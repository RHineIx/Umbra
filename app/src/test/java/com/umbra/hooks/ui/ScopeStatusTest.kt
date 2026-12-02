package com.umbra.hooks.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class ScopeStatusTest {
    private val targets = setOf(ScopePackages.GBOARD, ScopePackages.GOOGLE_PLAY,
        ScopePackages.PYDROID, ScopePackages.GRAFIKA, ScopePackages.SHOWLY)

    @Test fun membershipIsIndependentForEveryTarget() {
        for (selected in targets) {
            for (target in targets) {
                assertEquals(if (target == selected) ScopeStatus.SCOPED else ScopeStatus.NOT_IN_SCOPE,
                    ScopeStatus.resolve(true, false, setOf(selected), target))
            }
        }
    }

    @Test fun emptyScopeIsNotAnError() {
        assertEquals(ScopeStatus.NOT_IN_SCOPE, ScopeStatus.resolve(true, false, emptySet(), ScopePackages.GBOARD))
    }

    @Test fun unavailableIsDifferentFromEmptyScope() {
        assertEquals(ScopeStatus.UNAVAILABLE, ScopeStatus.resolve(true, false, null, ScopePackages.GBOARD))
    }

    @Test fun pendingAndDisconnectedStatesDoNotTrustOldMembership() {
        assertEquals(ScopeStatus.CHECKING, ScopeStatus.resolve(true, true, targets, ScopePackages.GBOARD))
        assertEquals(ScopeStatus.MODULE_INACTIVE, ScopeStatus.resolve(false, true, targets, ScopePackages.GBOARD))
        assertEquals(ScopeStatus.MODULE_INACTIVE, ScopeStatus.resolve(false, false, targets, ScopePackages.GOOGLE_PLAY))
    }

    @Test fun removingAndRestoringScopeChangesOnlyMembership() {
        val target = ScopePackages.GBOARD
        assertEquals(ScopeStatus.SCOPED, ScopeStatus.resolve(true, false, targets, target))
        assertEquals(ScopeStatus.NOT_IN_SCOPE, ScopeStatus.resolve(true, false, targets - target, target))
        assertEquals(ScopeStatus.SCOPED, ScopeStatus.resolve(true, false, targets, target))
    }
}
