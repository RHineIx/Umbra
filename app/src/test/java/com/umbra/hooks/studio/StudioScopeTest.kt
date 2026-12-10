package com.umbra.hooks.studio

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class StudioScopeTest {
    @Test fun existingGrantNeedsNoNotification() = runBlocking {
        val existing = setOf("app.one", "app.two")
        assertEquals(existing, ensureScope(listOf("app.one"), { existing }) { error("unexpected request") })
    }

    @Test fun requestsOnlyMissingAppsAndChecksFinalGrant() = runBlocking {
        var scope = setOf("app.one")
        val result = ensureScope(listOf("app.one", "app.two", "app.two"), { scope }) { missing ->
            assertEquals(listOf("app.two"), missing)
            scope = scope + missing
        }
        assertEquals(setOf("app.one", "app.two"), result)
    }

    @Test fun partialApprovalDoesNotAuthorizeActivation() {
        assertThrows(IllegalStateException::class.java) {
            runBlocking { ensureScope(listOf("app.one", "app.two"), { setOf("app.one") }) { } }
        }
    }

    @Test fun denialLeavesRequestRetryable() = runBlocking {
        val targets = listOf("app.one")
        var scope = emptySet<String>()
        assertThrows(IllegalStateException::class.java) {
            runBlocking { ensureScope(targets, { scope }) { error("Denied") } }
        }
        assertEquals(targets.toSet(), ensureScope(targets, { scope }) { scope = it.toSet() })
    }
}
