package com.umbra.hooks.update

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * Which scoped apps may show the injected update dialog.
 *
 * Grafika (built-in) plus any app with an enabled custom hook. Gboard and
 * Google Play are always excluded so the dialog never interrupts typing or
 * checkout. Eligibility is decided in Umbra's own process from its local
 * library; the caller's identity itself is verified by the transport
 * (provider calling UID / broadcast sent-from UID) before this is consulted.
 */
internal object UpdateTargets {
    const val GRAFIKA = "org.picquantmedia.grafika"
    val EXCLUDED = setOf(
        "com.google.android.inputmethod.latin", // Gboard
        "com.android.vending", // Google Play
    )

    /** Pure policy, unit-tested. */
    fun eligible(packageName: String, hasEnabledCustomHook: Boolean): Boolean =
        packageName !in EXCLUDED && (packageName == GRAFIKA || hasEnabledCustomHook)

    /** Caller check for Umbra's process; fails closed on any read error. */
    fun isEligibleCaller(context: Context, caller: String): Boolean {
        if (caller in EXCLUDED) return false
        if (caller == GRAFIKA) return true
        return runCatching {
            val file = File(context.filesDir, "hook-studio-v1.json")
            if (!file.isFile || file.length() > 8 * 1024 * 1024) return false
            val configs = JSONObject(file.readText()).optJSONArray("configs") ?: return false
            (0 until configs.length()).any { index ->
                val config = configs.optJSONObject(index) ?: return@any false
                val packages = config.optJSONArray("packages")
                config.optBoolean("selected", false) && packages != null &&
                    (0 until packages.length()).any { packages.optString(it).trim() == caller }
            }
        }.getOrDefault(false)
    }
}
