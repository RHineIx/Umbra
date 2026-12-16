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

    // v2: one validated controller with an explicit method list instead
    // of every NavigationView-method owner; older caches are invalidated.
    override val discoveryRulesVersion = 2

    companion object {
        private const val NAV_VIEW_CLASS = PremiumHookRules.NAV_VIEW_CLASS
        private const val TARGET_VIEW_NAME = "story_circle"
        private const val KEY_HOOK_TARGETS = "pydroid_hook_targets"
    }

    override fun hasValidCache(cachePrefs: SharedPreferences): Boolean {
        return cachePrefs.contains(KEY_HOOK_TARGETS)
    }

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
        val controller = PremiumHookRules.pydroidController(
            navMethods.map { it.toEvidence() }, classes
        )
        if (controller != null) {
            logInfo("[SEARCH] Validated controller ${controller.owner} " +
                "(nav=${controller.navMethod}, " +
                "${controller.booleanMethods.size} boolean methods).")
        } else {
            logInfo("[SEARCH] No unique validated controller " +
                "(${navMethods.size} NavigationView methods, " +
                "${classes.size} owners); controller hook skipped.")
        }
        cachePrefs.edit()
            .putStringSet(
                KEY_HOOK_TARGETS,
                controller?.let { setOf(PremiumHookRules.encodeController(it)) } ?: emptySet()
            )
            .apply()

        applyHooks(targetClassLoader, cachePrefs)
    }

    override fun applyHooks(classLoader: ClassLoader, cachePrefs: SharedPreferences) {
        val cachedTargets = cachePrefs.getStringSet(KEY_HOOK_TARGETS, emptySet()) ?: emptySet()
        if (cachedTargets.isEmpty()) return
        val controller = cachedTargets.singleOrNull()
            ?.let { PremiumHookRules.decodeController(it) }
        if (controller == null) {
            logInfo("[WARN] Cached controller target failed validation; not hooking.")
            return
        }
        hookMainControllerClass(classLoader, controller)
    }

    /** Resolve the nav method and every boolean getter first; hook all or none. */
    private fun hookMainControllerClass(
        classLoader: ClassLoader,
        controller: PremiumHookRules.ControllerTarget,
    ) {
        val navMethod: Method
        val booleanMethods: List<Method>
        try {
            val clazz = classLoader.loadClass(controller.owner)
            navMethod = clazz.getDeclaredMethod(
                controller.navMethod, classLoader.loadClass(NAV_VIEW_CLASS)
            ).also {
                require(it.returnType == Void.TYPE && !Modifier.isStatic(it.modifiers) &&
                    !Modifier.isAbstract(it.modifiers)) { "Unexpected nav method shape" }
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
            pending.add(xposedModule.hook(navMethod).intercept { null })
            for (method in booleanMethods) {
                pending.add(xposedModule.hook(method).intercept { true })
            }
            pending.forEach(::registerHook)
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
