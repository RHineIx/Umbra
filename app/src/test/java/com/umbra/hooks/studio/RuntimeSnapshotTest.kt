package com.umbra.hooks.studio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RuntimeSnapshotTest {
    private fun config(name: String, selected: Boolean) = HookConfig(
        name = name, packages = "example.target", selected = selected,
        rules = listOf(HookRule(name = "Skip work", owner = "example.target.Work", method = "run")),
    )

    @Test fun transmitsOnlyEnabledConfigurations() {
        val active = config("Active", true)
        val saved = config("Saved", false)
        val document = RuntimeSnapshot.encode(listOf(active, saved))
        val restored = RuntimeSnapshot.decode(document)
        assertEquals(1, restored.size)
        assertEquals(active.id, restored.single().id)
        assertEquals(active.rules, restored.single().rules)
        assertTrue(restored.single().selected)
        assertFalse(document.contains("Saved"))
    }

    @Test fun emptyOrInvalidRuntimeDocumentDoesNotEnableRules() {
        assertTrue(RuntimeSnapshot.decode(null).isEmpty())
        assertTrue(RuntimeSnapshot.decode("").isEmpty())
        try {
            RuntimeSnapshot.decode("""{"schemaVersion":2,"configs":[]}""")
            throw AssertionError("Unsupported schema was accepted")
        } catch (_: IllegalArgumentException) {
            // Reject unknown formats before any hook is installed.
        }
    }

    @Test fun disablingOverLimitPushesEmptySnapshotInsteadOfRefusing() {
        // 65 enabled configurations exceed the 64 limit.
        val many = (1..65).map { config("Config $it", true) }
        try {
            RuntimeSnapshot.encode(many)
            throw AssertionError("Over-limit snapshot was encoded")
        } catch (_: IllegalArgumentException) { }
        assertTrue(RuntimeSnapshot.decode(RuntimeSnapshot.encodeOrEmpty(many)).isEmpty())

        // 513 enabled rules exceed the 512 limit.
        val rule = HookRule(name = "Skip work", owner = "example.target.Work", method = "run")
        val heavy = HookConfig(name = "Heavy", packages = "example.target",
            selected = true, rules = List(513) { rule })
        assertTrue(RuntimeSnapshot.decode(RuntimeSnapshot.encodeOrEmpty(listOf(heavy))).isEmpty())

        // Over 256 KB of enabled configuration.
        val bulky = config("x".repeat(300 * 1024), true)
        assertTrue(RuntimeSnapshot.decode(RuntimeSnapshot.encodeOrEmpty(listOf(bulky))).isEmpty())

        // A set within limits is encoded unchanged, never emptied.
        val fine = listOf(config("Active", true), config("Saved", false))
        assertEquals(RuntimeSnapshot.encode(fine), RuntimeSnapshot.encodeOrEmpty(fine))
        assertTrue(RuntimeSnapshot.decode(RuntimeSnapshot.empty()).isEmpty())
    }

    @Test fun deeplyNestedRuntimeDocumentIsRejected() {
        val deep = "{\"a\":".repeat(100) + "1" + "}".repeat(100)
        try {
            RuntimeSnapshot.decode(deep)
            throw AssertionError("Deeply nested runtime document was accepted")
        } catch (_: IllegalArgumentException) { }
    }
}
