package com.umbra.hooks.studio

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal enum class Lookup(val label: String) {
    EXACT("Class & name"), TEXT("DexKit text"), CLASS_FIRST("Class → method"),
    SIGNATURE("DexKit signature"), AUTO("Exact → class text → text → signature"),
    // Discovery lookups: DexKit finds the targets by evidence, like the
    // built-in premium hooks. CLASS_BOOLEANS finds classes using the
    // needle string and hooks every eligible no-arg boolean method of
    // each; TEXT_NAME finds methods with the configured name that use
    // the needle string, whatever their parameters. Older app versions
    // reject these values at import instead of misinterpreting them.
    CLASS_BOOLEANS("DexKit class → boolean methods"),
    TEXT_NAME("DexKit text + method name"),
    // CLASS_NEUTRALIZE finds one class by string evidence (or a known
    // fallback class) and neutralizes its name-matched methods:
    // boolean returns are forced, void/reference returns become null
    // (the Pairip LicenseClient shape). CONTROLLER finds classes that
    // declare a (parameterClass) -> void method and, per class, hooks
    // those methods to null plus every eligible boolean getter
    // (the Pydroid controller shape).
    CLASS_NEUTRALIZE("DexKit class → neutralize methods"),
    CONTROLLER("DexKit controller → booleans + parameter methods")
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

/** Same package-name rule config validation applies to target lines. */
internal fun isValidPackageName(name: String): Boolean = packageName.matches(name.trim())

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
    /**
     * Optional discovery group: enabled rules sharing a group are one
     * evidence set. If some group rules find targets and others do not,
     * the found ones install and the missing ones retry after the
     * partial-cache interval instead of being sealed by negative-cache
     * backoff — the built-in hooks' partial-cache policy.
     */
    val group: String = "",
    /** Discovery caps; blank means the DiscoveryRules defaults. */
    val maxClasses: String = "",
    val maxPerClass: String = "",
    val maxTotal: String = "",
    /** Discovery only: skip android/androidx/google/kotlin library classes. */
    val excludeLibraryClasses: Boolean = true,
    /**
     * CLASS_BOOLEANS alternative evidence: a boolean method name whose
     * declaring class is the premium class (Grafika nativeIsProActive).
     * Mutually exclusive with [needle]; the first validating owner is
     * taken, and the anchor alone survives a class that does not
     * validate as a whole.
     */
    val anchorMethod: String = "",
    /** CLASS_BOOLEANS: take the first validating class only (one
     *  evidence side), instead of every validating class. */
    val firstClassOnly: Boolean = false,
    /** CLASS_NEUTRALIZE: known class name tried when string evidence
     *  finds no candidate (Pairip's LicenseClient). */
    val fallbackOwner: String = "",
    /** CLASS_NEUTRALIZE: one name substring per line, matched
     *  case-insensitively against declared method names. */
    val namePatterns: String = "",
    /** CONTROLLER: the single parameter type of the controller's
     *  navigation-style methods (Pydroid's NavigationView). */
    val parameterClass: String = "",
    /** CONTROLLER: skip owners whose class name contains this text
     *  (Pydroid excludes Activity owners). */
    val excludeOwnerContains: String = "",
    /**
     * Discovery only: resolve and cache as usual, but install only after
     * the target Application.onCreate returns. Grafika's nativeInit
     * compares Java premium state with its native snapshot during
     * onCreate and opens the integrity activity on a mismatch, so its
     * premium rules must not be live yet; the built-in hook deferred
     * exactly this way. Non-deferred sibling rules (Pairip) install at
     * the earliest opportunity instead.
     */
    val deferUntilAppInit: Boolean = false,
) {
    val isDiscovery: Boolean
        get() = lookup == Lookup.CLASS_BOOLEANS || lookup == Lookup.TEXT_NAME ||
            lookup == Lookup.CLASS_NEUTRALIZE || lookup == Lookup.CONTROLLER

    /** Discovery string evidence, one required string per line. */
    fun needles(): List<String> =
        needle.lines().map(String::trim).filter(String::isNotEmpty)

    fun patterns(): List<String> =
        namePatterns.lines().map(String::trim).filter(String::isNotEmpty)

    fun problem(): String? {
        val normalizedClass = owner.trim().removePrefix("L").takeIf { owner.trim().endsWith(';') }
            ?.removeSuffix(";")?.replace('/', '.') ?: owner.trim()
        if (name.isBlank()) return "Give this rule a name."
        if (group.isNotEmpty() && !Regex("[A-Za-z0-9_-]{1,64}").matches(group))
            return "Group may use letters, digits, - and _ (up to 64 characters)."
        for ((field, limit) in listOf(
            maxClasses to DiscoveryRules.MAX_CLASSES_LIMIT,
            maxPerClass to DiscoveryRules.MAX_PER_CLASS_LIMIT,
            maxTotal to DiscoveryRules.MAX_TOTAL_LIMIT,
        )) {
            if (field.isNotEmpty() && (field.toIntOrNull() ?: 0) !in 1..limit)
                return "Discovery caps must be whole numbers between 1 and $limit."
        }
        if (!isDiscovery && (anchorMethod.isNotEmpty() || firstClassOnly ||
                fallbackOwner.isNotEmpty() || namePatterns.isNotEmpty() ||
                parameterClass.isNotEmpty() || excludeOwnerContains.isNotEmpty() ||
                deferUntilAppInit))
            return "Discovery fields apply to discovery rules only."
        if (isDiscovery) {
            if (targetKind != TargetKind.METHOD)
                return "Discovery rules target methods, not constructors."
            if (selection != Selection.ALL)
                return "Discovery rules install every selected target; use All selection."
            if (owner.isNotBlank())
                return "Discovery finds the class by evidence; leave the class name empty."
            if (condition.isNotBlank() || opcodes.isNotBlank() || matchParameters ||
                count.isNotEmpty() || flags.isNotEmpty())
                return "Discovery rules do not combine with condition, opcodes, parameters, count or flags."
            if (needles().size > 8 || needles().any { it.length > 256 })
                return "Discovery string evidence is capped at 8 strings of 256 characters."
            when (lookup) {
                Lookup.CLASS_BOOLEANS -> {
                    if (method.isNotBlank())
                        return "Class discovery hooks every eligible boolean method; leave the method name empty."
                    if (action !in setOf(Action.TRUE, Action.FALSE))
                        return "Class discovery forces boolean methods; use Return true or Return false."
                    if (returnType.isNotBlank() && returnType.trim() !in setOf("boolean", "Z"))
                        return "Class discovery return type must be boolean."
                    if (fallbackOwner.isNotEmpty() || namePatterns.isNotEmpty() ||
                        parameterClass.isNotEmpty() || excludeOwnerContains.isNotEmpty())
                        return "Fallback, name patterns and controller fields belong to other discovery rules."
                    if (anchorMethod.isNotEmpty()) {
                        if (!isIdentifier(anchorMethod.trim()))
                            return "Enter a valid anchor method name."
                        if (needles().isNotEmpty())
                            return "Anchor discovery replaces string evidence; clear the text or the anchor."
                    } else if (needles().isEmpty()) {
                        return "Enter the text to match, or an anchor method."
                    }
                }
                Lookup.TEXT_NAME -> {
                    if (needles().isEmpty()) return "Enter the text to match."
                    if (!isIdentifier(method.trim())) return "Enter a method name."
                    if (action !in setOf(Action.NULL, Action.SKIP))
                        return "Text + name discovery neutralizes methods; use Return null or Skip."
                    if (returnType.isNotBlank())
                        return "Text + name discovery accepts any void/reference return; leave the return type empty."
                    if (maxClasses.isNotEmpty() || maxPerClass.isNotEmpty())
                        return "Class caps apply to class discovery only."
                    if (anchorMethod.isNotEmpty() || firstClassOnly ||
                        fallbackOwner.isNotEmpty() || namePatterns.isNotEmpty() ||
                        parameterClass.isNotEmpty() || excludeOwnerContains.isNotEmpty())
                        return "Anchor, fallback, name patterns and controller fields belong to other discovery rules."
                    if (maxTotal.isNotEmpty() &&
                        (maxTotal.toIntOrNull() ?: 0) > DiscoveryRules.MAX_TARGETS_LIMIT)
                        return "Text + name discovery is capped at ${DiscoveryRules.MAX_TARGETS_LIMIT} targets."
                }
                Lookup.CLASS_NEUTRALIZE -> {
                    if (needles().isEmpty() && fallbackOwner.isBlank())
                        return "Enter the text to match, or a fallback class."
                    if (method.isNotBlank())
                        return "Class neutralization matches method names by pattern; leave the method name empty."
                    if (action !in setOf(Action.TRUE, Action.FALSE))
                        return "Class neutralization forces boolean methods and nulls the rest; use Return true or Return false."
                    if (returnType.isNotBlank())
                        return "Class neutralization accepts boolean/void/reference returns; leave the return type empty."
                    if (patterns().isEmpty() || patterns().size > 16 ||
                        patterns().any { !Regex("[A-Za-z_$][A-Za-z0-9_$]{0,63}").matches(it) })
                        return "Enter 1 to 16 method-name patterns, one per line."
                    if (fallbackOwner.isNotBlank() && !isClassName(fallbackOwner.trim()))
                        return "Enter a valid fallback class name."
                    if (maxClasses.isNotEmpty() || maxPerClass.isNotEmpty())
                        return "Class caps apply to class discovery only."
                    if (anchorMethod.isNotEmpty() || firstClassOnly ||
                        parameterClass.isNotEmpty() || excludeOwnerContains.isNotEmpty())
                        return "Anchor and controller fields belong to other discovery rules."
                    if (maxTotal.isNotEmpty() &&
                        (maxTotal.toIntOrNull() ?: 0) > DiscoveryRules.MAX_TARGETS_LIMIT)
                        return "Class neutralization is capped at ${DiscoveryRules.MAX_TARGETS_LIMIT} targets."
                }
                Lookup.CONTROLLER -> {
                    if (needles().isNotEmpty())
                        return "Controller discovery uses parameter evidence; clear the text."
                    if (method.isNotBlank())
                        return "Controller discovery finds methods by parameter type; leave the method name empty."
                    if (action !in setOf(Action.TRUE, Action.FALSE))
                        return "Controller discovery forces boolean methods and nulls parameter methods; use Return true or Return false."
                    if (returnType.isNotBlank())
                        return "Controller discovery accepts boolean/void returns; leave the return type empty."
                    if (!isClassName(parameterClass.trim()))
                        return "Enter the controller parameter class."
                    if (excludeOwnerContains.length > 64 ||
                        excludeOwnerContains.any { it == '\n' || it == '\r' })
                        return "Owner exclusion is capped at 64 characters on one line."
                    if (anchorMethod.isNotEmpty() || firstClassOnly ||
                        fallbackOwner.isNotEmpty() || namePatterns.isNotEmpty())
                        return "Anchor, fallback and name-pattern fields belong to other discovery rules."
                }
                else -> Unit
            }
        }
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

    /**
     * Compact document form: fields holding their default (or empty)
     * value are omitted, and [from] fills them back on import. This
     * keeps exported/shared/catalog JSON readable instead of padding
     * every rule with `"index": ""`-style noise. The one empty value
     * that is meaningful — Return text with empty text — is kept.
     */
    fun json(): JSONObject {
        val json = JSONObject().put("name", name)
        if (lookup != Lookup.EXACT) json.put("lookup", lookup.name)
        if (owner.isNotEmpty()) json.put("owner", owner)
        if (method.isNotEmpty()) json.put("method", method)
        if (needle.isNotEmpty()) json.put("needle", needle)
        if (parameters.isNotEmpty()) json.put("parameters", parameters)
        if (matchParameters) json.put("matchParameters", true)
        if (consecutive) json.put("consecutive", true)
        if (returnType.isNotEmpty()) json.put("returnType", returnType)
        if (flags.isNotEmpty()) json.put("flags", JSONArray(flags.sorted()))
        if (selection != Selection.UNIQUE) json.put("selection", selection.name)
        if (index.isNotEmpty()) json.put("index", index)
        if (action != Action.SKIP) json.put("action", action.name)
        if (value.isNotEmpty() || action == Action.TEXT) json.put("value", value)
        if (count.isNotEmpty()) json.put("count", count)
        if (opcodes.isNotEmpty()) json.put("opcodes", opcodes)
        if (!enabled) json.put("enabled", false)
        if (targetKind != TargetKind.METHOD) json.put("targetKind", targetKind.name)
        if (condition.isNotEmpty()) json.put("condition", condition)
        if (trace) json.put("trace", true)
        if (group.isNotEmpty()) json.put("group", group)
        if (maxClasses.isNotEmpty()) json.put("maxClasses", maxClasses)
        if (maxPerClass.isNotEmpty()) json.put("maxPerClass", maxPerClass)
        if (maxTotal.isNotEmpty()) json.put("maxTotal", maxTotal)
        if (!excludeLibraryClasses) json.put("excludeLibraryClasses", false)
        if (anchorMethod.isNotEmpty()) json.put("anchorMethod", anchorMethod)
        if (firstClassOnly) json.put("firstClassOnly", true)
        if (fallbackOwner.isNotEmpty()) json.put("fallbackOwner", fallbackOwner)
        if (namePatterns.isNotEmpty()) json.put("namePatterns", namePatterns)
        if (parameterClass.isNotEmpty()) json.put("parameterClass", parameterClass)
        if (excludeOwnerContains.isNotEmpty()) json.put("excludeOwnerContains", excludeOwnerContains)
        if (deferUntilAppInit) json.put("deferUntilAppInit", true)
        return json
    }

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

        /** Optional boolean that rejects non-boolean JSON instead of
         *  silently coercing it: a mistyped defer flag would install
         *  premium hooks before the target finished initializing. */
        private fun strictBoolean(j: JSONObject, key: String): Boolean {
            if (!j.has(key) || j.isNull(key)) return false
            val value = j.get(key)
            require(value is Boolean) { "$key must be true or false." }
            return value
        }

        fun from(j: JSONObject): HookRule {
            // Omitted fields take the HookRule defaults, matching the
            // compact form json() writes; full documents from older
            // exports and the catalog parse exactly as before.
            val flags = j.optJSONArray("flags")?.let(::strings)?.toSet().orEmpty()
            require(flags.all { it in allowedFlags }) { "Unknown access flag." }
            return HookRule(j.getString("name"),
                Lookup.valueOf(j.optString("lookup", Lookup.EXACT.name)),
                j.optString("owner"), j.optString("method"), j.optString("needle"),
                j.optString("parameters"), j.optBoolean("matchParameters", false),
                j.optBoolean("consecutive", false),
                j.optString("returnType"), flags,
                Selection.valueOf(j.optString("selection", Selection.UNIQUE.name)),
                j.optString("index"),
                Action.valueOf(j.optString("action", Action.SKIP.name)),
                j.optString("value"), j.optString("count"), j.optString("opcodes"),
                j.optBoolean("enabled", true),
                runCatching { TargetKind.valueOf(j.optString("targetKind", "METHOD")) }.getOrDefault(TargetKind.METHOD),
                j.optString("condition"), j.optBoolean("trace", false),
                j.optString("group"), j.optString("maxClasses"), j.optString("maxPerClass"),
                j.optString("maxTotal"), j.optBoolean("excludeLibraryClasses", true),
                j.optString("anchorMethod"), j.optBoolean("firstClassOnly", false),
                j.optString("fallbackOwner"), j.optString("namePatterns"),
                j.optString("parameterClass"), j.optString("excludeOwnerContains"),
                strictBoolean(j, "deferUntilAppInit"))
        }
    }
}

internal fun strings(a: JSONArray) = (0 until a.length()).map(a::getString)

/**
 * Where a library configuration came from, when it was imported from a
 * catalog. Library bookkeeping only: it is stored beside the config in
 * the local library file, never inside the exported/runtime document,
 * so sharing a config does not share (or forge) its update source.
 * Manually imported or hand-written configs have no origin and are
 * never checked for catalog updates.
 */
internal data class ConfigOrigin(
    val catalogUrl: String,
    val entryUrl: String,
    val entryName: String,
    val version: String,
    // Catalog display metadata captured at import/update time; blank
    // when the catalog omitted it or the config predates this field.
    val author: String = "",
    val testedAppVersion: String = "",
    // True when this config was applied from a catalog template to a
    // user-chosen target; updates then keep that target and name.
    val template: Boolean = false,
) {
    fun json() = JSONObject().put("catalogUrl", catalogUrl).put("entryUrl", entryUrl)
        .put("entryName", entryName).put("version", version)
        .also { json ->
            if (author.isNotEmpty()) json.put("author", author)
            if (testedAppVersion.isNotEmpty()) json.put("testedAppVersion", testedAppVersion)
            if (template) json.put("template", true)
        }

    companion object {
        /** Lenient reader for our own library file: a damaged origin
         *  drops update tracking, never the configuration itself. */
        fun from(j: JSONObject?): ConfigOrigin? {
            if (j == null) return null
            fun text(key: String) = (j.opt(key) as? String)?.trim().orEmpty()
            val origin = ConfigOrigin(text("catalogUrl"), text("entryUrl"),
                text("entryName"), text("version"),
                author = text("author").take(100),
                testedAppVersion = text("testedAppVersion").take(100),
                template = j.optBoolean("template", false))
            val valid = origin.catalogUrl.startsWith("https://") &&
                origin.entryUrl.startsWith("https://") &&
                origin.entryName.isNotEmpty() && origin.version.isNotEmpty() &&
                listOf(origin.catalogUrl, origin.entryUrl, origin.entryName, origin.version)
                    .all { it.length <= 2048 }
            return origin.takeIf { valid }
        }
    }
}

internal data class HookConfig(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val packages: String = "",
    val rules: List<HookRule> = emptyList(),
    val selected: Boolean = false,
    val mainProcessOnly: Boolean = false,
    val origin: ConfigOrigin? = null,
) {
    fun targets() = packages.lines().map(String::trim).filter(String::isNotEmpty).distinct()
    fun problem(): String? {
        if (name.isBlank()) return "Give this configuration a name."
        if (targets().isEmpty() || targets().any { !packageName.matches(it) }) return "Enter a valid app package on each line."
        if (rules.isEmpty()) return "Add at least one rule."
        for ((i, rule) in rules.withIndex()) rule.problem()?.let { return "Rule ${i + 1}: $it" }
        return null
    }

    fun json(): JSONObject {
        val json = JSONObject().put("format", "umbra.hooks").put("schemaVersion", 1)
            .put("name", name.trim()).put("packages", JSONArray(targets()))
        if (mainProcessOnly) json.put("mainProcessOnly", true)
        return json.put("rules", JSONArray().also { a -> rules.forEach { a.put(it.json()) } })
    }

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
