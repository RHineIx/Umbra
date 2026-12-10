package com.umbra.hooks.studio

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.util.AtomicFile
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.libxposed.service.XposedService
import com.umbra.hooks.utils.Constants
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.net.URL
import javax.net.ssl.HttpsURLConnection

internal data class CatalogEntry(val name: String, val version: String, val packages: List<String>, val url: String)
internal data class Catalog(val url: String, val name: String, val entries: List<CatalogEntry>, val document: JSONObject) {
    companion object {
        fun read(url: String, document: JSONObject): Catalog {
            require(document.optInt("schemaVersion") == 1) { "Unsupported catalog version." }
            val entries = document.getJSONArray("configs")
            require(entries.length() <= 1000) { "Catalog is too large." }
            return Catalog(url, document.getJSONObject("provider").getString("name"),
                (0 until entries.length()).map { i ->
                    val entry = entries.getJSONObject(i)
                    val apps = entry.getJSONArray("apps")
                    CatalogEntry(entry.getString("name"), entry.getString("versionName"),
                        (0 until apps.length()).map { apps.getJSONObject(it).getString("packageName") },
                        URL(URL(url), entry.getString("downloadUrl")).toString())
                }, document)
        }
    }
}

private const val documentLimit = 512 * 1024
private fun InputStream.readDocument(limit: Int = documentLimit): String {
    val buffer = ByteArray(8192)
    val out = ByteArrayOutputStream()
    while (true) {
        val count = read(buffer)
        if (count == -1) break
        require(out.size() + count <= limit) { "The document is too large." }
        out.write(buffer, 0, count)
    }
    return out.toString("UTF-8")
}

private fun fetch(url: String): JSONObject {
    val address = URL(url)
    require(address.protocol == "https" && address.host.isNotBlank() && address.userInfo == null) { "Enter an HTTPS catalog URL." }
    val connection = address.openConnection() as HttpsURLConnection
    return try {
        connection.connectTimeout = 6000
        connection.readTimeout = 10000
        connection.instanceFollowRedirects = false
        require(connection.responseCode == 200) { "The server returned HTTP ${connection.responseCode}." }
        connection.inputStream.use { JSONObject(it.readDocument()) }
    } finally { connection.disconnect() }
}

internal class StudioLibrary(app: Application) : AndroidViewModel(app) {
    private val library = AtomicFile(File(app.filesDir, "hook-studio-v1.json"))
    var configs by mutableStateOf(emptyList<HookConfig>())
        private set
    var catalogs by mutableStateOf(emptyList<Catalog>())
        private set
    var loaded by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
    var draft by mutableStateOf<HookConfig?>(null)
    var original by mutableStateOf<HookConfig?>(null)
    var rule by mutableStateOf<HookRule?>(null)
    var ruleIndex = -1
    var packages by mutableStateOf(emptyList<Pair<String, String>>())
        private set

    private var framework: XposedService? = null
    private var refreshQueued = false
    private var approval: CompletableDeferred<Unit>? = null
    private var requestedPackages = emptyList<String>()
    private var pendingMask: Int? = null
    var scope by mutableStateOf<Set<String>?>(null)
        private set
    var applied by mutableStateOf<Int?>(null)
        private set
    var awaiting by mutableStateOf<String?>(null)
        private set
    var connected by mutableStateOf(false)
        private set

    fun connect(service: XposedService?) {
        if (framework !== service) {
            approval?.completeExceptionally(IllegalStateException("Framework connection changed. Please retry."))
            scope = null
            applied = null
        }
        framework = service
        connected = service != null
        if (service == null) return
        approval?.let { reply ->
            val packages = requestedPackages
            viewModelScope.launch {
                val granted = withContext(Dispatchers.IO) { runCatching { service.scope.containsAll(packages) }.getOrDefault(false) }
                if (granted && framework === service && approval === reply) reply.complete(Unit)
            }
        }
        if (busy || !loaded) refreshQueued = true else refresh()
    }

    private fun refresh(): Unit = work {
        val service = framework ?: return@work
        val snapshot = withContext(Dispatchers.IO) {
            service.scope.toSet() to service.getRemotePreferences(Constants.PREFS_FILE).getInt(DARK_TUNNEL_SELECTION, 0)
        }
        if (framework === service) {
            scope = snapshot.first
            applied = snapshot.second
            val retained = snapshot.second and AdRule.selection(configs)
            if (pendingMask == null && retained != snapshot.second) persist(configs, catalogs, retained)
            flush(service)
        }
    }

    private suspend fun approve(targets: List<String>, requestId: String) {
        val service = checkNotNull(framework) { "Enable Umbra in LSPosed, then try again." }
        scope = ensureScope(targets, read = {
            check(service === framework) { "Framework disconnected." }
            withContext(Dispatchers.IO) { service.scope.toSet() }
        }, request = { missing ->
            val reply = CompletableDeferred<Unit>()
            requestedPackages = missing
            approval = reply
            awaiting = requestId
            try { requestApproval(service, missing, reply) }
            finally { awaiting = null; approval = null; reply.cancel() }
        })
    }

    fun cancelRequest() {
        approval?.completeExceptionally(IllegalStateException("Scope request cancelled in Umbra."))
    }

    fun addScope(item: HookConfig) = work {
        approve(item.targets(), item.id)
        message = "Apps added to scope."
    }

    fun removePackage(packageName: String) = work {
        val service = checkNotNull(framework) { "Connect to LSPosed first." }
        withContext(Dispatchers.IO) { service.removeScope(listOf(packageName)) }
        check(service === framework) { "Framework disconnected. Refresh and retry." }
        scope = withContext(Dispatchers.IO) { service.scope.toSet() }
        check(packageName !in scope.orEmpty()) { "LSPosed has not removed this app from scope." }
        val updated = configs.map { if (it.selected && packageName in it.targets()) it.copy(selected = false) else it }
        persist(updated, catalogs, AdRule.selection(updated))
        flush(service)
        message = "Removed from scope. Restart the app to clear existing hooks."
    }

    fun addPackage(packageName: String) = work {
        approve(listOf(packageName), packageName)
        message = "App added to scope."
    }

    private suspend fun flush(service: XposedService) {
        val mask = pendingMask ?: return
        val success = withContext(Dispatchers.IO) {
            service.getRemotePreferences(Constants.PREFS_FILE).edit().putInt(DARK_TUNNEL_SELECTION, mask).commit()
        }
        check(success && service === framework) { "Changes saved locally. Reconnect to LSPosed to finish applying them." }
        applied = mask
        persist(configs, catalogs, null)
    }

    init { load() }

    private fun work(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        viewModelScope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { message = e.localizedMessage ?: "Could not read or save this document." }
            finally {
                busy = false
                if (refreshQueued && loaded) {
                    refreshQueued = false
                    if (framework != null) refresh()
                }
            }
        }
    }

    fun load() = work {
        val (items, sources, journal) = withContext(Dispatchers.IO) {
            val json = try { library.openRead().use { JSONObject(it.readDocument(8 * 1024 * 1024)) } }
                catch (e: FileNotFoundException) { if (library.baseFile.exists()) throw e else JSONObject() }
            val items = json.optJSONArray("configs") ?: JSONArray()
            val sources = json.optJSONArray("sources") ?: JSONArray()
            val savedItems = (0 until items.length()).map {
                val j = items.getJSONObject(it)
                HookConfig.parse(j).copy(id = j.getString("id"), selected = j.getBoolean("selected"))
            }
            val savedSources = (0 until sources.length()).map {
                val j = sources.getJSONObject(it)
                Catalog.read(j.getString("url"), j.getJSONObject("document"))
            }
            Triple(savedItems, savedSources, if (json.has("pendingMask")) json.getInt("pendingMask") else null)
        }
        pendingMask = journal
        configs = items
        catalogs = sources
        loaded = true
    }

    private suspend fun persist(items: List<HookConfig>, sources: List<Catalog>, journal: Int? = pendingMask) {
        withContext(Dispatchers.IO) {
            val configsJson = JSONArray()
            items.forEach { configsJson.put(it.json().put("id", it.id).put("selected", it.selected)) }
            val sourcesJson = JSONArray()
            sources.forEach { sourcesJson.put(JSONObject().put("url", it.url).put("document", it.document)) }
            val bytes = JSONObject().put("configs", configsJson).put("sources", sourcesJson).put("pendingMask", journal).toString().toByteArray()
            require(bytes.size <= 8 * 1024 * 1024) { "Library storage limit reached." }
            val stream = library.startWrite()
            try { stream.write(bytes); library.finishWrite(stream) }
            catch (e: Exception) { library.failWrite(stream); throw e }
        }
        configs = items
        catalogs = sources
        pendingMask = journal
    }

    fun edit(config: HookConfig) {
        draft = config
        original = config
        rule = null
    }

    fun closeDraft() { draft = null; original = null; rule = null }

    private suspend fun storeConfig(item: HookConfig, sync: Boolean) {
        val items = if (configs.any { it.id == item.id }) configs.map { if (it.id == item.id) item else it }
            else configs + item
        persist(items, catalogs, if (sync) AdRule.selection(items) else pendingMask)
        if (sync) framework?.let { flush(it) }
    }

    fun save(activate: Boolean) {
        val item = draft ?: return
        item.problem()?.let { message = it; return }
        work {
            require(item.json().toString(2).toByteArray().size <= documentLimit) { "Configuration is too large to export." }
            if (activate) approve(item.targets(), item.id)
            val wasSelected = configs.any { it.id == item.id && it.selected }
            storeConfig(item.copy(selected = activate), activate || wasSelected)
            closeDraft()
            message = if (activate) "Enabled. Restart the target app." else "Configuration saved."
        }
    }

    fun enable(item: HookConfig, enabled: Boolean) = work {
        if (enabled) approve(item.targets(), item.id)
        storeConfig(item.copy(selected = enabled), true)
        message = when {
            pendingMask != null -> "Changes saved. They will sync when LSPosed reconnects."
            enabled -> "Enabled. Restart the target app."
            else -> "Disabled. Restart the target app."
        }
    }

    fun remove(item: HookConfig) = work {
        val items = configs.filterNot { it.id == item.id }
        persist(items, catalogs, if (item.selected) AdRule.selection(items) else pendingMask)
        if (item.selected) framework?.let { flush(it) }
    }

    fun importFile(uri: Uri) = work {
        val item = withContext(Dispatchers.IO) {
            val json = getApplication<Application>().contentResolver.openInputStream(uri)?.use { it.readDocument() }
            HookConfig.importDocument(JSONObject(requireNotNull(json) { "File could not be opened." }))
        }
        edit(item)
        message = "Review this configuration before saving."
    }

    fun export(uri: Uri, text: String) = work {
        withContext(Dispatchers.IO) {
            val stream = getApplication<Application>().contentResolver.openOutputStream(uri, "wt")
            requireNotNull(stream) { "File could not be opened." }.use { it.write(text.toByteArray()) }
        }
        message = "Configuration exported."
    }

    fun source(url: String) = work {
        val source = withContext(Dispatchers.IO) { Catalog.read(url, fetch(url)) }
        persist(configs, catalogs.filterNot { it.url == url } + source)
        message = "Catalog refreshed."
    }

    fun removeSource(source: Catalog) = work { persist(configs, catalogs - source) }

    fun openEntry(entry: CatalogEntry) = work {
        val item = withContext(Dispatchers.IO) { HookConfig.importDocument(fetch(entry.url)) }
        edit(item)
    }

    fun readPackages() = work {
        packages = withContext(Dispatchers.IO) {
            val pm = getApplication<Application>().packageManager
            pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                .map { it.loadLabel(pm).toString() to it.activityInfo.packageName }
                .distinctBy { it.second }.sortedBy { it.first.lowercase() }
        }
    }
}
