package com.umbra.hooks

import android.annotation.SuppressLint
import android.app.AppComponentFactory
import android.content.Context
import android.content.pm.ApplicationInfo
import android.util.Log
import com.umbra.hooks.apps.GooglePlayHook
import com.umbra.hooks.studio.CustomHookEngine
import com.umbra.hooks.studio.StudioDiagnostics
import com.umbra.hooks.apps.GboardHook
import com.umbra.hooks.apps.GrafikaHook
import com.umbra.hooks.core.AppHook
import com.umbra.hooks.update.InjectedUpdateHook
import com.umbra.hooks.update.UpdateTargets
import com.umbra.hooks.utils.Constants
import com.umbra.hooks.utils.PrefsManager
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface

@SuppressLint("NewApi")
class MainHook : XposedModule() {
    companion object {
        private const val TAG = "UMBRA-MAIN"
    }

    // Lazy initialization mapping
    private val hooksFactory: Map<String, () -> AppHook> =
        mapOf(
            "com.google.android.inputmethod.latin" to { GboardHook() },
            "org.picquantmedia.grafika" to { GrafikaHook() },
        )

    // API 102: Tracking active module instances for hot-reload scenarios securely
    private val lifecycleLock = Any()
    private val activeHooks = mutableMapOf<String, AppHook>()
    private var retired = false
    private val updateDialogs = mutableMapOf<String, InjectedUpdateHook>()

    // Play Store uses the final package class loader, rather than the initial loader.
    private val customHooks = mutableMapOf<String, CustomHookEngine>()
    private var googlePlayHook: GooglePlayHook? = null

    override fun onPackageLoaded(param: XposedModuleInterface.PackageLoadedParam) {
        super.onPackageLoaded(param)
        synchronized(lifecycleLock) {
            if (retired) return
            installBuiltInLocked(param, context = null)
        }
    }

    override fun onPackageReady(param: XposedModuleInterface.PackageReadyParam) {
        synchronized(lifecycleLock) {
            if (retired) return
            installCustomLocked(param)
            installGooglePlayLocked(param.packageName, param.classLoader, context = null)
        }
    }

    /**
     * Built-in hook plus update dialog for one package. A non-null [context]
     * means this generation arrived by hot reload into a process whose
     * Application already attached, so hooks install against the live
     * context instead of waiting for an attach that will never repeat.
     * Caller must hold [lifecycleLock].
     */
    private fun installBuiltInLocked(
        param: XposedModuleInterface.PackageLoadedParam,
        context: Context?,
    ) {
        val packageName = param.packageName
        val factory = hooksFactory[packageName] ?: return
        if (activeHooks.containsKey(packageName)) return

        val logsEnabled = PrefsManager.getHookInt(this, Constants.KEY_GLOBAL_LOGS, 0) == 1
        if (logsEnabled) {
            log(Log.INFO, TAG, "[DEBUG] Analyzing supported package load: $packageName")
        }
        installUpdateDialogLocked(packageName, hasEnabledCustomHook = false)
        var hook: AppHook? = null
        try {
            val instance = factory()
            hook = instance
            activeHooks[packageName] = instance
            if (logsEnabled) {
                log(Log.INFO, TAG, "[MATCH] Executing " + instance.javaClass.simpleName + " for " + packageName)
            }
            if (context == null) instance.handleLoadPackage(this, param)
            else instance.handleHotReload(this, param, context)
            if (logsEnabled) {
                log(Log.INFO, TAG, "[SUCCESS] " + instance.javaClass.simpleName + " attached successfully.")
            }
        } catch (t: Throwable) {
            activeHooks.remove(packageName)
            runCatching { hook?.detachAll() }
            if (logsEnabled) log(Log.ERROR, TAG, "[FATAL] Exception occurred during module execution", t)
        }
    }

    /** Caller must hold [lifecycleLock]. One dialog hook per package. */
    private fun installUpdateDialogLocked(packageName: String, hasEnabledCustomHook: Boolean) {
        if (packageName in updateDialogs) return
        if (!UpdateTargets.eligible(packageName, hasEnabledCustomHook)) return
        runCatching { InjectedUpdateHook(this, packageName).also { it.install() } }
            .onSuccess { updateDialogs[packageName] = it }
            .onFailure { log(Log.ERROR, "UMBRA-UPDATE", "[$packageName] Lifecycle hook installation failed", it) }
    }

    /** Caller must hold [lifecycleLock]. */
    private fun installCustomLocked(
        param: XposedModuleInterface.PackageReadyParam,
        appInitCompleted: Boolean = false,
    ) {
        if (param.packageName in customHooks) return
        val engine = CustomHookEngine()
        try {
            if (engine.install(this, param, appInitCompleted)) {
                customHooks[param.packageName] = engine
                // Enabled custom hook in scope: this app may also show the
                // update dialog (Gboard/Play excluded by policy).
                installUpdateDialogLocked(param.packageName, hasEnabledCustomHook = true)
            }
        } catch (error: Throwable) {
            engine.detach()
            log(Log.ERROR, StudioDiagnostics.TAG, "[${param.packageName}] Runtime initialization failed", error)
        }
    }

    /** Caller must hold [lifecycleLock]. */
    private fun installGooglePlayLocked(packageName: String, classLoader: ClassLoader, context: Context?) {
        if (packageName != GooglePlayHook.PACKAGE || googlePlayHook != null) return
        val hook = GooglePlayHook(this)
        googlePlayHook = hook
        try {
            if (context == null) hook.start(classLoader) else hook.startHotReload(context)
        } catch (t: Throwable) {
            runCatching { hook.detachAll() }
            googlePlayHook = null
            log(Log.ERROR, TAG, "Google Play initialization failed", t)
        }
    }

    override fun onHotReloading(param: XposedModuleInterface.HotReloadingParam): Boolean {
        // Retire this generation before draining handles. New package callbacks
        // cannot race with teardown and repopulate the old registry.
        synchronized(lifecycleLock) {
            retired = true
            runCatching { googlePlayHook?.detachAll() }
            googlePlayHook = null
            customHooks.values.forEach { runCatching { it.detach() } }
            customHooks.clear()
            activeHooks.values.forEach { runCatching { it.detachAll() } }
            activeHooks.clear()
            updateDialogs.values.forEach { runCatching { it.detach() } }
            updateDialogs.clear()
        }

        return true // Confirm and allow the hot reload process
    }

    /**
     * This generation replaced the previous one inside a process that never
     * restarted (module updated while the target kept running). The old
     * generation detached its hooks in onHotReloading; without reinstalling
     * here the target would run unhooked until force-stopped. The package,
     * class loader and ApplicationInfo are recovered from the live
     * Application instead of saved state, whose class would belong to the
     * previous generation's class loader.
     */
    override fun onHotReloaded(param: XposedModuleInterface.HotReloadedParam) {
        // Anything the old generation failed to detach must not duplicate.
        param.oldHookHandles.forEach { handle -> runCatching { handle.unhook() } }
        val application = currentApplication()
        if (application == null) {
            // Package not loaded yet in this process; the normal
            // onPackageLoaded/onPackageReady callbacks will install hooks.
            log(Log.INFO, TAG, "[HOT-RELOAD] No live Application in ${param.processName}; waiting for package callbacks.")
            return
        }
        val packageName = application.packageName
        val classLoader = application.classLoader
        val loaded = ReloadedPackageLoaded(packageName, application.applicationInfo, classLoader)
        val ready = ReloadedPackageReady(packageName, application.applicationInfo, classLoader)
        synchronized(lifecycleLock) {
            if (retired) return
            installBuiltInLocked(loaded, application)
            installCustomLocked(ready, appInitCompleted = true)
            installGooglePlayLocked(packageName, classLoader, application)
        }
        log(Log.INFO, TAG, "[HOT-RELOAD] Reinstalled hooks in $packageName (${param.processName}) after module update.")
    }

    private fun currentApplication(): Context? = runCatching {
        val activityThread = Class.forName("android.app.ActivityThread")
        activityThread.getDeclaredMethod("currentApplication").invoke(null) as? Context
    }.getOrNull()

    private class ReloadedPackageLoaded(
        private val name: String,
        private val info: ApplicationInfo,
        private val loader: ClassLoader,
    ) : XposedModuleInterface.PackageLoadedParam {
        override fun getPackageName(): String = name
        override fun getApplicationInfo(): ApplicationInfo = info
        override fun isFirstPackage(): Boolean = true
        override fun getDefaultClassLoader(): ClassLoader = loader
    }

    private class ReloadedPackageReady(
        private val name: String,
        private val info: ApplicationInfo,
        private val loader: ClassLoader,
    ) : XposedModuleInterface.PackageReadyParam {
        override fun getPackageName(): String = name
        override fun getApplicationInfo(): ApplicationInfo = info
        override fun isFirstPackage(): Boolean = true
        override fun getDefaultClassLoader(): ClassLoader = loader
        override fun getClassLoader(): ClassLoader = loader
        // Only package, ApplicationInfo and class loader are consumed by the
        // custom-hooks engine; the factory is never used after the fact.
        override fun getAppComponentFactory(): AppComponentFactory = AppComponentFactory()
    }
}
