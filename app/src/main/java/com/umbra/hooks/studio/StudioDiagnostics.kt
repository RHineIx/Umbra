package com.umbra.hooks.studio

import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean

/** Runtime events only; do not log arguments, return values, or user-authored JSON. */
internal class StudioDiagnostics(private val enabled: Boolean, private val write: (Int, String) -> Unit) {
    fun info(message: String) { if (enabled) write(Log.INFO, message) }
    fun warning(message: String) { if (enabled) write(Log.WARN, message) }

    fun firstUse(rule: String): (() -> Unit)? {
        if (!enabled) return null
        val reported = AtomicBoolean(false)
        return {
            if (!reported.get() && reported.compareAndSet(false, true)) info("First use: $rule")
        }
    }

    companion object { const val TAG = "Umbra-CustomHooks" }
}
