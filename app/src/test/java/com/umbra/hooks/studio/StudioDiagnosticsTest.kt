package com.umbra.hooks.studio

import org.junit.Assert.*
import org.junit.Test

class StudioDiagnosticsTest {
    @Test fun disabledLoggingCreatesNoFirstUseCallback() {
        val log = StudioDiagnostics(false) { _, _ -> fail("Unexpected log event") }
        log.info("Installed")
        log.warning("Skipped")
        assertNull(log.firstUse("Example"))
    }

    @Test fun reportsFirstUseOncePerRuleInstallation() {
        val events = mutableListOf<String>()
        val log = StudioDiagnostics(true) { _, event -> events += event }
        val first = requireNotNull(log.firstUse("One"))
        repeat(10) { first() }
        requireNotNull(log.firstUse("Two"))()
        assertEquals(listOf("First use: One", "First use: Two"), events)
    }
}
