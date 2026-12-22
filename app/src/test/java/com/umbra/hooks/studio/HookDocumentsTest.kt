package com.umbra.hooks.studio

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HookDocumentsTest {
    private val config = HookConfig(
        name = "Pinterest Ad Block",
        packages = "com.pinterest",
        mainProcessOnly = true,
        rules = listOf(
            HookRule(
                name = "Meta banner load",
                owner = "Lcom/facebook/ads/AdView;",
                method = "loadAd",
                parameters = "",
                matchParameters = true,
                returnType = "V",
                flags = setOf("public"),
                action = Action.SKIP,
                count = "0",
            ),
            HookRule(
                name = "Empty text",
                owner = "com.example.Ads",
                method = "label",
                returnType = "java.lang.String",
                action = Action.TEXT,
                value = "",
                enabled = false,
            ),
        ),
    )

    @Test
    fun `export omits default and empty fields`() {
        val rule = config.json().getJSONArray("rules").getJSONObject(0)
        for (field in listOf(
            "lookup", "needle", "parameters", "consecutive", "selection",
            "index", "action", "value", "opcodes", "enabled", "targetKind",
            "condition", "trace", "group", "maxClasses", "maxPerClass",
            "maxTotal", "excludeLibraryClasses", "anchorMethod",
            "firstClassOnly", "fallbackOwner", "namePatterns",
            "parameterClass", "excludeOwnerContains", "deferUntilAppInit",
        )) assertFalse("$field should be omitted", rule.has(field))
        // Meaningful values stay, including count 0.
        assertEquals("0", rule.getString("count"))
        assertTrue(rule.getBoolean("matchParameters"))
        assertTrue(config.json().getBoolean("mainProcessOnly"))
        // Empty Return-text value is meaningful and kept.
        val text = config.json().getJSONArray("rules").getJSONObject(1)
        assertEquals("", text.getString("value"))
        assertFalse(text.getBoolean("enabled"))
    }

    @Test
    fun `compact export round-trips through import`() {
        val parsed = HookConfig.parse(JSONObject(config.json().toString()))
        assertEquals(config.name, parsed.name)
        assertEquals(config.targets(), parsed.targets())
        assertEquals(config.mainProcessOnly, parsed.mainProcessOnly)
        assertEquals(config.rules, parsed.rules)
    }

    @Test
    fun `full document from older exports still imports`() {
        val full = JSONObject(
            """
            {"format":"umbra.hooks","schemaVersion":1,"name":"Old",
             "packages":["com.example"],"mainProcessOnly":false,
             "rules":[{"name":"R","lookup":"EXACT","owner":"com.example.A",
               "method":"m","needle":"","parameters":"","matchParameters":false,
               "consecutive":false,"returnType":"V","flags":[],
               "selection":"UNIQUE","index":"","action":"SKIP","value":"",
               "count":"","opcodes":"","enabled":true,"targetKind":"METHOD",
               "condition":"","trace":false,"group":"","maxClasses":"",
               "maxPerClass":"","maxTotal":"","excludeLibraryClasses":true,
               "anchorMethod":"","firstClassOnly":false,"fallbackOwner":"",
               "namePatterns":"","parameterClass":"","excludeOwnerContains":"",
               "deferUntilAppInit":false}]}
            """.trimIndent()
        )
        val parsed = HookConfig.parse(full)
        assertEquals(HookRule(name = "R", owner = "com.example.A", method = "m", returnType = "V"), parsed.rules.single())
        assertFalse(parsed.mainProcessOnly)
    }
}
