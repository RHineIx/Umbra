package com.umbra.hooks.update

import android.content.Context

/** One persistent cache and notification record in Umbra's own process. */
internal object UpdateRepository {
    private const val SUCCESS_TTL = 6 * 60 * 60 * 1000L
    private const val FAILURE_TTL = 60_000L
    private const val PREFS = "umbra_updates"
    // Schema 3 adds the asset digest; older caches cannot verify a download
    // and are ignored so the next check refetches it.
    private const val SCHEMA = 3
    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun installedVersion(context: Context): String =
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "Unknown"

    // Only call on a worker or provider binder thread. Serialize refreshes
    // across the module UI and all authenticated clients.
    @Synchronized fun check(context: Context): ReleaseChecker.Result? {
        val version = installedVersion(context)
        val prefs = prefs(context)
        val now = System.currentTimeMillis()
        val sameVersion = prefs.getString("installed", null) == version
        val currentSchema = prefs.getInt("schema", 0) == SCHEMA
        val age = now - prefs.getLong("checked", 0L)
        if (sameVersion && currentSchema && age in 0 until SUCCESS_TTL) {
            val tag = prefs.getString("tag", null)
            if (tag == null) return ReleaseChecker.Result(null)
            val candidate = UpdateRules.available(version, tag, false, false)
            val update = candidate?.copy(
                downloadUrl = UpdateRules.downloadUrl(candidate.tag,
                    UpdateRules.apkName(candidate.tag), prefs.getString("apk_url", "").orEmpty()),
                sha256 = UpdateRules.validDigest(prefs.getString("apk_sha256", null)))
            // A cached tag without its verified URL and digest is not
            // trusted; fall through to a fresh check instead of offering it.
            if (update != null && UpdateRules.verified(update) != null) {
                return ReleaseChecker.Result(update)
            }
        }
        val retryAge = now - prefs.getLong("attempt", 0L)
        if (sameVersion && currentSchema && retryAge in 0 until FAILURE_TTL) return null
        val result = ReleaseChecker.check(version)
        val editor = prefs.edit().putString("installed", version)
            .putLong("attempt", System.currentTimeMillis()).putInt("schema", SCHEMA).remove("notes")
        if (!sameVersion) editor.remove("checked").remove("tag").remove("apk_url").remove("apk_sha256")
        if (result != null) {
            editor.putLong("checked", System.currentTimeMillis())
                .putString("tag", result.update?.tag)
                .putString("apk_url", result.update?.downloadUrl)
                .putString("apk_sha256", result.update?.sha256)
        }
        editor.apply()
        return result
    }

    @Synchronized fun wasShown(context: Context, tag: String): Boolean =
        prefs(context).getString("shown", null) == tag

    @Synchronized fun markShown(context: Context, tag: String): Boolean =
        prefs(context).edit().putString("shown", tag).commit()
}
