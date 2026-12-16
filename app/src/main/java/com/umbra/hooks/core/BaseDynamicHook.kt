package com.umbra.hooks.core

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import com.umbra.hooks.utils.Constants
import com.umbra.hooks.utils.PrefsManager
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface
import org.luckypray.dexkit.DexKitBridge
import java.io.File
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Shared lifecycle and exact-build cache for background-discovered hooks.
 * Gboard overrides initialization to preserve its early synchronous discovery.
 * Target-specific matchers and hook callbacks remain the responsibility of adapters.
 */
abstract class BaseDynamicHook : AppHook {
    protected abstract val tag: String
    protected abstract val prefsCacheName: String
    protected abstract val successToastMessage: String
    protected open val discoveryRulesVersion: Int = 1
    // Deferred adapters can legitimately install no handles during discovery.
    // A discovery result must not be reported as installed in that case.
    protected open val mayDeferInstallation: Boolean = false

    /**
     * Whether a cached discovery result contains everything this hook
     * looks for. A partial result (some evidence found, some missing)
     * is still applied, but discovery retries after
     * [DynamicCacheRules.PARTIAL_RETRY_MS] instead of the partial cache
     * sealing out the missing hooks forever — the Grafika Pairip-only
     * and Showly no-sync caches did exactly that.
     */
    protected open fun isCacheComplete(cachePrefs: SharedPreferences): Boolean = true

    @Volatile protected var logsEnabled = false
    protected lateinit var xposedModule: XposedModule
    protected lateinit var targetClassLoader: ClassLoader

    private val lifecycle = Any()
    private val activeHookHandles = mutableListOf<XposedInterface.HookHandle>()
    private val attemptHandles = ThreadLocal<MutableList<XposedInterface.HookHandle>>()
    private val started = AtomicBoolean(false)
    private val attached = AtomicBoolean(false)
    @Volatile private var detached = false
    private var worker: ExecutorService? = null
    private var task: Future<*>? = null

    protected fun logInfo(message: String) {
        if (logsEnabled) xposedModule.log(Log.INFO, tag, message)
    }

    protected fun logError(message: String, t: Throwable? = null) {
        if (logsEnabled) {
            if (t != null) xposedModule.log(Log.ERROR, tag, message, t)
            else xposedModule.log(Log.ERROR, tag, message)
        }
    }

    /** A late registration from a cancelled scan is immediately unhooked. */
    protected fun registerHook(handle: XposedInterface.HookHandle?) {
        if (handle == null) return
        val accepted = synchronized(lifecycle) {
            if (detached) false else {
                activeHookHandles.add(handle)
                attemptHandles.get()?.add(handle)
                true
            }
        }
        if (!accepted) unhook(handle)
    }

    private fun unhook(handle: XposedInterface.HookHandle) {
        try { handle.unhook() } catch (_: Throwable) {}
    }

    override fun detachAll() {
        val handles = synchronized(lifecycle) {
            detached = true
            task?.cancel(true)
            worker?.shutdownNow()
            task = null
            worker = null
            activeHookHandles.toList().asReversed().also { activeHookHandles.clear() }
        }
        handles.forEach(::unhook)
        logInfo("[TEARDOWN] Detached " + handles.size + " hooks and cancelled discovery.")
    }

    override fun handleLoadPackage(module: XposedModule, param: XposedModuleInterface.PackageLoadedParam) {
        if (detached || param.packageName !in targetPackages || !started.compareAndSet(false, true)) return
        xposedModule = module
        targetClassLoader = param.defaultClassLoader
        logsEnabled = PrefsManager.getHookInt(module, Constants.KEY_GLOBAL_LOGS, 0) == 1

        try {
            val attach = android.app.Application::class.java.getDeclaredMethod("attach", Context::class.java)
            registerHook(module.hook(attach).intercept { chain ->
                val result = chain.proceed()
                try {
                    val context = chain.args.firstOrNull() as? Context
                    if (!detached && context != null && context.packageName in targetPackages &&
                        attached.compareAndSet(false, true)) {
                        targetClassLoader = context.classLoader
                        onAppAttached(context)
                    }
                } catch (t: Throwable) {
                    logError("[ERROR] Dynamic initialization failed.", t)
                }
                result
            })
        } catch (t: Throwable) {
            logError("[ERROR] Failed to hook Application.attach", t)
        }
        if (!detached) onPackageLoaded(targetClassLoader)
    }

    override fun handleHotReload(
        module: XposedModule,
        param: XposedModuleInterface.PackageLoadedParam,
        context: Context,
    ) {
        if (detached || param.packageName !in targetPackages || !started.compareAndSet(false, true)) return
        xposedModule = module
        targetClassLoader = context.classLoader
        logsEnabled = PrefsManager.getHookInt(module, Constants.KEY_GLOBAL_LOGS, 0) == 1
        // Mirror the cold-start order (early hooks first, then the attached
        // initialization) but run the attached step now: Application.attach
        // already happened in this process and will not fire again.
        if (!detached) onPackageLoaded(targetClassLoader)
        if (!detached && attached.compareAndSet(false, true)) {
            try {
                onAppAttached(context)
            } catch (t: Throwable) {
                logError("[ERROR] Hot-reload initialization failed.", t)
            }
        }
        logInfo("[HOT-RELOAD] Reinstalled after module update without process restart.")
    }

    open fun onPackageLoaded(classLoader: ClassLoader) {}

    private fun identity(context: Context): String? = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        @Suppress("DEPRECATION")
        val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        val app = context.applicationInfo
        val paths = listOf(app.sourceDir) + app.splitSourceDirs.orEmpty()
        // Hashing every split on every process start is main-thread I/O
        // before the target finishes launching. The content hash is still
        // what the cache binds to; it is simply memoized against the
        // files' path/length/mtime/version stat, and recomputed whenever
        // any of those change (which every real update does).
        val stat = (listOf(context.packageName, code.toString(), info.lastUpdateTime.toString(),
            discoveryRulesVersion.toString()) + paths.map { path ->
            val file = File(path); "$path:${file.length()}:${file.lastModified()}"
        }).joinToString("|")
        val memo = context.getSharedPreferences(prefsCacheName + "_identity", Context.MODE_PRIVATE)
        if (memo.getString("stat", null) == stat) {
            memo.getString("key", null)?.let { return@runCatching it }
        }
        val key = DynamicCacheRules.buildKey(context.packageName, code, info.versionName, info.lastUpdateTime,
            DynamicCacheRules.sha256(File(app.sourceDir)),
            app.splitSourceDirs.orEmpty().map { DynamicCacheRules.sha256(File(it)) },
            discoveryRulesVersion)
        memo.edit().putString("stat", stat).putString("key", key).apply()
        key
    }.getOrNull()

    private fun hasCandidates(prefs: SharedPreferences): Boolean =
        hasValidCache(prefs) && DynamicCacheRules.hasTargets(prefs.all)

    /**
     * Track only handles created on this installation thread. Existing lifecycle
     * hooks and independently deferred callbacks are never part of its rollback.
     */
    private fun attempt(block: () -> Unit): Int? {
        if (detached) return null
        val batch = mutableListOf<XposedInterface.HookHandle>()
        attemptHandles.set(batch)
        return try {
            block()
            if (detached) null else batch.size
        } catch (t: Throwable) {
            val rollback = synchronized(lifecycle) {
                batch.asReversed().filter { activeHookHandles.remove(it) }
            }
            rollback.forEach(::unhook)
            logError("[ERROR] Installation attempt failed; its registered handles were rolled back.", t)
            null
        } finally {
            attemptHandles.remove()
        }
    }

    /**
     * Honour a user cache-clear request before anything reads the cache:
     * empty the discovery cache and the identity memo in place (the old
     * cache is not retained anywhere), then record the generation beside
     * the empty cache so the wipe happens exactly once and discovery
     * below rebuilds from scratch into the same files. Returns the
     * generation now stored, so later cache rewrites in this process
     * (publish, negative stamp) can preserve the marker.
     */
    private fun applyCacheClearRequest(context: Context, prefs: SharedPreferences): Long {
        val stored = prefs.getLong(CacheClearRules.STORED_GENERATION_KEY, 0L)
        val requested = PrefsManager.requestedClearGeneration(xposedModule, context.packageName)
        if (!CacheClearRules.shouldClear(requested, stored)) return stored
        prefs.edit().clear()
            .putLong(CacheClearRules.STORED_GENERATION_KEY, requested).commit()
        runCatching {
            context.getSharedPreferences(prefsCacheName + "_identity", Context.MODE_PRIVATE)
                .edit().clear().commit()
        }
        logInfo("[CACHE] Cleared by user request; rediscovering.")
        return requested
    }

    private fun onAppAttached(context: Context) {
        val prefs = context.getSharedPreferences(prefsCacheName, Context.MODE_PRIVATE)
        val clearGeneration = applyCacheClearRequest(context, prefs)
        // Compute content identity once on attach to preserve the previous
        // synchronous cache-hit installation timing. Fresh scanning is asynchronous.
        val key = identity(context)
        if (detached) return
        val now = System.currentTimeMillis()
        // A completed scan that found nothing is a valid result for this
        // exact build, but only for a backoff interval: sealing it for
        // the whole build meant one bad scan disabled the hook until
        // the target app updated. An app update or rules change alters
        // the key and retries immediately regardless.
        var negativeFailures = 0
        var partialApplied = false
        if (key != null && prefs.getString(DynamicCacheRules.BUILD_KEY, null) == key &&
            prefs.getBoolean(DynamicCacheRules.NEGATIVE_KEY, false)) {
            negativeFailures = prefs.getInt(DynamicCacheRules.NEGATIVE_FAILURES_KEY, 1)
            val delay = DynamicCacheRules.negativeDelayMs(negativeFailures.coerceAtLeast(1))
            if (!DynamicCacheRules.retryDue(
                    prefs.getLong(DynamicCacheRules.NEGATIVE_AT_KEY, 0L), delay, now)) {
                logInfo("[CACHE] No targets for this build; discovery skipped " +
                    "(failure " + negativeFailures + ", retry after backoff).")
                return
            }
            logInfo("[CACHE] Negative result backoff elapsed; rediscovering.")
        }
        if (key != null && prefs.getString(DynamicCacheRules.BUILD_KEY, null) == key && hasCandidates(prefs)) {
            val count = attempt { applyHooks(targetClassLoader, prefs) }
            if (count != null && (count > 0 || mayDeferInstallation)) {
                logInfo("[CACHE] Candidate cache applied; registered " + count + " immediate hooks.")
                if (isCacheComplete(prefs)) return
                if (!DynamicCacheRules.retryDue(
                        prefs.getLong(DynamicCacheRules.PARTIAL_AT_KEY, 0L),
                        DynamicCacheRules.PARTIAL_RETRY_MS, now)) {
                    logInfo("[CACHE] Partial cache; rediscovery deferred until retry interval.")
                    return
                }
                // Fall through: cached hooks are already installed for
                // this process (adapters dedupe on re-apply) and the
                // scan below looks for the missing evidence.
                partialApplied = true
                logInfo("[CACHE] Partial cache; rediscovering for the missing targets.")
            } else {
                logInfo("[CACHE] No immediate installation; invalidating and rediscovering.")
            }
        }
        // Each adapter owns a separate cache preference file. No user settings
        // are touched, and old schema/version-only entries are invalidated.
        synchronized(lifecycle) {
            if (detached || task != null) return
            prefs.edit().clear()
                .putLong(CacheClearRules.STORED_GENERATION_KEY, clearGeneration).apply()
            val executor = Executors.newSingleThreadExecutor()
            worker = executor
            task = executor.submit {
                try {
                    discover(context, prefs, key, negativeFailures, partialApplied, clearGeneration)
                } catch (t: Throwable) {
                    logError("[ERROR] Background discovery failed.", t)
                } finally {
                    executor.shutdown()
                    synchronized(lifecycle) {
                        if (worker === executor) {
                            worker = null
                            task = null
                        }
                    }
                }
            }
        }
    }

    private fun discover(
        context: Context,
        prefs: SharedPreferences,
        key: String?,
        negativeFailures: Int,
        partialApplied: Boolean,
        clearGeneration: Long,
    ) {
        if (detached || Thread.currentThread().isInterrupted) return
        // Existing adapters write discovery candidates through SharedPreferences.
        // Isolate those writes from the persistent cache until this generation
        // has completed the scan and is still active. An old cancelled worker
        // cannot overwrite a newer generation's cache.
        val stagingName = prefsCacheName + "_scan_" + UUID.randomUUID().toString()
        val staging = context.getSharedPreferences(stagingName, Context.MODE_PRIVATE)
        try {
            val count = attempt {
                if (detached || Thread.currentThread().isInterrupted) return@attempt
                DexKitRuntime.open(xposedModule, context.applicationInfo, targetClassLoader).use {
                    if (!detached && !Thread.currentThread().isInterrupted) performSearchSynchronous(it, staging)
                }
            }
            synchronized(lifecycle) {
                if (detached || Thread.currentThread().isInterrupted) return
                // partialApplied: adapters dedupe hooks already installed
                // from the partial cache, so a completing rediscovery can
                // legitimately register zero new handles this process.
                val usable = count != null && hasCandidates(staging) &&
                    (count > 0 || mayDeferInstallation || partialApplied)
                val complete = usable && isCacheComplete(staging)
                if (usable && key != null) {
                    publishCache(prefs, staging, key, clearGeneration)
                    if (!complete) {
                        // Partial: keep what was found, stamp it so the
                        // next retry is scheduled instead of sealed.
                        prefs.edit()
                            .putLong(DynamicCacheRules.PARTIAL_AT_KEY, System.currentTimeMillis())
                            .apply()
                        logInfo("[DISCOVERY] Partial result cached; missing targets " +
                            "will be rediscovered after the retry interval.")
                    }
                } else if (count != null && key != null && !hasCandidates(staging)) {
                    // Negative cache: scan completed, nothing to hook.
                    // Stamped with a failure count so the backoff in
                    // onAppAttached eventually retries.
                    prefs.edit().clear()
                        .putLong(CacheClearRules.STORED_GENERATION_KEY, clearGeneration)
                        .putString(DynamicCacheRules.BUILD_KEY, key)
                        .putBoolean(DynamicCacheRules.NEGATIVE_KEY, true)
                        .putLong(DynamicCacheRules.NEGATIVE_AT_KEY, System.currentTimeMillis())
                        .putInt(DynamicCacheRules.NEGATIVE_FAILURES_KEY, negativeFailures + 1)
                        .apply()
                                } else prefs.edit().clear()
                    .putLong(CacheClearRules.STORED_GENERATION_KEY, clearGeneration).apply()
                if (!usable || (count == 0 && !partialApplied)) {
                    logInfo("[DISCOVERY] No confirmed immediate installation; no success notification.")
                    return
                }
                logInfo("[DISCOVERY] Registered " + count + " immediate hooks; behavior still requires runtime validation.")
                if (!complete) return
            }
        } finally {
            runCatching { context.deleteSharedPreferences(stagingName) }
        }
        Handler(Looper.getMainLooper()).post {
            if (!detached) {
                try {
                    Toast.makeText(context, successToastMessage, Toast.LENGTH_LONG).show()
                } catch (t: Throwable) {
                    logError("[WARN] Unable to display discovery notification.", t)
                }
            }
        }
    }

    private fun publishCache(destination: SharedPreferences, staging: SharedPreferences, key: String,
                             clearGeneration: Long) {
        val editor = destination.edit().clear()
            .putLong(CacheClearRules.STORED_GENERATION_KEY, clearGeneration)
        for ((name, value) in staging.all) {
            if (name == DynamicCacheRules.BUILD_KEY || name == DynamicCacheRules.NEGATIVE_KEY ||
                name == DynamicCacheRules.NEGATIVE_AT_KEY ||
                name == DynamicCacheRules.NEGATIVE_FAILURES_KEY ||
                name == DynamicCacheRules.PARTIAL_AT_KEY || name == "app_version") continue
            when (value) {
                is String -> editor.putString(name, value)
                is Set<*> -> {
                    require(value.all { it is String })
                    editor.putStringSet(name, value.filterIsInstance<String>().toSet())
                }
                is Int -> editor.putInt(name, value)
                is Long -> editor.putLong(name, value)
                is Boolean -> editor.putBoolean(name, value)
                is Float -> editor.putFloat(name, value)
                else -> throw IllegalArgumentException("Unsupported cache entry")
            }
        }
        editor.putString(DynamicCacheRules.BUILD_KEY, key).apply()
    }

    protected abstract fun hasValidCache(cachePrefs: SharedPreferences): Boolean
    protected abstract fun performSearchSynchronous(bridge: DexKitBridge, cachePrefs: SharedPreferences)
    protected abstract fun applyHooks(classLoader: ClassLoader, cachePrefs: SharedPreferences)
}
