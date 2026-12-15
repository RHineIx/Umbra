package com.umbra.hooks.core

import android.content.Context
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface

interface AppHook {
    val targetPackages: Set<String>

    fun handleLoadPackage(module: XposedModule, param: XposedModuleInterface.PackageLoadedParam)

    /**
     * The module was updated inside a process that is already running and
     * whose Application has long attached, so waiting for Application.attach
     * would never fire. Reinstall against the live context instead of
     * forcing the user to force-stop the target app.
     */
    fun handleHotReload(
        module: XposedModule,
        param: XposedModuleInterface.PackageLoadedParam,
        context: Context,
    ) = handleLoadPackage(module, param)

    /**
     * API 102 Feature: Safely detach and clean up all active hooks
     * to prevent memory leaks and support Hot Reload.
     */
    fun detachAll()
}
