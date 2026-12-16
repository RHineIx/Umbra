package com.umbra.hooks.studio

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal enum class Lookup(val label: String) {
    EXACT("Class & name"), TEXT("DexKit text"), CLASS_FIRST("Class → method"),
    SIGNATURE("DexKit signature"), AUTO("Exact → class text → text → signature")
}

internal enum class Selection(val label: String) {
    UNIQUE("Unique match"), FIRST("First"), LAST("Last"), ALL("All"), INDEX("By index")
}

internal enum class Action(val label: String) {
    SKIP("Skip void method"), NULL("Return null"), TRUE("Return true"), FALSE("Return false"),
    INT("Return integer"), LONG("Return long"), FLOAT("Return float"), DOUBLE("Return double"),
    BYTE("Return byte"), SHORT("Return short"), CHAR("Return char"),
    TEXT("Return text"), FIELDS("Set fields"), ARGUMENTS("Change arguments"),
    BEFORE("Before · change arguments"), AFTER("After · replace result")
}

internal enum class TargetKind(val label: String) {
    METHOD("Method"), CONSTRUCTOR("Constructor")
}

/**
 * Depth bound checked on the raw text before any untrusted JSON (catalog,
 * import, draft, library, runtime snapshot, method cache, rule fragments)
 * reaches the recursive org.json parser. A deeply nested document is
 * rejected with a plain [IllegalArgumentException] instead of overflowing
 * the parser stack. Brackets inside strings do not count.
 */
internal object JsonGuard {
    const val MAX_DEPTH = 64

    fun check(text: String) {
        var depth = 0
        var inString = false
        var escaped = false
        for (char in text) {
            if (inString) {
                when {
                    escaped -> escaped = false
                    char == '\\' -> escaped = true
                    char == '"' -> inString = false
                }
            } else when (char) {
                '"' -> inString = true
                '{', '[' -> {
                    depth++
                    require(depth <= MAX_DEPTH) { "JSON is nested too deeply (over $MAX_DEPTH levels)." }
                }
                '}', ']' -> if (depth > 0) depth--
            }
        }
    }

    fun parseObject(text: String): JSONObject {
        check(text)
        return JSONObject(text)
    }

    fun parseObjectOrNull(text: String): JSONObject? = runCatching { parseObject(text) }.getOrNull()
}

private fun isIdentifier(name: String): Boolean {
    if (name.isEmpty() || !Character.isJavaIdentifierStart(name.codePointAt(0))) return false
    return name.codePoints().allMatch { Character.isJavaIdentifierPart(it) && !Character.isIdentifierIgnorable(it) }
}

private fun isClassName(name: String): Boolean = name.split('.').all(::isIdentifier)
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
    val enabled: Boolean = true,
    val targetKind: TargetKind = TargetKind.METHOD,
    /** Optional JSON {"index":0,"equals":value}; action runs only on match. */
    val condition: String = "",
    val trace: Boolean = false,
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
        if (targetKind == TargetKind.CONSTRUCTOR &&
            action !in setOf(Action.FIELDS, Action.ARGUMENTS, Action.BEFORE))
            return "Constructor rules support field and argument actions only; a constructor cannot be skipped or replaced."
        if (condition.isNotBlank()) {
            val parsed = JsonGuard.parseObjectOrNull(condition)
                ?: return "Enter the condition as a JSON object."
            val index = parsed.optInt("index", -1)
            if (!parsed.has("equals") || index < 0 ||
                parsed.keys().asSequence().any { it != "index" && it != "equals" } ||
                parsed.get("equals") is JSONObject || parsed.get("equals") is JSONArray)
                return "Condition needs a zero-based index and a simple equals value."
        }
        if (action == Action.FIELDS && (value.isBlank() || value.lines().filter(String::isNotBlank).any { line ->
                val trimmed = line.trim()
                val name = trimmed.substringBefore('=', "")
                val assigned = trimmed.substringAfter('=', "")
                !isIdentifier(name) || assigned.isEmpty() ||
                    runCatching { JsonGuard.parseObject("{\"v\":$assigned}").get("v") }
                        .map { it is JSONObject || it is JSONArray }.getOrDefault(true)
            }))
            return "Enter one field=value assignment per line (true, false, number, \"text\" or null)."
        if (action == Action.ARGUMENTS || action == Action.BEFORE) {
            val args = JsonGuard.parseObjectOrNull(value) ?: return "Enter a JSON object of argument values."
            if (args.keys().asSequence().any { key ->
                (key.toIntOrNull() ?: -1) < 0 || (count.isNotEmpty() && key.toInt() >= count.toInt()) ||
                    args.get(key) is JSONObject || args.get(key) is JSONArray
            }) return "Use zero-based argument indexes and simple JSON values."
        }
        if (lookup in setOf(Lookup.EXACT, Lookup.CLASS_FIRST, Lookup.AUTO) && !isClassName(normalizedClass))
            return "Enter a valid class name or descriptor."
        if (targetKind == TargetKind.METHOD && lookup in setOf(Lookup.EXACT, Lookup.AUTO) && !isIdentifier(method.trim())) return "Enter a method name."
        if (lookup in setOf(Lookup.TEXT, Lookup.CLASS_FIRST, Lookup.AUTO) && needle.isBlank()) return "Enter the text to match."
        if (lookup in setOf(Lookup.SIGNATURE, Lookup.AUTO) && (!matchParameters || consecutive ||
                (parameters.isBlank() && count != "0") || returnType.isBlank()))
            return "Signature search needs a return type and a complete parameter list. For no parameters, set count to 0."
        if (lookup in setOf(Lookup.SIGNATURE, Lookup.AUTO) && count.isNotBlank() && count.toIntOrNull() != parameters.lineSequence().count(String::isNotBlank))
            return "Parameter count conflicts with the signature."
        if (selection == Selection.INDEX && (index.toIntOrNull() ?: -1) < 0) return "Enter a non-negative match index."
        if (matchParameters && parameters.lineSequence().filter(String::isNotBlank).any {
                it.trim() != "*" && !validType(it.trim(), false) })
            return "Use one Java type or JVM descriptor per line."
        if (matchParameters && consecutive && parameters.isBlank()) return "Enter at least one consecutive parameter type."
        if (flags.count { it in setOf("public", "protected", "private") } > 1) return "Choose only one visibility."
        if (returnType.isNotBlank() && !validType(returnType.trim(), true)) return "Enter a valid return type."
        if (opcodes.lines().map(String::trim).filter(String::isNotEmpty)
                .any { !Regex("[a-z][a-z0-9_-]*|[0-9]{1,3}").matches(it.lowercase()) })
            return "Enter one Dalvik opcode name or number per line."
        if (!allows(action)) return "The selected action is incompatible with the return type."
        if (action == Action.INT && value.toIntOrNull() == null) return "Enter a 32-bit integer."
        if (action == Action.LONG && value.toLongOrNull() == null) return "Enter a 64-bit integer."
        if (action == Action.FLOAT && value.toFloatOrNull() == null) return "Enter a float value."
        if (action == Action.DOUBLE && value.toDoubleOrNull() == null) return "Enter a double value."
        if (action == Action.BYTE && value.toByteOrNull() == null) return "Enter a byte value (-128..127)."
        if (action == Action.SHORT && value.toShortOrNull() == null) return "Enter a short value."
        if (action == Action.CHAR && value.length != 1) return "Enter a single character."
        if (action == Action.AFTER && !validAfterValue(value)) return "Enter a JSON result value or a constructor object with class and args."
        return null
    }

    fun allows(candidate: Action): Boolean {
        val type = returnType.trim()
        if (type.isEmpty()) return true
        return when (candidate) {
            Action.FIELDS, Action.ARGUMENTS, Action.BEFORE -> true
            Action.AFTER -> type !in setOf("void", "V")
            Action.SKIP -> type in setOf("void", "V")
            Action.NULL -> type !in primitives
            Action.TRUE, Action.FALSE -> type in setOf("boolean", "Z", "java.lang.Boolean", "Ljava/lang/Boolean;")
            Action.INT -> type in setOf("int", "I", "java.lang.Integer", "Ljava/lang/Integer;")
            Action.LONG -> type in setOf("long", "J", "java.lang.Long", "Ljava/lang/Long;")
            Action.FLOAT -> type in setOf("float", "F", "java.lang.Float", "Ljava/lang/Float;")
            Action.DOUBLE -> type in setOf("double", "D", "java.lang.Double", "Ljava/lang/Double;")
            Action.BYTE -> type in setOf("byte", "B", "java.lang.Byte", "Ljava/lang/Byte;")
            Action.SHORT -> type in setOf("short", "S", "java.lang.Short", "Ljava/lang/Short;")
            Action.CHAR -> type in setOf("char", "C", "java.lang.Character", "Ljava/lang/Character;")
            Action.TEXT -> type in setOf("java.lang.String", "Ljava/lang/String;",
                "java.lang.CharSequence", "Ljava/lang/CharSequence;", "java.lang.Object", "Ljava/lang/Object;")
        }
    }

    fun json() = JSONObject().put("name", name).put("lookup", lookup.name)
        .put("owner", owner).put("method", method).put("needle", needle)
        .put("parameters", parameters).put("matchParameters", matchParameters).put("consecutive", consecutive)
        .put("returnType", returnType).put("flags", JSONArray(flags.sorted()))
        .put("selection", selection.name).put("index", index).put("action", action.name).put("value", value).put("count", count).put("opcodes", opcodes)
        .put("enabled", enabled).put("targetKind", targetKind.name).put("condition", condition).put("trace", trace)

    companion object {
        val allowedFlags = listOf("public", "protected", "private", "static", "final")
        private val primitives = setOf("void","V","boolean","Z","int","I","long","J","short","S","byte","B","char","C","float","F","double","D")
        private fun validAfterValue(input: String): Boolean = runCatching {
            val wrapper = JsonGuard.parseObject("{\"result\":$input}")
            val result = wrapper.get("result")
            result !is JSONArray && (result !is JSONObject ||
                (result.optString("class").isNotBlank() && result.optJSONArray("args") != null &&
                    result.keys().asSequence().all { it == "class" || it == "args" }))
        }.getOrDefault(false)
        private fun validType(input: String, allowVoid: Boolean): Boolean {
            val base = input.trimStart('[').replace(Regex("""(\[\])+$"""), "")
            if (base in setOf("V", "void")) return allowVoid && input == base
            if (base in primitives) return true
            val clean = if (base.startsWith("L") && base.endsWith(";"))
                base.substring(1, base.lastIndex).replace('/', '.') else base
            return isClassName(clean)
        }

        fun from(j: JSONObject): HookRule {
            val flags = strings(j.getJSONArray("flags")).toSet()
            require(flags.all { it in allowedFlags }) { "Unknown access flag." }
            return HookRule(j.getString("name"), Lookup.valueOf(j.getString("lookup")),
                j.getString("owner"), j.getString("method"), j.getString("needle"),
                j.getString("parameters"), j.getBoolean("matchParameters"), j.getBoolean("consecutive"),
                j.getString("returnType"), flags, Selection.valueOf(j.getString("selection")),
                j.getString("index"), Action.valueOf(j.getString("action")), j.getString("value"), j.optString("count"), j.optString("opcodes"),
                j.optBoolean("enabled", true),
                runCatching { TargetKind.valueOf(j.optString("targetKind", "METHOD")) }.getOrDefault(TargetKind.METHOD),
                j.optString("condition"), j.optBoolean("trace", false))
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
    val mainProcessOnly: Boolean = false,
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
        .put("mainProcessOnly", mainProcessOnly)
        .put("rules", JSONArray().also { a -> rules.forEach { a.put(it.json()) } })

    companion object {
        fun importDocument(j: JSONObject): HookConfig {
            if (j.has("format") || !j.has("config")) return parse(j)
            val config = j.getJSONObject("config")
            require(config.keys().asSequence().all { it == "methods" }) { "Unsupported configuration fields." }
            val methods = config.getJSONArray("methods")
            require(methods.length() in 1..256) { "Expected between 1 and 256 method rules." }
            val targets = strings(j.getJSONArray("packages")).joinToString("\n")
            val rules = (0 until methods.length()).map { i ->
                val item = methods.getJSONObject(i)
                val matcher = item.getJSONObject("matcher")
                val supported = setOf("definingClass", "name", "returns", "parameters", "accessFlags", "methodMatchSelect")
                require(item.keys().asSequence().all { it in setOf("name", "action", "matcher") } &&
                        matcher.keys().asSequence().all { it in supported }) { "Rule ${i + 1} has unsupported options." }
                require(item.getString("action") == "RETURN_NULL") { "Unsupported action in rule ${i + 1}." }
                val type = matcher.getString("returns")
                val flags = strings(matcher.getJSONArray("accessFlags")).map(String::lowercase).toSet()
                require(flags.all { it in HookRule.allowedFlags }) { "Unknown access flag in rule ${i + 1}." }
                val selected = when (matcher.getString("methodMatchSelect")) {
                    "all" -> Selection.ALL
                    "first" -> Selection.FIRST
                    "last" -> Selection.LAST
                    else -> throw IllegalArgumentException("Unsupported match selection in rule ${i + 1}.")
                }
                HookRule(name = item.getString("name"), owner = matcher.getString("definingClass"),
                    method = matcher.getString("name"), returnType = type,
                    parameters = strings(matcher.getJSONArray("parameters")).joinToString("\n"),
                    matchParameters = true, flags = flags, selection = selected,
                    action = if (type == "V" || type == "void") Action.SKIP else Action.NULL)
            }
            val imported = HookConfig(name = j.optString("name").ifBlank { targets.substringBefore('\n') },
                packages = targets, rules = rules)
            imported.problem()?.let { throw IllegalArgumentException(it) }
            return imported
        }

        fun parse(j: JSONObject): HookConfig {
            require(j.optString("format") == "umbra.hooks" && j.optInt("schemaVersion") == 1) {
                "Choose an Umbra configuration in format umbra.hooks, version 1."
            }
            val rules = j.getJSONArray("rules")
            require(rules.length() in 1..256) { "A configuration supports up to 256 rules." }
            val config = HookConfig(name = j.getString("name"), packages = strings(j.getJSONArray("packages")).joinToString("\n"),
                rules = (0 until rules.length()).map { HookRule.from(rules.getJSONObject(it)) },
                mainProcessOnly = j.optBoolean("mainProcessOnly", false))
            config.problem()?.let { throw IllegalArgumentException(it) }
            return config
        }
    }
}
