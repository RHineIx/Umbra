package com.umbra.hooks.studio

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
 * Where configurations are submitted to the catalog: the Telegram bot.
 * A bot link cannot carry the configuration itself, so callers copy the
 * JSON to the clipboard for pasting or uploading in the bot.
 */
internal object CatalogSubmit {
    const val URL = "https://t.me/UmbraConfigsBot"
}
