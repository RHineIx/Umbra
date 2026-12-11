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
}
