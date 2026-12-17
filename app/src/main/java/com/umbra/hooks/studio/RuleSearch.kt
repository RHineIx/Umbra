package com.umbra.hooks.studio

import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.result.MethodData
import org.luckypray.dexkit.query.matchers.ParameterMatcher
import org.luckypray.dexkit.query.matchers.ParametersMatcher
import java.lang.reflect.Constructor
import java.lang.reflect.Executable
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** A search step matched more methods than the engine is willing to install. */
internal class TooManyMatchesException(message: String) : IllegalArgumentException(message)

/**
 * A rule with its matcher fields parsed once.
 *
 * Candidate filtering runs per method, so the parameter list, return type and
 * count are normalized a single time here instead of on every comparison.
 * The same compiled matcher backs DexKit results, reflected methods and the
 * method cache, which keeps those three paths from drifting apart.
 */
internal class CompiledRule(private val rule: HookRule) {
    private val returnType = rule.returnType.takeIf(String::isNotBlank)?.let(::typeName)
    private val count = rule.count.takeIf(String::isNotBlank)?.toInt()
    private val wanted: List<String> = if (rule.matchParameters)
        rule.parameters.lines().map(String::trim).filter(String::isNotEmpty).map(::typeName)
    else emptyList()
    private val opcodes: List<String> =
        rule.opcodes.lines().map(String::trim).filter(String::isNotEmpty)

    fun matches(modifiers: Int, methodReturnType: String, parameterTypes: List<String>): Boolean {
        if (Modifier.isAbstract(modifiers) || Modifier.isNative(modifiers)) return false
        if (returnType != null && returnType != methodReturnType) return false
        if (count != null && count != parameterTypes.size) return false
        if (!RuleSearch.flagsMatch(rule, modifiers)) return false
        if (!rule.matchParameters) return true
        return if (rule.consecutive) {
            wanted.isNotEmpty() && parameterTypes.windowed(wanted.size).any { window ->
                window.indices.all { wanted[it] == "*" || wanted[it] == window[it] }
            }
        } else {
            parameterTypes.size == wanted.size &&
                parameterTypes.indices.all { wanted[it] == "*" || wanted[it] == parameterTypes[it] }
        }
    }

    fun matches(method: Method): Boolean = !method.isBridge && !method.isSynthetic &&
        matches(method.modifiers, method.returnType.name, method.parameterTypes.map { it.name })

    fun matches(executable: Executable): Boolean = when (executable) {
        is Method -> matches(executable)
        is Constructor<*> -> !executable.isSynthetic &&
            matches(executable.modifiers, "void", executable.parameterTypes.map { it.name })
        else -> false
    }

    fun matches(method: MethodData): Boolean =
        matches(method.modifiers, typeName(method.returnTypeName), method.paramTypeNames.map(::typeName))

    fun opcodeMatches(method: MethodData): Boolean {
        if (opcodes.isEmpty()) return true
        val names = method.opNames.map(String::lowercase)
        val codes = method.opCodes.map(Int::toString)
        return opcodes.all { it.lowercase() in names || it in codes }
    }
}

/** Shared DexKit search for runtime installation and the read-only rule preview. */
internal object RuleSearch {
    /**
     * AUTO narrows gradually: the exact declared/inherited method, then the
     * same class filtered by its text literal, then that literal anywhere in
     * the APK, and only then the bare signature. The class-scoped text step
     * runs before the APK-wide one because it is both cheaper and far less
     * likely to select an unrelated method that happens to share the string.
     */
    fun steps(rule: HookRule): List<Lookup> = if (rule.lookup == Lookup.AUTO)
        listOf(Lookup.EXACT, Lookup.CLASS_FIRST, Lookup.TEXT, Lookup.SIGNATURE) else listOf(rule.lookup)

    fun find(dex: DexKitBridge, rule: HookRule, step: Lookup): List<MethodData> {
        val raw = when (step) {
            Lookup.EXACT -> dex.findMethod { matcher {
                declaredClass(typeName(rule.owner))
                name(if (rule.targetKind == TargetKind.CONSTRUCTOR) "<init>" else rule.method.trim())
            } }
            Lookup.TEXT -> dex.findMethod { matcher { usingStrings(rule.needle) } }
            Lookup.CLASS_FIRST -> dex.findMethod { matcher { declaredClass(typeName(rule.owner)); usingStrings(rule.needle) } }
            Lookup.SIGNATURE -> dex.findMethod {
                matcher {
                    returnType(if (rule.targetKind == TargetKind.CONSTRUCTOR) "void" else typeName(rule.returnType))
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
            Lookup.CLASS_BOOLEANS, Lookup.TEXT_NAME, Lookup.CLASS_NEUTRALIZE, Lookup.CONTROLLER ->
                error("Discovery lookups search through DiscoverySearch")
        }
        // The cap applies after filtering: a common string literal can
        // legitimately appear in thousands of methods while the rule's
        // signature narrows it to one. Only an absurd raw result is
        // rejected outright, to bound memory on pathological rules.
        if (raw.size > 8192) throw TooManyMatchesException("Search returned too many methods; narrow the matcher.")
        val compiled = CompiledRule(rule)
        val filtered = raw.asSequence()
            .filter {
                (if (rule.targetKind == TargetKind.CONSTRUCTOR) it.isConstructor else it.isMethod) &&
                    compiled.matches(it) && compiled.opcodeMatches(it)
            }
            .distinctBy { it.descriptor }.sortedBy { it.descriptor }.take(513).toList()
        if (filtered.size > 512) throw TooManyMatchesException("Search returned too many methods; narrow the matcher.")
        return filtered.take(129)
    }

    /**
     * Exact lookup by reflection, walking the superclass chain.
     *
     * A method the named class inherits is the method its instances actually
     * run, so it is a valid target even though DexKit's declared-class search
     * cannot see it. The nearest declaration shadows an inherited overload
     * with the same signature, matching virtual dispatch.
     */
    fun exactMethods(rule: HookRule, loader: ClassLoader): List<Method> {
        val compiled = CompiledRule(rule)
        val shadowed = HashSet<String>()
        val found = mutableListOf<Method>()
        var owner: Class<*>? = Class.forName(typeName(rule.owner), false, loader)
        while (owner != null && found.size <= 128) {
            for (method in owner.declaredMethods) {
                // Bridge/synthetic methods share the name but are compiler
                // artifacts; hooking one instead of the real method (or
                // counting it against UNIQUE) is never intended.
                if (method.isBridge || method.isSynthetic) continue
                if (method.name != rule.method.trim()) continue
                val signature = method.parameterTypes.joinToString(",", "(", ")") { it.name }
                if (!shadowed.add(signature)) continue
                if (compiled.matches(method)) {
                    found += method
                    if (found.size > 128) break
                }
            }
            owner = owner.superclass
        }
        return found.sortedBy { descriptor(it) }
    }

    /** Exact constructors by reflection (constructors are never inherited). */
    fun exactConstructors(rule: HookRule, loader: ClassLoader): List<Constructor<*>> {
        val compiled = CompiledRule(rule)
        val owner = Class.forName(typeName(rule.owner), false, loader)
        return owner.declaredConstructors
            .filter { !it.isSynthetic && compiled.matches(it) }
            .sortedBy { descriptor(it as Executable) }
    }

    fun exactExecutables(rule: HookRule, loader: ClassLoader): List<Executable> =
        if (rule.targetKind == TargetKind.CONSTRUCTOR) exactConstructors(rule, loader)
        else exactMethods(rule, loader)

    /** JVM descriptor, in the same shape DexKit reports for a method. */
    fun descriptor(executable: Executable): String = when (executable) {
        is Method -> descriptor(executable)
        is Constructor<*> -> "L${executable.declaringClass.name.replace('.', '/')};-><init>" +
            executable.parameterTypes.joinToString("", "(", ")") { typeDescriptor(it) } + "V"
        else -> executable.toString()
    }

    fun descriptor(method: Method): String =
        "L${method.declaringClass.name.replace('.', '/')};->${method.name}" +
            method.parameterTypes.joinToString("", "(", ")") { typeDescriptor(it) } +
            typeDescriptor(method.returnType)

    private fun typeDescriptor(type: Class<*>): String = when (type) {
        Void.TYPE -> "V"
        Boolean::class.javaPrimitiveType -> "Z"
        Byte::class.javaPrimitiveType -> "B"
        Short::class.javaPrimitiveType -> "S"
        Char::class.javaPrimitiveType -> "C"
        Int::class.javaPrimitiveType -> "I"
        Long::class.javaPrimitiveType -> "J"
        Float::class.javaPrimitiveType -> "F"
        Double::class.javaPrimitiveType -> "D"
        else -> if (type.isArray) type.name.replace('.', '/')
            else "L${type.name.replace('.', '/')};"
    }

    fun flagsMatch(rule: HookRule, modifiers: Int): Boolean = rule.flags.none { flag -> when (flag) {
        "public" -> !Modifier.isPublic(modifiers)
        "protected" -> !Modifier.isProtected(modifiers)
        "private" -> !Modifier.isPrivate(modifiers)
        "static" -> !Modifier.isStatic(modifiers)
        "final" -> !Modifier.isFinal(modifiers)
        else -> true
    } }

    fun <T> select(rule: HookRule, values: List<T>): List<T> = when (rule.selection) {
        Selection.UNIQUE -> values.singleOrNull()?.let(::listOf).orEmpty()
        Selection.FIRST -> values.firstOrNull()?.let(::listOf).orEmpty()
        Selection.LAST -> values.lastOrNull()?.let(::listOf).orEmpty()
        Selection.ALL -> values.also {
            if (it.size > 128) throw TooManyMatchesException("Too many matches; narrow the rule.")
        }
        Selection.INDEX -> values.getOrNull(rule.index.toInt())?.let(::listOf).orEmpty()
    }
}

internal fun typeName(input: String): String {
    val value = input.trim()
    return when (value) {
        "V" -> "void"
        "Z" -> "boolean"
        "B" -> "byte"
        "S" -> "short"
        "C" -> "char"
        "I" -> "int"
        "J" -> "long"
        "F" -> "float"
        "D" -> "double"
        else -> when {
            value.startsWith("L") && value.endsWith(";") ->
                value.substring(1, value.length - 1).replace('/', '.')
            value.startsWith("[") -> value.replace('/', '.')
            value.endsWith("[]") -> {
                val component = typeName(value.removeSuffix("[]"))
                val code = when (component) {
                    "void" -> "V"
                    "boolean" -> "Z"
                    "byte" -> "B"
                    "short" -> "S"
                    "char" -> "C"
                    "int" -> "I"
                    "long" -> "J"
                    "float" -> "F"
                    "double" -> "D"
                    else -> null
                }
                // Multi-dimensional arrays recurse to a descriptor such
                // as "[I" or "[Ljava.lang.String;", which only needs one
                // more '[' — wrapping it as a class name corrupts it.
                if (component.startsWith("[")) "[$component"
                else "[" + (code ?: "L$component;")
            }
            else -> value
        }
    }
}
