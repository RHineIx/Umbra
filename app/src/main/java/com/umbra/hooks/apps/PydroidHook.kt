package com.umbra.hooks.apps

import android.annotation.SuppressLint
import android.app.Activity
import android.content.SharedPreferences
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import com.umbra.hooks.core.BaseDynamicHook
import io.github.libxposed.api.XposedInterface
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.result.ClassData
import org.luckypray.dexkit.result.MethodData
import java.lang.reflect.Method
import java.lang.reflect.Modifier

@SuppressLint("NewApi", "DiscouragedApi")
class PydroidHook : BaseDynamicHook() {

    override val targetPackages = setOf("ru.iiec.pydroid3")
    override val tag = "UMBRA-PYDROID"
    override val prefsCacheName = "umbra_pydroid_cache"
    override val successToastMessage = "Umbra: Pydroid Premium patched. Please restart."

    // v3: every plausible controller again, as pre-v2 (v2 demanded
    // exactly one controller with exactly one nav method and would
    // have failed closed the same way Grafika/Showly did). Bumping
    // invalidates any v2 cache and forces rediscovery.
    override val discoveryRulesVersion = 3

    // Rediscovery after a partial/negative retry re-applies in the same
    // process; never hook the same controller twice.
    private val installed = mutableSetOf<String>()

    companion object {
        private const val NAV_VIEW_CLASS = PremiumHookRules.NAV_VIEW_CLASS
        private const val TARGET_VIEW_NAME = "story_circle"
        private const val KEY_HOOK_TARGETS = "pydroid_hook_targets"
    }

    override fun hasValidCache(cachePrefs: SharedPreferences): Boolean {
        return cachePrefs.contains(KEY_HOOK_TARGETS)
    }

    override fun isCacheComplete(cachePrefs: SharedPreferences): Boolean =
        cachePrefs.getStringSet(KEY_HOOK_TARGETS, emptySet()).orEmpty().isNotEmpty()

    override fun performSearchSynchronous(bridge: DexKitBridge, cachePrefs: SharedPreferences) {
        val navMethods = bridge.findMethod {
            matcher { paramTypes(NAV_VIEW_CLASS); returnType("void") }
        }
        // Evidence for every distinct owner; the rules decide which single
        // controller (if any) is trustworthy. Owners DexKit cannot expand
        // simply cannot become candidates.
        val classes = navMethods.mapNotNull { it.declaredClass }
            .distinctBy { it.name }
            .map { it.toEvidence() }
        val controllers = PremiumHookRules.pydroidControllers(
            navMethods.map { it.toEvidence() }, classes
        )
        if (controllers.value.isNotEmpty()) {
            logInfo("[SEARCH] Controllers " + controllers.value.joinToString {
                "${it.owner}(nav=${it.navMethods}, ${it.booleanMethods.size} boolean methods)" } + ".")
        } else {
            logInfo("[SEARCH] No controller (${navMethods.size} NavigationView methods, " +
                "${classes.size} owners); controller hook skipped.")
        }
        controllers.diagnostics.forEach { logInfo("[SEARCH] Controller candidate: $it") }
        cachePrefs.edit()
            .putStringSet(
                KEY_HOOK_TARGETS,
                controllers.value.map { PremiumHookRules.encodeController(it) }.toSet()
            )
            .apply()

        applyHooks(targetClassLoader, cachePrefs)
    }

    override fun applyHooks(classLoader: ClassLoader, cachePrefs: SharedPreferences) {
        val cachedTargets = cachePrefs.getStringSet(KEY_HOOK_TARGETS, emptySet()) ?: emptySet()
        if (cachedTargets.isEmpty()) return
        val controllers = cachedTargets.map { PremiumHookRules.decodeController(it) }
        if (controllers.any { it == null }) {
            logInfo("[WARN] Cached controller targets failed validation; not hooking.")
            return
        }
        controllers.filterNotNull().forEach { hookMainControllerClass(classLoader, it) }
    }

    /** Resolve the nav methods and every boolean getter first; hook all or none. */
    private fun hookMainControllerClass(
        classLoader: ClassLoader,
        controller: PremiumHookRules.ControllerTarget,
    ) {
        synchronized(installed) { if (controller.owner in installed) return }
        val navMethods: List<Method>
        val booleanMethods: List<Method>
        try {
            val clazz = classLoader.loadClass(controller.owner)
            val navViewClass = classLoader.loadClass(NAV_VIEW_CLASS)
            navMethods = controller.navMethods.map { name ->
                clazz.getDeclaredMethod(name, navViewClass).also {
                    require(it.returnType == Void.TYPE &&
                        !Modifier.isAbstract(it.modifiers)) { "Unexpected nav method shape" }
                }
            }
            booleanMethods = controller.booleanMethods.map { name ->
                clazz.getDeclaredMethod(name).also { method ->
                    require(PremiumHookRules.eligibleBooleanShape(
                        method.modifiers, method.parameterCount,
                        method.returnType == Boolean::class.javaPrimitiveType
                    )) { "Unexpected shape for ${controller.owner}.$name" }
                }
            }
        } catch (t: Throwable) {
            logError("[ERROR] Controller ${controller.owner} did not resolve as validated; not hooking.", t)
            return
        }

        val pending = mutableListOf<XposedInterface.HookHandle>()
        try {
            for (navMethod in navMethods) {
                pending.add(xposedModule.hook(navMethod).intercept { null })
            }
            for (method in booleanMethods) {
                pending.add(xposedModule.hook(method).intercept { true })
            }
            pending.forEach(::registerHook)
            synchronized(installed) { installed.add(controller.owner) }
            logInfo("[HOOK] Controller ${controller.owner} neutralized. " +
                "Premium state forced on ${booleanMethods.size} flags.")
        } catch (t: Throwable) {
            pending.asReversed().forEach { runCatching { it.unhook() } }
            logError("[ERROR] Hook installation failed for ${controller.owner}; rolled back.", t)
        }
    }

    private fun MethodData.toEvidence() = PremiumHookRules.MethodEvidence(
        owner = className,
        name = name,
        params = paramTypeNames,
        returns = returnTypeName,
        modifiers = modifiers,
    )

    private fun ClassData.toEvidence() = PremiumHookRules.ClassEvidence(
        name = name,
        methods = methods.map { it.toEvidence() },
    )

    override fun onPackageLoaded(classLoader: ClassLoader) {
        hookActivityLifecycle(classLoader)
    }

    private fun hookActivityLifecycle(classLoader: ClassLoader) {
        try {
            val activityClass = classLoader.loadClass("android.app.Activity")

            val hookHandle = xposedModule.hook(activityClass.getDeclaredMethod("onResume")).intercept { chain ->
                val r = chain.proceed()
                val activity = chain.thisObject as? Activity
                
                if (activity != null && activity.javaClass.name.endsWith("MainActivity")) {
                    val rootView = activity.window.decorView.rootView
                    val resId = activity.resources.getIdentifier(TARGET_VIEW_NAME, "id", activity.packageName)
                    
                    if (resId != 0) {
                        var attempts = 0
                        val layoutListener = object : ViewTreeObserver.OnGlobalLayoutListener {
                            override fun onGlobalLayout() {
                                // Always retire: a view that starts GONE or
                                // never appears must not accumulate one
                                // listener (capturing the Activity) per resume.
                                try {
                                    val targetView = activity.findViewById<View>(resId)
                                    if (targetView != null && targetView.visibility != View.GONE) {
                                        nukeView(targetView)
                                        logInfo("[UI] Target view '$TARGET_VIEW_NAME' neutralized.")
                                        attempts = Int.MAX_VALUE
                                    }
                                } finally {
                                    if (++attempts >= 30 && rootView.viewTreeObserver.isAlive) {
                                        rootView.viewTreeObserver.removeOnGlobalLayoutListener(this)
                                    }
                                }
                            }
                        }
                        
                        rootView.viewTreeObserver.addOnGlobalLayoutListener(layoutListener)
                    }
                }
                r
            }
            registerHook(hookHandle)
            logInfo("[SUCCESS] Activity lifecycle observation active.")
        } catch (t: Throwable) { 
            logError("[ERROR] Failed to attach to Activity lifecycle", t) 
        }
    }

    private fun nukeView(view: View) {
        try {
            view.visibility = View.GONE
            view.alpha = 0f
            view.layoutParams?.let { p ->
                p.width = 0; p.height = 0
                if (p is ViewGroup.MarginLayoutParams) p.setMargins(0, 0, 0, 0)
                view.layoutParams = p
            }
        } catch (e: Throwable) {
            logError("[WARN] Exception during UI element neutralization", e)
        }
    }
}
