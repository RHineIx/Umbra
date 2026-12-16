package com.umbra.hooks.apps

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.Context
import android.content.SharedPreferences
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import com.google.android.material.tabs.TabLayout
import com.umbra.hooks.core.BaseDynamicHook
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface
import io.github.libxposed.api.XposedInterface
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.result.ClassData
import org.luckypray.dexkit.result.MethodData
import java.lang.reflect.Method

@SuppressLint("NewApi")
class GrafikaHook : BaseDynamicHook() {

    override val targetPackages = setOf("org.picquantmedia.grafika")
    override val tag = "UMBRA-GRAFIKA"
    override val prefsCacheName = "umbra_grafika_cache"
    override val mayDeferInstallation = true
    // v3: native/billing evidence stands independently again (v2's
    // both-or-none left only Pairip hooked and Pro broken), and a
    // one-sided or Pairip-only cache is partial, not sealed. Bumping
    // invalidates the broken v2 cache on device and forces rediscovery.
    override val discoveryRulesVersion = 3

    // Rediscovery after a partial cache re-applies in the same process;
    // never hook Pairip twice (premium owners are deduped separately).
    @Volatile private var pairipInstalled = false
    override val successToastMessage = "Umbra: Grafika optimized & patched. Please restart."

    @Volatile private var isUiTweaked = false
    private val premiumHookLock = Any()
    private val pendingPremiumTargets = mutableSetOf<PremiumHookRules.Target>()
    private val hookedPremiumOwners = mutableSetOf<String>()
    private var applicationInitialized = false
    @Volatile private var tabRemoved = false

    companion object {
        private const val INTEGRITY_ACTIVITY = "com.grafika.app.integrity.AppIntegrityActivity"
        private const val KEY_PREMIUM_TARGETS = "grafika_premium_targets"
        private const val KEY_PAIRIP_TARGET = "grafika_pairip_target"
        private const val KEY_PREMIUM_COMPLETE = "grafika_premium_complete"
    }

    // Hot reload lands in a process whose GrafikaApplication.onCreate
    // already returned, so the deferral gate must open before the base
    // class applies cached hooks, or premium hooks wait forever.
    override fun handleHotReload(
        module: XposedModule,
        param: XposedModuleInterface.PackageLoadedParam,
        context: Context,
    ) {
        synchronized(premiumHookLock) { applicationInitialized = true }
        super.handleHotReload(module, param, context)
    }

    override fun hasValidCache(cachePrefs: SharedPreferences): Boolean {
        return cachePrefs.contains(KEY_PREMIUM_TARGETS)
    }

    override fun isCacheComplete(cachePrefs: SharedPreferences): Boolean {
        // Complete only when discovery found both premium evidences.
        // A Pairip-only or one-sided cache is partial and rediscovery
        // retries for the missing side instead of sealing it.
        return cachePrefs.getBoolean(KEY_PREMIUM_COMPLETE, false) &&
            cachePrefs.getStringSet(KEY_PREMIUM_TARGETS, emptySet()).orEmpty().isNotEmpty()
    }

    override fun performSearchSynchronous(bridge: DexKitBridge, cachePrefs: SharedPreferences) {
        val nativeMethods = bridge.findMethod {
            matcher {
                name(PremiumHookRules.NATIVE_PRO_METHOD)
                returnType("boolean")
            }
        }
        val nativeClasses = nativeMethods.mapNotNull { it.declaredClass }
            .distinctBy { it.name }
            .map { it.toEvidence() }
        val billingClasses = bridge.findClass {
            matcher {
                usingStrings("ITEM_ALREADY_OWNED", "ITEM_NOT_OWNED")
            }
        }.map { it.toEvidence() }

        val premium = PremiumHookRules.grafikaPremium(
            nativeMethods.map { it.toEvidence() }, nativeClasses, billingClasses
        )
        if (premium.targets.isNotEmpty()) {
            logInfo("[SEARCH] Premium classes " +
                premium.targets.joinToString { "${it.owner}(${it.booleanMethods.size})" } +
                " (native=${premium.nativeFound}, billing=${premium.billingFound}" +
                (if (premium.complete) "" else ", partial") + ").")
        } else {
            logInfo("[SEARCH] No premium class (${nativeMethods.size} native candidates, " +
                "${billingClasses.size} billing candidates); premium hooks skipped.")
        }
        premium.diagnostics.forEach { logInfo("[SEARCH] Premium candidate: $it") }

        val pairipCandidates = bridge.findClass {
            matcher {
                usingStrings("PAYWALL_INTENT")
            }
        }.map { it.name }
        val pairip = PremiumHookRules.grafikaPairip(pairipCandidates)
        when {
            pairip.owner != null && pairip.ambiguous ->
                logInfo("[SEARCH] ${pairipCandidates.distinct().size} Pairip candidates " +
                    "${pairipCandidates.distinct().sorted()}; using ${pairip.owner} " +
                    "(pre-v2 first-match behaviour).")
            pairip.owner != null -> logInfo("[SEARCH] Pairip LicenseClient: ${pairip.owner}")
            else -> logInfo("[SEARCH] No Pairip candidate; known-name fallback will be tried.")
        }

        cachePrefs.edit()
            .putStringSet(
                KEY_PREMIUM_TARGETS,
                premium.targets.map { PremiumHookRules.encodeTarget(it) }.toSet()
            )
            .putBoolean(KEY_PREMIUM_COMPLETE, premium.complete)
            // A missing value records "not found" and keeps the exact
            // known-name fallback; ambiguity no longer records "".
            .putString(KEY_PAIRIP_TARGET, pairip.owner)
            .apply()

        applyHooks(targetClassLoader, cachePrefs)
    }

    override fun applyHooks(classLoader: ClassLoader, cachePrefs: SharedPreferences) {
        val premiumValues = cachePrefs.getStringSet(KEY_PREMIUM_TARGETS, emptySet()) ?: emptySet()
        val pairipClass = cachePrefs.getString(KEY_PAIRIP_TARGET, null)

        // nativeInit checks that Java's premium state matches its native snapshot.
        // Installing the premium hooks before GrafikaApplication.onCreate returns
        // can make that check fail and open AppIntegrityActivity.
        val targets = if (premiumValues.isEmpty()) emptyList()
            else PremiumHookRules.decodeTargets(premiumValues, maxTargets = 2)
        if (targets == null) {
            logInfo("[WARN] Cached premium targets failed validation; not hooking.")
        } else if (targets.isNotEmpty()) {
            synchronized(premiumHookLock) {
                pendingPremiumTargets.addAll(targets)
                if (applicationInitialized) {
                    installPremiumHooks(classLoader)
                } else {
                    logInfo("[INTEGRITY] Premium hooks deferred until app initialization completes.")
                }
            }
        }

        installPairipHooks(
            classLoader,
            pairipClass?.takeIf { it.isNotEmpty() } ?: "com.pairip.licensecheck.LicenseClient"
        )
    }

    private fun installPairipHooks(classLoader: ClassLoader, pairipClass: String) {
        if (pairipInstalled) return
        val selected: List<Method>
        try {
            val clazz = classLoader.loadClass(pairipClass)
            val declared = clazz.declaredMethods.toList()
            val evidence = declared.map { method ->
                PremiumHookRules.MethodEvidence(
                    owner = clazz.name,
                    name = method.name,
                    params = method.parameterTypes.map { it.name },
                    returns = when (method.returnType) {
                        Void.TYPE -> "void"
                        Boolean::class.javaPrimitiveType -> "boolean"
                        else -> method.returnType.name
                    },
                    modifiers = method.modifiers,
                )
            }
            val chosen = PremiumHookRules.pairipMethods(evidence)
            if (chosen == null) {
                logInfo("[WARN] No Pairip license methods among ${declared.size} declared " +
                    "methods of $pairipClass; not hooking.")
                return
            }
            val chosenSet = chosen.toSet()
            selected = declared.filterIndexed { index, _ -> evidence[index] in chosenSet }
        } catch (e: Throwable) {
            logInfo("[WARN] Pairip LicenseClient not found. Assuming removed or fully obfuscated.")
            return
        }
        val pending = mutableListOf<XposedInterface.HookHandle>()
        try {
            for (method in selected) {
                // Returning null from a primitive-returning method would
                // throw inside Grafika; the rules already limited this to
                // void/boolean/reference returns.
                val replacement: Any? =
                    if (method.returnType == Boolean::class.javaPrimitiveType) false else null
                pending.add(xposedModule.hook(method).intercept { replacement })
            }
            pending.forEach(::registerHook)
            pairipInstalled = true
            logInfo("[SUCCESS] Pairip integrity checks neutralized (${selected.size} methods).")
        } catch (t: Throwable) {
            pending.asReversed().forEach { runCatching { it.unhook() } }
            logError("[WARN] Pairip hook installation failed; rolled back.", t)
        }
    }

    /** Caller must hold [premiumHookLock]. All classes or none. */
    private fun installPremiumHooks(classLoader: ClassLoader) {
        val targets = pendingPremiumTargets.filter { it.owner !in hookedPremiumOwners }
        if (targets.isEmpty()) return
        val resolved: List<Method>
        try {
            resolved = targets.flatMap { target ->
                val clazz = classLoader.loadClass(target.owner)
                target.booleanMethods.map { name ->
                    clazz.getDeclaredMethod(name).also { method ->
                        require(PremiumHookRules.eligibleBooleanShape(
                            method.modifiers, method.parameterCount,
                            method.returnType == Boolean::class.javaPrimitiveType
                        )) { "Unexpected shape for ${target.owner}.$name" }
                    }
                }
            }
        } catch (t: Throwable) {
            logError("[WARN] Premium classes did not resolve as validated; not hooking.", t)
            return
        }
        val pending = mutableListOf<XposedInterface.HookHandle>()
        try {
            for (method in resolved) {
                pending.add(xposedModule.hook(method).intercept { true })
            }
            pending.forEach(::registerHook)
            hookedPremiumOwners.addAll(targets.map { it.owner })
            logInfo("[SUCCESS] Premium state forced on ${resolved.size} methods " +
                "across ${targets.size} classes.")
        } catch (t: Throwable) {
            pending.asReversed().forEach { runCatching { it.unhook() } }
            logError("[WARN] Premium hook installation failed; rolled back.", t)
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
        hookApplicationInitialization(classLoader)
        observeIntegrityActivityLaunch(classLoader)
        hookActivityLifecycle(classLoader)
    }

    private fun hookApplicationInitialization(classLoader: ClassLoader) {
        try {
            val applicationClass = classLoader.loadClass("com.grafika.app.GrafikaApplication")
            val onCreate = applicationClass.getDeclaredMethod("onCreate")
            registerHook(xposedModule.hook(onCreate).intercept { chain ->
                val result = chain.proceed()
                synchronized(premiumHookLock) {
                    applicationInitialized = true
                    logInfo("[INTEGRITY] Grafika initialization completed.")
                    installPremiumHooks(classLoader)
                }
                result
            })
        } catch (t: Throwable) {
            logError("[ERROR] Failed to defer premium hooks until Grafika initialization", t)
        }
    }

    private fun observeIntegrityActivityLaunch(classLoader: ClassLoader) {
        // Keep the app's navigation intact while identifying the verifier's caller.
        try {
            val instrumentationClass = classLoader.loadClass("android.app.Instrumentation")
            instrumentationClass.declaredMethods
                .filter { method ->
                    method.name == "execStartActivity" &&
                        method.parameterTypes.any { it == Intent::class.java }
                }
                .forEach { method ->
                    try {
                        registerHook(xposedModule.hook(method).intercept { chain ->
                            val intent = chain.args.filterIsInstance<Intent>().firstOrNull()
                            if (intent?.component?.className == INTEGRITY_ACTIVITY) {
                                logError(
                                    "[INTEGRITY] AppIntegrityActivity launch requested",
                                    Throwable("Grafika integrity launch caller")
                                )
                            }
                            chain.proceed()
                        })
                    } catch (t: Throwable) {
                        logError("[WARN] Failed to hook ${method.name} overload", t)
                    }
                }
        } catch (t: Throwable) {
            logError("[WARN] Failed to observe integrity activity launches", t)
        }
    }

    private fun hookActivityLifecycle(classLoader: ClassLoader) {
        try {
            val activityClass = classLoader.loadClass("android.app.Activity")
            val hookHandle = xposedModule.hook(activityClass.getDeclaredMethod("onResume")).intercept { chain ->
                val result = chain.proceed()
                val activity = chain.thisObject as? Activity

                if (!isUiTweaked && activity != null && activity.javaClass.name.endsWith("StartActivity")) {
                    val rootView = activity.window.decorView.rootView

                    val layoutListener = object : ViewTreeObserver.OnGlobalLayoutListener {
                        override fun onGlobalLayout() {
                            try {
                                if (!isUiTweaked) {
                                    applyFunctionalUITweaks(activity)
                                }
                            } catch (e: Throwable) {
                                logError("[WARN] Exception during UI tweaks", e)
                            } finally {
                                if (rootView.viewTreeObserver.isAlive) {
                                    rootView.viewTreeObserver.removeOnGlobalLayoutListener(this)
                                }
                            }
                        }
                    }
                    rootView.viewTreeObserver.addOnGlobalLayoutListener(layoutListener)
                }
                result
            }
            registerHook(hookHandle)
            logInfo("[SUCCESS] Activity lifecycle observation active with micro-optimization.")
        } catch (t: Throwable) {
            logError("[ERROR] Failed to attach to Activity lifecycle", t)
        }
    }

    private fun applyFunctionalUITweaks(activity: Activity) {
        val connectId = activity.resources.getIdentifier("label_connect_with_us", "id", activity.packageName)
        if (connectId != 0) {
            activity.findViewById<View>(connectId)?.let { labelView ->
                labelView.visibility = View.GONE

                val parent = labelView.parent as? ViewGroup
                if (parent != null) {
                    for (i in 0 until parent.childCount) {
                        val child = parent.getChildAt(i)
                        if (child.javaClass.name.endsWith("HorizontalScrollView")) {
                            child.visibility = View.GONE
                        }
                    }
                    isUiTweaked = true
                    logInfo("[UI] Connect with us section and social buttons neutralized permanently.")
                }
            }
        }

        try {
            val tabFields = activity.javaClass.declaredFields.filter {
                it.type.name == "com.google.android.material.tabs.TabLayout"
            }
            for (field in tabFields) {
                field.isAccessible = true
                val tabLayout = field.get(activity) as? TabLayout
                // Remove exactly once: this runs on every StartActivity
                // resume until the label tweak succeeds, and removing
                // index 2 repeatedly would eat real tabs.
                if (!tabRemoved && tabLayout != null && tabLayout.tabCount >= 3) {
                    tabLayout.removeTabAt(2)
                    tabRemoved = true
                    logInfo("[UI] Broken Account Tab neutralized.")
                }
            }
        } catch (e: Throwable) {
            logError("[WARN] Failed to neutralize Account Tab", e)
        }
    }
}
