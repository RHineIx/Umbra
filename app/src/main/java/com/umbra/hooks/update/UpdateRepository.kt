package com.umbra.hooks.update

import android.content.Context
import android.content.SharedPreferences
import java.util.concurrent.CompletableFuture

/** Failure throttle only: a failed check may retry after this long. */
internal object UpdateCheckPolicy {
    const val FAILURE_THROTTLE_MS = 15_000L

    fun failureThrottled(now: Long, lastFailureAt: Long): Boolean =
        lastFailureAt > 0L && now - lastFailureAt in 0 until FAILURE_THROTTLE_MS
}

/**
 * Every open performs a real GitHub check; there is no success cache TTL.
 * The stored ETag makes repeat checks conditional requests: GitHub answers
 * 304 while the latest release is unchanged, and a 304 does not count
 * against the unauthenticated 60/hour rate limit, so checking on every
 * open stays cheap. Only failures are throttled, briefly, so an offline
 * device or a rate-limited IP is not hammered on every resume.
 */
internal object UpdateRepository {
    private const val PREFS = "umbra_updates"
    // Schema 3 adds the asset digest; older caches cannot verify a download
    // and are ignored so the next check refetches it.
    private const val SCHEMA = 3
    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // Concurrent callers share the single in-flight check instead of each
    // queueing its own request behind it.
    private val lock = Any()
    private var inFlight: CompletableFuture<ReleaseChecker.Result?>? = null

    fun installedVersion(context: Context): String =
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "Unknown"

    // Only call on a worker or provider binder thread.
    fun check(context: Context): ReleaseChecker.Result? {
        val (future, leader) = synchronized(lock) {
            val existing = inFlight
            if (existing != null) existing to false
            else CompletableFuture<ReleaseChecker.Result?>().also { inFlight = it } to true
        }
        if (!leader) return runCatching { future.get() }.getOrNull()
        val result = runCatching { checkFresh(context) }.getOrNull()
        synchronized(lock) { if (inFlight === future) inFlight = null }
        future.complete(result)
        return result
    }

    private fun checkFresh(context: Context): ReleaseChecker.Result? {
        val version = installedVersion(context)
        val prefs = prefs(context)
        val now = System.currentTimeMillis()
        if (UpdateCheckPolicy.failureThrottled(now, prefs.getLong("failed_at", 0L))) return null
        val sameVersion = prefs.getString("installed", null) == version
        val currentSchema = prefs.getInt("schema", 0) == SCHEMA
        val cached = if (sameVersion && currentSchema) cachedResult(prefs, version) else null
        // Only send the ETag when the cached answer it guards is usable.
        val etag = if (cached != null) prefs.getString("etag", null) else null
        var result = ReleaseChecker.check(version, etag)
        if (result?.notModified == true && cached == null) {
            // A 304 we cannot honour: refetch unconditionally once.
            result = ReleaseChecker.check(version, null)
        }
        val editor = prefs.edit().putString("installed", version).putInt("schema", SCHEMA)
            .remove("notes").remove("attempt").remove("checked").remove("shown")
        when {
            result == null -> editor.putLong("failed_at", System.currentTimeMillis())
            result.notModified -> editor.remove("failed_at")
            else -> editor.remove("failed_at")
                // Empty tag is the stored "up to date" answer the ETag guards;
                // a null value would delete the key and lose that answer.
                .putString("tag", result.update?.tag.orEmpty())
                .putString("apk_url", result.update?.downloadUrl)
                .putString("apk_sha256", result.update?.sha256)
                .putString("etag", result.etag)
        }
        editor.apply()
        return if (result?.notModified == true) cached else result
    }

    /** The last verified answer, used only to honour a 304. */
    private fun cachedResult(prefs: SharedPreferences, version: String): ReleaseChecker.Result? {
        if (!prefs.contains("tag")) return null
        val tag = prefs.getString("tag", null).orEmpty()
        if (tag.isEmpty()) return ReleaseChecker.Result(null)
        val candidate = UpdateRules.available(version, tag, false, false)
            ?: return ReleaseChecker.Result(null)
        val update = candidate.copy(
            downloadUrl = UpdateRules.downloadUrl(candidate.tag,
                UpdateRules.apkName(candidate.tag), prefs.getString("apk_url", "").orEmpty()),
            sha256 = UpdateRules.validDigest(prefs.getString("apk_sha256", null)))
        // A cached tag without its verified URL and digest is not trusted.
        return if (UpdateRules.verified(update) != null) ReleaseChecker.Result(update) else null
    }
}
