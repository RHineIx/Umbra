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

    init { load() }

    private fun work(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        viewModelScope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { message = e.localizedMessage ?: "Could not read or save this document." }
            finally { busy = false }
        }
    }

    fun load() = work {
        val (items, sources) = withContext(Dispatchers.IO) {
            val json = try { library.openRead().use { JSONObject(it.readDocument(8 * 1024 * 1024)) } }
                catch (e: FileNotFoundException) { if (library.baseFile.exists()) throw e else JSONObject() }
            val items = json.optJSONArray("configs") ?: JSONArray()
            val sources = json.optJSONArray("sources") ?: JSONArray()
            (0 until items.length()).map {
                val j = items.getJSONObject(it)
                HookConfig.parse(j).copy(id = j.getString("id"), selected = j.getBoolean("selected"))
            } to (0 until sources.length()).map {
                val j = sources.getJSONObject(it)
                Catalog.read(j.getString("url"), j.getJSONObject("document"))
            }
        }
        configs = items
        catalogs = sources
        loaded = true
    }

    private suspend fun persist(items: List<HookConfig>, sources: List<Catalog>) {
        withContext(Dispatchers.IO) {
            val configsJson = JSONArray()
            items.forEach { configsJson.put(it.json().put("id", it.id).put("selected", it.selected)) }
            val sourcesJson = JSONArray()
            sources.forEach { sourcesJson.put(JSONObject().put("url", it.url).put("document", it.document)) }
            val bytes = JSONObject().put("configs", configsJson).put("sources", sourcesJson).toString().toByteArray()
            require(bytes.size <= 8 * 1024 * 1024) { "Library storage limit reached." }
            val stream = library.startWrite()
            try { stream.write(bytes); library.finishWrite(stream) }
            catch (e: Exception) { library.failWrite(stream); throw e }
        }
        configs = items
        catalogs = sources
    }

    fun edit(config: HookConfig) {
        draft = config
        original = config
        rule = null
    }

    fun closeDraft() { draft = null; original = null; rule = null }

    fun save(selected: Boolean) {
        val item = draft?.copy(selected = selected) ?: return
        item.problem()?.let { message = it; return }
        work {
            require(item.json().toString(2).toByteArray().size <= documentLimit) { "Configuration is too large to export." }
            persist(if (configs.none { it.id == item.id }) configs + item else configs.map { if (it.id == item.id) item else it }, catalogs)
            closeDraft()
            message = "Configuration saved."
        }
    }

    fun choose(item: HookConfig) = work {
        persist(configs.map { if (it.id == item.id) it.copy(selected = !it.selected) else it }, catalogs)
    }

    fun remove(item: HookConfig) = work { persist(configs.filterNot { it.id == item.id }, catalogs) }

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
