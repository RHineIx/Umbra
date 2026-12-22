package com.umbra.hooks.studio

import org.junit.Assert.*
import org.junit.Test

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

    @Test fun catalogSubmitPointsToTelegramBot() {
        assertEquals("https://t.me/UmbraConfigsBot", CatalogSubmit.URL)
    }
}
