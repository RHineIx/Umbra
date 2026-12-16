package com.umbra.hooks.studio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JsonGuardTest {
    private fun nested(depth: Int): String =
        "{\"a\":".repeat(depth) + "1" + "}".repeat(depth)

    @Test fun depthAtLimitParsesAndBeyondIsRejectedCleanly() {
        assertNotNull(JsonGuard.parseObjectOrNull(nested(JsonGuard.MAX_DEPTH)))
        assertNull(JsonGuard.parseObjectOrNull(nested(JsonGuard.MAX_DEPTH + 1)))
        try {
            JsonGuard.parseObject(nested(500))
            throw AssertionError("Deeply nested JSON was accepted")
        } catch (error: IllegalArgumentException) {
            assertTrue(error.message.orEmpty().contains("nested too deeply"))
        }
    }

    @Test fun bracketsInsideStringsDoNotCount() {
        val text = """{"a":"[[[[{{{{","b":"quote \" ]]]]" }"""
        assertEquals("[[[[{{{{", JsonGuard.parseObject(text).getString("a"))
    }

    @Test fun deepRuleFragmentsAreProblemsNotCrashes() {
        val deepCondition = HookRule(name = "x", owner = "example.Work", method = "run",
            condition = nested(100))
        assertTrue(deepCondition.problem() != null)
        val deepArguments = HookRule(name = "x", owner = "example.Work", method = "run",
            action = Action.BEFORE, value = nested(100))
        assertTrue(deepArguments.problem() != null)
        val deepAfter = HookRule(name = "x", owner = "example.Work", method = "run",
            action = Action.AFTER, value = "[".repeat(100) + "]".repeat(100))
        assertTrue(deepAfter.problem() != null)
    }
}
