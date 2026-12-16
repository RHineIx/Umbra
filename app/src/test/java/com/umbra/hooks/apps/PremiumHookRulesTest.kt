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

    @Test fun showlyUniqueClassWithAgreeingStringOwners() {
        val target = R.showlyPremium(listOf(clazz("app.Premium")), setOf("app.Premium"))
        assertEquals(R.Target("app.Premium", listOf("flag0", "flag1")), target)
    }

    @Test fun showlyRejectsTwoClassCandidates() {
        assertNull(R.showlyPremium(
            listOf(clazz("app.Premium"), clazz("app.Other")), setOf("app.Premium")))
    }

    @Test fun showlyRejectsStringUsedElsewhere() {
        assertNull(R.showlyPremium(
            listOf(clazz("app.Premium")), setOf("app.Premium", "app.Ui")))
        assertNull(R.showlyPremium(listOf(clazz("app.Premium")), setOf("app.Ui")))
        assertNull(R.showlyPremium(listOf(clazz("app.Premium")), emptySet()))
    }

    @Test fun showlyRejectsLibraryAndBooleanFreeClasses() {
        assertNull(R.showlyPremium(
            listOf(clazz("androidx.Premium")), setOf("androidx.Premium")))
        assertNull(R.showlyPremium(
            listOf(clazz("app.Premium", booleanCount = 0)), setOf("app.Premium")))
    }

    @Test fun booleanMethodCapIsEnforced() {
        val atCap = clazz("app.Premium", booleanCount = R.MAX_BOOLEAN_METHODS_PER_CLASS)
        assertNotNull(R.showlyPremium(listOf(atCap), setOf("app.Premium")))
        val overCap = clazz("app.Premium", booleanCount = R.MAX_BOOLEAN_METHODS_PER_CLASS + 1)
        assertNull(R.showlyPremium(listOf(overCap), setOf("app.Premium")))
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

    @Test fun showlySyncUniqueVoidOnStart() {
        val candidate = method("app.Main", "onStart", returns = "void")
        assertEquals(R.SyncTarget("app.Main", "onStart"), R.showlySync(listOf(candidate)))
    }

    @Test fun showlySyncRejectsAmbiguousOrWrongShape() {
        val good = method("app.Main", "onStart", returns = "void")
        assertNull(R.showlySync(listOf(good, method("app.Other", "onStart", returns = "void"))))
        assertNull(R.showlySync(listOf(method("app.Main", "onStart", returns = "boolean"))))
        assertNull(R.showlySync(listOf(
            method("app.Main", "onStart", params = listOf("int"), returns = "void"))))
        assertNull(R.showlySync(listOf(
            method("app.Main", "onStart", returns = "void", modifiers = public or static))))
        assertNull(R.showlySync(emptyList()))
    }

    // --- Pydroid controller ---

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

    @Test fun pydroidUniqueController() {
        val (nav, owner) = controller()
        assertEquals(
            R.ControllerTarget("app.Controller", "setupNav", listOf("flag0", "flag1", "flag2")),
            R.pydroidController(listOf(nav), listOf(owner)))
    }

    @Test fun pydroidIgnoresLibraryAndActivityOwners() {
        val (nav, owner) = controller()
        val libraryNav = method("com.google.android.material.Nav", "setup",
            params = listOf(R.NAV_VIEW_CLASS), returns = "void")
        val activityNav = method("app.MainActivity", "setup",
            params = listOf(R.NAV_VIEW_CLASS), returns = "void")
        val result = R.pydroidController(
            listOf(nav, libraryNav, activityNav),
            listOf(owner, clazz("com.google.android.material.Nav"), clazz("app.MainActivity")))
        assertEquals("app.Controller", result?.owner)
    }

    @Test fun pydroidRejectsTwoControllers() {
        val (navA, ownerA) = controller("app.ControllerA")
        val (navB, ownerB) = controller("app.ControllerB")
        assertNull(R.pydroidController(listOf(navA, navB), listOf(ownerA, ownerB)))
    }

    @Test fun pydroidRejectsSecondNavMethodStaticNavAndCapOverflow() {
        val (nav, owner) = controller(extraNav = true)
        assertNull(R.pydroidController(listOf(nav), listOf(owner)))

        val (staticNav, staticOwner) = controller(navModifiers = public or static)
        assertNull(R.pydroidController(listOf(staticNav), listOf(staticOwner)))

        val (capNav, capOwner) = controller(
            booleanCount = R.MAX_BOOLEAN_METHODS_PER_CLASS + 1)
        assertNull(R.pydroidController(listOf(capNav), listOf(capOwner)))

        val (noBoolNav, noBoolOwner) = controller(booleanCount = 0)
        assertNull(R.pydroidController(listOf(noBoolNav), listOf(noBoolOwner)))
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
        val targets = R.grafikaPremium(listOf(nativeMethod), listOf(nativeClass), listOf(billing))
        assertEquals(listOf("app.NativePremium", "app.Billing"), targets?.map { it.owner })
        assertTrue(targets!!.first().booleanMethods.contains(R.NATIVE_PRO_METHOD))
    }

    @Test fun grafikaSameClassForBothEvidences() {
        val (nativeMethod, nativeClass) = nativeSide()
        val targets = R.grafikaPremium(
            listOf(nativeMethod), listOf(nativeClass), listOf(nativeClass))
        assertEquals(1, targets?.size)
    }

    @Test fun grafikaRejectsAmbiguousOrMissingSide() {
        val (nativeMethod, nativeClass) = nativeSide()
        val billing = clazz("app.Billing")
        // Ambiguous billing: both-or-none, so no targets at all.
        assertNull(R.grafikaPremium(listOf(nativeMethod), listOf(nativeClass),
            listOf(billing, clazz("app.BillingCopy"))))
        // Missing billing.
        assertNull(R.grafikaPremium(listOf(nativeMethod), listOf(nativeClass), emptyList()))
        // Ambiguous native method.
        val (otherNative, otherClass) = nativeSide("app.OtherNative")
        assertNull(R.grafikaPremium(listOf(nativeMethod, otherNative),
            listOf(nativeClass, otherClass), listOf(billing)))
        // Native method with parameters is not the known check.
        val (paramNative, paramClass) = nativeSide(nativeParams = listOf("int"))
        assertNull(R.grafikaPremium(listOf(paramNative), listOf(paramClass), listOf(billing)))
        // Billing class over the boolean cap.
        assertNull(R.grafikaPremium(listOf(nativeMethod), listOf(nativeClass),
            listOf(clazz("app.Billing", booleanCount = R.MAX_BOOLEAN_METHODS_PER_CLASS + 1))))
    }

    // --- Grafika Pairip ---

    @Test fun pairipDecisionUniqueNoneAmbiguous() {
        assertEquals(R.PairipDecision("com.pairip.licensecheck.LicenseClient", false),
            R.grafikaPairip(listOf("com.pairip.licensecheck.LicenseClient")))
        assertEquals(R.PairipDecision(null, false), R.grafikaPairip(emptyList()))
        assertEquals(R.PairipDecision(null, true),
            R.grafikaPairip(listOf("a.Client", "b.Client")))
        // Duplicate reports of the same class are not ambiguity.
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

        val many = (0..R.MAX_PAIRIP_METHODS).map {
            method(owner, "checkLicense$it", returns = "void")
        }
        assertNull(R.pairipMethods(many))
        assertNull(R.pairipMethods(listOf(method(owner, "unrelated", returns = "void"))))
    }

    // --- Cache encoding ---

    @Test fun targetEncodingRoundTrip() {
        val target = R.Target("app.Premium", listOf("flag0", "flag1"))
        assertEquals(listOf(target), R.decodeTargets(setOf(R.encodeTarget(target)), 1))
        val controller = R.ControllerTarget("app.Controller", "setupNav", listOf("flag0"))
        assertEquals(controller, R.decodeController(R.encodeController(controller)))
        val sync = R.SyncTarget("app.Main", "onStart")
        assertEquals(sync, R.decodeSync(R.encodeSync(sync)))
    }

    @Test fun decodeRejectsOldFormatAndTamperedEntries() {
        // Old caches stored bare class names.
        assertNull(R.decodeTargets(setOf("app.Premium"), 2))
        assertNull(R.decodeController("app.Controller|setupNav"))
        // Over-cap, duplicate, invalid and library entries.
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
        assertNull(R.decodeController("app.MainActivity|setupNav|flag0"))
    }
}
