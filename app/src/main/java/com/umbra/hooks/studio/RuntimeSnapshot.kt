package com.umbra.hooks.studio

import org.json.JSONArray
import org.json.JSONObject

/** The single runtime document shared with LSPosed. Only enabled configs cross the process boundary. */
internal object RuntimeSnapshot {
    private const val MAX_BYTES = 256 * 1024
    private const val MAX_CONFIGS = 64
    private const val MAX_RULES = 512

    fun encode(configs: List<HookConfig>): String {
        val enabled = configs.filter(HookConfig::selected)
        require(enabled.size <= MAX_CONFIGS) { "Too many enabled configurations." }
        require(enabled.sumOf { it.rules.size } <= MAX_RULES) { "Too many enabled rules." }
        val document = JSONObject().put("schemaVersion", 1).put("configs", JSONArray().also { array ->
            enabled.forEach { config ->
                config.problem()?.let { throw IllegalArgumentException("${config.name}: $it") }
                array.put(config.json().put("id", config.id))
            }
        }).toString()
        require(document.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) { "Enabled configurations exceed the 256 KB runtime limit." }
        return document
    }

    /** A snapshot with nothing enabled; decoding it installs no hooks. */
    fun empty(): String = encode(emptyList())

    /**
     * For disabling/removing: if the remaining enabled set no longer fits
     * the runtime limits (64 configurations / 512 rules / 256 KB) or is
     * invalid, push an empty snapshot instead of refusing the disable and
     * leaving the old hooks live. Enabling keeps using strict [encode] so
     * the user sees why the new configuration cannot go live. Callers that
     * compare against [encode] still see a mismatch, so a synced indicator
     * stays honest: empty was applied, the desired set was not.
     */
    fun encodeOrEmpty(configs: List<HookConfig>): String =
        runCatching { encode(configs) }.getOrElse { empty() }

    fun decode(document: String?): List<HookConfig> {
        if (document.isNullOrEmpty()) return emptyList()
        require(document.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) { "Runtime configuration is too large." }
        val root = JsonGuard.parseObject(document)
        require(root.getInt("schemaVersion") == 1) { "Unsupported runtime configuration version." }
        val array = root.getJSONArray("configs")
        require(array.length() <= MAX_CONFIGS) { "Too many runtime configurations." }
        val configs = (0 until array.length()).map { index ->
            val item = array.getJSONObject(index)
            HookConfig.parse(item).copy(id = item.getString("id"), selected = true)
        }
        require(configs.sumOf { it.rules.size } <= MAX_RULES) { "Too many runtime rules." }
        return configs
    }
}
