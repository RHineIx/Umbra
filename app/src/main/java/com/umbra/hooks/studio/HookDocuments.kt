package com.umbra.hooks.studio

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal enum class Lookup(val label: String) {
    EXACT("Class & name"), TEXT("DexKit text"), CLASS_FIRST("Class → method")
}

internal enum class Selection(val label: String) {
    UNIQUE("Unique match"), FIRST("First"), LAST("Last"), ALL("All"), INDEX("By index")
}

internal enum class Action(val label: String) {
    SKIP("Skip void method"), NULL("Return null"), TRUE("Return true"), FALSE("Return false"),
    INT("Return integer"), LONG("Return long"), TEXT("Return text"), FIELDS("Set static flags"), ARGUMENTS("Change arguments")
}

private val javaName = Regex("""[A-Za-z_$][\w$]*(\.[A-Za-z_$][\w$]*)*""")
private val packageName = Regex("""[A-Za-z][\w]*(\.[A-Za-z][\w]*)+""")

internal data class HookRule(
    val name: String = "",
    val lookup: Lookup = Lookup.EXACT,
    val owner: String = "",
    val method: String = "",
    val needle: String = "",
    val parameters: String = "",
    val matchParameters: Boolean = false,
    val consecutive: Boolean = false,
    val returnType: String = "",
    val flags: Set<String> = emptySet(),
    val selection: Selection = Selection.UNIQUE,
    val index: String = "",
    val action: Action = Action.SKIP,
    val value: String = "",
    val count: String = "",
    val opcodes: String = "",
) {
    fun problem(): String? {
        val normalizedClass = owner.trim().removePrefix("L").takeIf { owner.trim().endsWith(';') }
            ?.removeSuffix(";")?.replace('/', '.') ?: owner.trim()
        if (name.isBlank()) return "Give this rule a name."
        if (count.isNotEmpty() && (count.toIntOrNull() ?: -1) < 0) return "Enter a non-negative parameter count."
        if (matchParameters && count.isNotEmpty()) {
            val n = parameters.lineSequence().count(String::isNotBlank)
            if (consecutive && n > count.toInt() || !consecutive && n != count.toInt()) return "Parameter count conflicts with the signature."
        }
        if (action == Action.FIELDS && (value.isBlank() || value.lines().any { !Regex("""[A-Za-z_$][\w$]*=(true|false)""").matches(it.trim()) }))
            return "Enter one field=true or field=false assignment per line."
        if (action == Action.ARGUMENTS) {
            val args = runCatching { JSONObject(value) }.getOrNull() ?: return "Enter a JSON object of argument values."
            if (args.length() == 0 || args.keys().asSequence().any { key ->
                (key.toIntOrNull() ?: -1) < 0 || (count.isNotEmpty() && key.toInt() >= count.toInt()) ||
                    args.get(key) is JSONObject || args.get(key) is JSONArray
            }) return "Use zero-based argument indexes and simple JSON values."
        }
        if (lookup != Lookup.TEXT && !javaName.matches(normalizedClass)) return "Enter a valid class name or descriptor."
        if (lookup == Lookup.EXACT && !Regex("""[A-Za-z_$][\w$]*""").matches(method.trim())) return "Enter a method name."
        if (lookup != Lookup.EXACT && needle.isBlank()) return "Enter the text to match."
        if (selection == Selection.INDEX && (index.toIntOrNull() ?: -1) < 0) return "Enter a non-negative match index."
        if (matchParameters && parameters.lineSequence().filter(String::isNotBlank).any { !validType(it.trim(), false) })
            return "Use one Java type or JVM descriptor per line."
        if (matchParameters && consecutive && parameters.isBlank()) return "Enter at least one consecutive parameter type."
        if (flags.count { it in setOf("public", "protected", "private") } > 1) return "Choose only one visibility."
        if (returnType.isNotBlank() && !validType(returnType.trim(), true)) return "Enter a valid return type."
        if (!allows(action)) return "The selected action is incompatible with the return type."
        if (action == Action.INT && value.toIntOrNull() == null) return "Enter a 32-bit integer."
        if (action == Action.LONG && value.toLongOrNull() == null) return "Enter a 64-bit integer."
        return null
    }

    fun allows(candidate: Action): Boolean {
        val type = returnType.trim()
        if (type.isEmpty()) return true
        return when (candidate) {
            Action.FIELDS, Action.ARGUMENTS -> true
            Action.SKIP -> type in setOf("void", "V")
            Action.NULL -> type !in primitives
            Action.TRUE, Action.FALSE -> type in setOf("boolean", "Z")
            Action.INT -> type in setOf("int", "I")
            Action.LONG -> type in setOf("long", "J")
            Action.TEXT -> type in setOf("java.lang.String", "Ljava/lang/String;")
        }
    }

    fun json() = JSONObject().put("name", name).put("lookup", lookup.name)
        .put("owner", owner).put("method", method).put("needle", needle)
        .put("parameters", parameters).put("matchParameters", matchParameters).put("consecutive", consecutive)
        .put("returnType", returnType).put("flags", JSONArray(flags.sorted()))
        .put("selection", selection.name).put("index", index).put("action", action.name).put("value", value).put("count", count).put("opcodes", opcodes)

    companion object {
        val allowedFlags = listOf("public", "protected", "private", "static", "final")
        private val primitives = setOf("void","V","boolean","Z","int","I","long","J","short","S","byte","B","char","C","float","F","double","D")
        private fun validType(input: String, allowVoid: Boolean): Boolean {
            val base = input.trimStart('[').replace(Regex("""(\[\])+$"""), "")
            if (base in setOf("V", "void")) return allowVoid && input == base
            if (base in primitives) return true
            val clean = if (base.startsWith("L") && base.endsWith(";"))
                base.substring(1, base.lastIndex).replace('/', '.') else base
            return javaName.matches(clean)
        }

        fun from(j: JSONObject): HookRule {
            val flags = strings(j.getJSONArray("flags")).toSet()
            require(flags.all { it in allowedFlags }) { "Unknown access flag." }
            return HookRule(j.getString("name"), Lookup.valueOf(j.getString("lookup")),
                j.getString("owner"), j.getString("method"), j.getString("needle"),
                j.getString("parameters"), j.getBoolean("matchParameters"), j.getBoolean("consecutive"),
                j.getString("returnType"), flags, Selection.valueOf(j.getString("selection")),
                j.getString("index"), Action.valueOf(j.getString("action")), j.getString("value"), j.optString("count"), j.optString("opcodes"))
        }
    }
}

internal fun strings(a: JSONArray) = (0 until a.length()).map(a::getString)

internal data class HookConfig(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val packages: String = "",
    val rules: List<HookRule> = emptyList(),
    val selected: Boolean = false,
) {
    fun targets() = packages.lines().map(String::trim).filter(String::isNotEmpty).distinct()
    fun problem(): String? {
        if (name.isBlank()) return "Give this configuration a name."
        if (targets().isEmpty() || targets().any { !packageName.matches(it) }) return "Enter a valid app package on each line."
        if (rules.isEmpty()) return "Add at least one rule."
        for ((i, rule) in rules.withIndex()) rule.problem()?.let { return "Rule ${i + 1}: $it" }
        return null
    }

    fun json() = JSONObject().put("format", "umbra.hooks").put("schemaVersion", 1)
        .put("name", name.trim()).put("packages", JSONArray(targets()))
        .put("rules", JSONArray().also { a -> rules.forEach { a.put(it.json()) } })

    companion object {
        fun parse(j: JSONObject): HookConfig {
            require(j.optString("format") == "umbra.hooks" && j.optInt("schemaVersion") == 1) {
                "Choose an Umbra configuration in format umbra.hooks, version 1."
            }
            val rules = j.getJSONArray("rules")
            require(rules.length() in 1..256) { "A configuration supports up to 256 rules." }
            val config = HookConfig(name = j.getString("name"), packages = strings(j.getJSONArray("packages")).joinToString("\n"),
                rules = (0 until rules.length()).map { HookRule.from(rules.getJSONObject(it)) })
            config.problem()?.let { throw IllegalArgumentException(it) }
            return config
        }
    }
}
