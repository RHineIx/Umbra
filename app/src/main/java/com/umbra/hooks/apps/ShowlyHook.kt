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

    // v3: sync targets carry their parameter types (the real candidate
    // is onStart(LifecycleOwner), which v2 rejected) and a premium-only
    // cache is partial, not sealed. Bumping invalidates the broken v2
    // cache on device and forces rediscovery.
    override val discoveryRulesVersion = 3

    // Rediscovery after a partial cache re-applies in the same process;
    // never hook the same method twice.
    private val installed = mutableSetOf<String>()

    companion object {
        private const val KEY_PREMIUM_TARGETS = "showly_premium_targets"
        private const val KEY_SYNC_TARGETS = "showly_sync_targets"
    }

    override fun hasValidCache(cachePrefs: SharedPreferences): Boolean {
        return cachePrefs.contains(KEY_PREMIUM_TARGETS) && cachePrefs.contains(KEY_SYNC_TARGETS)
    }

    override fun isCacheComplete(cachePrefs: SharedPreferences): Boolean {
        val premium = cachePrefs.getStringSet(KEY_PREMIUM_TARGETS, emptySet()).orEmpty()
        val sync = cachePrefs.getStringSet(KEY_SYNC_TARGETS, emptySet()).orEmpty()
        return premium.isNotEmpty() && sync.isNotEmpty()
    }

    override fun performSearchSynchronous(bridge: DexKitBridge, cachePrefs: SharedPreferences) {
        val classCandidates = bridge.findClass {
            matcher {
                usingStrings("KEY_PREMIUM")
            }
        }.map { it.toEvidence() }
        val premium = PremiumHookRules.showlyPremium(classCandidates)
        if (premium.value.isNotEmpty()) {
            logInfo("[SEARCH] Premium classes " + premium.value.joinToString {
                "${it.owner}(${it.booleanMethods.size} boolean methods)" } + ".")
        } else {
            logInfo("[SEARCH] No premium class (${classCandidates.size} candidates); " +
                "premium hook skipped.")
        }
        premium.diagnostics.forEach { logInfo("[SEARCH] Premium candidate: $it") }

        val syncCandidates = bridge.findMethod {
            matcher {
                name("onStart")
                usingStrings("settingsRepository")
            }
        }.map { it.toEvidence() }
        val sync = PremiumHookRules.showlySync(syncCandidates)
        if (sync.value.isNotEmpty()) {
            logInfo("[SEARCH] Lifecycle sync methods " + sync.value.joinToString {
                "${it.owner}.${it.method}(${it.params.joinToString(",")})" } + ".")
        } else {
            logInfo("[SEARCH] No lifecycle sync method (${syncCandidates.size} candidates); " +
                "sync hook skipped.")
        }
        sync.diagnostics.forEach { logInfo("[SEARCH] Sync candidate: $it") }

        cachePrefs.edit()
            .putStringSet(
                KEY_PREMIUM_TARGETS,
                premium.value.map { PremiumHookRules.encodeTarget(it) }.toSet()
            )
            .putStringSet(
                KEY_SYNC_TARGETS,
                sync.value.map { PremiumHookRules.encodeSync(it) }.toSet()
            )
            .apply()

        applyHooks(targetClassLoader, cachePrefs)
    }

    override fun applyHooks(classLoader: ClassLoader, cachePrefs: SharedPreferences) {
        val premiumValues = cachePrefs.getStringSet(KEY_PREMIUM_TARGETS, emptySet()) ?: emptySet()
        val syncValues = cachePrefs.getStringSet(KEY_SYNC_TARGETS, emptySet()) ?: emptySet()

        if (premiumValues.isNotEmpty()) {
            val targets = PremiumHookRules.decodeTargets(
                premiumValues, maxTargets = PremiumHookRules.MAX_PREMIUM_CLASSES)
            if (targets == null) {
                logInfo("[WARN] Cached premium targets failed validation; not hooking.")
            } else {
                targets.forEach { installPremium(classLoader, it) }
            }
        }

        if (syncValues.isNotEmpty()) {
            val syncs = syncValues.map { PremiumHookRules.decodeSync(it) }
            if (syncs.any { it == null }) {
                logInfo("[WARN] Cached sync targets failed validation; not hooking.")
            } else {
                syncs.filterNotNull().forEach { installSync(classLoader, it) }
            }
        }
    }

    /** Resolve every listed method first; hook all of them or none. */
    private fun installPremium(classLoader: ClassLoader, target: PremiumHookRules.Target) {
        val key = "premium:${target.owner}"
        synchronized(installed) { if (key in installed) return }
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
            synchronized(installed) { installed.add(key) }
            logInfo("[SUCCESS] Premium state forced on ${methods.size} methods " +
                "of ${target.owner}.")
        }
    }

    private fun installSync(classLoader: ClassLoader, sync: PremiumHookRules.SyncTarget) {
        val key = "sync:${sync.owner}.${sync.method}(${sync.params.joinToString(",")})"
        synchronized(installed) { if (key in installed) return }
        val method = try {
            val paramTypes = sync.params.map { resolveType(classLoader, it) }.toTypedArray()
            classLoader.loadClass(sync.owner).getDeclaredMethod(sync.method, *paramTypes).also {
                // Never return null from a primitive-returning namesake.
                require(!it.returnType.isPrimitive || it.returnType == Void.TYPE) {
                    "Sync method return ${it.returnType.name} cannot be replaced with null"
                }
            }
        } catch (t: Throwable) {
            logError("[WARN] Sync method ${sync.owner}.${sync.method}" +
                "(${sync.params.joinToString(",")}) did not resolve; not hooking.", t)
            return
        }
        if (hookAll(listOf(method)) { null }) {
            synchronized(installed) { installed.add(key) }
            logInfo("[SUCCESS] Lifecycle sync execution neutralized for ${sync.owner}.")
        }
    }

    private fun resolveType(classLoader: ClassLoader, name: String): Class<*> = when (name) {
        "boolean" -> Boolean::class.javaPrimitiveType!!
        "byte" -> Byte::class.javaPrimitiveType!!
        "char" -> Char::class.javaPrimitiveType!!
        "short" -> Short::class.javaPrimitiveType!!
        "int" -> Int::class.javaPrimitiveType!!
        "long" -> Long::class.javaPrimitiveType!!
        "float" -> Float::class.javaPrimitiveType!!
        "double" -> Double::class.javaPrimitiveType!!
        "void" -> Void.TYPE
        else -> if (name.endsWith("[]")) {
            java.lang.reflect.Array.newInstance(
                resolveType(classLoader, name.removeSuffix("[]")), 0).javaClass
        } else classLoader.loadClass(name)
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
