package com.umbra.hooks.apps

import org.junit.Assert.*
import org.junit.Test
import com.umbra.hooks.apps.PremiumHookRules as R

class PremiumHookRulesTest {
    // Dex access flags, written raw so a wrong flag value in the rules
    // cannot hide behind a shared constant.
    private val public = 0x0001
    private val static = 0x0008
    private val native = 0x0100
    private val abstract = 0x0400
    private val bridge = 0x0040
    private val synthetic = 0x1000

    private fun method(
        owner: String,
        name: String,
        params: List<String> = emptyList(),
        returns: String = "boolean",
        modifiers: Int = public,
    ) = R.MethodEvidence(owner, name, params, returns, modifiers)

    private fun clazz(
        name: String,
        booleanCount: Int = 2,
        extra: List<R.MethodEvidence> = emptyList(),
    ): R.ClassEvidence {
        val booleans = (0 until booleanCount).map { method(name, "flag$it") }
        return R.ClassEvidence(name, booleans + extra)
    }

    // --- Showly premium ---

    @Test fun showlyPremiumClass() {
        val result = R.showlyPremium(listOf(clazz("app.Premium")))
        assertEquals(listOf(R.Target("app.Premium", listOf("flag0", "flag1"))), result.value)
    }

    @Test fun showlyPremiumHooksEveryValidClassNotJustUnique() {
        // Pre-v2 hooked every class using the premium key; uniqueness
        // must not veto the hook when a second class appears.
        val result = R.showlyPremium(listOf(clazz("app.Premium"), clazz("app.Other")))
        assertEquals(listOf("app.Other", "app.Premium"), result.value.map { it.owner })
    }

    @Test fun showlyPremiumSkipsLibraryAndBooleanFreeWithReasons() {
        val result = R.showlyPremium(listOf(
            clazz("androidx.Premium"),
            clazz("app.Empty", booleanCount = 0),
            clazz("app.Premium"),
        ))
        assertEquals(listOf("app.Premium"), result.value.map { it.owner })
        assertTrue(result.diagnostics.any { "androidx.Premium" in it && "library" in it })
        assertTrue(result.diagnostics.any { "app.Empty" in it && "no eligible" in it })
    }

    @Test fun booleanMethodCapIsEnforcedWithReason() {
        val atCap = clazz("app.Premium", booleanCount = R.MAX_BOOLEAN_METHODS_PER_CLASS)
        assertEquals(1, R.showlyPremium(listOf(atCap)).value.size)
        val overCap = clazz("app.Premium", booleanCount = R.MAX_BOOLEAN_METHODS_PER_CLASS + 1)
        val result = R.showlyPremium(listOf(overCap))
        assertTrue(result.value.isEmpty())
        assertTrue(result.diagnostics.any { "over cap" in it })
    }

    @Test fun eligibleBooleansExcludeAbstractSyntheticBridgeAndShapes() {
        val owner = "app.Premium"
        val evidence = R.ClassEvidence(owner, listOf(
            method(owner, "real"),
            method(owner, "alsoReal", modifiers = public or static),
            method(owner, "nativeReal", modifiers = public or native),
            method(owner, "abstractOne", modifiers = public or abstract),
            method(owner, "syntheticOne", modifiers = public or synthetic),
            method(owner, "bridgeOne", modifiers = public or bridge),
            method(owner, "withParam", params = listOf("int")),
            method(owner, "notBoolean", returns = "int"),
            method("app.Other", "foreign"),
        ))
        assertEquals(listOf("alsoReal", "nativeReal", "real"), R.eligibleBooleanMethods(evidence))
    }

    @Test fun eligibleBooleanShape() {
        assertTrue(R.eligibleBooleanShape(public, 0, true))
        assertTrue(R.eligibleBooleanShape(public or static or native, 0, true))
        assertFalse(R.eligibleBooleanShape(public or abstract, 0, true))
        assertFalse(R.eligibleBooleanShape(public or synthetic, 0, true))
        assertFalse(R.eligibleBooleanShape(public or bridge, 0, true))
        assertFalse(R.eligibleBooleanShape(public, 1, true))
        assertFalse(R.eligibleBooleanShape(public, 0, false))
    }

    // --- Showly sync ---

    @Test fun showlySyncAcceptsLifecycleOwnerCandidate() {
        // The exact on-device breakage: one candidate, rejected by v2's
        // no-arg shape. A lifecycle-observer onStart(LifecycleOwner)
        // must be accepted with its parameter type preserved.
        val candidate = method(
            "app.SyncObserver", "onStart",
            params = listOf("androidx.lifecycle.LifecycleOwner"), returns = "void")
        val result = R.showlySync(listOf(candidate))
        assertEquals(
            listOf(R.SyncTarget("app.SyncObserver", "onStart",
                listOf("androidx.lifecycle.LifecycleOwner"))),
            result.value)
    }

    @Test fun showlySyncAcceptsNoArgAndMultipleCandidates() {
        val a = method("app.Main", "onStart", returns = "void")
        val b = method("app.Other", "onStart",
            params = listOf("androidx.lifecycle.LifecycleOwner"), returns = "void")
        val result = R.showlySync(listOf(a, b, a))
        assertEquals(2, result.value.size)
    }

    @Test fun showlySyncRejectsPrimitiveReturnAndBadShapesWithReasons() {
        val result = R.showlySync(listOf(
            method("app.Main", "onStart", returns = "boolean"),
            method("app.Main", "onStart", returns = "void", modifiers = public or abstract),
            method("app.Main", "onStart", returns = "void", modifiers = public or synthetic),
            method("androidx.Lib", "onStart", returns = "void"),
        ))
        assertTrue(result.value.isEmpty())
        assertEquals(4, result.diagnostics.size)
        assertTrue(result.diagnostics.any { "primitive return boolean" in it })
        assertTrue(result.diagnostics.any { "abstract" in it })
        assertTrue(result.diagnostics.any { "library" in it })
        assertTrue(R.showlySync(emptyList()).diagnostics.isNotEmpty())
    }

    // --- Pydroid controllers ---

    private fun controller(
        name: String = "app.Controller",
        booleanCount: Int = 3,
        navModifiers: Int = public,
        extraNav: Boolean = false,
    ): Pair<R.MethodEvidence, R.ClassEvidence> {
        val nav = method(name, "setupNav", params = listOf(R.NAV_VIEW_CLASS),
            returns = "void", modifiers = navModifiers)
        val extras = mutableListOf(nav)
        if (extraNav) {
            extras.add(method(name, "setupNavAgain", params = listOf(R.NAV_VIEW_CLASS),
                returns = "void"))
        }
        return nav to clazz(name, booleanCount, extras)
    }

    @Test fun pydroidController() {
        val (nav, owner) = controller()
        assertEquals(
            listOf(R.ControllerTarget("app.Controller", listOf("setupNav"),
                listOf("flag0", "flag1", "flag2"))),
            R.pydroidControllers(listOf(nav), listOf(owner)).value)
    }

    @Test fun pydroidIgnoresLibraryAndActivityOwners() {
        val (nav, owner) = controller()
        val libraryNav = method("com.google.android.material.Nav", "setup",
            params = listOf(R.NAV_VIEW_CLASS), returns = "void")
        val activityNav = method("app.MainActivity", "setup",
            params = listOf(R.NAV_VIEW_CLASS), returns = "void")
        val result = R.pydroidControllers(
            listOf(nav, libraryNav, activityNav),
            listOf(owner, clazz("com.google.android.material.Nav"), clazz("app.MainActivity")))
        assertEquals(listOf("app.Controller"), result.value.map { it.owner })
        assertEquals(2, result.diagnostics.size)
    }

    @Test fun pydroidHooksEveryControllerNotJustUnique() {
        // Pre-v2 hooked every controller vector; two controllers must
        // not fail closed the way v2 Grafika/Showly did.
        val (navA, ownerA) = controller("app.ControllerA")
        val (navB, ownerB) = controller("app.ControllerB")
        val result = R.pydroidControllers(listOf(navA, navB), listOf(ownerA, ownerB))
        assertEquals(listOf("app.ControllerA", "app.ControllerB"), result.value.map { it.owner })
    }

    @Test fun pydroidSecondNavMethodStaticNavAndNoBooleansStillHook() {
        val (nav, owner) = controller(extraNav = true)
        val secondNav = method("app.Controller", "setupNavAgain",
            params = listOf(R.NAV_VIEW_CLASS), returns = "void")
        val extra = R.pydroidControllers(listOf(nav, secondNav), listOf(owner)).value.single()
        assertEquals(listOf("setupNav", "setupNavAgain"), extra.navMethods)

        val (staticNav, staticOwner) = controller(navModifiers = public or static)
        assertEquals(1, R.pydroidControllers(listOf(staticNav), listOf(staticOwner)).value.size)

        // Nav-only neutralization, as the old code did.
        val (noBoolNav, noBoolOwner) = controller(booleanCount = 0)
        val navOnly = R.pydroidControllers(listOf(noBoolNav), listOf(noBoolOwner)).value.single()
        assertTrue(navOnly.booleanMethods.isEmpty())
        assertEquals(navOnly, R.decodeController(R.encodeController(navOnly)))
    }

    @Test fun pydroidOverCapBooleansFallBackToNavOnly() {
        val (capNav, capOwner) = controller(
            booleanCount = R.MAX_BOOLEAN_METHODS_PER_CLASS + 1)
        val result = R.pydroidControllers(listOf(capNav), listOf(capOwner))
        assertEquals(1, result.value.size)
        assertTrue(result.value.single().booleanMethods.isEmpty())
        assertTrue(result.diagnostics.any { "over cap" in it })
    }

    // --- Grafika premium ---

    private fun nativeSide(
        name: String = "app.NativePremium",
        booleanCount: Int = 1,
        nativeParams: List<String> = emptyList(),
    ): Pair<R.MethodEvidence, R.ClassEvidence> {
        val nativeMethod = method(name, R.NATIVE_PRO_METHOD, params = nativeParams,
            modifiers = public or native)
        return nativeMethod to clazz(name, booleanCount, listOf(nativeMethod))
    }

    @Test fun grafikaBothSidesValidated() {
        val (nativeMethod, nativeClass) = nativeSide()
        val billing = clazz("app.Billing", booleanCount = 2)
        val result = R.grafikaPremium(listOf(nativeMethod), listOf(nativeClass), listOf(billing))
        assertEquals(listOf("app.Billing", "app.NativePremium"), result.targets.map { it.owner })
        assertTrue(result.complete)
        assertTrue(result.targets.first { it.owner == "app.NativePremium" }
            .booleanMethods.contains(R.NATIVE_PRO_METHOD))
    }

    @Test fun grafikaSameClassForBothEvidences() {
        val (nativeMethod, nativeClass) = nativeSide()
        val result = R.grafikaPremium(
            listOf(nativeMethod), listOf(nativeClass), listOf(nativeClass))
        assertEquals(1, result.targets.size)
        assertTrue(result.complete)
    }

    @Test fun grafikaNativeAloneInstallsAndIsPartial() {
        // The exact on-device breakage: missing/ambiguous billing must
        // not remove the native premium hook, and the result must be
        // marked incomplete so the cache is not sealed.
        val (nativeMethod, nativeClass) = nativeSide()
        val missing = R.grafikaPremium(listOf(nativeMethod), listOf(nativeClass), emptyList())
        assertEquals(listOf("app.NativePremium"), missing.targets.map { it.owner })
        assertTrue(missing.nativeFound)
        assertFalse(missing.billingFound)
        assertFalse(missing.complete)
        assertTrue(missing.diagnostics.any { "no billing" in it })
    }

    @Test fun grafikaBillingAloneInstallsAndIsPartial() {
        val billing = clazz("app.Billing")
        val result = R.grafikaPremium(emptyList(), emptyList(), listOf(billing))
        assertEquals(listOf("app.Billing"), result.targets.map { it.owner })
        assertFalse(result.complete)
    }

    @Test fun grafikaAmbiguousSidesUseFirstValidatingWithDiagnostics() {
        val (nativeMethod, nativeClass) = nativeSide()
        val (otherNative, otherClass) = nativeSide("app.OtherNative")
        val result = R.grafikaPremium(
            listOf(nativeMethod, otherNative),
            listOf(nativeClass, otherClass),
            listOf(clazz("app.Billing"), clazz("app.BillingCopy")))
        assertEquals(2, result.targets.size)
        assertTrue(result.complete)
        assertTrue(result.diagnostics.any { "2 native premium owners" in it })
        assertTrue(result.diagnostics.any { "2 billing candidates" in it })
    }

    @Test fun grafikaNativeAnchorSurvivesClassCap() {
        // Class over the boolean cap: hook at least the named anchor.
        val (nativeMethod, nativeClass) = nativeSide(
            booleanCount = R.MAX_BOOLEAN_METHODS_PER_CLASS + 1)
        val result = R.grafikaPremium(
            listOf(nativeMethod), listOf(nativeClass), listOf(clazz("app.Billing")))
        val native = result.targets.first { it.owner == "app.NativePremium" }
        assertEquals(listOf(R.NATIVE_PRO_METHOD), native.booleanMethods)
        assertTrue(result.diagnostics.any { "hooking ${R.NATIVE_PRO_METHOD} alone" in it })
    }

    @Test fun grafikaNothingFoundIsEmptyWithReasons() {
        val result = R.grafikaPremium(emptyList(), emptyList(), emptyList())
        assertTrue(result.targets.isEmpty())
        assertFalse(result.complete)
        assertEquals(2, result.diagnostics.size)
    }

    // --- Grafika Pairip ---

    @Test fun pairipDecisionUniqueNoneAmbiguous() {
        assertEquals(R.PairipDecision("com.pairip.licensecheck.LicenseClient", false),
            R.grafikaPairip(listOf("com.pairip.licensecheck.LicenseClient")))
        assertEquals(R.PairipDecision(null, false), R.grafikaPairip(emptyList()))
        // Ambiguity still yields the deterministic first candidate, as
        // pre-v2 first-match did, with the ambiguity flag for logging.
        assertEquals(R.PairipDecision("a.Client", true),
            R.grafikaPairip(listOf("b.Client", "a.Client")))
        assertEquals(R.PairipDecision("a.Client", false),
            R.grafikaPairip(listOf("a.Client", "a.Client")))
    }

    @Test fun pairipMethodsSelectionAndCap() {
        val owner = "com.pairip.licensecheck.LicenseClient"
        val methods = listOf(
            method(owner, "checkLicense", returns = "void"),
            method(owner, "showPaywall", returns = "boolean"),
            method(owner, "showErrorDialog", returns = "java.lang.String"),
            method(owner, "checkLicenseCount", returns = "int"),
            method(owner, "unrelated", returns = "void"),
            method(owner, "checkLicenseAbstract", returns = "void",
                modifiers = public or abstract),
        )
        assertEquals(listOf("checkLicense", "showPaywall", "showErrorDialog"),
            R.pairipMethods(methods)?.map { it.name })

        // Over the cap: bounded partial neutralization, not none.
        val many = (0..R.MAX_PAIRIP_METHODS).map {
            method(owner, "checkLicense$it", returns = "void")
        }
        assertEquals(R.MAX_PAIRIP_METHODS, R.pairipMethods(many)?.size)
        assertNull(R.pairipMethods(listOf(method(owner, "unrelated", returns = "void"))))
    }

    // --- Cache encoding ---

    @Test fun encodingRoundTrips() {
        val target = R.Target("app.Premium", listOf("flag0", "flag1"))
        assertEquals(listOf(target), R.decodeTargets(setOf(R.encodeTarget(target)), 1))
        val controller = R.ControllerTarget("app.Controller", listOf("setupNav"), listOf("flag0"))
        assertEquals(controller, R.decodeController(R.encodeController(controller)))
        val sync = R.SyncTarget("app.SyncObserver", "onStart",
            listOf("androidx.lifecycle.LifecycleOwner"))
        assertEquals(sync, R.decodeSync(R.encodeSync(sync)))
        val noArgSync = R.SyncTarget("app.Main", "onStart", emptyList())
        assertEquals(noArgSync, R.decodeSync(R.encodeSync(noArgSync)))
        // v2 two-part sync encoding still decodes.
        assertEquals(noArgSync, R.decodeSync("app.Main|onStart"))
    }

    @Test fun decodeRejectsOldFormatAndTamperedEntries() {
        assertNull(R.decodeTargets(setOf("app.Premium"), 2))
        assertNull(R.decodeController("app.Controller|setupNav"))
        val overCap = "app.Premium|" +
            (0..R.MAX_BOOLEAN_METHODS_PER_CLASS).joinToString(",") { "flag$it" }
        assertNull(R.decodeTargets(setOf(overCap), 2))
        assertNull(R.decodeTargets(setOf("app.Premium|flag0,flag0"), 2))
        assertNull(R.decodeTargets(setOf("app.Premium|"), 2))
        assertNull(R.decodeTargets(setOf("app.Premium|not a method"), 2))
        assertNull(R.decodeTargets(setOf("androidx.Premium|flag0"), 2))
        assertNull(R.decodeTargets(setOf("app.A|flag0", "app.A|flag1"), 2))
        assertNull(R.decodeTargets(setOf("app.A|flag0", "app.B|flag0"), 1))
        assertNull(R.decodeTargets(emptySet(), 2))
        assertNull(R.decodeSync("app.Main|onResume"))
        assertNull(R.decodeSync("app.Main|onStart|not a type"))
        assertNull(R.decodeController("app.MainActivity|setupNav|flag0"))
        assertNull(R.decodeController("app.Controller||flag0"))
    }
}
