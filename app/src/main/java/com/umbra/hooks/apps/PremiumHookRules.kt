package com.umbra.hooks.apps

/**
 * Pure candidate-selection rules for the Showly/Pydroid/Grafika built-in
 * hooks, modeled on [GooglePlayRules]: a class is only trusted when
 * several independent pieces of evidence agree on exactly one candidate,
 * and only a bounded, explicitly listed set of no-arg boolean methods is
 * ever forced. Anything ambiguous fails closed (no hook) instead of
 * picking the first match. No Android or DexKit types here, so the rules
 * are unit-testable on the JVM; adapters translate DexKit/reflection
 * results into [MethodEvidence]/[ClassEvidence].
 */
internal object PremiumHookRules {
    /** Sanity bound: a premium/controller class with more no-arg boolean
     *  getters than this is almost certainly the wrong class. */
    const val MAX_BOOLEAN_METHODS_PER_CLASS = 16
    const val MAX_BOOLEAN_METHODS_TOTAL = 32
    const val MAX_PAIRIP_METHODS = 8
    private const val MAX_CLASS_METHODS = 2048
    private const val MAX_ENCODED_LENGTH = 2048

    // Dex access flags (identical values in reflection modifiers).
    private const val FLAG_STATIC = 0x0008
    private const val FLAG_NATIVE = 0x0100
    private const val FLAG_ABSTRACT = 0x0400
    private const val FLAG_BRIDGE = 0x0040
    private const val FLAG_SYNTHETIC = 0x1000

    const val NAV_VIEW_CLASS = "com.google.android.material.navigation.NavigationView"
    const val NATIVE_PRO_METHOD = "nativeIsProActive"

    private val libraryPrefixes = listOf(
        "android.", "androidx.", "com.google.", "java.", "javax.", "kotlin.", "kotlinx."
    )
    private val primitiveReturns = setOf("byte", "char", "short", "int", "long", "float", "double")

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

    data class SyncTarget(val owner: String, val method: String)

    data class ControllerTarget(
        val owner: String,
        val navMethod: String,
        val booleanMethods: List<String>,
    )

    /** [owner] null + [ambiguous] false means "not found" (known-name
     *  fallback may apply); ambiguous means several classes matched and
     *  none may be hooked. */
    data class PairipDecision(val owner: String?, val ambiguous: Boolean)

    fun isLibraryClass(name: String): Boolean = libraryPrefixes.any { name.startsWith(it) }

    private fun isAbstract(m: MethodEvidence) = m.modifiers and FLAG_ABSTRACT != 0
    private fun isStatic(m: MethodEvidence) = m.modifiers and FLAG_STATIC != 0
    private fun isNative(m: MethodEvidence) = m.modifiers and FLAG_NATIVE != 0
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
     * The exact forceable boolean getters of [owner], or null when there
     * are none or implausibly many. Sorted for a deterministic cache entry.
     */
    fun eligibleBooleanMethods(owner: ClassEvidence): List<String>? {
        if (owner.methods.size > MAX_CLASS_METHODS) return null
        val names = owner.methods
            .filter {
                it.owner == owner.name &&
                    eligibleBooleanShape(it.modifiers, it.params.size, it.returns == "boolean")
            }
            .map { it.name }
        if (names.isEmpty() || names.size > MAX_BOOLEAN_METHODS_PER_CLASS) return null
        if (names.distinct().size != names.size || !names.all(::member)) return null
        return names.sorted()
    }

    private fun targetFor(candidate: ClassEvidence): Target? {
        if (isLibraryClass(candidate.name) || !validOwner(candidate.name)) return null
        val methods = eligibleBooleanMethods(candidate) ?: return null
        return Target(candidate.name, methods)
    }

    /**
     * Showly premium class: exactly one class uses the premium key string,
     * every method using that string lives in that same class (a second,
     * independent query agreeing on the owner), and the class declares a
     * bounded number of boolean getters.
     */
    fun showlyPremium(
        classCandidates: List<ClassEvidence>,
        stringMethodOwners: Set<String>,
    ): Target? {
        val distinct = classCandidates.distinctBy { it.name }
        if (distinct.size != 1) return null
        val candidate = distinct.single()
        if (stringMethodOwners != setOf(candidate.name)) return null
        return targetFor(candidate)
    }

    /**
     * Showly lifecycle sync: the single method matching the name+string
     * search must be a plain no-arg void instance method. Any second
     * candidate, even with a different shape, is ambiguity.
     */
    fun showlySync(candidates: List<MethodEvidence>): SyncTarget? {
        val candidate = candidates.singleOrNull() ?: return null
        if (candidate.name != "onStart" || candidate.params.isNotEmpty() ||
            candidate.returns != "void" || isAbstract(candidate) ||
            isStatic(candidate) || isNative(candidate) || isSyntheticOrBridge(candidate) ||
            isLibraryClass(candidate.owner) || !validOwner(candidate.owner)
        ) return null
        return SyncTarget(candidate.owner, candidate.name)
    }

    /**
     * Pydroid controller: exactly one non-library, non-Activity class
     * declares a single instance (NavigationView) -> void method and a
     * bounded number of boolean getters. Library/Activity owners with a
     * NavigationView method are expected noise and simply not candidates;
     * two real controllers are ambiguity and fail closed.
     */
    fun pydroidController(
        navMethods: List<MethodEvidence>,
        classes: List<ClassEvidence>,
    ): ControllerTarget? {
        val byName = classes.associateBy { it.name }
        val matched = navMethods
            .filter {
                it.params == listOf(NAV_VIEW_CLASS) && it.returns == "void" &&
                    !isAbstract(it) && !isStatic(it) && !isNative(it) &&
                    !isSyntheticOrBridge(it) && member(it.name) &&
                    !isLibraryClass(it.owner) && "Activity" !in it.owner &&
                    validOwner(it.owner)
            }
            .mapNotNull { nav ->
                val owner = byName[nav.owner] ?: return@mapNotNull null
                // The controller must declare exactly one such method;
                // a second overload means we cannot tell which one wires
                // the navigation drawer.
                val navCount = owner.methods.count {
                    it.owner == owner.name && it.params == listOf(NAV_VIEW_CLASS) &&
                        it.returns == "void"
                }
                if (navCount != 1) return@mapNotNull null
                val booleans = eligibleBooleanMethods(owner) ?: return@mapNotNull null
                ControllerTarget(owner.name, nav.name, booleans)
            }
            .distinct()
        return matched.singleOrNull()
    }

    /**
     * Grafika premium classes, both-or-none: forcing only the billing
     * side or only the native side could leave Java premium state
     * inconsistent with the native snapshot its integrity check compares
     * against, so an ambiguous/missing side disables both. The native
     * side needs the uniquely named method (no-arg boolean) inside a
     * bounded-getter class; the billing side is the unique class using
     * both billing result strings.
     */
    fun grafikaPremium(
        nativeMethods: List<MethodEvidence>,
        nativeClasses: List<ClassEvidence>,
        billingClasses: List<ClassEvidence>,
    ): List<Target>? {
        val nativeMethod = nativeMethods.singleOrNull() ?: return null
        if (nativeMethod.name != NATIVE_PRO_METHOD || nativeMethod.params.isNotEmpty() ||
            nativeMethod.returns != "boolean" || isAbstract(nativeMethod) ||
            isSyntheticOrBridge(nativeMethod)
        ) return null
        val nativeClass = nativeClasses.filter { it.name == nativeMethod.owner }
            .singleOrNull() ?: return null
        val nativeTarget = targetFor(nativeClass) ?: return null
        if (NATIVE_PRO_METHOD !in nativeTarget.booleanMethods) return null

        val billingDistinct = billingClasses.distinctBy { it.name }
        if (billingDistinct.size != 1) return null
        val billingTarget = targetFor(billingDistinct.single()) ?: return null

        // Both evidences may legitimately land on the same class.
        val targets = listOf(nativeTarget, billingTarget).distinctBy { it.owner }
        if (targets.sumOf { it.booleanMethods.size } > MAX_BOOLEAN_METHODS_TOTAL) return null
        return targets
    }

    fun grafikaPairip(classNames: List<String>): PairipDecision {
        val distinct = classNames.distinct().filter { validOwner(it) }
        return when {
            distinct.size == 1 -> PairipDecision(distinct.single(), ambiguous = false)
            distinct.isEmpty() -> PairipDecision(null, ambiguous = false)
            else -> PairipDecision(null, ambiguous = true)
        }
    }

    /**
     * Pairip license methods to neutralize, selected from the resolved
     * class's declared methods at install time. Bounded count, and only
     * void/boolean/reference returns (returning null from another
     * primitive would throw inside the target).
     */
    fun pairipMethods(methods: List<MethodEvidence>): List<MethodEvidence>? {
        val matched = methods.filter { m ->
            !isAbstract(m) && !isSyntheticOrBridge(m) &&
                m.returns !in primitiveReturns &&
                (m.name.contains("checkLicense", ignoreCase = true) ||
                    m.name.contains("Paywall", ignoreCase = true) ||
                    m.name.contains("ErrorDialog", ignoreCase = true))
        }
        if (matched.isEmpty() || matched.size > MAX_PAIRIP_METHODS) return null
        return matched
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

    fun encodeSync(target: SyncTarget): String = target.owner + "|" + target.method

    fun decodeSync(value: String): SyncTarget? {
        if (value.length > MAX_ENCODED_LENGTH) return null
        val parts = value.split('|')
        if (parts.size != 2 || parts[1] != "onStart") return null
        if (isLibraryClass(parts[0]) || !validOwner(parts[0])) return null
        return SyncTarget(parts[0], parts[1])
    }

    fun encodeController(target: ControllerTarget): String =
        target.owner + "|" + target.navMethod + "|" + target.booleanMethods.joinToString(",")

    fun decodeController(value: String): ControllerTarget? {
        if (value.length > MAX_ENCODED_LENGTH) return null
        val parts = value.split('|')
        if (parts.size != 3 || !member(parts[1])) return null
        if (isLibraryClass(parts[0]) || "Activity" in parts[0] || !validOwner(parts[0])) return null
        val methods = decodeBooleanMethods(parts[2]) ?: return null
        return ControllerTarget(parts[0], parts[1], methods)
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
}
