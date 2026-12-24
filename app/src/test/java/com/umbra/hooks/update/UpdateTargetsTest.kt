package com.umbra.hooks.update

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateTargetsTest {
    @Test fun grafikaAlwaysEligible() {
        assertTrue(UpdateTargets.eligible(UpdateTargets.GRAFIKA, hasEnabledCustomHook = false))
        assertTrue(UpdateTargets.eligible(UpdateTargets.GRAFIKA, hasEnabledCustomHook = true))
    }

    @Test fun customHookAppsEligibleOnlyWhenEnabled() {
        assertTrue(UpdateTargets.eligible("com.example.app", hasEnabledCustomHook = true))
        assertFalse(UpdateTargets.eligible("com.example.app", hasEnabledCustomHook = false))
    }

    @Test fun keyboardAndCheckoutAlwaysExcluded() {
        assertFalse(UpdateTargets.eligible(
            "com.google.android.inputmethod.latin", hasEnabledCustomHook = true))
        assertFalse(UpdateTargets.eligible("com.android.vending", hasEnabledCustomHook = true))
    }
}
