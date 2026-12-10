package com.umbra.hooks.studio

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DarkTunnelProfileTest {
    private fun document() = JSONObject(requireNotNull(javaClass.getResource("/dark-tunnel-1.0.26.json")).readText())

    @Test fun importsAllSixVerifiedSignaturesAndRoundTrips() {
        val config = HookConfig.importDocument(document())
        assertNull(config.problem())
        assertEquals(AdRule.entries.map { it.definition() }, config.rules)
        assertEquals(config.rules, HookConfig.parse(config.json()).rules)
        assertEquals(0, AdRule.selection(listOf(config)))
        assertEquals(63, AdRule.selection(listOf(config.copy(selected = true))))
    }

    @Test fun selectionTracksScopeAndExactSignature() {
        val config = HookConfig.importDocument(document()).copy(selected = true)
        val last = config.rules.last()
        val partial = config.copy(rules = listOf(last.copy(name = "Layout"), last, last.copy(method = "anotherMethod")))
        assertEquals(32, AdRule.selection(listOf(partial)))
        assertEquals(0, AdRule.selection(listOf(partial.copy(packages = "example.other"))))
        assertEquals(0, AdRule.selection(listOf(partial.copy(rules = listOf(last.copy(action = Action.TRUE))))))
    }

    @Test fun unknownMatcherConstraintsAreReported() {
        val doc = document()
        doc.getJSONObject("config").getJSONArray("methods").getJSONObject(0)
            .getJSONObject("matcher").put("extraConstraint", "value")
        assertThrows(IllegalArgumentException::class.java) { HookConfig.importDocument(doc) }
    }
}
