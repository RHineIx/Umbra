package com.umbra.hooks.update

import com.umbra.hooks.studio.JsonGuard
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.io.IOException

/** Public release metadata only; no account information or device identifiers. */
internal object ReleaseChecker {
    private const val ENDPOINT = "https://api.github.com/repos/RHineIx/Umbra/releases/latest"
    private const val MAX_RESPONSE = 512 * 1024
    data class Result(
        val update: AppUpdate?,
        val etag: String? = null,
        val notModified: Boolean = false,
    )

    // A null result is a failed check, not confirmation of being up to date.
    // With an ETag this is a conditional request: GitHub's 304 answer does
    // not count against the unauthenticated rate limit.
    fun check(currentVersion: String, etag: String? = null): Result? {
        return try {
            val connection = URL(ENDPOINT).openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 5_000
                connection.readTimeout = 5_000
                connection.instanceFollowRedirects = false
                connection.requestMethod = "GET"
                connection.setRequestProperty("Accept", "application/vnd.github+json")
                connection.setRequestProperty("User-Agent", "Umbra")
                if (!etag.isNullOrBlank()) connection.setRequestProperty("If-None-Match", etag)
                if (connection.responseCode == HttpURLConnection.HTTP_NOT_MODIFIED)
                    return Result(null, etag, notModified = true)
                if (connection.responseCode != HttpURLConnection.HTTP_OK) return null
                val responseEtag = connection.getHeaderField("ETag")
                val body = connection.inputStream.use { input ->
                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (output.size() + count > MAX_RESPONSE) throw IOException("Release response too large")
                        output.write(buffer, 0, count)
                    }
                    output.toString(Charsets.UTF_8.name())
                }
                val release = JsonGuard.parseObject(body)
                val update = UpdateRules.available(currentVersion, release.getString("tag_name"),
                    release.getBoolean("draft"), release.getBoolean("prerelease"))
                val assets = release.optJSONArray("assets")
                val candidates = if (update == null || assets == null) emptyList() else
                    (0 until assets.length()).mapNotNull { index ->
                        val asset = assets.optJSONObject(index) ?: return@mapNotNull null
                        val url = UpdateRules.downloadUrl(update.tag, asset.optString("name"),
                            asset.optString("browser_download_url"))
                            ?.takeIf { asset.optString("state") == "uploaded" && asset.optLong("size") > 0 }
                            ?: return@mapNotNull null
                        url to UpdateRules.parseDigest(asset.optString("digest"))
                    }
                // Fail closed: a release whose asset has no usable digest is
                // not offered at all, rather than downloaded unverified. The
                // cost is a suppressed prompt until the asset carries a
                // digest; checking GitHub manually
                // still works.
                val verified = UpdateRules.selectVerified(candidates)
                Result(if (update != null && verified != null)
                    update.copy(downloadUrl = verified.first, sha256 = verified.second) else null,
                    responseEtag)
            } finally {
                connection.disconnect()
            }
        } catch (_: Exception) {
            null
        }
    }
}
