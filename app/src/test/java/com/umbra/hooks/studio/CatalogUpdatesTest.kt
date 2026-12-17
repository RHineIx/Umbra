package com.umbra.hooks.studio

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CatalogUpdatesTest {

    private fun catalog(entries: String) = Catalog.read(
        "https://example.com/catalog.json",
        JSONObject("""{"schemaVersion":1,"provider":{"name":"Test"},"configs":[$entries]}"""))

    private fun entry(version: String, extra: String = "") = """
        {"name":"Showly Pro","versionName":"$version",
         "apps":[{"packageName":"com.michaldrabik.showly2"}],
         "downloadUrl":"configs/showly-pro.json"$extra}
    """.trimIndent()

    private fun tracked(version: String, entryUrl: String =
        "https://example.com/configs/showly-pro.json") = HookConfig(
        name = "Showly Pro", packages = "com.michaldrabik.showly2",
        origin = ConfigOrigin("https://example.com/catalog.json", entryUrl,
            "Showly Pro", version))

    @Test fun readsOptionalCatalogMetadata() {
        val parsed = catalog(entry("1.1",
            ""","author":" RHineIx ","description":"Unlocks premium.","testedAppVersion":"3.73.0""""))
            .entries.single()
        assertEquals("RHineIx", parsed.author)
        assertEquals("Unlocks premium.", parsed.description)
        assertEquals("3.73.0", parsed.testedAppVersion)
    }

    @Test fun missingOrMistypedMetadataReadsAsAbsent() {
        val bare = catalog(entry("1.0")).entries.single()
        assertEquals("", bare.author)
        assertEquals("", bare.description)
        assertEquals("", bare.testedAppVersion)

        val mistyped = catalog(entry("1.0",
            ""","author":42,"description":null,"testedAppVersion":["3.73.0"]"""))
            .entries.single()
        assertEquals("", mistyped.author)
        assertEquals("", mistyped.description)
        assertEquals("", mistyped.testedAppVersion)
    }

    @Test fun metadataIsCapped() {
        val parsed = catalog(entry("1.0",
            ""","description":"${"x".repeat(5000)}"""")).entries.single()
        assertEquals(1000, parsed.description.length)
    }

    @Test fun comparesDottedVersions() {
        assertTrue(compareConfigVersions("1.1", "1.0") > 0)
        assertTrue(compareConfigVersions("1.0", "1.1") < 0)
        assertTrue(compareConfigVersions("2.0", "1.9.9") > 0)
        assertTrue(compareConfigVersions("1.0.1", "1.0") > 0)
        assertTrue(compareConfigVersions("1.10", "1.9") > 0)
        assertEquals(0, compareConfigVersions("1.0", "1.0.0"))
        assertEquals(0, compareConfigVersions(" 1.2 ", "1.2"))
        assertTrue(compareConfigVersions("1.0", "1.0-beta") > 0)
        assertTrue(compareConfigVersions("1.0-beta2", "1.0-beta1") > 0)
    }

    @Test fun findsNewerCatalogVersionForTrackedConfig() {
        val config = tracked("1.0")
        val updates = findConfigUpdates(listOf(config), listOf(catalog(entry("1.1"))))
        assertEquals("1.1", updates[config.id]?.entry?.version)
        assertEquals("https://example.com/catalog.json", updates[config.id]?.catalogUrl)
    }

    @Test fun sameOrOlderCatalogVersionIsNotAnUpdate() {
        assertTrue(findConfigUpdates(listOf(tracked("1.1")),
            listOf(catalog(entry("1.1")))).isEmpty())
        assertTrue(findConfigUpdates(listOf(tracked("1.2")),
            listOf(catalog(entry("1.1")))).isEmpty())
    }

    @Test fun manualConfigsAreNeverChecked() {
        val manual = HookConfig(name = "Showly Pro",
            packages = "com.michaldrabik.showly2")
        assertTrue(findConfigUpdates(listOf(manual),
            listOf(catalog(entry("9.9")))).isEmpty())
    }

    @Test fun matchesByNameAndPackagesWhenDownloadMoved() {
        val config = tracked("1.0",
            entryUrl = "https://example.com/old/showly-pro.json")
        val updates = findConfigUpdates(listOf(config), listOf(catalog(entry("1.1"))))
        assertEquals("1.1", updates[config.id]?.entry?.version)
    }

    @Test fun unknownCatalogOrEntryProducesNoUpdate() {
        val otherCatalog = Catalog.read("https://other.example/catalog.json",
            JSONObject("""{"schemaVersion":1,"provider":{"name":"Other"},"configs":[${entry("9.9")}]}"""))
        assertTrue(findConfigUpdates(listOf(tracked("1.0")), listOf(otherCatalog)).isEmpty())
        assertTrue(findConfigUpdates(listOf(tracked("1.0")), emptyList()).isEmpty())
    }

    @Test fun originRoundTripsAndDamagedOriginDrops() {
        val origin = ConfigOrigin("https://example.com/catalog.json",
            "https://example.com/configs/showly-pro.json", "Showly Pro", "1.0",
            author = "RHineIx", testedAppVersion = "3.73.0")
        assertEquals(origin, ConfigOrigin.from(origin.json()))
        assertNull(ConfigOrigin.from(null))
        assertNull(ConfigOrigin.from(JSONObject("""{"catalogUrl":"http://x"}""")))
        assertNull(ConfigOrigin.from(JSONObject("""{"catalogUrl":1}""")))
    }

    @Test fun enrichesLegacyOriginFromSameCatalogVersionOnly() {
        val legacy = tracked("1.0")
        val same = enrichConfigOrigins(listOf(legacy), listOf(catalog(entry("1.0",
            ""","author":"RHineIx","testedAppVersion":"3.73.0" """)))).single()
        assertEquals("RHineIx", same.origin?.author)
        assertEquals("3.73.0", same.origin?.testedAppVersion)

        val newer = enrichConfigOrigins(listOf(legacy), listOf(catalog(entry("1.1",
            ""","author":"Someone Else","testedAppVersion":"4.0" """)))).single()
        assertEquals("", newer.origin?.author)
        assertEquals("", newer.origin?.testedAppVersion)
    }

    @Test fun originStaysOutOfExportedDocument() {
        val config = tracked("1.0").copy(rules = listOf(HookRule(
            name = "Rule", owner = "com.example.Foo", method = "bar",
            returnType = "boolean", action = Action.TRUE)))
        assertFalse(config.json().has("origin"))
        assertNull(HookConfig.parse(config.json()).origin)
    }
}
