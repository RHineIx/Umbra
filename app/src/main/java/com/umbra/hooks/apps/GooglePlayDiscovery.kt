package com.umbra.hooks.apps

import android.content.Context
import android.os.Build
import android.util.Log
import io.github.libxposed.api.XposedModule
import com.umbra.hooks.core.DexKitRuntime
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.result.MethodData
import org.luckypray.dexkit.result.FieldUsingType
import java.io.File
import java.lang.reflect.Modifier
import com.umbra.hooks.core.ApkDigest

/** Offline semantic discovery with exact installed APK identity and versioned cache. */
internal object GooglePlayDiscovery {
    private const val TAG = "UMBRA-PLAY"
    private const val STORE = "com.android.vending"
    private const val CACHE = "umbra_play_mapping"
    private const val KEY_IDENTITY_STAT = "identity_stat"
    private const val KEY_IDENTITY_KEY = "identity_key"
    private const val KEY_IDENTITY_BASE = "identity_base"

    data class Identity(val code: Long, val name: String?, val baseHash: String, val key: String)

    private fun sha256(path: String): String = ApkDigest.sha256(File(path))

    /**
     * Exact content identity (base + splits), memoized against file stat
     * (path/length/mtime + version) in the mapping preferences: hashing
     * every split on every Play start is main-thread I/O inside
     * Application.attach, and any real update changes the stat and
     * forces a rehash. Only a stat miss (first start / app update)
     * hashes, synchronously, because the reviewed-build and cached
     * mapping checks that follow need the result before account routing
     * can install.
     */
    @JvmStatic fun identity(context: Context): Identity? = runCatching {
        val info=context.packageManager.getPackageInfo(STORE,0)
        @Suppress("DEPRECATION")
        val code=if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        val sourceDir=context.applicationInfo.sourceDir
        val splitDirs=context.applicationInfo.splitSourceDirs.orEmpty().sorted()
        val stat=GooglePlayRules.identityStat(code,info.versionName,info.lastUpdateTime,
            (listOf(sourceDir)+splitDirs).map { path ->
                val file=File(path)
                GooglePlayRules.FileStat(path,file.length(),file.lastModified())
            })
        val prefs=context.getSharedPreferences(CACHE,Context.MODE_PRIVATE)
        if (prefs.getString(KEY_IDENTITY_STAT,null) == stat) {
            val key=prefs.getString(KEY_IDENTITY_KEY,null)
            val base=prefs.getString(KEY_IDENTITY_BASE,null)
            if (key != null && base != null) {
                return@runCatching Identity(code,info.versionName,base,key)
            }
        }
        val base=sha256(sourceDir)
        val splits=splitDirs.map { sha256(it) }
        val key=GooglePlayRules.identityKey(code,info.versionName,info.lastUpdateTime,base,splits)
        prefs.edit()
            .putString(KEY_IDENTITY_STAT,stat)
            .putString(KEY_IDENTITY_KEY,key)
            .putString(KEY_IDENTITY_BASE,base)
            .apply()
        Identity(code,info.versionName,base,key)
    }.getOrNull()

    @JvmStatic fun reviewed(id: Identity?): GooglePlayRules.Mapping? =
        id?.let { GooglePlayRules.reviewed(it.code,it.name,it.baseHash) }

    @JvmStatic fun cached(context: Context, id: Identity?): GooglePlayRules.Mapping? {
        if (id == null) return null
        val prefs=context.getSharedPreferences(CACHE,Context.MODE_PRIVATE)
        if (prefs.getString("version",null) != id.key) return null
        return GooglePlayRules.decode(prefs.getString("mapping",null))
    }

    /** Clear generation last honoured in this store, 0 when none. */
    @JvmStatic fun storedClearGeneration(context: Context): Long =
        context.getSharedPreferences(CACHE,Context.MODE_PRIVATE)
            .getLong(com.umbra.hooks.core.CacheClearRules.STORED_GENERATION_KEY, 0L)

    /**
     * User cache-clear request: empty the whole mapping store in place —
     * cached mapping and identity memo alike, nothing retained — and
     * record the generation so the wipe happens exactly once. Identity
     * is then recomputed (rehash) and discovery reruns; a reviewed build
     * still installs its reviewed mapping, since that needs no cache.
     */
    @JvmStatic fun clearAll(context: Context, generation: Long) {
        context.getSharedPreferences(CACHE,Context.MODE_PRIVATE).edit().clear()
            .putLong(com.umbra.hooks.core.CacheClearRules.STORED_GENERATION_KEY, generation)
            .commit()
    }

    /** Drop the cached mapping only; the identity memo stays, so the
     *  rediscovery that follows does not rehash on the next start. */
    @JvmStatic fun clear(context: Context) {
        context.getSharedPreferences(CACHE,Context.MODE_PRIVATE).edit()
            .remove("version").remove("mapping").apply()
    }

    @JvmStatic fun remember(context: Context, id: Identity?, mapping: GooglePlayRules.Mapping) {
        if (id == null) return
        context.getSharedPreferences(CACHE,Context.MODE_PRIVATE).edit()
            .putString("version",id.key).putString("mapping",GooglePlayRules.encode(mapping)).apply()
    }

    /**
     * DexKit scan, deliberately still synchronous: the caller installs
     * account-routing hooks inside Application.attach and publishes
     * status right after, so deferring discovery would change which
     * account early Play code observes and needs an async redesign of
     * GooglePlayHook rather than a local change here. Steady-state
     * starts avoid this entirely via the reviewed/cached mapping, and
     * [identity] no longer rehashes; only a first start or app update
     * pays the scan, once, for that exact build.
     */
    @JvmStatic fun discover(module: XposedModule, loader: ClassLoader, context: Context): GooglePlayRules.Mapping? {
        return try {
            val result = DexKitRuntime.open(module, context.applicationInfo, loader).use { scan(it) }
            module.log(Log.INFO,TAG,if (result == null) "DexKit: no unique semantic primary mapping"
                else "DexKit: unique primary; checkout candidate=" + (result.checkout != null))
            result
        } catch (failure: Throwable) {
            module.log(Log.WARN,TAG,"DexKit discovery failed: " + failure.javaClass.simpleName)
            null
        }
    }

    private fun instance(m: MethodData) = m.isMethod && !Modifier.isStatic(m.modifiers) &&
        !Modifier.isAbstract(m.modifiers) && !Modifier.isNative(m.modifiers)

    private fun scan(bridge: DexKitBridge): GooglePlayRules.Mapping? {
        val current=bridge.findMethod {
            matcher { usingStrings(GooglePlayRules.CURRENT); returnType(GooglePlayRules.ACCOUNT) }
        }.filter { instance(it) && it.paramTypeNames.isEmpty() }
        val list=bridge.findMethod {
            matcher { usingStrings(GooglePlayRules.CACHE_A); returnType(GooglePlayRules.LIST) }
        }.filter { instance(it) && it.paramTypeNames.isEmpty() }
        val owners=current.map { it.className }.toSet().intersect(list.map { it.className }.toSet())
        val evidence=owners.mapNotNull { owner ->
            val cls=current.first { it.className == owner }.declaredClass ?: return@mapNotNull null
            val methods=cls.methods.filter { m ->
                instance(m) && ((m.paramTypeNames.isEmpty() && m.returnTypeName in
                    listOf(GooglePlayRules.ACCOUNT,GooglePlayRules.LIST,GooglePlayRules.STRING)) ||
                    (m.paramTypeNames == listOf(GooglePlayRules.STRING) && m.returnTypeName == GooglePlayRules.ACCOUNT))
            }.map { m -> GooglePlayRules.MethodEvidence(m.className,m.name,m.descriptor,m.paramTypeNames,
                m.returnTypeName,m.usingStrings.toSet(),m.invokes.map { it.descriptor }.toSet()) }
            GooglePlayRules.OwnerEvidence(owner,cls.fields.any {
                it.typeName == GooglePlayRules.MANAGER && !Modifier.isStatic(it.modifiers)
            },methods)
        }
        val primary=GooglePlayRules.primary(evidence) ?: return null
        val constructors=bridge.findMethod {
            matcher { usingStrings(GooglePlayRules.BILLING); returnType("void") }
        }.filter { it.isConstructor && it.paramTypeNames == listOf("android.content.Context","android.os.Bundle") }
            .map { m ->
                GooglePlayRules.CheckoutEvidence(m.className,m.descriptor,m.usingStrings.toSet(),
                    m.invokes.map { it.descriptor }.toSet(),m.usingFields.filter {
                        it.usingType == FieldUsingType.Write && it.field.className == m.className &&
                            it.field.typeName == GooglePlayRules.STRING && !Modifier.isStatic(it.field.modifiers)
                    }.map { it.field.name })
            }
        return GooglePlayRules.Mapping(primary,GooglePlayRules.checkout(constructors))
    }
}
