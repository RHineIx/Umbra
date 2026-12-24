package com.umbra.hooks.update

import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import java.util.UUID

/** One claim coordinator shared by both transports in Umbra's process. */
internal object UpdateClaims {
    private data class Lease(val tag: String, val token: String, val caller: String, val expires: Long)
    private var lease: Lease? = null
    private var downloadGrant: Lease? = null
    fun status(value: String) = Bundle().apply { putString("status", value) }

    @Synchronized fun call(ctx: Context, caller: String, method: String, arg: String?): Bundle {
        return when (method) {
            "claim" -> {
                val result = UpdateRepository.check(ctx) ?: return status("check_failed_or_throttled")
                val found = result.update ?: return status("up_to_date")
                // Defense in depth: never prompt for an update that has no
                // verified asset URL and digest to download against.
                val update = UpdateRules.verified(found) ?: return status("release_unavailable")
                // No already-shown record: the dialog is offered on every
                // start while an update is available. The lease only stops
                // two activities prompting at the same moment.
                val now = SystemClock.elapsedRealtime()
                if (lease?.let { it.expires > now } == true) return status("claimed_by_another_activity")
                val token = UUID.randomUUID().toString()
                lease = Lease(update.tag, token, caller, now + 30_000L)
                downloadGrant = Lease(update.tag, token, caller, now + 30 * 60_000L)
                Bundle().apply {
                    putString("status", "available")
                    putString("token", token)
                    putString("tag", update.tag)
                    putString("installed", UpdateRepository.installedVersion(ctx))
                }
            }
            "shown", "release" -> {
                val current = lease
                if (current == null || current.caller != caller || current.token != arg ||
                    current.expires <= SystemClock.elapsedRealtime()) {
                    if (current != null && current.expires <= SystemClock.elapsedRealtime()) lease = null
                    return status("invalid_claim")
                }
                lease = null
                if (method == "release" && downloadGrant?.token == arg) downloadGrant = null
                status("acknowledged")
            }
            else -> status("unknown_operation")
        }
    }

    /** Grant for Umbra's own update dialog, same single-use token shape. */
    @Synchronized fun selfGrant(update: AppUpdate): String {
        val token = UUID.randomUUID().toString()
        downloadGrant = Lease(update.tag, token, "com.umbra.hooks",
            SystemClock.elapsedRealtime() + 30 * 60_000L)
        return token
    }

    /** Single-use: the install activity consumes the grant exactly once. */
    @Synchronized fun consumeDownload(token: String, tag: String): Boolean {
        val grant = downloadGrant ?: return false
        if (grant.token != token || grant.tag != tag ||
            grant.expires <= SystemClock.elapsedRealtime()) return false
        downloadGrant = null
        return true
    }
}
