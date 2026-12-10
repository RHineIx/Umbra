package com.umbra.hooks.apps

import android.util.Log
import com.umbra.hooks.core.ApkDigest
import com.umbra.hooks.studio.AdRule
import com.umbra.hooks.studio.DARK_TUNNEL_BASE_SHA256
import com.umbra.hooks.studio.DARK_TUNNEL_SELECTION
import com.umbra.hooks.utils.PrefsManager
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface
import java.io.File
import java.lang.reflect.Modifier

internal class DarkTunnelAds {
    private val handles = mutableListOf<XposedInterface.HookHandle>()

    fun install(module: XposedModule, target: XposedModuleInterface.PackageReadyParam) {
        val selection = PrefsManager.getHookInt(module, DARK_TUNNEL_SELECTION, 0)
        if (selection == 0) return
        if (ApkDigest.sha256(File(target.applicationInfo.sourceDir)) != DARK_TUNNEL_BASE_SHA256) {
            module.log(Log.WARN, TAG, "Skipped: base APK differs from the verified 1.0.26 build.")
            return
        }
        val loader = target.classLoader
        fun resolve(descriptor: String): Class<*> = if (descriptor == "I") Integer.TYPE
            else Class.forName(descriptor.substring(1, descriptor.lastIndex).replace('/', '.'), false, loader)
        for (rule in AdRule.entries) {
            if ((selection and rule.bit) == 0) continue
            try {
                val method = resolve(rule.owner).getDeclaredMethod(rule.method, *rule.params.map(::resolve).toTypedArray())
                check(method.returnType == Void.TYPE && Modifier.isPublic(method.modifiers) &&
                    Modifier.isStatic(method.modifiers) == rule.static)
                handles += module.hook(method).intercept { null }
                module.log(Log.INFO, TAG, "Installed: ${rule.title}")
            } catch (e: Exception) {
                module.log(Log.WARN, TAG, "Skipped: ${rule.title}", e)
            } catch (e: LinkageError) {
                module.log(Log.WARN, TAG, "Unavailable: ${rule.title}", e)
            }
        }
    }

    fun detach() {
        handles.forEach { runCatching { it.unhook() } }
        handles.clear()
    }

    companion object { private const val TAG = "Umbra-DarkTunnel" }
}
