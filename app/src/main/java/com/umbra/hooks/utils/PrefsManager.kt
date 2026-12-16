package com.umbra.hooks.utils

import android.util.Log
import com.umbra.hooks.core.CacheClearRules
import io.github.libxposed.api.XposedModule
import io.github.libxposed.service.XposedService

object PrefsManager {

    private const val TAG = "UMBRA-PREFS"

    fun putInt(service: XposedService?, key: String, value: Int): Boolean {
        if (service == null) return false
        return try {
            val prefs = service.getRemotePreferences(Constants.PREFS_FILE)
            prefs.edit().putInt(key, value).commit()
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to write int to remote prefs. Key: $key", e)
            false
        }
    }

    fun getInt(service: XposedService?, key: String, defValue: Int): Int {
        if (service == null) return defValue
        return try {
            val prefs = service.getRemotePreferences(Constants.PREFS_FILE)
            prefs.getInt(key, defValue)
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to read int from remote prefs. Key: $key", e)
            defValue
        }
    }

    fun putGboardClipboardSettings(
        service: XposedService?,
        clipboardLimit: Int,
        retentionDays: Int,
    ): Boolean {
        if (service == null) return false
        return try {
            service.getRemotePreferences(Constants.PREFS_FILE).edit()
                .putInt(Constants.KEY_GBOARD_CLIPBOARD_LIMIT, clipboardLimit)
                .putInt(Constants.KEY_GBOARD_CLIPBOARD_RETENTION_DAYS, retentionDays)
                .apply()
            true
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to write Gboard clipboard settings.", e)
            false
        }
    }

    fun putGboardSpacebarSettings(service: XposedService?, settings: SpacebarSettings): Boolean {
        if (service == null) return false
        return try {
            val editor = service.getRemotePreferences(Constants.PREFS_FILE).edit()
                .putInt(Constants.KEY_GBOARD_SPACEBAR_ENABLED, if (settings.enabled) 1 else 0)
                .putInt(Constants.KEY_GBOARD_SPACEBAR_ICON, settings.icon.id)
                .putInt(Constants.KEY_GBOARD_SPACEBAR_CUSTOM_TINT, if (settings.customTint) 1 else 0)
            if (settings.customImage != null) editor.putString(Constants.KEY_GBOARD_SPACEBAR_CUSTOM_IMAGE, settings.customImage)
            else editor.remove(Constants.KEY_GBOARD_SPACEBAR_CUSTOM_IMAGE)
            editor.apply()
            true
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to write Gboard spacebar settings.", e)
            false
        }
    }

    fun getString(service: XposedService?, key: String): String? {
        if (service == null) return null
        return try {
            service.getRemotePreferences(Constants.PREFS_FILE).getString(key, null)
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to read string from remote prefs. Key: $key", e)
            null
        }
    }

    /**
     * Publish a cache-clear request: bump the clear generation for each of
     * [packages], or the global generation when [packages] is null (clear
     * all). Nothing is deleted here — the cache files live in each target
     * app's data, so the target hook empties them at its next start when
     * it sees the newer generation. Committed synchronously so a success
     * report to the user means the request is really recorded.
     */
    fun requestCacheClear(service: XposedService?, packages: Collection<String>?): Boolean {
        if (service == null) return false
        if (packages != null && packages.isEmpty()) return false
        return try {
            val prefs = service.getRemotePreferences(Constants.PREFS_FILE)
            val keys = packages?.distinct()?.map { CacheClearRules.packageKey(it) }
                ?: listOf(CacheClearRules.allKey())
            val existing = keys.map { prefs.getLong(it, 0L) } +
                prefs.getLong(CacheClearRules.allKey(), 0L)
            val generation = CacheClearRules.nextGeneration(System.currentTimeMillis(), existing)
            val editor = prefs.edit()
            keys.forEach { editor.putLong(it, generation) }
            editor.commit()
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to record cache-clear request.", e)
            false
        }
    }

    /**
     * The clear generation [packageName] must honour in the target
     * process: the newer of its per-package and the global generation.
     * Any read failure means "no request", so a prefs hiccup can never
     * wipe a working cache.
     */
    fun requestedClearGeneration(module: XposedModule, packageName: String): Long {
        return try {
            val prefs = module.getRemotePreferences(Constants.PREFS_FILE)
            CacheClearRules.effectiveGeneration(
                prefs.getLong(CacheClearRules.packageKey(packageName), 0L),
                prefs.getLong(CacheClearRules.allKey(), 0L),
            )
        } catch (e: Throwable) {
            module.log(Log.ERROR, TAG, "Failed to read cache-clear generation.", e)
            0L
        }
    }

    fun getHookInt(module: XposedModule, key: String, defValue: Int): Int {
        return try {
            val prefs = module.getRemotePreferences(Constants.PREFS_FILE)
            prefs.getInt(key, defValue)
        } catch (e: Throwable) {
            module.log(Log.ERROR, TAG, "Failed to read int from hook prefs. Key: $key", e)
            defValue
        }
    }
}
