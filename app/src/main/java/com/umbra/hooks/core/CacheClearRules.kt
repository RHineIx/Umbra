package com.umbra.hooks.core

/**
 * User-requested hook-cache clearing, generation based.
 *
 * The caches live inside each target app's own data (built-in discovery in
 * `shared_prefs/umbra_<app>_cache.xml`, custom-hook method caches in
 * `files/umbra-hook-cache/`), so the module UI cannot delete them directly.
 * Instead the UI bumps a clear generation in the module's remote
 * preferences — per package, plus one global generation for "clear all" —
 * and each hook, at target start, compares the requested generation with
 * the one stored beside its cache. A newer request empties the cache in
 * place (nothing is retained or archived) and records the generation so
 * the wipe happens exactly once; discovery then rebuilds from scratch and
 * writes the new cache to the same paths.
 *
 * Generations are epoch-millis based and strictly increasing, so a request
 * is always newer than anything a target has stored before it.
 */
object CacheClearRules {
    /** Marker key stored inside each target-side cache store. */
    const val STORED_GENERATION_KEY = "umbra_cache_clear_generation"

    private const val ALL_KEY = "cache_clear_generation_all"
    private const val PACKAGE_PREFIX = "cache_clear_generation_"

    fun allKey(): String = ALL_KEY

    fun packageKey(packageName: String): String = PACKAGE_PREFIX + packageName

    /** The generation a target must honour: its own or the global one. */
    fun effectiveGeneration(packageGeneration: Long, allGeneration: Long): Long =
        maxOf(packageGeneration, allGeneration)

    /** True only for a request strictly newer than the stored marker. */
    fun shouldClear(requestedGeneration: Long, storedGeneration: Long): Boolean =
        requestedGeneration > storedGeneration

    /**
     * Next generation to publish: wall-clock based, but always greater
     * than every generation already published, even if the clock moved
     * backwards or two requests land in the same millisecond.
     */
    fun nextGeneration(nowMs: Long, existing: Collection<Long>): Long =
        maxOf(nowMs, (existing.maxOrNull() ?: 0L) + 1L)
}
