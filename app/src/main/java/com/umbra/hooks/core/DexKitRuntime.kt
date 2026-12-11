package com.umbra.hooks.core

import android.content.pm.ApplicationInfo
import io.github.libxposed.api.XposedModule
import org.luckypray.dexkit.DexKitBridge
import java.io.File

/** Share native initialization per module class loader; each scan owns its own bridge. */
internal object DexKitRuntime {
    private var loaded = false

    @Synchronized
    private fun load(module: XposedModule) {
        if (loaded) return
        try {
            System.loadLibrary("dexkit")
        } catch (first: UnsatisfiedLinkError) {
            val directory = module.moduleApplicationInfo.nativeLibraryDir ?: throw first
            try {
                System.load(File(directory, "libdexkit.so").absolutePath)
            } catch (fallback: UnsatisfiedLinkError) {
                fallback.addSuppressed(first)
                throw fallback
            }
        }
        loaded = true
    }

    fun open(module: XposedModule, app: ApplicationInfo, loader: ClassLoader, fullLoader: Boolean = false): DexKitBridge {
        load(module)
        return if (fullLoader || !app.splitSourceDirs.isNullOrEmpty()) DexKitBridge.create(loader, true)
            else DexKitBridge.create(app.sourceDir)
    }
}
