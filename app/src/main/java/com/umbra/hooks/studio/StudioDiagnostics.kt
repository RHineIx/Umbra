package com.umbra.hooks.studio

import android.util.Log

/** Runtime events only; do not log arguments, return values, or user-authored JSON. */
internal class StudioDiagnostics(private val enabled: Boolean, private val write: (Int, String) -> Unit) {
    fun info(message: String) { if (enabled) write(Log.INFO, message) }
    fun warning(message: String) { if (enabled) write(Log.WARN, message) }

    fun firstUse(rule: String): (() -> Unit)? {
        if (!enabled) return null
        // The callback runs on every intercepted call, so the steady state is
        // a single volatile read; synchronization only happens until the
        // first call has been reported.
        val state = FirstUseState()
        return {
            if (!state.reported) {
                synchronized(state) {
                    if (!state.reported) {
                        state.reported = true
                        info("First use: $rule")
                    }
                }
            }
        }
    }

    private class FirstUseState {
        @Volatile var reported = false
    }

    companion object { const val TAG = "Umbra-CustomHooks" }
}
