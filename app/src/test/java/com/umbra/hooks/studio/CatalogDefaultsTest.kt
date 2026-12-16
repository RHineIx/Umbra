package com.umbra.hooks.studio

import org.junit.Assert.*
import org.junit.Test
import java.net.URLDecoder

class CatalogDefaultsTest {

    @Test fun seedsOnlyWhenNoSourcesAndNotDismissed() {
        assertTrue(DefaultCatalog.shouldSeed(emptyList(), dismissed = false))
        assertFalse(DefaultCatalog.shouldSeed(emptyList(), dismissed = true))
        assertFalse(DefaultCatalog.shouldSeed(listOf("https://example.com/catalog.json"), dismissed = false))
        assertFalse(DefaultCatalog.shouldSeed(listOf(DefaultCatalog.URL), dismissed = false))
    }

    @Test fun recognisesManuallyAddedDefaultUrl() {
        assertTrue(DefaultCatalog.isDefault(DefaultCatalog.URL))
        assertTrue(DefaultCatalog.isDefault(DefaultCatalog.URL + "/"))
        assertTrue(DefaultCatalog.isDefault("  " + DefaultCatalog.URL.uppercase() + "  "))
        assertFalse(DefaultCatalog.isDefault("https://example.com/catalog.json"))
        assertFalse(DefaultCatalog.isDefault(DefaultCatalog.URL + ".bak"))
    }

    @Test fun submitLinkCarriesEncodedConfigAndMetadata() {
        val json = """{"format":"umbra.hooks","name":"A B+C"}"""
        val url = SubmitLink.build(json, author = "Rhine", testedAppVersion = "1.0",
            description = "Unlocks Pro")!!
        assertTrue(url.startsWith(SubmitLink.PAGE + "?config="))
        val params = url.substringAfter('?').split('&').associate {
            it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8")
        }
        assertEquals(json, params["config"])
        assertEquals("Rhine", params["author"])
        assertEquals("1.0", params["tested"])
        assertEquals("Unlocks Pro", params["description"])
    }

    @Test fun submitLinkOmitsBlankMetadata() {
        val url = SubmitLink.build("{}", author = " ", testedAppVersion = null, description = "")!!
        assertFalse(url.contains("author="))
        assertFalse(url.contains("tested="))
        assertFalse(url.contains("description="))
    }

    @Test fun submitLinkRejectsOversizedConfig() {
        val big = "{\"rules\":\"" + "x".repeat(SubmitLink.MAX_URL_LENGTH) + "\"}"
        assertNull(SubmitLink.build(big))
        // A config that encodes to just under the limit still links.
        val small = "{\"name\":\"" + "y".repeat(100) + "\"}"
        val url = SubmitLink.build(small)!!
        assertTrue(url.length <= SubmitLink.MAX_URL_LENGTH)
    }
}
