package com.umbra.hooks.studio

import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.result.MethodData
import org.luckypray.dexkit.query.matchers.ParameterMatcher
import org.luckypray.dexkit.query.matchers.ParametersMatcher
import java.lang.reflect.Modifier

/** Shared DexKit search for runtime installation and the read-only rule preview. */
internal object RuleSearch {
    fun steps(rule: HookRule): List<Lookup> = if (rule.lookup == Lookup.AUTO)
        listOf(Lookup.EXACT, Lookup.TEXT, Lookup.SIGNATURE) else listOf(rule.lookup)

    fun find(dex: DexKitBridge, rule: HookRule, step: Lookup): List<MethodData> {
        val raw = when (step) {
            Lookup.EXACT -> dex.findMethod { matcher { declaredClass(typeName(rule.owner)); name(rule.method) } }
            Lookup.TEXT -> dex.findMethod { matcher { usingStrings(rule.needle) } }
            Lookup.CLASS_FIRST -> dex.findMethod { matcher { declaredClass(typeName(rule.owner)); usingStrings(rule.needle) } }
            Lookup.SIGNATURE -> dex.findMethod {
                matcher {
                    returnType(typeName(rule.returnType))
                    val types = rule.parameters.lines().map(String::trim).filter(String::isNotEmpty)
                    if ("*" in types) {
                        params(ParametersMatcher().apply {
                            count(types.size)
                            types.forEach { value ->
                                add(if (value == "*") ParameterMatcher() else ParameterMatcher().type(typeName(value)))
                            }
                        })
                    } else paramTypes(types.map(::typeName))
                }
            }
            Lookup.AUTO -> error("AUTO is a search chain, not a search step")
        }
        require(raw.size <= 512) { "Search returned too many methods; narrow the matcher." }
        return raw.asSequence().filter { it.isMethod && matches(rule, it) && opcodeMatches(rule, it) }
            .distinctBy { it.descriptor }.sortedBy { it.descriptor }.take(129).toList()
    }

    fun matches(rule: HookRule, method: MethodData): Boolean {
        val modifiers = method.modifiers
        if (Modifier.isAbstract(modifiers) || Modifier.isNative(modifiers)) return false
        if (rule.returnType.isNotBlank() && typeName(rule.returnType) != typeName(method.returnTypeName)) return false
        if (rule.count.isNotBlank() && rule.count.toInt() != method.paramCount) return false
        if (!flagsMatch(rule, modifiers)) return false
        if (rule.matchParameters) {
            val wanted = rule.parameters.lines().map(String::trim).filter(String::isNotEmpty).map(::typeName)
            val actual = method.paramTypeNames.map(::typeName)
            if (rule.consecutive) {
                if (wanted.isEmpty() || actual.windowed(wanted.size).none { window ->
                        window.indices.all { wanted[it] == "*" || wanted[it] == window[it] } }) return false
            } else if (actual.size != wanted.size || actual.indices.any { wanted[it] != "*" && actual[it] != wanted[it] }) return false
        }
        return true
    }

    fun flagsMatch(rule: HookRule, modifiers: Int): Boolean = rule.flags.none { flag -> when (flag) {
        "public" -> !Modifier.isPublic(modifiers)
        "protected" -> !Modifier.isProtected(modifiers)
        "private" -> !Modifier.isPrivate(modifiers)
        "static" -> !Modifier.isStatic(modifiers)
        "final" -> !Modifier.isFinal(modifiers)
        else -> true
    } }

    private fun opcodeMatches(rule: HookRule, method: MethodData): Boolean {
        val wanted = rule.opcodes.lines().map(String::trim).filter(String::isNotEmpty)
        if (wanted.isEmpty()) return true
        val names = method.opNames.map(String::lowercase)
        val codes = method.opCodes.map(Int::toString)
        return wanted.all { it.lowercase() in names || it in codes }
    }

    fun <T> select(rule: HookRule, values: List<T>): List<T> = when (rule.selection) {
        Selection.UNIQUE -> values.singleOrNull()?.let(::listOf).orEmpty()
        Selection.FIRST -> values.firstOrNull()?.let(::listOf).orEmpty()
        Selection.LAST -> values.lastOrNull()?.let(::listOf).orEmpty()
        Selection.ALL -> values.also { require(it.size <= 128) { "Too many matches; narrow the rule." } }
        Selection.INDEX -> values.getOrNull(rule.index.toInt())?.let(::listOf).orEmpty()
    }
}

internal fun typeName(input: String): String {
    val value = input.trim()
    val primitives = mapOf("V" to "void", "Z" to "boolean", "B" to "byte", "S" to "short",
        "C" to "char", "I" to "int", "J" to "long", "F" to "float", "D" to "double")
    return when {
        value in primitives -> primitives.getValue(value)
        value.startsWith("L") && value.endsWith(";") -> value.substring(1, value.length - 1).replace('/', '.')
        value.startsWith("[") -> value.replace('/', '.')
        value.endsWith("[]") -> {
            val component = typeName(value.removeSuffix("[]"))
            val code = primitives.entries.firstOrNull { it.value == component }?.key
            "[" + (code ?: "L$component;")
        }
        else -> value
    }
}
