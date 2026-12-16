package com.umbra.hooks.studio

import com.umbra.hooks.core.DynamicCacheRules
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Executable

class MethodCacheTest {
    open class Base {
        open fun inherited(value: Int): String = "base$value"
    }

    class Target : Base() {
        fun work(value: Int): String = value.toString()
        fun work(value: String): String = value
        fun flag(): Boolean = true
        fun nothing() {}
    }

    private val loader = requireNotNull(Target::class.java.classLoader)
    private val key = "studio_method_cache_test"
    private val workInt = Target::class.java.getDeclaredMethod("work", Int::class.javaPrimitiveType)
    private val workString = Target::class.java.getDeclaredMethod("work", String::class.java)
    private val rule = HookRule(name = "Work", owner = Target::class.java.name, method = "work",
        returnType = "Ljava/lang/String;", parameters = "I", matchParameters = true,
        action = Action.NULL)

    private fun decode(text: String, candidate: HookRule = rule, now: Long = 1_000_000L) =
        MethodCache.decode(text, key, loader, candidate, now)

    private fun tamper(text: String, edit: (JSONObject) -> Unit): String =
        JSONObject(text).also(edit).toString()

    @Test fun roundTripHit() {
        val entry = decode(MethodCache.encode(key, listOf(workInt), CandidateCompleteness.COMPLETE))
        val hit = entry as MethodCache.Entry.Hit
        assertEquals(listOf<Executable>(workInt), hit.methods)
        assertEquals(CandidateCompleteness.COMPLETE, hit.completeness)
    }

    @Test fun identitySchemaAndDepthAreEnforced() {
        val encoded = MethodCache.encode(key, listOf(workInt), CandidateCompleteness.COMPLETE)
        assertNull(MethodCache.decode(encoded, "other", loader, rule, 0))
        assertNull(decode(tamper(encoded) { it.put("schema", DynamicCacheRules.SCHEMA + 1) }))
        assertNull(decode("{\"a\":".repeat(100) + "1" + "}".repeat(100)))
        assertNull(decode("not json"))
    }

    @Test fun semanticRevalidationRejectsStaleEntries() {
        val encoded = MethodCache.encode(key, listOf(workInt), CandidateCompleteness.COMPLETE)
        // Name the lookup implies.
        assertNull(decode(encoded, rule.copy(method = "pair")))
        // Owner the lookup implies: Target does not declare an inherited
        // Base method under a Base owner rule, and vice versa below.
        val inherited = Base::class.java.getDeclaredMethod("inherited", Int::class.javaPrimitiveType)
        val inheritedRule = rule.copy(method = "inherited")
        assertTrue(decode(MethodCache.encode(key, listOf(inherited),
            CandidateCompleteness.COMPLETE), inheritedRule) is MethodCache.Entry.Hit)
        assertNull(decode(MethodCache.encode(key, listOf(workInt),
            CandidateCompleteness.COMPLETE), rule.copy(owner = Base::class.java.name)))
        // Compiled matcher (parameter signature).
        assertNull(decode(encoded, rule.copy(parameters = "Ljava/lang/String;")))
        // Action must still fit at prepare time.
        assertNull(decode(encoded, rule.copy(action = Action.TRUE, returnType = "")))
        // Target kind must match.
        assertNull(decode(encoded, rule.copy(targetKind = TargetKind.CONSTRUCTOR,
            action = Action.BEFORE, value = "{}")))
        // Invalid rule definition.
        assertNull(decode(encoded, rule.copy(name = "")))
    }

    @Test fun cardinalityOrderAndCompletenessAreEnforced() {
        // UNIQUE cannot hold two methods.
        assertNull(decode(MethodCache.encode(key, listOf(workInt, workString),
            CandidateCompleteness.COMPLETE)))
        // ALL holds both, but only in canonical descriptor order.
        val all = rule.copy(selection = Selection.ALL, parameters = "", matchParameters = false)
        val encodedAll = MethodCache.encode(key, listOf(workString, workInt),
            CandidateCompleteness.COMPLETE)
        val hit = decode(encodedAll, all) as MethodCache.Entry.Hit
        assertEquals(CandidateSelection.ordered(listOf(workInt, workString)), hit.methods)
        val reversed = tamper(encodedAll) { document ->
            val methods = document.getJSONArray("methods")
            document.put("methods", JSONArray().put(methods.getJSONObject(1)).put(methods.getJSONObject(0)))
        }
        assertNull(decode(reversed, all))
        // Truncated results only prove FIRST.
        val truncated = MethodCache.encode(key, listOf(workInt), CandidateCompleteness.TRUNCATED)
        assertNull(decode(truncated, rule))
        assertTrue(decode(truncated, rule.copy(selection = Selection.FIRST))
            is MethodCache.Entry.Hit)
        assertNull(decode(MethodCache.encode(key, listOf(workInt),
            CandidateCompleteness.PARTIAL), rule.copy(selection = Selection.FIRST)))
    }

    @Test fun negativeCacheRoundTripAndTamperRejection() {
        val now = 5_000_000L
        val encoded = MethodCache.encodeNegative(key, 2, now)
        val entry = decode(encoded, rule, now) as MethodCache.Entry.Negative
        assertEquals(2, entry.failures)
        assertEquals(now + DynamicCacheRules.negativeDelayMs(2), entry.retryAfterMs)
        assertTrue(DynamicCacheRules.negativeActive(entry.retryAfterMs, now))
        assertTrue(!DynamicCacheRules.negativeActive(entry.retryAfterMs, entry.retryAfterMs))
        // Backoff cannot be stretched by editing the file.
        assertNull(decode(tamper(encoded) {
            it.put("retryAfterMs", it.getLong("retryAfterMs") + 86_400_000L)
        }, rule, now))
        // Nor written from the future.
        assertNull(decode(MethodCache.encodeNegative(key, 1, now + 3_600_000L), rule, now))
        assertNull(decode(tamper(encoded) { it.put("failures", 0) }, rule, now))
    }

    @Test fun cacheKeyMaterialBindsSchemaModuleAndRule() {
        val material = cacheKeyMaterial("example.target", "apk1", "module1", rule)
        assertTrue(material.contains("schema=${DynamicCacheRules.SCHEMA}"))
        assertTrue(material.contains("module=module1"))
        assertNotEquals(material, cacheKeyMaterial("example.target", "apk1", "module2", rule))
        assertNotEquals(material, cacheKeyMaterial("example.target", "apk2", "module1", rule))
        assertNotEquals(material, cacheKeyMaterial("example.target", "apk1", "module1",
            rule.copy(method = "flag")))
    }
}
