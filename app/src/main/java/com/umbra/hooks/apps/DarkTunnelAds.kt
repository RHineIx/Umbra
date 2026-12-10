package com.umbra.hooks.apps

import com.umbra.hooks.studio.StudioDiagnostics
import com.umbra.hooks.utils.Constants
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
        val packageName = target.packageName
        val diagnostics = StudioDiagnostics(PrefsManager.getHookInt(module, Constants.KEY_GLOBAL_LOGS, 0) == 1) { level, event ->
            module.log(level, StudioDiagnostics.TAG, "[$packageName] $event")
        }
        val requested = AdRule.entries.count { selection and it.bit != 0 }
        diagnostics.info("Preparing $requested selected rules.")
        if (ApkDigest.sha256(File(target.applicationInfo.sourceDir)) != DARK_TUNNEL_BASE_SHA256) {
            diagnostics.warning("Skipped all selected rules: base APK differs from the verified 1.0.26 build.")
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
                val firstUse = diagnostics.firstUse(rule.title)
                handles += module.hook(method).intercept {
                    firstUse?.invoke()
                    null
                }
                diagnostics.info("Installed: ${rule.title}")
            } catch (e: Exception) {
                diagnostics.warning("Skipped ${rule.title}: ${e.javaClass.simpleName}")
            } catch (e: LinkageError) {
                diagnostics.warning("Unavailable ${rule.title}: ${e.javaClass.simpleName}")
            }
        }
        diagnostics.info("Installed ${handles.size}/$requested selected rules.")
    }

    fun detach() {
        handles.forEach { runCatching { it.unhook() } }
        handles.clear()
    }
}
