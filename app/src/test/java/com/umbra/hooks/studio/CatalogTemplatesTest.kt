package com.umbra.hooks.studio

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CatalogTemplatesTest {

    private fun catalog(entries: String) = Catalog.read(
        "https://example.com/catalog.json",
        JSONObject("""{"schemaVersion":1,"provider":{"name":"Test"},"configs":[$entries]}"""))

    private fun templateEntry(version: String) = """
        {"name":"Universal Ad Block","versionName":"$version","type":"template",
         "apps":[],"downloadUrl":"templates/universal-ad-block.json",
         "author":"RHineIx","description":"Blocks ads."}
    """.trimIndent()

    private fun configEntry(version: String) = """
        {"name":"Showly Pro","versionName":"$version",
         "apps":[{"packageName":"com.michaldrabik.showly2"}],
         "downloadUrl":"configs/showly-pro.json"}
    """.trimIndent()

    private fun fetchedTemplate() = HookConfig(
        name = "Universal Ad Block", packages = "com.example.targetapp",
        mainProcessOnly = true,
        rules = listOf(HookRule(name = "Block", owner = "com.example.Ads",
            method = "loadAd", returnType = "V", action = Action.SKIP)))

    @Test fun readsTemplateTypeAndDefaultsToConfiguration() {
        val entries = catalog(templateEntry("1.0") + "," + configEntry("1.0")).entries
        assertTrue(entries[0].template)
        assertTrue(entries[0].packages.isEmpty())
        assertFalse(entries[1].template)
    }

    @Test fun unknownOrMistypedTypeReadsAsConfiguration() {
        val entry = catalog("""
            {"name":"X","versionName":"1.0","type":42,"apps":[],
             "downloadUrl":"x.json"}
        """.trimIndent()).entries.single()
        assertFalse(entry.template)
        val other = catalog("""
            {"name":"X","versionName":"1.0","type":"bundle","apps":[],
             "downloadUrl":"x.json"}
        """.trimIndent()).entries.single()
        assertFalse(other.template)
    }

    @Test fun applyingCreatesNormalConfigForChosenTarget() {
        val entry = catalog(templateEntry("1.0")).entries.single()
        val item = appliedTemplate(fetchedTemplate(),
            "https://example.com/catalog.json", entry, " com.example.game ")
        assertEquals("Universal Ad Block", item.name)
        assertEquals(listOf("com.example.game"), item.targets())
        assertFalse(item.selected)
        assertTrue(item.mainProcessOnly)
        assertEquals(1, item.rules.size)
        assertTrue(item.origin!!.template)
        assertEquals("1.0", item.origin!!.version)
        assertNull(item.problem())
    }

    @Test fun duplicateTargetIsDetectedPerTemplate() {
        val entry = catalog(templateEntry("1.0")).entries.single()
        val applied = appliedTemplate(fetchedTemplate(),
            "https://example.com/catalog.json", entry, "com.example.game")
        assertTrue(isTemplateApplied(listOf(applied),
            "https://example.com/catalog.json", entry, "com.example.game"))
        assertFalse(isTemplateApplied(listOf(applied),
            "https://example.com/catalog.json", entry, "com.example.other"))
        assertEquals(1, templateInstances(listOf(applied),
            "https://example.com/catalog.json", entry).size)
    }

    @Test fun templateUpdateKeepsTargetNameAndEnabledState() {
        val entryV1 = catalog(templateEntry("1.0")).entries.single()
        val entryV2 = catalog(templateEntry("1.1")).entries.single()
        val item = appliedTemplate(fetchedTemplate(),
            "https://example.com/catalog.json", entryV1, "com.example.game")
            .copy(name = "My Ad Block", selected = true)
        val newer = fetchedTemplate().copy(rules = fetchedTemplate().rules +
            HookRule(name = "More", owner = "com.example.Ads", method = "showAd",
                returnType = "V", action = Action.SKIP))
        val updated = updatedConfig(item, newer,
            "https://example.com/catalog.json", entryV2)
        assertEquals(item.id, updated.id)
        assertEquals("My Ad Block", updated.name)
        assertEquals(listOf("com.example.game"), updated.targets())
        assertTrue(updated.selected)
        assertEquals(2, updated.rules.size)
        assertEquals("1.1", updated.origin!!.version)
        assertTrue(updated.origin!!.template)
    }

    @Test fun everyInstanceSeesTheTemplateUpdate() {
        val entryV1 = catalog(templateEntry("1.0")).entries.single()
        val one = appliedTemplate(fetchedTemplate(),
            "https://example.com/catalog.json", entryV1, "com.example.game")
        val two = appliedTemplate(fetchedTemplate(),
            "https://example.com/catalog.json", entryV1, "com.example.other")
        val updates = findConfigUpdates(listOf(one, two),
            listOf(catalog(templateEntry("1.1"))))
        assertEquals(setOf(one.id, two.id), updates.keys)
    }

    @Test fun templateOriginRoundTrips() {
        val entry = catalog(templateEntry("1.0")).entries.single()
        val origin = configOrigin("https://example.com/catalog.json", entry)
        assertEquals(origin, ConfigOrigin.from(origin.json()))
        assertTrue(ConfigOrigin.from(origin.json())!!.template)
    }

    @Test fun packageNameValidation() {
        assertTrue(isValidPackageName("com.example.game"))
        assertFalse(isValidPackageName("game"))
        assertFalse(isValidPackageName("com.example."))
        assertFalse(isValidPackageName(""))
    }
}
