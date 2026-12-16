package com.umbra.hooks.ui

import com.umbra.hooks.studio.ConfigStatus
import com.umbra.hooks.studio.DraftDebouncer
import com.umbra.hooks.studio.configStatus
import com.umbra.hooks.studio.isSnapshotSynced
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class StudioUiLogicTest {

    // Checking flicker: a resume with the same service and a known scope
    // refreshes in the background without flashing "Checking scope…".
    @Test fun resumeWithKnownScopeDoesNotShowChecking() {
        assertFalse(scopeCheckingOnConnect(serviceChanged = false, knownPackages = setOf("a.b")))
        assertFalse(scopeCheckingOnConnect(serviceChanged = false, knownPackages = emptySet()))
    }

    @Test fun newServiceOrUnknownScopeShowsChecking() {
        assertTrue(scopeCheckingOnConnect(serviceChanged = true, knownPackages = setOf("a.b")))
        assertTrue(scopeCheckingOnConnect(serviceChanged = true, knownPackages = null))
        assertTrue(scopeCheckingOnConnect(serviceChanged = false, knownPackages = null))
    }

    // Honest synced: only a confirmed applied snapshot equal to a
    // successfully encoded desired snapshot counts.
    @Test fun syncedRequiresConfirmedEqualSnapshots() {
        assertTrue(isSnapshotSynced(applied = "doc", desired = "doc"))
        assertFalse(isSnapshotSynced(applied = "old", desired = "doc"))
        assertFalse(isSnapshotSynced(applied = null, desired = "doc"))
        // Encode failed (over runtime limits) and nothing was ever
        // confirmed: two nulls must not read as synced.
        assertFalse(isSnapshotSynced(applied = null, desired = null))
        assertFalse(isSnapshotSynced(applied = "doc", desired = null))
    }

    @Test fun configStatusPriorities() {
        fun status(
            pending: Boolean = false, connected: Boolean = true, selected: Boolean = true,
            inScope: Boolean = true, synced: Boolean = false, syncFailed: Boolean = false,
            busy: Boolean = false,
        ) = configStatus(pending, connected, selected, inScope, synced, syncFailed, busy)

        assertEquals(ConfigStatus.WAITING, status(pending = true, synced = true))
        assertEquals(ConfigStatus.OFFLINE, status(connected = false, synced = true))
        assertEquals(ConfigStatus.SYNCED, status(synced = true))
        assertEquals(ConfigStatus.OUT_OF_SCOPE, status(inScope = false, synced = true))
        assertEquals(ConfigStatus.SYNC_FAILED, status(syncFailed = true, busy = true))
        assertEquals(ConfigStatus.SYNCING, status(busy = true))
        assertEquals(ConfigStatus.NOT_SYNCED, status())
        assertEquals(ConfigStatus.OFF_IN_SCOPE, status(selected = false))
        assertEquals(ConfigStatus.OFF_NEEDS_SCOPE, status(selected = false, inScope = false))
    }

    @Test fun debouncerCommitsOnlyLatestValueAfterPause() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val commits = CopyOnWriteArrayList<Pair<String, String>>()
            val latch = CountDownLatch(1)
            val debouncer = DraftDebouncer(scope, delayMs = 60) { name, packages ->
                commits += name to packages
                latch.countDown()
            }
            debouncer.schedule("a", "pkg")
            debouncer.schedule("ab", "pkg")
            debouncer.schedule("abc", "pkg.other")
            assertTrue(commits.isEmpty())
            assertTrue(latch.await(5, TimeUnit.SECONDS))
            Thread.sleep(150)
            assertEquals(listOf("abc" to "pkg.other"), commits.toList())
        } finally {
            scope.cancel()
        }
    }

    @Test fun debouncerFlushCommitsImmediatelyAndOnlyOnce() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val commits = CopyOnWriteArrayList<Pair<String, String>>()
            val debouncer = DraftDebouncer(scope, delayMs = 10_000) { name, packages ->
                commits += name to packages
            }
            debouncer.flush()
            assertTrue(commits.isEmpty())
            debouncer.schedule("name", "pkg")
            debouncer.flush()
            debouncer.flush()
            assertEquals(listOf("name" to "pkg"), commits.toList())
            // Explicit flush carries the on-screen values even if no
            // schedule ran yet (e.g. picker selection, Back press).
            debouncer.flush("name2", "pkg2")
            assertEquals(listOf("name" to "pkg", "name2" to "pkg2"), commits.toList())
            debouncer.schedule("typed", "pkg")
            debouncer.cancel()
            debouncer.flush()
            assertEquals(2, commits.size)
        } finally {
            scope.cancel()
        }
    }
}
