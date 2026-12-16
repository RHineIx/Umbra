package com.umbra.hooks.studio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.json.JSONObject
import java.io.File

class CustomHookEngineTest {
    open class Base {
        companion object {
            @JvmField var inheritedFlag: Boolean = false
        }
        open fun inherited(value: Int): String = "base$value"
        open fun shadowed(value: Int): String = "base$value"
    }

    class Target : Base() {
        fun work(value: Int): String = value.toString()
        fun work(value: String): String = value
        fun pair(left: Int, right: String): String = "$left$right"
        fun flag(): Boolean = true
        fun nothing() {}
        override fun shadowed(value: Int): String = "target$value"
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
        // Canonical selection dedupes first: the same method twice is one candidate.
        assertEquals(listOf(method), engine.select(rule.copy(selection = Selection.UNIQUE), listOf(method, method)))
        val other = Target::class.java.getDeclaredMethod("flag")
        assertEquals(listOf(method), engine.select(rule.copy(selection = Selection.INDEX, index = "1"), listOf(other, method)))
    }

    @Test fun actionsRespectReturnTypesAndArgumentRanges() {
        val flag = Target::class.java.getDeclaredMethod("flag")
        val nothing = Target::class.java.getDeclaredMethod("nothing")
        val pair = Target::class.java.getDeclaredMethod("pair", Int::class.javaPrimitiveType, String::class.java)
        assertEquals(false, engine.prepare(HookRule(action = Action.FALSE), flag).constant)
        assertEquals(null, engine.prepare(HookRule(action = Action.SKIP), nothing).constant)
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

    @Test fun fallbackAndSignatureRulesRequireCompleteEvidence() {
        val rule = HookRule(name = "Banner", lookup = Lookup.AUTO, owner = Target::class.java.name,
            method = "work", needle = "banner", returnType = "Ljava/lang/String;",
            parameters = "I", matchParameters = true, action = Action.NULL)
        assertEquals(null, rule.problem())
        assertEquals(listOf(Lookup.EXACT, Lookup.CLASS_FIRST, Lookup.TEXT, Lookup.SIGNATURE), RuleSearch.steps(rule))
        assertTrue(rule.copy(needle = "").problem() != null)
        assertTrue(rule.copy(returnType = "").problem() != null)
        assertTrue(rule.copy(consecutive = true).problem() != null)
        assertEquals(null, rule.copy(lookup = Lookup.SIGNATURE, parameters = "", count = "0").problem())
    }

    @Test fun signatureWildcardPreservesKnownParameterPositions() {
        val rule = HookRule(name = "Ad layout", lookup = Lookup.SIGNATURE,
            returnType = "Ljava/lang/String;", parameters = "*\nLjava/lang/String;",
            matchParameters = true, count = "2", action = Action.NULL)
        assertEquals(null, rule.problem())
        val pair = Target::class.java.getDeclaredMethod("pair", Int::class.javaPrimitiveType, String::class.java)
        assertTrue(engine.matches(rule, pair))
        assertFalse(engine.matches(rule.copy(parameters = "Ljava/lang/String;\n*"), pair))
    }

    @Test fun adaptiveDarkTunnelFileImports() {
        val path = listOf(File("docs/examples/dark-tunnel-adaptive.json"),
            File("../docs/examples/dark-tunnel-adaptive.json")).first(File::isFile)
        val config = HookConfig.parse(JSONObject(path.readText()))
        assertEquals(listOf("net.darktunnel.app"), config.targets())
        assertEquals(6, config.rules.size)
        assertEquals(Lookup.SIGNATURE, config.rules.last().lookup)
        assertEquals(Selection.UNIQUE, config.rules.last().selection)
    }

    @Test fun afterActionChecksResultCompatibility() {
        val flag = Target::class.java.getDeclaredMethod("flag")
        val nothing = Target::class.java.getDeclaredMethod("nothing")
        assertEquals(null, HookRule(name = "After", owner = Target::class.java.name,
            method = "flag", action = Action.AFTER, value = "false").problem())
        engine.prepare(HookRule(action = Action.AFTER, value = "false"), flag)
        try {
            engine.prepare(HookRule(action = Action.AFTER, value = "null"), flag)
            throw AssertionError("Null was accepted for a primitive result")
        } catch (_: IllegalArgumentException) { }
        assertFalse(HookRule(action = Action.AFTER, returnType = "V").allows(Action.AFTER))
        try {
            engine.prepare(HookRule(action = Action.AFTER, value = "true"), nothing)
            throw AssertionError("After action was accepted for a void method")
        } catch (_: IllegalArgumentException) { }
    }

    @Test fun exactLookupFindsInheritedAndShadowedMethods() {
        val loader = requireNotNull(Target::class.java.classLoader)
        val inherited = HookRule(name = "Inherited", owner = Target::class.java.name, method = "inherited",
            returnType = "Ljava/lang/String;", parameters = "I", matchParameters = true)
        val found = RuleSearch.exactMethods(inherited, loader)
        assertEquals(1, found.size)
        assertEquals(Base::class.java, found.single().declaringClass)

        val shadowed = inherited.copy(name = "Shadowed", method = "shadowed")
        val resolved = RuleSearch.exactMethods(shadowed, loader)
        assertEquals(1, resolved.size)
        assertEquals(Target::class.java, resolved.single().declaringClass)
        assertTrue(RuleSearch.descriptor(resolved.single()).endsWith(";->shadowed(I)Ljava/lang/String;"))
    }

    @Test fun fieldsResolveThroughHierarchyOnce() {
        val method = Target::class.java.getDeclaredMethod("flag")
        val fields = engine.resolveFields(method, "inheritedFlag=true")
        assertEquals(1, fields.size)
        assertEquals(Base::class.java, fields.single().first.declaringClass)
        assertEquals(true, fields.single().second)
        fields.single().first.setBoolean(null, fields.single().second as Boolean)
        assertTrue(Base.inheritedFlag)
        Base.inheritedFlag = false
    }

    @Test fun replacementsAreConvertedAndValidatedAtPrepareTime() {
        val pair = Target::class.java.getDeclaredMethod("pair", Int::class.javaPrimitiveType, String::class.java)
        val replacements = engine.parseReplacements(pair, """{"0":5,"1":"new"}""")
        assertEquals(listOf(0 to 5, 1 to "new"), replacements)
        try {
            engine.prepare(HookRule(action = Action.BEFORE, value = """{"0":"not-a-number"}"""), pair)
            throw AssertionError("Invalid argument value was accepted at install time")
        } catch (_: Exception) { }
        try {
            engine.prepare(HookRule(action = Action.BEFORE, value = """{"2":5}"""), pair)
            throw AssertionError("Out-of-range argument index was accepted")
        } catch (_: IllegalArgumentException) { }
    }

    @Test fun tooManyMatchesIsDistinctAndConsecutiveEmptyIsSafe() {
        val rule = HookRule(name = "All", selection = Selection.ALL)
        try {
            engine.select(rule, List(129) { Target::class.java.getDeclaredMethod("flag") })
            throw AssertionError("ALL accepted more than 128 matches")
        } catch (_: TooManyMatchesException) { }

        val pair = Target::class.java.getDeclaredMethod("pair", Int::class.javaPrimitiveType, String::class.java)
        val emptyConsecutive = HookRule(name = "Empty", matchParameters = true, consecutive = true, parameters = "")
        assertFalse(engine.matches(emptyConsecutive, pair))
    }

    @Test fun multiDimensionalArrayTypeNames() {
        assertEquals("[I", typeName("int[]"))
        assertEquals("[[I", typeName("int[][]"))
        assertEquals("[[[Ljava.lang.String;", typeName("java.lang.String[][][]"))
        assertEquals("[Ljava.lang.String;", typeName("Ljava/lang/String;[]"))
    }

    @Test fun wrapperReturnActionsAndOpcodeValidation() {
        class Wrappers {
            fun boxedFlag(): Boolean? = null
            fun boxedCount(): Int? = null
        }
        val flag = Wrappers::class.java.getDeclaredMethod("boxedFlag")
        val count = Wrappers::class.java.getDeclaredMethod("boxedCount")
        assertEquals(true, engine.prepare(HookRule(action = Action.TRUE), flag).constant)
        assertEquals(7, engine.prepare(HookRule(action = Action.INT, value = "7"), count).constant)
        assertTrue(HookRule(name = "x", opcodes = "invoke-virtual\n0x6e").problem() != null)
        assertEquals(null, HookRule(name = "x", owner = "java.lang.String", method = "length",
            opcodes = "invoke-virtual\n110").problem())
    }

    @Test fun exactLookupTrimsMethodNameAndSkipsBridge() {
        val rule = HookRule(name = "Inherited", owner = Target::class.java.name, method = "  inherited  ")
        val loader = requireNotNull(Target::class.java.classLoader)
        assertEquals(1, RuleSearch.exactMethods(rule, loader).size)
    }

    @Test fun constructorNumericConditionAndInstanceFields() {
        class Widget(val label: String) {
            var count: Int = 1
            var ratio: Double = 0.0
            fun score(): Double = ratio
        }
        val loader = requireNotNull(Widget::class.java.classLoader)
        val ctorRule = HookRule(name = "Ctor", owner = Widget::class.java.name,
            targetKind = TargetKind.CONSTRUCTOR, action = Action.BEFORE, value = "{\"0\":\"patched\"}")
        val ctors = RuleSearch.exactExecutables(ctorRule, loader)
        assertEquals(1, ctors.size)
        assertEquals(listOf(0 to "patched"), engine.prepare(ctorRule, ctors.single()).replacements)

        val score = Widget::class.java.getDeclaredMethod("score")
        assertEquals(2.5, engine.prepare(HookRule(action = Action.DOUBLE, value = "2.5"), score).constant)

        val conditional = HookRule(name = "Cond", action = Action.DOUBLE, value = "9.0",
            condition = "{\"index\":0,\"equals\":3}")
        val pair = Target::class.java.getDeclaredMethod("pair", Int::class.javaPrimitiveType, String::class.java)
        val plan = engine.prepare(conditional.copy(action = Action.TEXT, value = "x"), pair)
        assertTrue(plan.conditionMatches(listOf(3, "a")))
        assertFalse(plan.conditionMatches(listOf(4, "a")))

        val fields = engine.resolveFields(score, "count=42\nratio=1.5")
        assertEquals(listOf(42, 1.5), fields.map { it.second })
        assertEquals(null, HookRule(name = "x", owner = Widget::class.java.name,
            targetKind = TargetKind.CONSTRUCTOR, action = Action.BEFORE, value = "{}").problem())
        assertTrue(HookRule(name = "x", owner = Widget::class.java.name,
            targetKind = TargetKind.CONSTRUCTOR, action = Action.SKIP).problem() != null)
    }

    @Test fun constructorActionsAreRejectedInPrepare() {
        class Widget(val label: String)
        val constructor = Widget::class.java.declaredConstructors.single()
        for (action in listOf(Action.SKIP, Action.NULL, Action.TRUE, Action.FALSE,
            Action.INT, Action.TEXT, Action.AFTER)) {
            try {
                engine.prepare(HookRule(action = action, value = "1"), constructor)
                throw AssertionError("$action was accepted for a constructor")
            } catch (_: IllegalArgumentException) { }
        }
        // Field and argument actions stay valid on constructors.
        engine.prepare(HookRule(action = Action.BEFORE, value = "{\"0\":\"patched\"}"), constructor)
        engine.prepare(HookRule(action = Action.ARGUMENTS, value = "{}"), constructor)
    }

    @Test fun loggingFailuresAreIsolatedAndHitsCountOnlyWithListener() {
        safelyLog { throw IllegalStateException("log sink failed") }
        safelyLog { throw LinkageError("log sink unavailable") }
        var ran = false
        safelyLog { ran = true }
        assertTrue(ran)

        val silent = HitCounter(enabled = false)
        assertEquals(null, silent.next())
        assertEquals(0L, silent.count)
        val counting = HitCounter(enabled = true)
        assertEquals(1L, counting.next())
        assertEquals(2L, counting.next())
        assertEquals(2L, counting.count)
    }

    @Test fun truncatedResultsRejectPositionalSelections() {
        val flag = Target::class.java.getDeclaredMethod("flag")
        val truncated = CandidateSelection.result(List(129) { flag },
            CandidateCompleteness.COMPLETE)
        assertEquals(CandidateCompleteness.TRUNCATED, truncated.completeness)
        val partial129 = CandidateResult(List(129) { flag }, CandidateCompleteness.TRUNCATED)
        for (selection in listOf(Selection.LAST, Selection.INDEX, Selection.UNIQUE, Selection.ALL)) {
            try {
                CandidateSelection.select(
                    HookRule(selection = selection, index = "0"), partial129)
                throw AssertionError("$selection accepted truncated results")
            } catch (_: TooManyMatchesException) { }
        }
        // FIRST of an ordered truncated prefix is still the true first.
        assertEquals(listOf(flag), CandidateSelection.select(
            HookRule(selection = Selection.FIRST), partial129))
        // Unresolved candidates make even FIRST unprovable.
        try {
            CandidateSelection.select(HookRule(selection = Selection.FIRST),
                CandidateResult(listOf(flag), CandidateCompleteness.PARTIAL))
            throw AssertionError("FIRST accepted partial results")
        } catch (_: TooManyMatchesException) { }
        // The engine helper applies the same bound at 129 candidates.
        try {
            engine.select(HookRule(selection = Selection.LAST), List(129) { flag })
            throw AssertionError("LAST accepted 129 candidates")
        } catch (_: TooManyMatchesException) { }
    }

    @Test fun candidateOrderingIsCanonical() {
        val workInt = Target::class.java.getDeclaredMethod("work", Int::class.javaPrimitiveType)
        val workString = Target::class.java.getDeclaredMethod("work", String::class.java)
        val flag = Target::class.java.getDeclaredMethod("flag")
        val ordered = CandidateSelection.ordered(listOf(workString, flag, workInt, flag))
        assertEquals(ordered.sortedBy { RuleSearch.descriptor(it) }, ordered)
        assertEquals(3, ordered.size)
    }
}
