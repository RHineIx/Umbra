package com.umbra.hooks.update

import org.junit.Assert.*
import org.junit.Test

class UpdateDigestTest {
    private val digest = "0123456789abcdef".repeat(4)
    private val otherDigest = "fedcba9876543210".repeat(4)
    private val tag = "v3.8.3"
    private val url = "https://github.com/RHineIx/Umbra/releases/download/$tag/Umbra-$tag-app-release.apk"

    @Test fun parsesOnlyGitHubDigestFormat() {
        assertEquals(digest, UpdateRules.parseDigest("sha256:$digest"))
        assertNull(UpdateRules.parseDigest(null))
        assertNull(UpdateRules.parseDigest(""))
        assertNull(UpdateRules.parseDigest(digest))
        assertNull(UpdateRules.parseDigest("sha512:$digest"))
        assertNull(UpdateRules.parseDigest("SHA256:$digest"))
        assertNull(UpdateRules.parseDigest("sha256:${digest.uppercase()}"))
        assertNull(UpdateRules.parseDigest("sha256:${digest.dropLast(1)}"))
        assertNull(UpdateRules.parseDigest("sha256:${digest}0"))
        assertNull(UpdateRules.parseDigest("sha256: $digest"))
        assertNull(UpdateRules.parseDigest(" sha256:$digest"))
    }

    @Test fun storedDigestMustBeBareLowercaseHex() {
        assertEquals(digest, UpdateRules.validDigest(digest))
        assertNull(UpdateRules.validDigest(null))
        assertNull(UpdateRules.validDigest("sha256:$digest"))
        assertNull(UpdateRules.validDigest(digest.uppercase()))
        assertNull(UpdateRules.validDigest(digest.dropLast(2)))
        assertNull(UpdateRules.validDigest("g".repeat(64)))
    }

    @Test fun digestComparisonRejectsMissingOrDifferent() {
        assertTrue(UpdateRules.digestEquals(digest, digest))
        assertFalse(UpdateRules.digestEquals(digest, otherDigest))
        assertFalse(UpdateRules.digestEquals(digest, null))
        assertFalse(UpdateRules.digestEquals(null, digest))
        assertFalse(UpdateRules.digestEquals(null, null))
        assertFalse(UpdateRules.digestEquals(digest, digest.dropLast(1)))
    }

    @Test fun selectsOnlySingleVerifiedAsset() {
        assertEquals(url to digest, UpdateRules.selectVerified(listOf(url to digest)))
        assertEquals(url to digest,
            UpdateRules.selectVerified(listOf(url to digest, url to digest)))
        assertNull(UpdateRules.selectVerified(emptyList()))
        assertNull(UpdateRules.selectVerified(listOf(url to null)))
        assertNull(UpdateRules.selectVerified(listOf(url to "not-a-digest")))
        // A conflicting or unverifiable duplicate rejects the whole release.
        assertNull(UpdateRules.selectVerified(listOf(url to digest, url to otherDigest)))
        assertNull(UpdateRules.selectVerified(listOf(url to digest, url to null)))
        assertNull(UpdateRules.selectVerified(listOf(url to digest, "$url.bak" to digest)))
    }

    @Test fun updateIsActionableOnlyWithUrlAndDigest() {
        val update = AppUpdate(tag, url, digest)
        assertEquals(update, UpdateRules.verified(update))
        assertNull(UpdateRules.verified(AppUpdate(tag, url, null)))
        assertNull(UpdateRules.verified(AppUpdate(tag, url, "sha256:$digest")))
        assertNull(UpdateRules.verified(AppUpdate(tag, null, digest)))
        assertNull(UpdateRules.verified(AppUpdate(tag, "https://example.com/x.apk", digest)))
        assertNull(UpdateRules.verified(AppUpdate("v3.8.3-rc.1", url, digest)))
    }

    @Test fun signerSetsMustMatchExactly() {
        assertTrue(UpdateRules.signersMatch(setOf(digest), setOf(digest)))
        assertTrue(UpdateRules.signersMatch(setOf(digest, otherDigest), setOf(otherDigest, digest)))
        assertFalse(UpdateRules.signersMatch(setOf(digest), setOf(otherDigest)))
        assertFalse(UpdateRules.signersMatch(setOf(digest), setOf(digest, otherDigest)))
        assertFalse(UpdateRules.signersMatch(setOf(digest, otherDigest), setOf(digest)))
        assertFalse(UpdateRules.signersMatch(emptySet(), emptySet()))
        assertFalse(UpdateRules.signersMatch(setOf(digest), emptySet()))
        assertFalse(UpdateRules.signersMatch(emptySet(), setOf(digest)))
    }

    @Test fun verdictAcceptsOnlyVerifiedDownload() {
        val accept = UpdateRules.DownloadVerdict.ACCEPT
        val redownload = UpdateRules.DownloadVerdict.REDOWNLOAD
        val reject = UpdateRules.DownloadVerdict.REJECT
        assertEquals(accept, UpdateRules.verdict(digest, digest, true, true))
        // Signer unreadable: only tolerable where it is not required.
        assertEquals(accept, UpdateRules.verdict(digest, digest, null, false))
        assertEquals(reject, UpdateRules.verdict(digest, digest, null, true))
        assertEquals(reject, UpdateRules.verdict(digest, digest, false, true))
        assertEquals(reject, UpdateRules.verdict(digest, digest, false, false))
        // Wrong or unreadable bytes may be fixed by a fresh copy.
        assertEquals(redownload, UpdateRules.verdict(digest, otherDigest, true, true))
        assertEquals(redownload, UpdateRules.verdict(digest, null, true, true))
        // No digest to verify against: never accept, never retry blindly.
        assertEquals(reject, UpdateRules.verdict(null, digest, true, true))
        assertEquals(reject, UpdateRules.verdict("sha256:$digest", digest, true, true))
        assertEquals(reject, UpdateRules.verdict(null, null, null, false))
    }
}
