package com.umbra.hooks.studio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomHookEngineTest {
    class Target {
        fun work(value: Int): String = value.toString()
        fun work(value: String): String = value
        fun pair(left: Int, right: String): String = "$left$right"
        fun flag(): Boolean = true
        fun nothing() {}
    }

    private val engine = CustomHookEngine()

    @Test fun exactSignatureFiltersOverloads() {
        val rule = HookRule(name = "Integer overload", owner = Target::class.java.name, method = "work",
            returnType = "Ljava/lang/String;", parameters = "I", matchParameters = true,
            flags = setOf("public"))
        val overloads = Target::class.java.declaredMethods.filter { it.name == "work" }
        assertEquals(1, overloads.count { engine.matches(rule, it) })
        assertTrue(engine.matches(rule, overloads.single { it.parameterTypes.single() == Int::class.javaPrimitiveType }))
        assertFalse(engine.matches(rule.copy(returnType = "V"), overloads.first()))
    }

    @Test fun consecutiveParametersAndSelectionStayBounded() {
        val method = Target::class.java.getDeclaredMethod("pair", Int::class.javaPrimitiveType, String::class.java)
        val rule = HookRule(name = "Pair", owner = Target::class.java.name, method = "pair",
            parameters = "Ljava/lang/String;", matchParameters = true, consecutive = true)
        assertTrue(engine.matches(rule, method))
        assertFalse(engine.matches(rule.copy(consecutive = false), method))
        assertEquals(listOf(method), engine.select(rule.copy(selection = Selection.UNIQUE), listOf(method)))
        assertTrue(engine.select(rule.copy(selection = Selection.UNIQUE), listOf(method, method)).isEmpty())
        assertEquals(listOf(method), engine.select(rule.copy(selection = Selection.INDEX, index = "1"), listOf(method, method)))
    }

    @Test fun actionsRespectReturnTypesAndArgumentRanges() {
        val flag = Target::class.java.getDeclaredMethod("flag")
        val nothing = Target::class.java.getDeclaredMethod("nothing")
        val pair = Target::class.java.getDeclaredMethod("pair", Int::class.javaPrimitiveType, String::class.java)
        assertEquals(false, engine.prepare(HookRule(action = Action.FALSE), flag))
        assertEquals(null, engine.prepare(HookRule(action = Action.SKIP), nothing))
        try {
            engine.prepare(HookRule(action = Action.NULL), flag)
            throw AssertionError("Null was accepted for a primitive return")
        } catch (_: IllegalArgumentException) { }
        assertEquals(listOf(5, "new"), engine.changeArguments(arrayOf(1, "old"), pair, """{"0":5,"1":"new"}""").toList())
        try {
            engine.changeArguments(arrayOf(1, "old"), pair, """{"0":1.5}""")
            throw AssertionError("Fractional value was accepted for an integer")
        } catch (_: IllegalArgumentException) { }
    }
}
