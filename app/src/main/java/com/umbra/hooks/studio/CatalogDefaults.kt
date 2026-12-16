package com.umbra.hooks.studio

import java.net.URLEncoder

/**
 * The built-in catalog source and the rules for seeding it exactly once.
 *
 * Seeding happens only when the user has no sources at all and has never
 * explicitly removed the default source. Existing libraries keep their
 * sources untouched, and a manually added copy of the default URL is
 * recognised (ignoring a trailing slash or letter case) so it is never
 * duplicated.
 */
internal object DefaultCatalog {
    const val URL = "https://raw.githubusercontent.com/RHineIx/Umbra-Configs/main/catalog.json"
    const val NAME = "Umbra Sources"

    private fun normalize(url: String) = url.trim().trimEnd('/').lowercase()

    fun isDefault(url: String) = normalize(url) == normalize(URL)

    fun shouldSeed(existingUrls: List<String>, dismissed: Boolean) =
        !dismissed && existingUrls.isEmpty()
}

/**
 * Builds the pre-filled submit-page link for a configuration.
 *
 * The whole minified JSON travels in the `config` query parameter, so the
 * link is only built while it stays within a length every browser and
 * Android intent handler accepts comfortably. Callers fall back to the
 * clipboard plus the empty page when [build] returns null.
 */
internal object SubmitLink {
    const val PAGE = "https://rhineix.github.io/Umbra/submit/"
    const val MAX_URL_LENGTH = 7000

    fun build(
        configJson: String,
        author: String? = null,
        testedAppVersion: String? = null,
        description: String? = null,
    ): String? {
        val params = mutableListOf("config" to configJson)
        author?.takeIf(String::isNotBlank)?.let { params += "author" to it }
        testedAppVersion?.takeIf(String::isNotBlank)?.let { params += "tested" to it }
        description?.takeIf(String::isNotBlank)?.let { params += "description" to it }
        val url = PAGE + "?" + params.joinToString("&") { (key, value) -> "$key=${encode(value)}" }
        return url.takeIf { it.length <= MAX_URL_LENGTH }
    }

    private fun encode(value: String) =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")
}
