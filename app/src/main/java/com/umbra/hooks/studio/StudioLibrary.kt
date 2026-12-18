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
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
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
import org.luckypray.dexkit.DexKitBridge
import dalvik.system.PathClassLoader

internal data class CatalogEntry(
    val name: String, val version: String, val packages: List<String>, val url: String,
    // Optional catalog metadata; blank when the catalog omits it.
    val author: String = "", val description: String = "", val testedAppVersion: String = "",
    // Catalog "type":"template": no fixed target; applying it asks the
    // user for an app and creates a normal config for that target.
    val template: Boolean = false,
)

/** A newer catalog version of a library configuration. */
internal data class ConfigUpdate(val catalogUrl: String, val entry: CatalogEntry)

/**
 * Dotted version comparison for catalog versions ("1.0", "1.1", "2.0.1").
 * Each segment compares by its leading number, missing segments count as
 * zero, and a plain release outranks a suffixed one ("1.0" > "1.0-beta").
 * Non-numeric segments compare lexically so the order stays deterministic
 * instead of failing on a catalog's free-form version string.
 */
internal fun compareConfigVersions(a: String, b: String): Int {
    val left = a.trim().split('.')
    val right = b.trim().split('.')
    for (i in 0 until maxOf(left.size, right.size)) {
        val l = left.getOrElse(i) { "0" }
        val r = right.getOrElse(i) { "0" }
        val lNumber = l.takeWhile(Char::isDigit).toLongOrNull() ?: 0L
        val rNumber = r.takeWhile(Char::isDigit).toLongOrNull() ?: 0L
        if (lNumber != rNumber) return lNumber.compareTo(rNumber)
        val lSuffix = l.dropWhile(Char::isDigit)
        val rSuffix = r.dropWhile(Char::isDigit)
        if (lSuffix != rSuffix) return when {
            lSuffix.isEmpty() -> 1
            rSuffix.isEmpty() -> -1
            else -> lSuffix.compareTo(rSuffix)
        }
    }
    return 0
}

private fun normalizeCatalogUrl(url: String) = url.trim().trimEnd('/').lowercase()

/**
 * A tracked configuration matches its catalog entry by download URL,
 * falling back to entry name + target packages if the catalog moved the
 * file. Configs without an origin (manual imports) never match.
 */
private fun catalogEntryFor(config: HookConfig, catalogs: List<Catalog>): Pair<Catalog, CatalogEntry>? {
    val origin = config.origin ?: return null
    val catalog = catalogs.firstOrNull {
        normalizeCatalogUrl(it.url) == normalizeCatalogUrl(origin.catalogUrl)
    } ?: return null
    val entry = catalog.entries.firstOrNull { it.url == origin.entryUrl }
        ?: catalog.entries.firstOrNull {
            // A template instance targets a user-chosen app, so its
            // packages never match the entry's (empty) list; name and
            // template kind are the fallback identity there.
            it.name == origin.entryName &&
                if (origin.template) it.template
                else it.packages.toSet() == config.targets().toSet()
        } ?: return null
    return catalog to entry
}

/** Which tracked configurations have a newer version in [catalogs], by config id. */
internal fun findConfigUpdates(
    configs: List<HookConfig>, catalogs: List<Catalog>,
): Map<String, ConfigUpdate> {
    val updates = mutableMapOf<String, ConfigUpdate>()
    for (config in configs) {
        val (catalog, entry) = catalogEntryFor(config, catalogs) ?: continue
        if (compareConfigVersions(entry.version, config.origin!!.version) > 0)
            updates[config.id] = ConfigUpdate(catalog.url, entry)
    }
    return updates
}

/**
 * Backfills display metadata into origins saved before author/tested
 * version were tracked. Only a same-version catalog entry may enrich
 * an origin: a newer entry's metadata belongs to the update, not to
 * the installed configuration.
 */
internal fun enrichConfigOrigins(
    configs: List<HookConfig>, catalogs: List<Catalog>,
): List<HookConfig> = configs.map { config ->
    val origin = config.origin ?: return@map config
    val entry = catalogEntryFor(config, catalogs)?.second ?: return@map config
    if (compareConfigVersions(entry.version, origin.version) != 0) config
    else config.copy(origin = origin.copy(
        author = entry.author.ifEmpty { origin.author },
        testedAppVersion = entry.testedAppVersion.ifEmpty { origin.testedAppVersion }))
}

internal fun configOrigin(catalogUrl: String, entry: CatalogEntry) = ConfigOrigin(
    catalogUrl, entry.url, entry.name, entry.version,
    author = entry.author, testedAppVersion = entry.testedAppVersion,
    template = entry.template)

/** Library instances already applied from [entry] of [catalogUrl]. */
internal fun templateInstances(
    configs: List<HookConfig>, catalogUrl: String, entry: CatalogEntry,
): List<HookConfig> = configs.filter { config ->
    val origin = config.origin
    origin != null && origin.template &&
        normalizeCatalogUrl(origin.catalogUrl) == normalizeCatalogUrl(catalogUrl) &&
        origin.entryUrl == entry.url
}

/** True when [entry] is already applied to [target]; one instance per target. */
internal fun isTemplateApplied(
    configs: List<HookConfig>, catalogUrl: String, entry: CatalogEntry, target: String,
): Boolean = templateInstances(configs, catalogUrl, entry)
    .any { it.targets() == listOf(target.trim()) }

/** The library config created by applying a fetched template to [target]. */
internal fun appliedTemplate(
    fetched: HookConfig, catalogUrl: String, entry: CatalogEntry, target: String,
): HookConfig = fetched.copy(
    id = java.util.UUID.randomUUID().toString(),
    name = entry.name, packages = target.trim(), selected = false,
    origin = configOrigin(catalogUrl, entry))

/**
 * A catalog update over [item]. A template instance keeps the target,
 * name and enabled state the user chose; only the rules (and process
 * scope) come from the newer template document.
 */
internal fun updatedConfig(
    item: HookConfig, fetched: HookConfig, catalogUrl: String, entry: CatalogEntry,
): HookConfig =
    if (item.origin?.template == true)
        fetched.copy(id = item.id, name = item.name, packages = item.packages,
            selected = item.selected, origin = configOrigin(catalogUrl, entry))
    else
        fetched.copy(id = item.id, selected = item.selected,
            origin = configOrigin(catalogUrl, entry))
internal data class RuleTestReport(val app: String, val version: String, val steps: List<String>,
    val matches: List<String>, val selected: List<String>)
internal data class BrowseEntry(val owner: String, val name: String, val descriptor: String,
    val constructor: Boolean)
/** Optional catalog text: only real strings count, trimmed and capped so
 *  a hostile catalog cannot flood a card; anything else reads as absent. */
private fun optionalText(entry: JSONObject, key: String, limit: Int): String =
    (entry.opt(key) as? String)?.trim()?.take(limit).orEmpty()

internal data class Catalog(val url: String, val name: String, val entries: List<CatalogEntry>, val document: JSONObject) {
    companion object {
        // The document text is depth-checked by JsonGuard at every parse
        // point (fetch, library load) before it reaches this reader.
        fun read(url: String, document: JSONObject): Catalog {
            require(document.optInt("schemaVersion") == 1) { "Unsupported catalog version." }
            val entries = document.getJSONArray("configs")
            require(entries.length() <= 1000) { "Catalog is too large." }
            return Catalog(url, document.getJSONObject("provider").getString("name"),
                (0 until entries.length()).map { i ->
                    val entry = entries.getJSONObject(i)
                    val apps = entry.getJSONArray("apps")
                    require(apps.length() <= 1000) { "Catalog entry lists too many apps." }
                    CatalogEntry(entry.getString("name"), entry.getString("versionName"),
                        (0 until apps.length()).map { apps.getJSONObject(it).getString("packageName") },
                        URL(URL(url), entry.getString("downloadUrl")).toString(),
                        author = optionalText(entry, "author", 100),
                        description = optionalText(entry, "description", 1000),
                        testedAppVersion = optionalText(entry, "testedAppVersion", 100),
                        // Unknown or absent type reads as a plain
                        // configuration, so older catalogs parse as before.
                        template = optionalText(entry, "type", 32) == "template")
                }, document)
        }
    }
}

private data class LoadedLibrary(
    val items: List<HookConfig>,
    val sources: List<Catalog>,
    val journal: String?,
    val defaultSourceDismissed: Boolean,
)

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

/** Unique-per-request URL so CDN caches (raw.githubusercontent serves
 *  catalog.json stale for minutes) cannot delay new catalog entries. */
internal fun cacheBustedUrl(url: String, now: Long): String =
    url + (if ('?' in url) "&" else "?") + "_=" + now

private fun fetch(url: String, fresh: Boolean = false): JSONObject {
    val address = URL(if (fresh) cacheBustedUrl(url, System.currentTimeMillis()) else url)
    require(address.protocol == "https" && address.host.isNotBlank() && address.userInfo == null) { "Enter an HTTPS catalog URL." }
    val connection = address.openConnection() as HttpsURLConnection
    return try {
        connection.connectTimeout = 6000
        connection.readTimeout = 10000
        connection.instanceFollowRedirects = false
        if (fresh) {
            connection.useCaches = false
            connection.setRequestProperty("Cache-Control", "no-cache")
            connection.setRequestProperty("Pragma", "no-cache")
        }
        require(connection.responseCode == 200) { "The server returned HTTP ${connection.responseCode}." }
        connection.inputStream.use { JsonGuard.parseObject(it.readDocument()) }
    } finally { connection.disconnect() }
}

internal class StudioLibrary(app: Application) : AndroidViewModel(app) {
    private val library = AtomicFile(File(app.filesDir, "hook-studio-v1.json"))
    var configs by mutableStateOf(emptyList<HookConfig>())
        private set
    var catalogs by mutableStateOf(emptyList<Catalog>())
        private set
    /** Newer catalog versions found by the last update check, by config id. */
    var configUpdates by mutableStateOf(emptyMap<String, ConfigUpdate>())
        private set
    private var checkingUpdates = false
    // Set when the user explicitly removes the built-in catalog source;
    // a dismissed default is never seeded again.
    private var defaultSourceDismissed = false
    var loaded by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
    private val draftState = mutableStateOf<HookConfig?>(null)
    var draft: HookConfig?
        get() = draftState.value
        set(value) {
            draftState.value = value
            // Persist the unsaved draft so process death does not lose
            // editing work. Stored raw: intermediate states may be invalid.
            val prefs = getApplication<Application>()
                .getSharedPreferences("umbra_studio_draft", android.content.Context.MODE_PRIVATE)
            if (value == null) prefs.edit().remove("draft").apply()
            else prefs.edit().putString("draft", JSONObject()
                .put("id", value.id).put("name", value.name).put("packages", value.packages)
                .put("selected", value.selected).put("mainProcessOnly", value.mainProcessOnly)
                .put("origin", value.origin?.json())
                .put("rules", JSONArray().also { a -> value.rules.forEach { a.put(it.json()) } })
                .toString()).apply()
        }
    var original by mutableStateOf<HookConfig?>(null)
    var rule by mutableStateOf<HookRule?>(null)
    var ruleIndex = -1
    var packages by mutableStateOf(emptyList<Pair<String, String>>())
        private set
    var testReport by mutableStateOf<RuleTestReport?>(null)
        private set
    var browseResults by mutableStateOf<List<BrowseEntry>?>(null)
        private set

    private var framework: XposedService? = null
    private var refreshQueued = false
    private var approval: CompletableDeferred<Unit>? = null
    private var requestedPackages = emptyList<String>()
    private var pendingSnapshot: String? = null
    var scope by mutableStateOf<Set<String>?>(null)
        private set
    var applied by mutableStateOf<String?>(null)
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

    private fun refresh(): Unit = work(quiet = true) {
        val service = framework ?: return@work
        val snapshot = withContext(Dispatchers.IO) {
            service.scope.toSet() to service.getRemotePreferences(Constants.PREFS_FILE).getString(Constants.KEY_CUSTOM_HOOKS_CONFIG, null)
        }
        if (framework === service) {
            scope = snapshot.first
            applied = snapshot.second
            if (pendingSnapshot == null) {
                // A pending snapshot (possibly the empty safe-disable one)
                // is flushed as-is below; recomputing the desired set must
                // not block it. With nothing pending, an over-limit enabled
                // set is not pushed and not silently emptied on reconnect:
                // the applied snapshot stays, and the synced state stays
                // visibly out of sync until the user disables something.
                val desired = runCatching { RuntimeSnapshot.encode(configs) }.getOrNull()
                if (desired == null) {
                    message = "Enabled configurations exceed the runtime limits; nothing was pushed. Disable a configuration to sync safely."
                } else if (desired != snapshot.second) persist(configs, catalogs, desired)
            }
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

    fun removePackage(packageName: String) = work {
        val service = checkNotNull(framework) { "Connect to LSPosed first." }
        withContext(Dispatchers.IO) { service.removeScope(listOf(packageName)) }
        check(service === framework) { "Framework disconnected. Refresh and retry." }
        scope = withContext(Dispatchers.IO) { service.scope.toSet() }
        check(packageName !in scope.orEmpty()) { "LSPosed has not removed this app from scope." }
        message = "Removed from scope. Restart the app to clear its hooks. Other targets stay enabled."
    }

    fun addPackage(packageName: String) = work {
        approve(listOf(packageName), packageName)
        message = "App added to scope."
    }

    private suspend fun flush(service: XposedService) {
        val snapshot = pendingSnapshot ?: return
        val success = withContext(Dispatchers.IO) {
            service.getRemotePreferences(Constants.PREFS_FILE).edit()
                .putString(Constants.KEY_CUSTOM_HOOKS_CONFIG, snapshot).commit()
        }
        check(success && service === framework) { "Changes saved locally. Reconnect to LSPosed to finish applying them." }
        applied = snapshot
        persist(configs, catalogs, null)
    }

    init {
        // Restore an unsaved draft from before process death, if any.
        runCatching {
            val text = app.getSharedPreferences("umbra_studio_draft", android.content.Context.MODE_PRIVATE)
                .getString("draft", null)
            if (text != null) {
                val j = JsonGuard.parseObject(text)
                val rules = j.getJSONArray("rules")
                draft = HookConfig(
                    id = j.optString("id").ifBlank { java.util.UUID.randomUUID().toString() },
                    name = j.optString("name"), packages = j.optString("packages"),
                    rules = (0 until rules.length()).map { HookRule.from(rules.getJSONObject(it)) },
                    selected = j.optBoolean("selected", false),
                    mainProcessOnly = j.optBoolean("mainProcessOnly", false),
                    origin = ConfigOrigin.from(j.optJSONObject("origin")),
                )
                original = draft
            }
        }
        load()
    }

    private fun work(quiet: Boolean = false, block: suspend () -> Unit) {
        // Never swallow a user action silently: they must know it did not
        // run instead of assuming it succeeded. Internal refreshes stay
        // quiet; they requeue through refreshQueued instead.
        if (busy) {
            if (!quiet) message = "Another operation is still in progress. Try again in a moment."
            return
        }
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

    fun load() = work(quiet = true) {
        val (items, sources, journal, dismissed) = withContext(Dispatchers.IO) {
            val json = try { library.openRead().use { JsonGuard.parseObject(it.readDocument(8 * 1024 * 1024)) } }
                catch (e: FileNotFoundException) { if (library.baseFile.exists()) throw e else JSONObject() }
            val items = json.optJSONArray("configs") ?: JSONArray()
            val sources = json.optJSONArray("sources") ?: JSONArray()
            // One corrupt entry must not lock the whole library: skip it,
            // keep everything else, and tell the user what was dropped.
            var skipped = 0
            val seenIds = HashSet<String>()
            val savedItems = (0 until items.length()).mapNotNull {
                runCatching {
                    val j = items.getJSONObject(it)
                    val parsed = HookConfig.parse(j)
                        .copy(id = j.getString("id"), selected = j.getBoolean("selected"),
                            origin = ConfigOrigin.from(j.optJSONObject("origin")))
                    // Duplicate ids would make edit/remove/enable act on
                    // every copy at once; later copies get a fresh id.
                    if (seenIds.add(parsed.id)) parsed
                    else parsed.copy(id = java.util.UUID.randomUUID().toString())
                }.getOrElse { skipped++; null }
            }
            val savedSources = (0 until sources.length()).mapNotNull {
                runCatching {
                    val j = sources.getJSONObject(it)
                    Catalog.read(j.getString("url"), j.getJSONObject("document"))
                }.getOrElse { skipped++; null }
            }
            if (skipped > 0) message =
                "$skipped damaged library entr${if (skipped == 1) "y was" else "ies were"} skipped. The rest loaded normally."
            LoadedLibrary(savedItems, savedSources,
                json.optString("pendingSnapshot").takeIf(String::isNotEmpty),
                json.optBoolean("defaultSourceDismissed", false))
        }
        pendingSnapshot = journal
        configs = items
        catalogs = sources
        defaultSourceDismissed = dismissed
        loaded = true
        if (DefaultCatalog.shouldSeed(sources.map(Catalog::url), dismissed)) {
            // Seed the built-in catalog so Sources is useful on first
            // run. It starts as an empty placeholder and fills in from
            // the background refresh below; offline it simply stays
            // empty until the user refreshes it.
            val placeholder = Catalog.read(DefaultCatalog.URL, JSONObject()
                .put("schemaVersion", 1)
                .put("provider", JSONObject().put("name", DefaultCatalog.NAME))
                .put("configs", JSONArray()))
            persist(configs, listOf(placeholder))
        }
        // Opening the app refreshes every added catalog silently, so
        // Sources is current by the time the user looks at it; opening
        // Custom hooks checks again. Never periodic, never notified.
        checkConfigUpdates()
    }

    /**
     * Refreshes every added catalog and flags tracked configurations
     * whose catalog version moved ahead. Runs when the app opens and
     * again when the Custom hooks screen opens — never periodically,
     * never with notifications —
     * and stays silent: offline or broken catalogs keep their last
     * known entries and simply produce no badges.
     */
    fun checkConfigUpdates() {
        if (checkingUpdates || !loaded || catalogs.isEmpty()) return
        checkingUpdates = true
        val sourcesAtStart = catalogs
        viewModelScope.launch {
            try {
                val fresh = coroutineScope {
                    sourcesAtStart.map { source ->
                        async(Dispatchers.IO) {
                            runCatching { Catalog.read(source.url, fetch(source.url, fresh = true)) }.getOrNull()
                        }
                    }.awaitAll()
                }
                // Sources added or removed while fetching win; only
                // catalogs still present take their refreshed entries.
                val merged = catalogs.map { current ->
                    fresh.firstOrNull { it?.url == current.url } ?: current
                }
                configUpdates = findConfigUpdates(configs, merged)
                // Show the refreshed entries immediately even while a
                // user operation (or the initial load) is in flight;
                // persisting must not race that operation's own write,
                // and its persist reads this state, so nothing is lost.
                val changed = merged != catalogs
                catalogs = merged
                if (!busy) {
                    val enriched = enrichConfigOrigins(configs, merged)
                    if (changed || enriched != configs)
                        runCatching { persist(enriched, merged) }
                }
            } finally {
                checkingUpdates = false
            }
        }
    }

    /** Imports the newer catalog version over [item], keeping its id and
     *  enabled state; scope is re-approved if the update targets new apps. */
    fun updateConfig(item: HookConfig) = work {
        val update = configUpdates[item.id]
            ?: throw IllegalStateException("No update is available for this configuration.")
        val fetched = withContext(Dispatchers.IO) { HookConfig.importDocument(fetch(update.entry.url)) }
        val updated = updatedConfig(item, fetched, update.catalogUrl, update.entry)
        if (updated.selected) approve(updated.targets(), item.id)
        storeConfig(updated, updated.selected)
        configUpdates = configUpdates - item.id
        message = if (updated.selected)
            "Updated to v${update.entry.version}. Restart the target app."
        else "Updated to v${update.entry.version}."
    }

    private suspend fun persist(items: List<HookConfig>, sources: List<Catalog>, journal: String? = pendingSnapshot) {
        withContext(Dispatchers.IO) {
            val configsJson = JSONArray()
            items.forEach {
                configsJson.put(it.json().put("id", it.id).put("selected", it.selected)
                    .put("origin", it.origin?.json()))
            }
            val sourcesJson = JSONArray()
            sources.forEach { sourcesJson.put(JSONObject().put("url", it.url).put("document", it.document)) }
            val bytes = JSONObject().put("configs", configsJson).put("sources", sourcesJson)
                .put("pendingSnapshot", journal)
                .put("defaultSourceDismissed", defaultSourceDismissed).toString().toByteArray()
            require(bytes.size <= 8 * 1024 * 1024) { "Library storage limit reached." }
            val stream = library.startWrite()
            try { stream.write(bytes); library.finishWrite(stream) }
            catch (e: Exception) { library.failWrite(stream); throw e }
        }
        configs = items
        catalogs = sources
        pendingSnapshot = journal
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
        // Disabling (or saving a previously enabled configuration as
        // disabled) must never be refused because the remaining enabled
        // set exceeds the runtime limits: an empty snapshot is pushed
        // instead. Enabling stays strict so the limit error is visible.
        val snapshot = when {
            !sync -> pendingSnapshot
            item.selected -> RuntimeSnapshot.encode(items)
            else -> RuntimeSnapshot.encodeOrEmpty(items)
        }
        persist(items, catalogs, snapshot)
        if (sync) framework?.let { flush(it) }
    }

    fun save(activate: Boolean) {
        val item = draft ?: return
        item.problem()?.let { message = it; return }
        val duplicate = configs.any { other ->
            other.id != item.id && other.name.equals(item.name, true) &&
                other.targets() == item.targets() &&
                other.rules.map { it.json().toString() } == item.rules.map { it.json().toString() }
        }
        if (duplicate) {
            message = "An identical configuration already exists in the library."
            return
        }
        work {
            require(item.json().toString(2).toByteArray().size <= documentLimit) { "Configuration is too large to export." }
            if (activate) approve(item.targets(), item.id)
            val wasSelected = configs.any { it.id == item.id && it.selected }
            val saved = item.copy(selected = activate)
            storeConfig(saved, activate || wasSelected)
            // Saving can wait on scope approval while the editor stays
            // editable. Edits made meanwhile must not be discarded by
            // closing the draft over them.
            if (draft == item) {
                closeDraft()
                message = if (activate) "Enabled. Restart the target app." else "Configuration saved."
            } else {
                original = saved
                message = "Saved. Your newer edits are still open and unsaved."
            }
        }
    }

    fun enable(item: HookConfig, enabled: Boolean) = work {
        if (enabled) approve(item.targets(), item.id)
        storeConfig(item.copy(selected = enabled), true)
        // If the remaining enabled set still exceeds the runtime limits,
        // an empty snapshot was pushed instead; say so plainly.
        val emptied = !enabled && runCatching { RuntimeSnapshot.encode(configs) }.isFailure
        message = when {
            emptied && pendingSnapshot != null ->
                "Disabled. Remaining enabled configurations exceed the runtime limits, so an empty snapshot will sync when LSPosed reconnects."
            emptied ->
                "Disabled. Remaining enabled configurations exceed the runtime limits, so an empty snapshot was pushed. Restart the target apps."
            pendingSnapshot != null -> "Changes saved. They will sync when LSPosed reconnects."
            enabled -> "Enabled. Restart the target app."
            else -> "Disabled. Restart the target app."
        }
    }

    fun remove(item: HookConfig) = work {
        configUpdates = configUpdates - item.id
        val items = configs.filterNot { it.id == item.id }
        persist(items, catalogs, if (item.selected) RuntimeSnapshot.encodeOrEmpty(items) else pendingSnapshot)
        if (item.selected) framework?.let { flush(it) }
    }

    fun importFile(uri: Uri) = work {
        val item = withContext(Dispatchers.IO) {
            val json = getApplication<Application>().contentResolver.openInputStream(uri)?.use { it.readDocument() }
            HookConfig.importDocument(JsonGuard.parseObject(requireNotNull(json) { "File could not be opened." }))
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
        val source = withContext(Dispatchers.IO) { Catalog.read(url, fetch(url, fresh = true)) }
        if (DefaultCatalog.isDefault(url)) defaultSourceDismissed = false
        persist(configs, catalogs.filterNot {
            it.url.trim().trimEnd('/').equals(url.trim().trimEnd('/'), ignoreCase = true)
        } + source)
        message = "Catalog refreshed."
    }

    fun removeSource(source: Catalog) = work {
        if (DefaultCatalog.isDefault(source.url)) defaultSourceDismissed = true
        persist(configs, catalogs - source)
    }

    fun openEntry(source: Catalog, entry: CatalogEntry) = work {
        require(!entry.template) { "Apply this template to an app instead." }
        val item = withContext(Dispatchers.IO) { HookConfig.importDocument(fetch(entry.url)) }
        // Remember where it came from so later catalog versions surface
        // as updates on its Library card once it is saved.
        edit(item.copy(origin = configOrigin(source.url, entry)))
    }

    /**
     * Applies a catalog template to one chosen [target] app, creating a
     * normal (disabled) library configuration. Enabling stays the usual
     * Library action, which requests LSPosed scope for the target.
     */
    fun applyTemplate(source: Catalog, entry: CatalogEntry, target: String) = work {
        require(entry.template) { "This catalog entry is not a template." }
        val chosen = target.trim()
        require(isValidPackageName(chosen)) { "Enter a valid app package." }
        require(!isTemplateApplied(configs, source.url, entry, chosen)) {
            "${entry.name} is already applied to $chosen."
        }
        val fetched = withContext(Dispatchers.IO) { HookConfig.importDocument(fetch(entry.url)) }
        val item = appliedTemplate(fetched, source.url, entry, chosen)
        item.problem()?.let { throw IllegalArgumentException(it) }
        storeConfig(item, sync = false)
        message = "Applied ${entry.name} to $chosen. Enable it from Library to request scope."
    }

    fun readPackages() = work {
        packages = withContext(Dispatchers.IO) {
            val pm = getApplication<Application>().packageManager
            pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                .map { it.loadLabel(pm).toString() to it.activityInfo.packageName }
                .distinctBy { it.second }.sortedBy { it.first.lowercase() }
        }
    }

    fun dismissTest() { testReport = null }
    fun dismissBrowse() { browseResults = null }

    /** Search the target APK for methods/constructors by name or class text. */
    fun browse(packageName: String, query: String) = work {
        require(query.isNotBlank()) { "Enter a search text." }
        browseResults = withContext(Dispatchers.IO) {
            val app = getApplication<Application>()
            val info = app.packageManager.getPackageInfo(packageName, 0)
            val targetApp = requireNotNull(info.applicationInfo) { "Target APK is unavailable." }
            val paths = listOf(targetApp.sourceDir) + targetApp.splitSourceDirs.orEmpty()
            val loader = PathClassLoader(paths.joinToString(File.pathSeparator), ClassLoader.getSystemClassLoader())
            System.loadLibrary("dexkit")
            DexKitBridge.create(loader, true).use { dex ->
                val byName = dex.findMethod { matcher {
                    name(query, org.luckypray.dexkit.query.enums.StringMatchType.Contains)
                } }
                val byClass = dex.findMethod { matcher {
                    declaredClass(query, org.luckypray.dexkit.query.enums.StringMatchType.Contains)
                } }
                (byName + byClass).distinctBy { it.descriptor }
                    .sortedBy { it.descriptor }.take(200).map { data ->
                        BrowseEntry(data.className, data.methodName, data.descriptor, data.isConstructor)
                    }
            }
        }
    }

    fun testRule(packageName: String, candidate: HookRule) = work {
        candidate.problem()?.let { throw IllegalArgumentException(it) }
        testReport = withContext(Dispatchers.IO) {
            val app = getApplication<Application>()
            val pm = app.packageManager
            val info = pm.getPackageInfo(packageName, 0)
            val targetApp = requireNotNull(info.applicationInfo) { "Target APK is unavailable." }
            val paths = listOf(targetApp.sourceDir) + targetApp.splitSourceDirs.orEmpty()
            val loader = PathClassLoader(paths.joinToString(File.pathSeparator), ClassLoader.getSystemClassLoader())
            val steps = mutableListOf<String>()
            val matches = mutableListOf<String>()
            var selected = emptyList<String>()
            var selectedMethods = emptyList<java.lang.reflect.Executable>()
            // DexKit is only opened when a step actually needs it; a pure
            // exact preview is reflection-only, like the runtime.
            var dex: DexKitBridge? = null
            try {
                for (step in RuleSearch.steps(candidate)) {
                    try {
                        // The preview must resolve exactly like the runtime:
                        // an exact rule without opcodes also sees inherited
                        // methods, which a declared-class DexKit search misses.
                        // Same candidate ordering, completeness and
                        // selection as the runtime, so the preview picks
                        // exactly what installation would pick.
                        val result: CandidateResult =
                            if (candidate.isDiscovery) {
                                if (dex == null) {
                                    System.loadLibrary("dexkit")
                                    dex = DexKitBridge.create(loader, true)
                                }
                                val discovery = DiscoverySearch.find(dex, candidate, loader)
                                discovery.diagnostics.forEach { steps += it }
                                CandidateResult(discovery.methods,
                                    if (discovery.partial) CandidateCompleteness.PARTIAL
                                    else CandidateCompleteness.COMPLETE)
                            } else if (step == Lookup.EXACT && candidate.opcodes.isBlank()) {
                                val exact = RuleSearch.exactExecutables(candidate, loader)
                                CandidateSelection.result(exact,
                                    if (exact.size > CandidateSelection.LIMIT)
                                        CandidateCompleteness.TRUNCATED
                                    else CandidateCompleteness.COMPLETE)
                            } else {
                                if (dex == null) {
                                    System.loadLibrary("dexkit")
                                    dex = DexKitBridge.create(loader, true)
                                }
                                val data = RuleSearch.find(dex, candidate, step)
                                var unresolved = 0
                                val resolved = data.mapNotNull { item ->
                                    runCatching<java.lang.reflect.Executable> {
                                        if (item.isConstructor) item.getConstructorInstance(loader)
                                        else item.getMethodInstance(loader)
                                    }.onFailure { unresolved++ }.getOrNull()
                                }
                                CandidateSelection.result(resolved, when {
                                    unresolved > 0 -> CandidateCompleteness.PARTIAL
                                    data.size > CandidateSelection.LIMIT ->
                                        CandidateCompleteness.TRUNCATED
                                    else -> CandidateCompleteness.COMPLETE
                                })
                            }
                        val methods = result.candidates
                        val picked = if (candidate.isDiscovery) methods
                            else CandidateSelection.select(candidate, result)
                        steps += "${step.label}: ${methods.size} match(es) " +
                            "(${result.completeness.name.lowercase()}), ${picked.size} selected"
                        matches += methods.map { "${step.name}: ${RuleSearch.descriptor(it)}" }
                        if (picked.isNotEmpty()) {
                            selected = picked.map { RuleSearch.descriptor(it) }
                            selectedMethods = picked
                            break
                        }
                    } catch (error: Exception) {
                        steps += "${step.label}: ${error.localizedMessage ?: error.javaClass.simpleName}"
                    }
                }
            } finally {
                dex?.close()
            }
            // A preview that only finds the method can still fail at
            // install time when the action does not fit it. Run the same
            // prepare-time validation the runtime runs.
            if (selectedMethods.isNotEmpty()) {
                val engine = CustomHookEngine()
                selectedMethods.forEach { method ->
                    steps += try {
                        engine.prepare(candidate, method)
                        "Action ${candidate.action.label}: valid for ${RuleSearch.descriptor(method)}"
                    } catch (error: Exception) {
                        "Action ${candidate.action.label}: INVALID for ${RuleSearch.descriptor(method)} (${error.javaClass.simpleName})"
                    } catch (error: LinkageError) {
                        "Action ${candidate.action.label}: INVALID for ${RuleSearch.descriptor(method)} (${error.javaClass.simpleName})"
                    }
                }
            }
            RuleTestReport(packageName, info.versionName ?: "Installed", steps, matches, selected)
        }
    }
}
