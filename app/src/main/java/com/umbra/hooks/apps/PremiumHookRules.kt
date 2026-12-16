package com.umbra.hooks.apps

/**
 * Pure candidate-selection rules for the Showly/Pydroid/Grafika built-in
 * hooks. No Android or DexKit types here, so the rules are unit-testable
 * on the JVM; adapters translate DexKit/reflection results into
 * [MethodEvidence]/[ClassEvidence].
 *
 * Selection deliberately follows the behaviour that worked on real
 * builds before the v2 tightening (commit 8d216f8), which broke Grafika
 * Pro and Showly sync on device: each piece of evidence stands on its
 * own (no both-or-none, no uniqueness-or-nothing), and every plausible
 * candidate the old code hooked is still hooked. What v2 added and this
 * keeps: explicit bounded method lists instead of bare class names,
 * abstract/synthetic/bridge and library exclusions, caps, all-or-none
 * installation with rollback in the adapters, and a diagnostic reason
 * for every candidate that is *not* taken so a rejection is never again
 * a bare "1 candidates; skipped" in the log.
 */
internal object PremiumHookRules {
    /** Bounds, not plausibility tests: a class over the cap is trimmed
     *  to the cap only when a named anchor method must survive (Grafika
     *  native), otherwise it is skipped with a logged reason. The caps
     *  are generous because the old code forced every boolean getter;
     *  a tight cap silently unhooked real premium classes. */
    const val MAX_BOOLEAN_METHODS_PER_CLASS = 64
    const val MAX_BOOLEAN_METHODS_TOTAL = 128
    const val MAX_PAIRIP_METHODS = 32
    const val MAX_PREMIUM_CLASSES = 4
    const val MAX_SYNC_TARGETS = 8
    const val MAX_CONTROLLERS = 8
    private const val MAX_CLASS_METHODS = 4096
    private const val MAX_ENCODED_LENGTH = 8192

    // Dex access flags (identical values in reflection modifiers).
    private const val FLAG_ABSTRACT = 0x0400
    private const val FLAG_BRIDGE = 0x0040
    private const val FLAG_SYNTHETIC = 0x1000

    const val NAV_VIEW_CLASS = "com.google.android.material.navigation.NavigationView"
    const val NATIVE_PRO_METHOD = "nativeIsProActive"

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
    data class Target(val owner: String, val booleanMethods: List<String>)

    /** Showly lifecycle sync method, with its parameter types: the real
     *  candidate is a lifecycle-observer `onStart(LifecycleOwner)`, not
     *  the no-arg Activity shape v2 required, which is why v2 rejected
     *  the single working candidate on device. */
    data class SyncTarget(val owner: String, val method: String, val params: List<String>)

    data class ControllerTarget(
        val owner: String,
        val navMethods: List<String>,
        val booleanMethods: List<String>,
    )

    /** [owner] null + [ambiguous] false means "not found" (known-name
     *  fallback may apply); ambiguous means several classes matched. */
    data class PairipDecision(val owner: String?, val ambiguous: Boolean)

    /** Selection outcome plus one human-readable reason per candidate
     *  that was considered but not taken (or taken despite ambiguity). */
    data class Selection<T>(val value: T, val diagnostics: List<String>)

    /**
     * Grafika premium outcome. [complete] is true only when both the
     * native and the billing evidence produced a target; a one-sided
     * result is still installed (that is what worked before v2) but is
     * cached as partial so discovery retries instead of sealing it.
     */
    data class GrafikaPremium(
        val targets: List<Target>,
        val nativeFound: Boolean,
        val billingFound: Boolean,
        val diagnostics: List<String>,
    ) {
        val complete: Boolean get() = nativeFound && billingFound
    }

    fun isLibraryClass(name: String): Boolean = libraryPrefixes.any { name.startsWith(it) }

    private fun isAbstract(m: MethodEvidence) = m.modifiers and FLAG_ABSTRACT != 0
    private fun isSyntheticOrBridge(m: MethodEvidence) =
        m.modifiers and (FLAG_SYNTHETIC or FLAG_BRIDGE) != 0

    /** Shape shared by discovery evidence and reflection re-validation at
     *  install time. Static/native getters stay eligible (a premium check
     *  may legitimately be either); abstract/synthetic/bridge never are. */
    fun eligibleBooleanShape(modifiers: Int, paramCount: Int, returnsBoolean: Boolean): Boolean =
        paramCount == 0 && returnsBoolean &&
            modifiers and FLAG_ABSTRACT == 0 &&
            modifiers and (FLAG_SYNTHETIC or FLAG_BRIDGE) == 0

    /**
     * The exact forceable boolean getters of [owner], sorted for a
     * deterministic cache entry, or null (with the reason appended to
     * [diagnostics] when given) when there are none or implausibly many.
     */
    fun eligibleBooleanMethods(
        owner: ClassEvidence,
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
        if (names.size > MAX_BOOLEAN_METHODS_PER_CLASS) {
            diagnostics?.add("${owner.name}: ${names.size} boolean methods " +
                "over cap $MAX_BOOLEAN_METHODS_PER_CLASS")
            return null
        }
        return names
    }

    private fun targetFor(
        candidate: ClassEvidence,
        diagnostics: MutableList<String>,
    ): Target? {
        if (isLibraryClass(candidate.name)) {
            diagnostics.add("${candidate.name}: library class excluded")
            return null
        }
        if (!validOwner(candidate.name)) {
            diagnostics.add("${candidate.name}: invalid class name")
            return null
        }
        val methods = eligibleBooleanMethods(candidate, diagnostics) ?: return null
        return Target(candidate.name, methods)
    }

    /**
     * Showly premium classes: every class using the premium key string
     * that validates, as before v2 (which demanded exactly one class and
     * string-method owners in perfect agreement). Bounded by
     * [MAX_PREMIUM_CLASSES] and the total boolean cap; extra candidates
     * are named in diagnostics instead of vetoing the whole hook.
     */
    fun showlyPremium(classCandidates: List<ClassEvidence>): Selection<List<Target>> {
        val diagnostics = mutableListOf<String>()
        val targets = mutableListOf<Target>()
        var total = 0
        for (candidate in classCandidates.distinctBy { it.name }.sortedBy { it.name }) {
            val target = targetFor(candidate, diagnostics) ?: continue
            if (targets.size >= MAX_PREMIUM_CLASSES) {
                diagnostics.add("${candidate.name}: over $MAX_PREMIUM_CLASSES premium classes, skipped")
                continue
            }
            if (total + target.booleanMethods.size > MAX_BOOLEAN_METHODS_TOTAL) {
                diagnostics.add("${candidate.name}: boolean total would exceed " +
                    "$MAX_BOOLEAN_METHODS_TOTAL, skipped")
                continue
            }
            targets.add(target)
            total += target.booleanMethods.size
        }
        if (classCandidates.isEmpty()) diagnostics.add("no class uses the premium key string")
        return Selection(targets, diagnostics)
    }

    /**
     * Showly lifecycle sync: every `onStart` candidate whose return type
     * tolerates a null replacement (void or reference — the pre-v2
     * install rule), whatever its parameters. The working candidate on
     * device takes a LifecycleOwner; v2's no-arg/void/instance-only
     * shape rejected it and Showly restarted in a loop. Abstract,
     * synthetic and bridge methods are still excluded, as are library
     * owners (the string anchor lives in app code).
     */
    fun showlySync(candidates: List<MethodEvidence>): Selection<List<SyncTarget>> {
        val diagnostics = mutableListOf<String>()
        val targets = mutableListOf<SyncTarget>()
        for (candidate in candidates.distinct().sortedWith(
            compareBy({ it.owner }, { it.params.joinToString(",") }))) {
            val where = "${candidate.owner}.${candidate.name}(${candidate.params.joinToString(",")})" +
                ":${candidate.returns}"
            val reason = when {
                candidate.name != "onStart" -> "not named onStart"
                candidate.returns in primitiveReturns ->
                    "primitive return ${candidate.returns} cannot be replaced with null"
                isAbstract(candidate) -> "abstract"
                isSyntheticOrBridge(candidate) -> "synthetic/bridge"
                isLibraryClass(candidate.owner) -> "library class excluded"
                !validOwner(candidate.owner) -> "invalid class name"
                !candidate.params.all(::validTypeName) -> "invalid parameter type"
                else -> null
            }
            if (reason != null) {
                diagnostics.add("$where rejected: $reason")
                continue
            }
            if (targets.size >= MAX_SYNC_TARGETS) {
                diagnostics.add("$where skipped: over $MAX_SYNC_TARGETS sync targets")
                continue
            }
            targets.add(SyncTarget(candidate.owner, candidate.name, candidate.params))
        }
        if (candidates.isEmpty()) diagnostics.add("no onStart candidate uses the sync string")
        return Selection(targets, diagnostics)
    }

    /**
     * Pydroid controllers: every non-library, non-Activity class that
     * declares a (NavigationView) -> void method, as before v2 (which
     * demanded exactly one controller with exactly one nav method and
     * would have failed closed on the real app the same way Grafika
     * did). All nav methods of a controller are neutralized and its
     * boolean getters forced; a controller with no boolean getters
     * still gets its nav methods hooked, as the old code did.
     */
    fun pydroidControllers(
        navMethods: List<MethodEvidence>,
        classes: List<ClassEvidence>,
    ): Selection<List<ControllerTarget>> {
        val diagnostics = mutableListOf<String>()
        val byName = classes.associateBy { it.name }
        val navByOwner = navMethods
            .filter { candidate ->
                val where = "${candidate.owner}.${candidate.name}"
                val reason = when {
                    candidate.params != listOf(NAV_VIEW_CLASS) -> "unexpected parameters"
                    candidate.returns != "void" -> "return ${candidate.returns} is not void"
                    isAbstract(candidate) -> "abstract"
                    isSyntheticOrBridge(candidate) -> "synthetic/bridge"
                    !member(candidate.name) -> "invalid method name"
                    isLibraryClass(candidate.owner) -> "library class excluded"
                    "Activity" in candidate.owner -> "Activity owner excluded"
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
            if (controllers.size >= MAX_CONTROLLERS) {
                diagnostics.add("$ownerName: over $MAX_CONTROLLERS controllers, skipped")
                continue
            }
            // No boolean getters is not a veto (old code still hooked the
            // nav method); over-cap is, with the count in diagnostics.
            val booleans = eligibleBooleanMethods(owner, diagnostics) ?: emptyList()
            if (total + booleans.size > MAX_BOOLEAN_METHODS_TOTAL) {
                diagnostics.add("$ownerName: boolean total would exceed " +
                    "$MAX_BOOLEAN_METHODS_TOTAL, skipped")
                continue
            }
            total += booleans.size
            controllers.add(ControllerTarget(
                ownerName, navs.map { it.name }.distinct().sorted(), booleans))
        }
        if (navMethods.isEmpty()) diagnostics.add("no NavigationView method found")
        return Selection(controllers, diagnostics)
    }

    /**
     * Grafika premium classes, each side independent as before v2: the
     * old code took the first `nativeIsProActive` owner and the first
     * billing-string class and hooked both, so either one alone was
     * enough to keep Pro working. v2's both-or-none plus uniqueness
     * vetoes meant one ambiguous/missing side removed every premium
     * hook and only Pairip remained. Here the first validating owner
     * per side (deterministic order) is taken, extra candidates are
     * logged, and a one-sided result is reported incomplete so the
     * cache is not sealed as a full success.
     */
    fun grafikaPremium(
        nativeMethods: List<MethodEvidence>,
        nativeClasses: List<ClassEvidence>,
        billingClasses: List<ClassEvidence>,
    ): GrafikaPremium {
        val diagnostics = mutableListOf<String>()

        var nativeTarget: Target? = null
        val nativeCandidates = nativeMethods.filter { candidate ->
            val reason = when {
                candidate.name != NATIVE_PRO_METHOD -> "not named $NATIVE_PRO_METHOD"
                candidate.returns != "boolean" -> "return ${candidate.returns} is not boolean"
                isAbstract(candidate) -> "abstract"
                isSyntheticOrBridge(candidate) -> "synthetic/bridge"
                else -> null
            }
            if (reason != null) {
                diagnostics.add("${candidate.owner}.${candidate.name} rejected: $reason")
            }
            reason == null
        }
        if (nativeCandidates.isEmpty()) {
            diagnostics.add("no $NATIVE_PRO_METHOD candidate")
        }
        val nativeOwners = nativeCandidates.map { it.owner }.distinct().sorted()
        if (nativeOwners.size > 1) {
            diagnostics.add("${nativeOwners.size} native premium owners $nativeOwners; " +
                "using the first that validates, as pre-v2 first-match did")
        }
        for (ownerName in nativeOwners) {
            val ownerClass = nativeClasses.firstOrNull { it.name == ownerName }
            if (ownerClass == null) {
                diagnostics.add("$ownerName: DexKit could not expand the class")
                continue
            }
            val target = targetFor(ownerClass, diagnostics)
            if (target != null) {
                nativeTarget = target
                break
            }
            // The named anchor itself is known-good evidence even when
            // the class as a whole does not validate (e.g. boolean cap):
            // hook at least nativeIsProActive rather than nothing.
            val anchor = nativeCandidates.firstOrNull {
                it.owner == ownerName && it.params.isEmpty() &&
                    eligibleBooleanShape(it.modifiers, 0, true)
            }
            if (anchor != null && !isLibraryClass(ownerName) && validOwner(ownerName)) {
                diagnostics.add("$ownerName: class did not validate; " +
                    "hooking $NATIVE_PRO_METHOD alone")
                nativeTarget = Target(ownerName, listOf(NATIVE_PRO_METHOD))
                break
            }
        }

        var billingTarget: Target? = null
        val billingDistinct = billingClasses.distinctBy { it.name }.sortedBy { it.name }
        if (billingDistinct.isEmpty()) diagnostics.add("no billing-string class candidate")
        if (billingDistinct.size > 1) {
            diagnostics.add("${billingDistinct.size} billing candidates " +
                "${billingDistinct.map { it.name }}; using the first that validates, " +
                "as pre-v2 first-match did")
        }
        for (candidate in billingDistinct) {
            val target = targetFor(candidate, diagnostics)
            if (target != null) {
                billingTarget = target
                break
            }
        }

        // Both evidences may legitimately land on the same class; merge
        // their method lists instead of dropping one side.
        val targets = listOfNotNull(nativeTarget, billingTarget)
            .groupBy { it.owner }
            .map { (owner, sides) ->
                Target(owner, sides.flatMap { it.booleanMethods }.distinct().sorted())
            }
            .sortedBy { it.owner }
        return GrafikaPremium(
            targets = targets,
            nativeFound = nativeTarget != null,
            billingFound = billingTarget != null,
            diagnostics = diagnostics,
        )
    }

    fun grafikaPairip(classNames: List<String>): PairipDecision {
        val distinct = classNames.distinct().filter { validOwner(it) }
        return when {
            distinct.size == 1 -> PairipDecision(distinct.single(), ambiguous = false)
            distinct.isEmpty() -> PairipDecision(null, ambiguous = false)
            // Pre-v2 took the first PAYWALL_INTENT class and Pairip
            // neutralization worked on device; ambiguity alone must not
            // remove it. Deterministic first, ambiguity still reported
            // so the adapter logs the candidate count.
            else -> PairipDecision(distinct.sorted().first(), ambiguous = true)
        }
    }

    /**
     * Pairip license methods to neutralize, selected from the resolved
     * class's declared methods at install time. Bounded count, and only
     * void/boolean/reference returns (returning null from another
     * primitive would throw inside the target). Over the cap the first
     * [MAX_PAIRIP_METHODS] in declaration order are taken rather than
     * none: partial neutralization beat none before v2 too.
     */
    fun pairipMethods(methods: List<MethodEvidence>): List<MethodEvidence>? {
        val matched = methods.filter { m ->
            !isAbstract(m) && !isSyntheticOrBridge(m) &&
                (m.returns == "boolean" || m.returns !in primitiveReturns) &&
                (m.name.contains("checkLicense", ignoreCase = true) ||
                    m.name.contains("Paywall", ignoreCase = true) ||
                    m.name.contains("ErrorDialog", ignoreCase = true))
        }
        if (matched.isEmpty()) return null
        return matched.take(MAX_PAIRIP_METHODS)
    }

    // --- Cache encoding: explicit method lists, re-validated on decode ---
    // Old caches stored bare class names; they no longer decode, and the
    // adapters also bump discoveryRulesVersion so such caches are
    // invalidated and rediscovered rather than applied.

    fun encodeTarget(target: Target): String =
        target.owner + "|" + target.booleanMethods.joinToString(",")

    fun decodeTarget(value: String): Target? {
        if (value.length > MAX_ENCODED_LENGTH) return null
        val parts = value.split('|')
        if (parts.size != 2) return null
        val methods = decodeBooleanMethods(parts[1]) ?: return null
        if (isLibraryClass(parts[0]) || !validOwner(parts[0])) return null
        return Target(parts[0], methods)
    }

    fun decodeTargets(values: Set<String>, maxTargets: Int): List<Target>? {
        if (values.isEmpty() || values.size > maxTargets) return null
        val targets = values.map { decodeTarget(it) ?: return null }
        if (targets.distinctBy { it.owner }.size != targets.size) return null
        if (targets.sumOf { it.booleanMethods.size } > MAX_BOOLEAN_METHODS_TOTAL) return null
        return targets.sortedBy { it.owner }
    }

    fun encodeSync(target: SyncTarget): String =
        target.owner + "|" + target.method + "|" + target.params.joinToString(",")

    fun decodeSync(value: String): SyncTarget? {
        if (value.length > MAX_ENCODED_LENGTH) return null
        val parts = value.split('|')
        // Two-part entries are the v2 encoding (no-arg); accept them so a
        // cache written by v2 still decodes, though the rules-version
        // bump rediscovery makes this belt-and-braces.
        if (parts.size !in 2..3 || parts[1] != "onStart") return null
        if (isLibraryClass(parts[0]) || !validOwner(parts[0])) return null
        val params = if (parts.size == 3 && parts[2].isNotEmpty()) parts[2].split(',')
            else emptyList()
        if (!params.all(::validTypeName)) return null
        return SyncTarget(parts[0], parts[1], params)
    }

    fun encodeController(target: ControllerTarget): String =
        target.owner + "|" + target.navMethods.joinToString(",") + "|" +
            target.booleanMethods.joinToString(",")

    fun decodeController(value: String): ControllerTarget? {
        if (value.length > MAX_ENCODED_LENGTH) return null
        val parts = value.split('|')
        if (parts.size != 3) return null
        if (isLibraryClass(parts[0]) || "Activity" in parts[0] || !validOwner(parts[0])) return null
        val navMethods = parts[1].split(',').filter { it.isNotEmpty() }
        if (navMethods.isEmpty() || !navMethods.all(::member)) return null
        if (navMethods.distinct().size != navMethods.size) return null
        // An empty boolean list is legitimate: nav-only neutralization.
        val methods = if (parts[2].isEmpty()) emptyList()
            else decodeBooleanMethods(parts[2]) ?: return null
        return ControllerTarget(parts[0], navMethods, methods)
    }

    private fun decodeBooleanMethods(value: String): List<String>? {
        if (value.isEmpty()) return null
        val methods = value.split(',')
        if (methods.size > MAX_BOOLEAN_METHODS_PER_CLASS) return null
        if (methods.distinct().size != methods.size || !methods.all(::member)) return null
        return methods
    }

    private fun member(s: String) = s.matches(Regex("[A-Za-z_$][A-Za-z0-9_$]*"))
    private fun validOwner(s: String) = s.isNotEmpty() && s.split('.').all(::member)

    /** DexKit type name: primitive, dotted class name, or array of either. */
    private fun validTypeName(s: String): Boolean {
        if (s == "void") return true
        val base = s.removeSuffix("[]")
        if (base == "void") return false
        return base in primitiveReturns || validOwner(base)
    }
}
