package com.umbra.hooks.update

import java.security.MessageDigest

/** Only stable, canonical release tags can become links. */
data class AppUpdate(val tag: String, val downloadUrl: String? = null, val sha256: String? = null) {
    val url: String get() = "https://github.com/RHineIx/Umbra/releases/tag/$tag"
}

internal object UpdateRules {
    private val stable = Regex("""v?(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)""")
    private val installed = Regex("""v?(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)(-[0-9A-Za-z.-]+)?""")
    private val digestHex = Regex("[0-9a-f]{64}")

    private data class Version(val major: Int, val minor: Int, val patch: Int, val prerelease: Boolean) :
        Comparable<Version> {
        override fun compareTo(other: Version): Int {
            if (major != other.major) return major.compareTo(other.major)
            if (minor != other.minor) return minor.compareTo(other.minor)
            if (patch != other.patch) return patch.compareTo(other.patch)
            return (!prerelease).compareTo(!other.prerelease)
        }
    }

    private fun parse(match: MatchResult): Version? {
        return Version(
        match.groupValues[1].toIntOrNull() ?: return null,
        match.groupValues[2].toIntOrNull() ?: return null,
        match.groupValues[3].toIntOrNull() ?: return null,
        match.groupValues.getOrNull(4)?.isNotEmpty() == true,
        )
    }

    fun apkName(tag: String): String = "Umbra-$tag-app-release.apk"

    // The tag and exact asset name are part of the official release workflow.
    // Never accept an arbitrary URL supplied by an IPC caller or release body.
    fun downloadUrl(tag: String, name: String, url: String): String? {
        if (!tag.startsWith("v") || stable.matchEntire(tag)?.let(::parse) == null) return null
        if (name != apkName(tag)) return null
        return url.takeIf { it == "https://github.com/RHineIx/Umbra/releases/download/$tag/$name" }
    }

    fun available(current: String, tag: String, draft: Boolean, prerelease: Boolean): AppUpdate? {
        if (draft || prerelease || !tag.startsWith("v")) return null
        val old = installed.matchEntire(current)?.let(::parse) ?: return null
        val latest = stable.matchEntire(tag)?.let(::parse) ?: return null
        return if (latest > old) AppUpdate(tag) else null
    }

    /**
     * Changelog as a GitHub compare between the installed and new release
     * tags. Only canonical stable versions on both sides can form it — a
     * prerelease or malformed installed version has no reliable base tag —
     * so anything else falls back to the new release page.
     */
    fun changelogUrl(current: String, update: AppUpdate): String {
        val old = stable.matchEntire(current.removePrefix("v"))?.let(::parse)
        val latest = stable.matchEntire(update.tag)?.let(::parse)
        if (old == null || latest == null || latest <= old) return update.url
        val base = "v" + current.removePrefix("v")
        return "https://github.com/RHineIx/Umbra/compare/$base...${update.tag}"
    }

    /**
     * Release-metadata digest, exactly as GitHub reports it ("sha256:<hex>").
     * Anything else — absent, bare hex, another algorithm, uppercase — is not
     * a digest we can verify against, so callers must fail closed on null.
     */
    fun parseDigest(raw: String?): String? {
        if (raw == null || !raw.startsWith("sha256:")) return null
        return raw.substring("sha256:".length).takeIf { digestHex.matches(it) }
    }

    /** A stored digest is the bare lowercase hex produced by [parseDigest]. */
    fun validDigest(value: String?): String? = value?.takeIf { digestHex.matches(it) }

    fun digestEquals(expected: String?, actual: String?): Boolean =
        expected != null && actual != null && MessageDigest.isEqual(
            expected.toByteArray(Charsets.UTF_8), actual.toByteArray(Charsets.UTF_8))

    /**
     * The single downloadable asset, or null. Duplicate listings of the same
     * asset collapse; conflicting listings, or a listing without a valid
     * digest, reject the whole release rather than picking a winner.
     */
    fun selectVerified(candidates: List<Pair<String, String?>>): Pair<String, String>? {
        val single = candidates.distinct().singleOrNull() ?: return null
        val digest = validDigest(single.second) ?: return null
        return single.first to digest
    }

    /** An update is actionable only with the official asset URL and a digest. */
    fun verified(update: AppUpdate): AppUpdate? = update.takeIf {
        downloadUrl(it.tag, apkName(it.tag), it.downloadUrl.orEmpty()) != null &&
            validDigest(it.sha256) != null
    }

    /**
     * Signing-certificate digests must match exactly. Key rotation therefore
     * rejects here and falls back to the browser instead of installing.
     */
    fun signersMatch(installed: Set<String>, candidate: Set<String>): Boolean =
        installed.isNotEmpty() && installed == candidate

    /** Download progress 0..100, or null when the total size is unknown. */
    fun progressPercent(downloaded: Long, total: Long): Int? =
        if (total <= 0) null else (100 * downloaded / total).toInt().coerceIn(0, 100)

    enum class DownloadVerdict { ACCEPT, REDOWNLOAD, REJECT }

    /**
     * Whether a downloaded APK may be treated as ready to install.
     * REDOWNLOAD means the bytes are wrong or unreadable and a fresh copy may
     * fix it; REJECT means retrying the same release cannot help (no digest
     * to verify against, or a signer that is not the installed app's).
     * [signerMatches] is null when the signer could not be read; that only
     * passes where [signerRequired] is false (API levels whose archive
     * parsing cannot reliably report v2-only signers). A definite signer
     * mismatch rejects at every level.
     */
    fun verdict(expected: String?, actual: String?, signerMatches: Boolean?,
                signerRequired: Boolean): DownloadVerdict = when {
        validDigest(expected) == null -> DownloadVerdict.REJECT
        !digestEquals(expected, actual) -> DownloadVerdict.REDOWNLOAD
        signerMatches == false -> DownloadVerdict.REJECT
        signerRequired && signerMatches == null -> DownloadVerdict.REJECT
        else -> DownloadVerdict.ACCEPT
    }
}
