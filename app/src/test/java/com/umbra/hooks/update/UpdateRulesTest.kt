package com.umbra.hooks.update

import org.junit.Assert.*
import org.junit.Test

class UpdateRulesTest {
    @Test fun acceptsOnlyOfficialReleaseAsset() {
        val tag = "v3.8.3"
        val name = "Umbra-v3.8.3-app-release.apk"
        val url = "https://github.com/RHineIx/Umbra/releases/download/$tag/$name"
        assertEquals(url, UpdateRules.downloadUrl(tag, name, url))
        assertNull(UpdateRules.downloadUrl(tag, "other.apk", url))
        assertNull(UpdateRules.downloadUrl(tag, name, url.replace("github.com", "example.com")))
        assertNull(UpdateRules.downloadUrl(tag, name, "$url?redirect=1"))
        assertNull(UpdateRules.downloadUrl("v3.8.2", name, url))
        assertNull(UpdateRules.downloadUrl("v3.8.3-rc.1", name, url))
    }

    @Test fun newerStableRelease() {
        val result = UpdateRules.available("3.8.2", "v3.8.3", false, false)
        assertEquals("v3.8.3", result?.tag)
        assertEquals("https://github.com/RHineIx/Umbra/releases/tag/v3.8.3", result?.url)
    }

    @Test fun changelogComparesInstalledToNewRelease() {
        val update = AppUpdate("v4.4.0")
        assertEquals("https://github.com/RHineIx/Umbra/compare/v4.3.0...v4.4.0",
            UpdateRules.changelogUrl("4.3.0", update))
        assertEquals("https://github.com/RHineIx/Umbra/compare/v4.3.0...v4.4.0",
            UpdateRules.changelogUrl("v4.3.0", update))
    }

    @Test fun changelogFallsBackToReleasePage() {
        val update = AppUpdate("v4.4.0")
        for (current in listOf("Unknown", "4.4.0", "4.5.0", "4.3.0-rc.1", "4.03.0", "4.3", "")) {
            assertEquals(update.url, UpdateRules.changelogUrl(current, update))
        }
        assertEquals("https://github.com/RHineIx/Umbra/releases/tag/v4.4.0-rc.1",
            UpdateRules.changelogUrl("4.3.0", AppUpdate("v4.4.0-rc.1")))
    }

    @Test fun numericVersionOrdering() {
        assertNotNull(UpdateRules.available("3.9.9", "v3.10.0", false, false))
        assertNotNull(UpdateRules.available("3.8.9", "v3.8.10", false, false))
        assertNotNull(UpdateRules.available("3.99.99", "v4.0.0", false, false))
    }

    @Test fun sameOrOlderDoesNotNotify() {
        assertNull(UpdateRules.available("3.8.2", "v3.8.2", false, false))
        assertNull(UpdateRules.available("3.8.2", "v3.8.1", false, false))
    }

    @Test fun ignoresDraftAndPrerelease() {
        assertNull(UpdateRules.available("3.8.2", "v3.8.3", true, false))
        assertNull(UpdateRules.available("3.8.2", "v3.8.3", false, true))
        assertNull(UpdateRules.available("3.8.2", "v3.8.3-rc.1", false, false))
    }

    @Test fun stableSupersedesInstalledPrerelease() {
        assertNotNull(UpdateRules.available("3.8.2-rc.1", "v3.8.2", false, false))
    }

    @Test fun malformedOrUnsafeTagsAreRejected() {
        for (tag in listOf("v3.8", "v3.08.3", "v3.8.3/../../", "v999999999999.8.3", "3.8.3", "v3.8.3?x=1")) {
            assertNull(UpdateRules.available("3.8.2", tag, false, false))
        }
        assertNull(UpdateRules.available("Unknown", "v3.8.3", false, false))
    }

    @Test fun downloadProgressPercent() {
        assertEquals(0, UpdateRules.progressPercent(0, 100))
        assertEquals(42, UpdateRules.progressPercent(42, 100))
        assertEquals(100, UpdateRules.progressPercent(150, 100))
        assertNull(UpdateRules.progressPercent(10, 0))
        assertNull(UpdateRules.progressPercent(10, -1))
    }
}
