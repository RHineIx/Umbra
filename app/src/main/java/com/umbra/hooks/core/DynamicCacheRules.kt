package com.umbra.hooks.core

import java.io.File

/** Pure cache rules, independent of Android and of a particular target. */
internal object DynamicCacheRules {
    const val SCHEMA = 2
    const val BUILD_KEY = "umbra_engine_build"
    const val NEGATIVE_KEY = "umbra_engine_negative"

    fun sha256(file: File): String = ApkDigest.sha256(file)

    fun buildKey(packageName: String, code: Long, name: String?, updated: Long,
                 baseHash: String, splitHashes: List<String>, rulesVersion: Int): String =
        listOf(SCHEMA.toString(), rulesVersion.toString(), packageName, code.toString(),
            name.orEmpty(), updated.toString(), baseHash,
            splitHashes.sorted().joinToString(",")).joinToString(":")

    /**
     * Negative-cache backoff: a search that selected nothing is not retried
     * on every process start. The delay doubles per consecutive failure,
     * from 30 minutes up to a 24-hour cap, so a rule that starts matching
     * (or a transient scan failure) recovers without user action.
     */
    const val NEGATIVE_BASE_MS = 30L * 60 * 1000
    const val NEGATIVE_MAX_MS = 24L * 60 * 60 * 1000
    const val NEGATIVE_MAX_FAILURES = 32

    fun negativeDelayMs(failures: Int): Long {
        require(failures >= 1) { "Negative cache needs at least one failure." }
        var delay = NEGATIVE_BASE_MS
        repeat(minOf(failures - 1, NEGATIVE_MAX_FAILURES)) {
            delay = minOf(delay * 2, NEGATIVE_MAX_MS)
        }
        return delay
    }

    /** True while [retryAfterMs] is still in the future at [nowMs]. */
    fun negativeActive(retryAfterMs: Long, nowMs: Long): Boolean = retryAfterMs > nowMs

    fun hasTargets(values: Map<String, *>): Boolean = values.any { (key, value) ->
        key != BUILD_KEY && key != NEGATIVE_KEY && key != "app_version" && when (value) {
            is String -> value.isNotBlank()
            is Set<*> -> value.any { it is String && it.isNotBlank() }
            else -> false
        }
    }
}
