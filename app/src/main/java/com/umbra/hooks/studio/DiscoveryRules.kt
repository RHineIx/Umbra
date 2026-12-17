package com.umbra.hooks.studio

import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.result.ClassData
import org.luckypray.dexkit.result.MethodData
import java.lang.reflect.Method

/**
 * Discovery-grade rule selection for the custom-hook engine.
 *
 * Premium configurations do not hook one pre-named method: they
 * discover classes/methods with DexKit evidence and then force every
 * eligible boolean getter of the discovered classes, or neutralize
 * every plausible lifecycle/license candidate. These pure rules give
 * configuration files that power, parameterized by the rule's caps
 * instead of hard-coded per app. Selection policy: each piece of
 * evidence stands on its own (no
 * uniqueness-or-nothing), abstract/synthetic/bridge and (by default)
 * library classes are excluded, caps bound the blast radius, and every
 * rejected candidate carries a diagnostic reason.
 */
internal object DiscoveryRules {
    const val DEFAULT_MAX_CLASSES = 4
    const val DEFAULT_MAX_PER_CLASS = 64
    const val DEFAULT_MAX_TOTAL_BOOLEANS = 128
    const val DEFAULT_MAX_TARGETS = 8
    const val DEFAULT_MAX_NEUTRALIZE = 32
    const val DEFAULT_MAX_CONTROLLERS = 8
    /** Navigation-style methods per controller; the built-in hook had
     *  no cap, this only bounds pathological classes. */
    const val MAX_NAV_PER_CONTROLLER = 32
    const val MAX_CLASSES_LIMIT = 16
    const val MAX_PER_CLASS_LIMIT = 128
    const val MAX_TOTAL_LIMIT = 256
    const val MAX_TARGETS_LIMIT = 64
    private const val MAX_CLASS_METHODS = 4096
    private const val MAX_CANDIDATES = 8192

    // Dex access flags (identical values in reflection modifiers).
    private const val FLAG_ABSTRACT = 0x0400
    private const val FLAG_BRIDGE = 0x0040
    private const val FLAG_SYNTHETIC = 0x1000

    private val libraryPrefixes = listOf(
        "android.", "androidx.", "com.google.", "java.", "javax.", "kotlin.", "kotlinx."
    )
    private val primitiveReturns = setOf(
        "boolean", "byte", "char", "short", "int", "long", "float", "double"
    )

    data class MethodEvidence(
        val owner: String,
        val name: String,
        val params: List<String>,
        val returns: String,
        val modifiers: Int,
    )

    data class ClassEvidence(val name: String, val methods: List<MethodEvidence>)

    /** One validated class plus the exact boolean methods to force. */
    data class ClassTarget(val owner: String, val booleanMethods: List<String>)

    data class MethodTarget(val owner: String, val method: String, val params: List<String>)

    /** One controller class: parameter methods to null plus boolean
     *  getters to force, installed all-or-none per controller. */
    data class ControllerTarget(
        val owner: String,
        val navMethods: List<String>,
        val booleanMethods: List<String>,
    )

    data class Selection<T>(val value: T, val diagnostics: List<String>)

    fun isLibraryClass(name: String): Boolean = libraryPrefixes.any { name.startsWith(it) }

    private fun isAbstract(m: MethodEvidence) = m.modifiers and FLAG_ABSTRACT != 0
    private fun isSyntheticOrBridge(m: MethodEvidence) =
        m.modifiers and (FLAG_SYNTHETIC or FLAG_BRIDGE) != 0

    /**
     * Shape shared by discovery evidence and reflection re-validation at
     * install/cache time. Static/native getters stay eligible (a premium
     * check may legitimately be either); abstract/synthetic/bridge never
     * are. Same rule as the built-in hooks.
     */
    fun eligibleBooleanShape(modifiers: Int, paramCount: Int, returnsBoolean: Boolean): Boolean =
        paramCount == 0 && returnsBoolean &&
            modifiers and FLAG_ABSTRACT == 0 &&
            modifiers and (FLAG_SYNTHETIC or FLAG_BRIDGE) == 0

    // Identifier rules for discovered owners/methods.
    private fun member(s: String) = s.matches(Regex("[A-Za-z_$][A-Za-z0-9_$]*"))
    private fun validOwner(s: String) = s.isNotEmpty() && s.split('.').all(::member)

    /** DexKit type name: primitive, dotted class name, or array of either. */
    private fun validTypeName(s: String): Boolean {
        if (s == "void") return true
        val base = s.removeSuffix("[]")
        if (base == "void") return false
        return base in primitiveReturns || validOwner(base)
    }

    /** The exact forceable boolean getters of [owner], or null with a reason. */
    fun eligibleBooleanMethods(
        owner: ClassEvidence,
        maxPerClass: Int,
        diagnostics: MutableList<String>? = null,
    ): List<String>? {
        if (owner.methods.size > MAX_CLASS_METHODS) {
            diagnostics?.add("${owner.name}: ${owner.methods.size} declared methods " +
                "over cap $MAX_CLASS_METHODS")
            return null
        }
        val names = owner.methods
            .filter {
                it.owner == owner.name &&
                    eligibleBooleanShape(it.modifiers, it.params.size, it.returns == "boolean")
            }
            .map { it.name }
            .distinct()
            .filter(::member)
            .sorted()
        if (names.isEmpty()) {
            diagnostics?.add("${owner.name}: no eligible no-arg boolean methods")
            return null
        }
        if (names.size > maxPerClass) {
            diagnostics?.add("${owner.name}: ${names.size} boolean methods over cap $maxPerClass")
            return null
        }
        return names
    }

    /**
     * Class discovery (Lookup.CLASS_BOOLEANS): every class the DexKit
     * string evidence produced that validates, bounded by [maxClasses]
     * and the total boolean cap. Extra candidates are named in
     * diagnostics instead of vetoing the whole rule — the behaviour that
     * works on real builds.
     */
    fun classBooleans(
        candidates: List<ClassEvidence>,
        maxClasses: Int,
        maxPerClass: Int,
        maxTotal: Int,
        excludeLibraryClasses: Boolean,
        firstClassOnly: Boolean = false,
    ): Selection<List<ClassTarget>> {
        val diagnostics = mutableListOf<String>()
        val targets = mutableListOf<ClassTarget>()
        var total = 0
        val ordered = candidates.distinctBy { it.name }.sortedBy { it.name }
        for ((index, candidate) in ordered.withIndex()) {
            val target = classTarget(candidate, maxPerClass, excludeLibraryClasses, diagnostics)
                ?: continue
            if (targets.size >= maxClasses) {
                diagnostics.add("${candidate.name}: over $maxClasses discovered classes, skipped")
                continue
            }
            if (total + target.booleanMethods.size > maxTotal) {
                diagnostics.add("${candidate.name}: boolean total would exceed $maxTotal, skipped")
                continue
            }
            targets.add(target)
            total += target.booleanMethods.size
            if (firstClassOnly) {
                val rest = ordered.drop(index + 1).map { it.name }
                if (rest.isNotEmpty()) diagnostics.add(
                    "${ordered.size} class candidates; using the first that validates " +
                        "(${target.owner}), not $rest")
                break
            }
        }
        if (candidates.isEmpty()) diagnostics.add("no class uses the discovery string")
        return Selection(targets, diagnostics)
    }

    private fun classTarget(
        candidate: ClassEvidence,
        maxPerClass: Int,
        excludeLibraryClasses: Boolean,
        diagnostics: MutableList<String>,
    ): ClassTarget? {
        if (excludeLibraryClasses && isLibraryClass(candidate.name)) {
            diagnostics.add("${candidate.name}: library class excluded")
            return null
        }
        if (!validOwner(candidate.name)) {
            diagnostics.add("${candidate.name}: invalid class name")
            return null
        }
        val methods = eligibleBooleanMethods(candidate, maxPerClass, diagnostics) ?: return null
        return ClassTarget(candidate.name, methods)
    }

    /**
     * Anchor discovery (Grafika native side): [anchorMethods] are the
     * DexKit matches for the named boolean method, [classes] their
     * expanded owners. The first validating owner (deterministic order)
     * is taken; extra owners are diagnostics, never a veto. When the
     * class as a whole does not validate (e.g. boolean cap) but the
     * anchor itself is an eligible no-arg boolean getter, the anchor
     * alone is hooked rather than nothing.
     */
    fun anchorClassBooleans(
        anchorMethods: List<MethodEvidence>,
        classes: List<ClassEvidence>,
        anchorName: String,
        maxPerClass: Int,
        excludeLibraryClasses: Boolean,
    ): Selection<List<ClassTarget>> {
        val diagnostics = mutableListOf<String>()
        val candidates = anchorMethods.filter { candidate ->
            val reason = when {
                candidate.name != anchorName -> "not named $anchorName"
                candidate.returns != "boolean" ->
                    "return ${candidate.returns} is not boolean"
                isAbstract(candidate) -> "abstract"
                isSyntheticOrBridge(candidate) -> "synthetic/bridge"
                else -> null
            }
            if (reason != null) {
                diagnostics.add("${candidate.owner}.${candidate.name} rejected: $reason")
            }
            reason == null
        }
        if (candidates.isEmpty()) diagnostics.add("no $anchorName candidate")
        val owners = candidates.map { it.owner }.distinct().sorted()
        if (owners.size > 1) {
            diagnostics.add("${owners.size} anchor owners $owners; " +
                "using the first that validates")
        }
        for (ownerName in owners) {
            val ownerClass = classes.firstOrNull { it.name == ownerName }
            if (ownerClass == null) {
                diagnostics.add("$ownerName: DexKit could not expand the class")
                continue
            }
            val target = classTarget(ownerClass, maxPerClass, excludeLibraryClasses, diagnostics)
            if (target != null) return Selection(listOf(target), diagnostics)
            val anchor = candidates.firstOrNull {
                it.owner == ownerName && it.params.isEmpty() &&
                    eligibleBooleanShape(it.modifiers, 0, true)
            }
            if (anchor != null && validOwner(ownerName) &&
                !(excludeLibraryClasses && isLibraryClass(ownerName))) {
                diagnostics.add("$ownerName: class did not validate; " +
                    "hooking $anchorName alone")
                return Selection(
                    listOf(ClassTarget(ownerName, listOf(anchorName))), diagnostics)
            }
        }
        return Selection(emptyList(), diagnostics)
    }

    /**
     * Owner choice for class neutralization (Pairip): the first valid
     * candidate in deterministic order; ambiguity is reported, never a
     * veto. Null means no candidate, so the known-name fallback applies.
     */
    fun firstOwner(classNames: List<String>): Selection<String?> {
        val distinct = classNames.distinct().filter { validOwner(it) }.sorted()
        val diagnostics = mutableListOf<String>()
        if (distinct.size > 1) diagnostics.add(
            "${distinct.size} class candidates $distinct; using ${distinct.first()}")
        if (distinct.isEmpty()) diagnostics.add("no class candidate")
        return Selection(distinct.firstOrNull(), diagnostics)
    }

    /**
     * Name-matched methods to neutralize, selected from the resolved
     * class's declared methods in declaration order. Only
     * boolean/void/reference returns: returning null from another
     * primitive would throw inside the target. Over the cap the first
     * [maxTotal] are taken rather than none.
     */
    fun neutralizeMethods(
        methods: List<MethodEvidence>,
        patterns: List<String>,
        maxTotal: Int,
    ): List<MethodEvidence> = methods.filter { m ->
        !isAbstract(m) && !isSyntheticOrBridge(m) &&
            (m.returns == "boolean" || m.returns !in primitiveReturns) &&
            patterns.any { m.name.contains(it, ignoreCase = true) }
    }.take(maxTotal)

    fun matchesPatterns(name: String, patterns: List<String>): Boolean =
        patterns.any { name.contains(it, ignoreCase = true) }

    /**
     * Controller discovery (Pydroid): every non-library owner (minus
     * [excludeOwnerContains]) that declares a ([parameterClass]) -> void
     * method. All such methods are neutralized and the class's boolean
     * getters forced; a controller with no boolean getters (or over the
     * per-class cap) still gets its parameter methods hooked. Boolean
     * totals and controller count are capped with diagnostics.
     */
    fun controllers(
        navMethods: List<MethodEvidence>,
        classes: List<ClassEvidence>,
        parameterClass: String,
        excludeOwnerContains: String,
        maxClasses: Int,
        maxPerClass: Int,
        maxTotalBooleans: Int,
        excludeLibraryClasses: Boolean,
    ): Selection<List<ControllerTarget>> {
        val diagnostics = mutableListOf<String>()
        val byName = classes.associateBy { it.name }
        val navByOwner = navMethods
            .filter { candidate ->
                val where = "${candidate.owner}.${candidate.name}"
                val reason = when {
                    candidate.params != listOf(parameterClass) -> "unexpected parameters"
                    candidate.returns != "void" -> "return ${candidate.returns} is not void"
                    isAbstract(candidate) -> "abstract"
                    isSyntheticOrBridge(candidate) -> "synthetic/bridge"
                    !member(candidate.name) -> "invalid method name"
                    excludeLibraryClasses && isLibraryClass(candidate.owner) ->
                        "library class excluded"
                    excludeOwnerContains.isNotEmpty() &&
                        excludeOwnerContains in candidate.owner ->
                        "owner contains '$excludeOwnerContains', excluded"
                    !validOwner(candidate.owner) -> "invalid class name"
                    else -> null
                }
                if (reason != null) diagnostics.add("$where rejected: $reason")
                reason == null
            }
            .groupBy { it.owner }

        val controllers = mutableListOf<ControllerTarget>()
        var total = 0
        for ((ownerName, navs) in navByOwner.toSortedMap()) {
            val owner = byName[ownerName]
            if (owner == null) {
                diagnostics.add("$ownerName: DexKit could not expand the class, skipped")
                continue
            }
            if (controllers.size >= maxClasses) {
                diagnostics.add("$ownerName: over $maxClasses controllers, skipped")
                continue
            }
            val booleans = eligibleBooleanMethods(owner, maxPerClass, diagnostics)
                ?: emptyList()
            if (total + booleans.size > maxTotalBooleans) {
                diagnostics.add("$ownerName: boolean total would exceed " +
                    "$maxTotalBooleans, skipped")
                continue
            }
            total += booleans.size
            val navNames = navs.map { it.name }.distinct().sorted()
            if (navNames.size > MAX_NAV_PER_CONTROLLER) diagnostics.add(
                "$ownerName: ${navNames.size} parameter methods over cap " +
                    "$MAX_NAV_PER_CONTROLLER, trimmed")
            controllers.add(ControllerTarget(
                ownerName, navNames.take(MAX_NAV_PER_CONTROLLER), booleans))
        }
        if (navMethods.isEmpty()) diagnostics.add("no ($parameterClass) -> void method found")
        return Selection(controllers, diagnostics)
    }

    /**
     * Method discovery (Lookup.TEXT_NAME): every candidate with the
     * configured name whose return type tolerates the action, whatever
     * its parameters. NULL tolerates void or reference returns (the
     * Showly lifecycle shape: onStart(LifecycleOwner)); SKIP only void.
     * Abstract/synthetic/bridge and (by default) library owners are
     * excluded.
     */
    fun textNameMethods(
        candidates: List<MethodEvidence>,
        methodName: String,
        action: Action,
        maxTargets: Int,
        excludeLibraryClasses: Boolean,
    ): Selection<List<MethodTarget>> {
        val diagnostics = mutableListOf<String>()
        val targets = mutableListOf<MethodTarget>()
        for (candidate in candidates.distinct().sortedWith(
            compareBy({ it.owner }, { it.params.joinToString(",") }))) {
            val where = "${candidate.owner}.${candidate.name}" +
                "(${candidate.params.joinToString(",")}):${candidate.returns}"
            val reason = when {
                candidate.name != methodName -> "not named $methodName"
                action == Action.SKIP && candidate.returns != "void" ->
                    "SKIP needs a void return, not ${candidate.returns}"
                action == Action.NULL && candidate.returns in primitiveReturns ->
                    "primitive return ${candidate.returns} cannot be replaced with null"
                isAbstract(candidate) -> "abstract"
                isSyntheticOrBridge(candidate) -> "synthetic/bridge"
                excludeLibraryClasses && isLibraryClass(candidate.owner) ->
                    "library class excluded"
                !validOwner(candidate.owner) -> "invalid class name"
                !candidate.params.all(::validTypeName) -> "invalid parameter type"
                else -> null
            }
            if (reason != null) {
                diagnostics.add("$where rejected: $reason")
                continue
            }
            if (targets.size >= maxTargets) {
                diagnostics.add("$where skipped: over $maxTargets targets")
                continue
            }
            targets.add(MethodTarget(candidate.owner, candidate.name, candidate.params))
        }
        if (candidates.isEmpty()) diagnostics.add("no $methodName candidate uses the discovery string")
        return Selection(targets, diagnostics)
    }

    fun caps(rule: HookRule): Caps = Caps(
        maxClasses = rule.maxClasses.toIntOrNull()
            ?: if (rule.lookup == Lookup.CONTROLLER) DEFAULT_MAX_CONTROLLERS
               else DEFAULT_MAX_CLASSES,
        maxPerClass = rule.maxPerClass.toIntOrNull() ?: DEFAULT_MAX_PER_CLASS,
        maxTotal = rule.maxTotal.toIntOrNull() ?: when (rule.lookup) {
            Lookup.TEXT_NAME -> DEFAULT_MAX_TARGETS
            Lookup.CLASS_NEUTRALIZE -> DEFAULT_MAX_NEUTRALIZE
            else -> DEFAULT_MAX_TOTAL_BOOLEANS
        },
    )

    data class Caps(val maxClasses: Int, val maxPerClass: Int, val maxTotal: Int)
}

/** DexKit discovery search shared by runtime installation and preview. */
internal object DiscoverySearch {
    data class Result(
        val methods: List<Method>,
        val diagnostics: List<String>,
        /** True when some selected target could not be resolved by reflection. */
        val partial: Boolean,
    )

    fun isDiscovery(rule: HookRule): Boolean = rule.isDiscovery

    fun find(dex: DexKitBridge, rule: HookRule, loader: ClassLoader): Result =
        when (rule.lookup) {
            Lookup.CLASS_BOOLEANS -> classBooleans(dex, rule, loader)
            Lookup.TEXT_NAME -> textName(dex, rule, loader)
            Lookup.CLASS_NEUTRALIZE -> classNeutralize(dex, rule, loader)
            Lookup.CONTROLLER -> controller(dex, rule, loader)
            else -> error("${rule.lookup} is not a discovery lookup")
        }

    private fun classBooleans(dex: DexKitBridge, rule: HookRule, loader: ClassLoader): Result {
        val caps = DiscoveryRules.caps(rule)
        val selection = if (rule.anchorMethod.isNotBlank()) {
            val anchorMethods = dex.findMethod {
                matcher {
                    name(rule.anchorMethod.trim())
                    returnType("boolean")
                }
            }
            if (anchorMethods.size > 8192) throw TooManyMatchesException(
                "Discovery returned too many anchor methods; narrow the rule.")
            val classes = anchorMethods.mapNotNull { it.declaredClass }
                .distinctBy { it.name }
            DiscoveryRules.anchorClassBooleans(
                anchorMethods.map { it.toEvidence() },
                classes.map { it.toEvidence() },
                rule.anchorMethod.trim(), caps.maxPerClass,
                rule.excludeLibraryClasses,
            )
        } else {
            val candidates = dex.findClass {
                matcher { usingStrings(*rule.needles().toTypedArray()) }
            }
            if (candidates.size > 8192) throw TooManyMatchesException(
                "Discovery returned too many classes; narrow the string.")
            DiscoveryRules.classBooleans(
                candidates.map { it.toEvidence() },
                caps.maxClasses, caps.maxPerClass, caps.maxTotal,
                rule.excludeLibraryClasses, rule.firstClassOnly,
            )
        }
        return resolveClassTargets(selection, loader)
    }

    private fun resolveClassTargets(
        selection: DiscoveryRules.Selection<List<DiscoveryRules.ClassTarget>>,
        loader: ClassLoader,
    ): Result {
        val diagnostics = selection.diagnostics.toMutableList()
        val methods = mutableListOf<Method>()
        var partial = false
        for (target in selection.value) {
            // Resolve every listed method of the class first; a class
            // that does not resolve exactly as validated contributes
            // nothing (all-or-none per class, as in the built-in hook).
            val resolved = runCatching {
                val clazz = loader.loadClass(target.owner)
                target.booleanMethods.map { name ->
                    clazz.getDeclaredMethod(name).also { method ->
                        require(DiscoveryRules.eligibleBooleanShape(
                            method.modifiers, method.parameterCount,
                            method.returnType == Boolean::class.javaPrimitiveType
                        )) { "Unexpected shape for ${target.owner}.$name" }
                    }
                }
            }.getOrElse { error ->
                partial = true
                diagnostics.add("${target.owner}: did not resolve as validated " +
                    "(${error.javaClass.simpleName}), skipped")
                emptyList()
            }
            methods += resolved
        }
        return Result(methods, diagnostics, partial)
    }

    private fun classNeutralize(dex: DexKitBridge, rule: HookRule, loader: ClassLoader): Result {
        val diagnostics = mutableListOf<String>()
        var owner: String? = null
        if (rule.needles().isNotEmpty()) {
            val candidates = dex.findClass {
                matcher { usingStrings(*rule.needles().toTypedArray()) }
            }
            if (candidates.size > 8192) throw TooManyMatchesException(
                "Discovery returned too many classes; narrow the string.")
            val decision = DiscoveryRules.firstOwner(candidates.map { it.name })
            diagnostics += decision.diagnostics
            owner = decision.value
        }
        if (owner == null) {
            owner = rule.fallbackOwner.trim().ifEmpty { null }
            if (owner != null) diagnostics.add(
                "no string-evidence candidate; trying known class $owner")
        }
        if (owner == null) return Result(emptyList(), diagnostics, partial = false)
        return neutralizeClass(owner, rule, loader, diagnostics)
    }

    /**
     * Known-class neutralization without a DexKit scan, so a Pairip-style
     * rule installs at the earliest opportunity on a cache miss instead
     * of waiting for background discovery. Discovery still runs later
     * and may add the obfuscated candidate; identical targets dedupe.
     */
    fun fallbackNeutralize(rule: HookRule, loader: ClassLoader): Result {
        val owner = rule.fallbackOwner.trim()
        if (owner.isEmpty()) return Result(emptyList(), emptyList(), partial = false)
        return neutralizeClass(owner, rule, loader,
            mutableListOf("installing known class $owner before discovery"))
    }

    private fun neutralizeClass(
        owner: String,
        rule: HookRule,
        loader: ClassLoader,
        diagnostics: MutableList<String>,
    ): Result {
        val clazz = runCatching { loader.loadClass(owner) }.getOrElse { error ->
            diagnostics.add("$owner: class not found " +
                "(${error.javaClass.simpleName}); assuming removed or fully obfuscated")
            return Result(emptyList(), diagnostics, partial = false)
        }
        val declared = clazz.declaredMethods.toList()
        val evidence = declared.map { method ->
            DiscoveryRules.MethodEvidence(
                owner = clazz.name,
                name = method.name,
                params = method.parameterTypes.map { it.name },
                returns = when (method.returnType) {
                    Void.TYPE -> "void"
                    Boolean::class.javaPrimitiveType -> "boolean"
                    else -> method.returnType.name
                },
                modifiers = method.modifiers,
            )
        }
        val caps = DiscoveryRules.caps(rule)
        val chosen = DiscoveryRules.neutralizeMethods(evidence, rule.patterns(), caps.maxTotal)
        if (chosen.isEmpty()) diagnostics.add(
            "$owner: no name-matched license methods among ${declared.size} declared methods")
        val chosenSet = chosen.toSet()
        val methods = declared.filterIndexed { index, _ -> evidence[index] in chosenSet }
        return Result(methods, diagnostics, partial = false)
    }

    private fun controller(dex: DexKitBridge, rule: HookRule, loader: ClassLoader): Result {
        val parameterClass = rule.parameterClass.trim()
        val navMethods = dex.findMethod {
            matcher { paramTypes(parameterClass); returnType("void") }
        }
        if (navMethods.size > 8192) throw TooManyMatchesException(
            "Discovery returned too many controller methods; narrow the rule.")
        val classes = navMethods.mapNotNull { it.declaredClass }.distinctBy { it.name }
        val caps = DiscoveryRules.caps(rule)
        val selection = DiscoveryRules.controllers(
            navMethods.map { it.toEvidence() },
            classes.map { it.toEvidence() },
            parameterClass, rule.excludeOwnerContains,
            caps.maxClasses, caps.maxPerClass, caps.maxTotal,
            rule.excludeLibraryClasses,
        )
        val diagnostics = selection.diagnostics.toMutableList()
        val methods = mutableListOf<Method>()
        var partial = false
        for (target in selection.value) {
            // Resolve nav methods and boolean getters first; hook the
            // whole controller or none of it.
            val resolved = runCatching {
                val clazz = loader.loadClass(target.owner)
                val paramClass = loader.loadClass(parameterClass)
                val nav = target.navMethods.map { name ->
                    clazz.getDeclaredMethod(name, paramClass).also {
                        require(it.returnType == Void.TYPE &&
                            !java.lang.reflect.Modifier.isAbstract(it.modifiers)) {
                            "Unexpected parameter method shape"
                        }
                    }
                }
                val booleans = target.booleanMethods.map { name ->
                    clazz.getDeclaredMethod(name).also { method ->
                        require(DiscoveryRules.eligibleBooleanShape(
                            method.modifiers, method.parameterCount,
                            method.returnType == Boolean::class.javaPrimitiveType
                        )) { "Unexpected shape for ${target.owner}.$name" }
                    }
                }
                nav + booleans
            }.getOrElse { error ->
                partial = true
                diagnostics.add("${target.owner}: did not resolve as validated " +
                    "(${error.javaClass.simpleName}), skipped")
                emptyList()
            }
            methods += resolved
        }
        return Result(methods, diagnostics, partial)
    }

    private fun textName(dex: DexKitBridge, rule: HookRule, loader: ClassLoader): Result {
        val candidates = dex.findMethod {
            matcher {
                name(rule.method.trim())
                usingStrings(*rule.needles().toTypedArray())
            }
        }
        if (candidates.size > 8192) throw TooManyMatchesException(
            "Discovery returned too many methods; narrow the matcher.")
        val caps = DiscoveryRules.caps(rule)
        val selection = DiscoveryRules.textNameMethods(
            candidates.map { it.toEvidence() },
            rule.method.trim(), rule.action, caps.maxTotal,
            rule.excludeLibraryClasses,
        )
        val diagnostics = selection.diagnostics.toMutableList()
        val methods = mutableListOf<Method>()
        var partial = false
        for (target in selection.value) {
            val resolved = runCatching {
                val paramTypes = target.params.map { resolveType(loader, it) }.toTypedArray()
                loader.loadClass(target.owner)
                    .getDeclaredMethod(target.method, *paramTypes).also { method ->
                        require(!method.returnType.isPrimitive ||
                            method.returnType == Void.TYPE) {
                            "Return ${method.returnType.name} cannot be replaced with null"
                        }
                        require(rule.action != Action.SKIP ||
                            method.returnType == Void.TYPE) {
                            "SKIP needs a void return"
                        }
                    }
            }.getOrElse { error ->
                partial = true
                diagnostics.add("${target.owner}.${target.method}: did not resolve " +
                    "(${error.javaClass.simpleName}), skipped")
                null
            }
            if (resolved != null) methods += resolved
        }
        return Result(methods, diagnostics, partial)
    }

    private fun resolveType(loader: ClassLoader, name: String): Class<*> = when (name) {
        "boolean" -> Boolean::class.javaPrimitiveType!!
        "byte" -> Byte::class.javaPrimitiveType!!
        "char" -> Char::class.javaPrimitiveType!!
        "short" -> Short::class.javaPrimitiveType!!
        "int" -> Int::class.javaPrimitiveType!!
        "long" -> Long::class.javaPrimitiveType!!
        "float" -> Float::class.javaPrimitiveType!!
        "double" -> Double::class.javaPrimitiveType!!
        "void" -> Void.TYPE
        else -> if (name.endsWith("[]")) {
            java.lang.reflect.Array.newInstance(
                resolveType(loader, name.removeSuffix("[]")), 0).javaClass
        } else loader.loadClass(name)
    }

    private fun MethodData.toEvidence() = DiscoveryRules.MethodEvidence(
        owner = className,
        name = name,
        params = paramTypeNames,
        returns = returnTypeName,
        modifiers = modifiers,
    )

    private fun ClassData.toEvidence() = DiscoveryRules.ClassEvidence(
        name = name,
        methods = methods.map { it.toEvidence() },
    )
}
