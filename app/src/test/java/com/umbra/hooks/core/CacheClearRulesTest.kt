package com.umbra.hooks.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CacheClearRulesTest {

    @Test fun newerGenerationClears() {
        assertTrue(CacheClearRules.shouldClear(requestedGeneration = 2L, storedGeneration = 1L))
        assertTrue(CacheClearRules.shouldClear(requestedGeneration = 1L, storedGeneration = 0L))
    }

    @Test fun equalOrOlderGenerationDoesNotClear() {
        // Already honoured: the wipe must not repeat on every start.
        assertFalse(CacheClearRules.shouldClear(requestedGeneration = 5L, storedGeneration = 5L))
        assertFalse(CacheClearRules.shouldClear(requestedGeneration = 4L, storedGeneration = 5L))
        // No request ever published.
        assertFalse(CacheClearRules.shouldClear(requestedGeneration = 0L, storedGeneration = 0L))
    }

    @Test fun clearAllCoversEveryPackage() {
        val all = 100L
        // A package with no request of its own still honours clear-all.
        assertEquals(all, CacheClearRules.effectiveGeneration(0L, all))
        assertTrue(CacheClearRules.shouldClear(
            CacheClearRules.effectiveGeneration(0L, all), storedGeneration = 50L))
        // A newer per-package request wins over an older clear-all, and
        // a newer clear-all wins over an older per-package request.
        assertEquals(200L, CacheClearRules.effectiveGeneration(200L, all))
        assertEquals(300L, CacheClearRules.effectiveGeneration(200L, 300L))
        // Once honoured, neither fires again.
        assertFalse(CacheClearRules.shouldClear(
            CacheClearRules.effectiveGeneration(200L, 300L), storedGeneration = 300L))
    }

    @Test fun nextGenerationIsStrictlyIncreasing() {
        assertEquals(1_000L, CacheClearRules.nextGeneration(nowMs = 1_000L, existing = emptyList()))
        // Same millisecond as the previous request: still newer.
        assertEquals(1_001L, CacheClearRules.nextGeneration(nowMs = 1_000L, existing = listOf(1_000L)))
        // Clock moved backwards: still newer than everything published.
        assertEquals(5_001L, CacheClearRules.nextGeneration(nowMs = 10L, existing = listOf(5_000L, 3L)))
    }

    @Test fun keysArePerPackageAndDistinctFromAll() {
        assertEquals("cache_clear_generation_all", CacheClearRules.allKey())
        assertEquals("cache_clear_generation_org.picquantmedia.grafika",
            CacheClearRules.packageKey("org.picquantmedia.grafika"))
        assertTrue(CacheClearRules.packageKey("com.michaldrabik.showly2") != CacheClearRules.allKey())
    }

    @Test fun markerAloneIsNotACacheTarget() {
        // After a wipe the cache store holds only the generation marker;
        // that must not look like cached candidates.
        assertFalse(DynamicCacheRules.hasTargets(
            mapOf(CacheClearRules.STORED_GENERATION_KEY to 123L)))
    }
}
