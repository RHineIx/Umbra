package com.umbra.hooks.core

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class DynamicCacheRulesTest {
    private fun key(code: Long = 1, updated: Long = 2, base: String = "base",
                    splits: List<String> = listOf("a","b"), rules: Int = 1,
                    pkg: String = "test", name: String = "v") =
        DynamicCacheRules.buildKey(pkg,code,name,updated,base,splits,rules)

    @Test fun exactBuildIdentity() {
        assertEquals(key(),key(splits=listOf("b","a")))
        assertNotEquals(key(),key(splits=listOf("a","c")))
        assertNotEquals(key(),key(base="changed"))
        assertNotEquals(key(),key(code=3))
        assertNotEquals(key(),key(updated=3))
        assertNotEquals(key(),key(rules=2))
        assertNotEquals(key(),key(pkg="other"))
        assertNotEquals(key(),key(name="other"))
    }

    @Test fun emptyOrMetadataOnlyNotUsable() {
        assertFalse(DynamicCacheRules.hasTargets(emptyMap<String, Any>()))
        assertFalse(DynamicCacheRules.hasTargets(mapOf(DynamicCacheRules.BUILD_KEY to "id","app_version" to 1)))
        assertFalse(DynamicCacheRules.hasTargets(mapOf("targets" to emptySet<String>(),"other" to " ")))
    }

    @Test fun nonemptyTargets() {
        assertTrue(DynamicCacheRules.hasTargets(mapOf("targets" to setOf("a|b"))))
        assertTrue(DynamicCacheRules.hasTargets(mapOf("target" to "a")))
        assertFalse(DynamicCacheRules.hasTargets(mapOf("targets" to setOf(" "))))
    }

    @Test fun sha256Content() {
        val f = File.createTempFile("umbra-core", ".apk")
        try {
            f.writeText("abc")
            assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",DynamicCacheRules.sha256(f))
            f.writeText("abcd")
            assertNotEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",DynamicCacheRules.sha256(f))
        } finally { f.delete() }
    }

    @Test fun negativeCacheBackoffDoublesToCap() {
        assertEquals(DynamicCacheRules.NEGATIVE_BASE_MS, DynamicCacheRules.negativeDelayMs(1))
        assertEquals(DynamicCacheRules.NEGATIVE_BASE_MS * 2, DynamicCacheRules.negativeDelayMs(2))
        assertEquals(DynamicCacheRules.NEGATIVE_BASE_MS * 4, DynamicCacheRules.negativeDelayMs(3))
        assertEquals(DynamicCacheRules.NEGATIVE_MAX_MS, DynamicCacheRules.negativeDelayMs(20))
        assertEquals(DynamicCacheRules.NEGATIVE_MAX_MS,
            DynamicCacheRules.negativeDelayMs(DynamicCacheRules.NEGATIVE_MAX_FAILURES))
        try {
            DynamicCacheRules.negativeDelayMs(0)
            throw AssertionError("Zero failures accepted")
        } catch (_: IllegalArgumentException) { }
    }

    @Test fun partialAndNegativeRetryDue() {
        val delay = DynamicCacheRules.PARTIAL_RETRY_MS
        // Fresh partial result: applied, but not yet rediscovered.
        assertFalse(DynamicCacheRules.retryDue(10_000, delay, 10_000 + delay - 1))
        // Interval elapsed: rediscovery for the missing side is due, so
        // a partial cache never seals out the missing hooks.
        assertTrue(DynamicCacheRules.retryDue(10_000, delay, 10_000 + delay))
        // Missing stamp or backwards clock retries immediately.
        assertTrue(DynamicCacheRules.retryDue(0, delay, 10_000))
        assertTrue(DynamicCacheRules.retryDue(20_000, delay, 10_000))
    }

    @Test fun engineMetadataAloneIsNotTargets() {
        // A Pairip-only Grafika cache has a real target; engine stamps
        // alone (partial/negative metadata) must not count as one.
        assertFalse(DynamicCacheRules.hasTargets(mapOf(
            DynamicCacheRules.BUILD_KEY to "id",
            DynamicCacheRules.PARTIAL_AT_KEY to 123L,
            DynamicCacheRules.NEGATIVE_AT_KEY to 123L,
            DynamicCacheRules.NEGATIVE_FAILURES_KEY to 2,
            DynamicCacheRules.NEGATIVE_KEY to true)))
        assertTrue(DynamicCacheRules.hasTargets(mapOf(
            DynamicCacheRules.PARTIAL_AT_KEY to 123L,
            "grafika_pairip_target" to "com.pairip.licensecheck.LicenseClient")))
    }

    @Test fun negativeCacheActivityWindow() {
        assertTrue(DynamicCacheRules.negativeActive(2_000, 1_999))
        assertFalse(DynamicCacheRules.negativeActive(2_000, 2_000))
        assertFalse(DynamicCacheRules.negativeActive(2_000, 2_001))
    }
}
