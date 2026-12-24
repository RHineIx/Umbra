package com.umbra.hooks.update

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckPolicyTest {
    @Test fun noFailureRecordNeverThrottles() {
        assertFalse(UpdateCheckPolicy.failureThrottled(now = 1_000_000L, lastFailureAt = 0L))
    }

    @Test fun failureThrottlesOnlyBriefly() {
        val failedAt = 1_000_000L
        assertTrue(UpdateCheckPolicy.failureThrottled(failedAt, failedAt))
        assertTrue(UpdateCheckPolicy.failureThrottled(
            failedAt + UpdateCheckPolicy.FAILURE_THROTTLE_MS - 1, failedAt))
        assertFalse(UpdateCheckPolicy.failureThrottled(
            failedAt + UpdateCheckPolicy.FAILURE_THROTTLE_MS, failedAt))
        assertFalse(UpdateCheckPolicy.failureThrottled(failedAt + 60_000L, failedAt))
    }

    @Test fun clockMovingBackwardsDoesNotThrottleForever() {
        assertFalse(UpdateCheckPolicy.failureThrottled(now = 500L, lastFailureAt = 1_000_000L))
    }
}
