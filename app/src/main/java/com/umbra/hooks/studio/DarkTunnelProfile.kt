package com.umbra.hooks.studio

internal const val DARK_TUNNEL = "net.darktunnel.app"
internal const val DARK_TUNNEL_BASE_SHA256 = "76e7688849d1d686bfcc174c33f6726ef5008696e56961b79983739eddc0f858"
internal const val DARK_TUNNEL_SELECTION = "dark_tunnel_ad_rules_v1"

private const val ADS = "Lcom/google/android/gms/ads/"
private const val REQUEST = "${ADS}AdRequest;"
private const val LOADER = "${ADS}AdLoader;"
private const val CONTEXT = "Landroid/content/Context;"
private const val STRING = "Ljava/lang/String;"

/** Bit assignments form the preference format. Keep them stable across releases. */
internal enum class AdRule(val bit: Int, val title: String, val owner: String, val method: String,
                           val static: Boolean, vararg val params: String) {
    BANNER(1, "Block Banner Ads", "${ADS}BaseAdView;", "loadAd", false, REQUEST),
    INTERSTITIAL(2, "Block Interstitial Ads", "${ADS}interstitial/InterstitialAd;", "load", true,
        CONTEXT, STRING, REQUEST, "${ADS}interstitial/InterstitialAdLoadCallback;"),
    APP_OPEN(4, "Block App Open Ads", "${ADS}appopen/AppOpenAd;", "load", true,
        CONTEXT, STRING, REQUEST, "${ADS}appopen/AppOpenAd\$AppOpenAdLoadCallback;"),
    NATIVE(8, "Block Native Ads", LOADER, "loadAd", false, REQUEST),
    NATIVE_BATCH(16, "Block Native Batch Ads", LOADER, "loadAds", false, REQUEST, "I"),
    BANNER_SPACE(32, "Remove Banner Layout Space", "Lˑﹶ/ʻ;", "ʻ", true, "Lʻʾ/ᵎ;", "${ADS}AdSize;", "Lˎˎ/ـ;", "I");

    fun definition() = HookRule(name = title, owner = owner, method = method, returnType = "V",
        parameters = params.joinToString("\n"), matchParameters = true,
        flags = if (static) setOf("public", "static") else setOf("public"), selection = Selection.ALL)

    companion object {
        fun preset() = HookConfig(name = "Dark Tunnel 1.0.26 · Ads", packages = DARK_TUNNEL,
            rules = entries.map { it.definition() })

        fun identify(rule: HookRule): AdRule? = entries.find { it.definition().copy(name = rule.name) == rule }

        fun selection(configs: List<HookConfig>): Int = configs.asSequence()
            .filter { it.selected && DARK_TUNNEL in it.targets() }.flatMap { it.rules.asSequence() }
            .mapNotNull(::identify).fold(0) { mask, rule -> mask or rule.bit }
    }
}
