package com.umbra.hooks.apps

import android.annotation.SuppressLint
import android.content.SharedPreferences
import com.umbra.hooks.core.BaseDynamicHook
import io.github.libxposed.api.XposedInterface
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.result.ClassData
import org.luckypray.dexkit.result.MethodData
import java.lang.reflect.Method

@SuppressLint("NewApi")
class ShowlyHook : BaseDynamicHook() {

    override val targetPackages = setOf("com.michaldrabik.showly2")
    override val tag = "UMBRA-SHOWLY"
    override val prefsCacheName = "umbra_showly_cache"
    override val successToastMessage = "Umbra: Showly optimized & patched. Please restart."

    // v2: explicit validated method lists instead of bare class names;
    // older caches are invalidated and rediscovered.
    override val discoveryRulesVersion = 2

    companion object {
        private const val KEY_PREMIUM_TARGETS = "showly_premium_targets"
        private const val KEY_SYNC_TARGETS = "showly_sync_targets"
    }

    override fun hasValidCache(cachePrefs: SharedPreferences): Boolean {
        return cachePrefs.contains(KEY_PREMIUM_TARGETS) && cachePrefs.contains(KEY_SYNC_TARGETS)
    }

    override fun performSearchSynchronous(bridge: DexKitBridge, cachePrefs: SharedPreferences) {
        // Two independent queries must agree on one premium class: the
        // class using the premium key, and the owners of every method
        // using it. Ambiguity on either side fails closed.
        val classCandidates = bridge.findClass {
            matcher {
                usingStrings("KEY_PREMIUM")
            }
        }.map { it.toEvidence() }
        val stringMethodOwners = bridge.findMethod {
            matcher {
                usingStrings("KEY_PREMIUM")
            }
        }.map { it.className }.toSet()
        val premium = PremiumHookRules.showlyPremium(classCandidates, stringMethodOwners)
        if (premium != null) {
            logInfo("[SEARCH] Validated premium class ${premium.owner} " +
                "(${premium.booleanMethods.size} boolean methods).")
        } else {
            logInfo("[SEARCH] No unique validated premium class " +
                "(${classCandidates.size} class candidates, " +
                "${stringMethodOwners.size} string-method owners); premium hook skipped.")
        }

        val syncCandidates = bridge.findMethod {
            matcher {
                name("onStart")
                usingStrings("settingsRepository")
            }
        }.map { it.toEvidence() }
        val sync = PremiumHookRules.showlySync(syncCandidates)
        if (sync != null) {
            logInfo("[SEARCH] Validated lifecycle sync method ${sync.owner}.${sync.method}.")
        } else {
            logInfo("[SEARCH] No unique validated lifecycle sync method " +
                "(${syncCandidates.size} candidates); sync hook skipped.")
        }

        cachePrefs.edit()
            .putStringSet(
                KEY_PREMIUM_TARGETS,
                premium?.let { setOf(PremiumHookRules.encodeTarget(it)) } ?: emptySet()
            )
            .putStringSet(
                KEY_SYNC_TARGETS,
                sync?.let { setOf(PremiumHookRules.encodeSync(it)) } ?: emptySet()
            )
            .apply()

        applyHooks(targetClassLoader, cachePrefs)
    }

    override fun applyHooks(classLoader: ClassLoader, cachePrefs: SharedPreferences) {
        val premiumValues = cachePrefs.getStringSet(KEY_PREMIUM_TARGETS, emptySet()) ?: emptySet()
        val syncValues = cachePrefs.getStringSet(KEY_SYNC_TARGETS, emptySet()) ?: emptySet()

        if (premiumValues.isNotEmpty()) {
            val targets = PremiumHookRules.decodeTargets(premiumValues, maxTargets = 1)
            if (targets == null) {
                logInfo("[WARN] Cached premium target failed validation; not hooking.")
            } else {
                installPremium(classLoader, targets.single())
            }
        }

        if (syncValues.isNotEmpty()) {
            val sync = syncValues.singleOrNull()?.let { PremiumHookRules.decodeSync(it) }
            if (sync == null) {
                logInfo("[WARN] Cached sync target failed validation; not hooking.")
            } else {
                installSync(classLoader, sync)
            }
        }
    }

    /** Resolve every listed method first; hook all of them or none. */
    private fun installPremium(classLoader: ClassLoader, target: PremiumHookRules.Target) {
        val methods = try {
            val clazz = classLoader.loadClass(target.owner)
            target.booleanMethods.map { name ->
                clazz.getDeclaredMethod(name).also { method ->
                    require(PremiumHookRules.eligibleBooleanShape(
                        method.modifiers, method.parameterCount,
                        method.returnType == Boolean::class.javaPrimitiveType
                    )) { "Unexpected shape for ${target.owner}.$name" }
                }
            }
        } catch (t: Throwable) {
            logError("[WARN] Premium class ${target.owner} did not resolve as validated; not hooking.", t)
            return
        }
        if (hookAll(methods) { true }) {
            logInfo("[SUCCESS] Validated premium state forced on ${methods.size} methods " +
                "of ${target.owner}.")
        }
    }

    private fun installSync(classLoader: ClassLoader, sync: PremiumHookRules.SyncTarget) {
        val method = try {
            classLoader.loadClass(sync.owner).getDeclaredMethod(sync.method).also {
                // onStart is void by contract; never return null from a
                // primitive-returning namesake.
                require(it.returnType == Void.TYPE) { "Sync method is not void" }
            }
        } catch (t: Throwable) {
            logError("[WARN] Sync method ${sync.owner}.${sync.method} did not resolve; not hooking.", t)
            return
        }
        if (hookAll(listOf(method)) { null }) {
            logInfo("[SUCCESS] Lifecycle sync execution neutralized for ${sync.owner}.")
        }
    }

    /** All-or-none installation: a partial premium state is worse than none. */
    private fun hookAll(methods: List<Method>, replacement: () -> Any?): Boolean {
        val pending = mutableListOf<XposedInterface.HookHandle>()
        return try {
            for (method in methods) {
                pending.add(xposedModule.hook(method).intercept { replacement() })
            }
            pending.forEach(::registerHook)
            true
        } catch (t: Throwable) {
            pending.asReversed().forEach { runCatching { it.unhook() } }
            logError("[WARN] Hook installation failed; partial hooks rolled back.", t)
            false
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
}
