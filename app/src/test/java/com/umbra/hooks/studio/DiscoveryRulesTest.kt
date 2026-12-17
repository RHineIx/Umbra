package com.umbra.hooks.studio

import com.umbra.hooks.core.DynamicCacheRules
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Executable

class DiscoveryRulesTest {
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
    ) = DiscoveryRules.MethodEvidence(owner, name, params, returns, modifiers)

    private fun clazz(
        name: String,
        booleanCount: Int = 2,
        extra: List<DiscoveryRules.MethodEvidence> = emptyList(),
    ): DiscoveryRules.ClassEvidence {
        val booleans = (0 until booleanCount).map { method(name, "flag$it") }
        return DiscoveryRules.ClassEvidence(name, booleans + extra)
    }

    // --- Class discovery: parity with the removed built-in Showly hook ---

    @Test fun classBooleansHooksEveryValidClassNotJustUnique() {
        val result = DiscoveryRules.classBooleans(
            listOf(clazz("app.Premium"), clazz("app.Other")),
            maxClasses = 4, maxPerClass = 64, maxTotal = 128, excludeLibraryClasses = true)
        assertEquals(listOf("app.Other", "app.Premium"), result.value.map { it.owner })
        assertEquals(listOf("flag0", "flag1"), result.value.first().booleanMethods)
    }

    @Test fun classBooleansSkipsLibraryAndBooleanFreeWithReasons() {
        val result = DiscoveryRules.classBooleans(
            listOf(clazz("androidx.Premium"), clazz("app.Empty", booleanCount = 0),
                clazz("app.Premium")),
            maxClasses = 4, maxPerClass = 64, maxTotal = 128, excludeLibraryClasses = true)
        assertEquals(listOf("app.Premium"), result.value.map { it.owner })
        assertTrue(result.diagnostics.any { "androidx.Premium" in it && "library" in it })
        assertTrue(result.diagnostics.any { "app.Empty" in it && "no eligible" in it })
    }

    @Test fun classBooleansCapsAreEnforcedWithReasons() {
        val overPerClass = DiscoveryRules.classBooleans(
            listOf(clazz("app.Premium", booleanCount = 65)),
            maxClasses = 4, maxPerClass = 64, maxTotal = 128, excludeLibraryClasses = true)
        assertTrue(overPerClass.value.isEmpty())
        assertTrue(overPerClass.diagnostics.any { "over cap 64" in it })

        val many = (0 until 6).map { clazz("app.Premium$it") }
        val overClasses = DiscoveryRules.classBooleans(
            many, maxClasses = 4, maxPerClass = 64, maxTotal = 128,
            excludeLibraryClasses = true)
        assertEquals(4, overClasses.value.size)
        assertTrue(overClasses.diagnostics.any { "over 4 discovered classes" in it })

        val overTotal = DiscoveryRules.classBooleans(
            listOf(clazz("app.A", booleanCount = 60), clazz("app.B", booleanCount = 60),
                clazz("app.C", booleanCount = 60)),
            maxClasses = 4, maxPerClass = 64, maxTotal = 128, excludeLibraryClasses = true)
        assertEquals(2, overTotal.value.size)
        assertTrue(overTotal.diagnostics.any { "boolean total would exceed 128" in it })
    }

    @Test fun eligibleBooleansExcludeAbstractSyntheticBridgeAndShapes() {
        val owner = "app.Premium"
        val evidence = DiscoveryRules.ClassEvidence(owner, listOf(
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
        assertEquals(listOf("alsoReal", "nativeReal", "real"),
            DiscoveryRules.eligibleBooleanMethods(evidence, 64))
    }

    // --- Method discovery: parity with the removed Showly sync hook ---

    @Test fun textNameAcceptsLifecycleOwnerCandidate() {
        val candidate = method(
            "app.SyncObserver", "onStart",
            params = listOf("androidx.lifecycle.LifecycleOwner"), returns = "void")
        val result = DiscoveryRules.textNameMethods(
            listOf(candidate), "onStart", Action.NULL,
            maxTargets = 8, excludeLibraryClasses = true)
        assertEquals(
            listOf(DiscoveryRules.MethodTarget("app.SyncObserver", "onStart",
                listOf("androidx.lifecycle.LifecycleOwner"))),
            result.value)
    }

    @Test fun textNameAcceptsNoArgAndMultipleCandidates() {
        val a = method("app.Main", "onStart", returns = "void")
        val b = method("app.Other", "onStart",
            params = listOf("androidx.lifecycle.LifecycleOwner"), returns = "void")
        val result = DiscoveryRules.textNameMethods(
            listOf(a, b, a), "onStart", Action.NULL,
            maxTargets = 8, excludeLibraryClasses = true)
        assertEquals(2, result.value.size)
    }

    @Test fun textNameRejectsPrimitiveReturnAndBadShapesWithReasons() {
        val result = DiscoveryRules.textNameMethods(
            listOf(
                method("app.Main", "onStart", returns = "boolean"),
                method("app.Main", "onStart", returns = "void",
                    modifiers = public or abstract),
                method("app.Main", "onStart", returns = "void",
                    modifiers = public or synthetic),
                method("androidx.Lib", "onStart", returns = "void"),
                method("app.Main", "onStop", returns = "void"),
            ), "onStart", Action.NULL, maxTargets = 8, excludeLibraryClasses = true)
        assertTrue(result.value.isEmpty())
        assertEquals(5, result.diagnostics.size)
        assertTrue(result.diagnostics.any { "primitive return boolean" in it })
        assertTrue(result.diagnostics.any { "abstract" in it })
        assertTrue(result.diagnostics.any { "library" in it })
        assertTrue(result.diagnostics.any { "not named onStart" in it })
        assertTrue(DiscoveryRules.textNameMethods(
            emptyList(), "onStart", Action.NULL, 8, true).diagnostics.isNotEmpty())
    }

    @Test fun textNameSkipNeedsVoidAndCapsApply() {
        val reference = method("app.Main", "onStart", returns = "java.lang.Object")
        assertTrue(DiscoveryRules.textNameMethods(
            listOf(reference), "onStart", Action.SKIP, 8, true).value.isEmpty())
        assertEquals(1, DiscoveryRules.textNameMethods(
            listOf(reference), "onStart", Action.NULL, 8, true).value.size)

        val many = (0 until 10).map { method("app.Sync$it", "onStart", returns = "void") }
        val capped = DiscoveryRules.textNameMethods(
            many, "onStart", Action.NULL, maxTargets = 8, excludeLibraryClasses = true)
        assertEquals(8, capped.value.size)
        assertTrue(capped.diagnostics.any { "over 8 targets" in it })
    }

    // --- Configuration format ---

    private fun premiumRule() = HookRule(
        name = "Premium", lookup = Lookup.CLASS_BOOLEANS, needle = "KEY_PREMIUM",
        selection = Selection.ALL, action = Action.TRUE, group = "showly",
        maxClasses = "4", maxPerClass = "64", maxTotal = "128")

    private fun syncRule() = HookRule(
        name = "Sync", lookup = Lookup.TEXT_NAME, method = "onStart",
        needle = "settingsRepository", selection = Selection.ALL,
        action = Action.NULL, group = "showly", maxTotal = "8")

    @Test fun discoveryRulesValidateAndRoundTrip() {
        assertNull(premiumRule().problem())
        assertNull(syncRule().problem())
        val config = HookConfig(name = "Showly Pro",
            packages = "com.michaldrabik.showly2",
            rules = listOf(premiumRule(), syncRule()))
        assertNull(config.problem())
        val parsed = HookConfig.parse(JSONObject(config.json().toString()))
        assertEquals(config.rules, parsed.rules)
        assertEquals(1, config.json().getInt("schemaVersion"))
    }

    @Test fun legacyConfigWithoutDiscoveryFieldsStillParses() {
        val legacy = JSONObject("""
            {"format":"umbra.hooks","schemaVersion":1,"name":"Legacy",
             "packages":["net.darktunnel.app"],"mainProcessOnly":false,
             "rules":[{"name":"Ad","lookup":"TEXT","owner":"","method":"",
               "needle":"isPremium","parameters":"","matchParameters":false,
               "consecutive":false,"returnType":"boolean","flags":[],
               "selection":"ALL","index":"","action":"TRUE","value":"",
               "count":"","opcodes":"","enabled":true,"targetKind":"METHOD",
               "condition":"","trace":false}]}
        """.trimIndent())
        val parsed = HookConfig.parse(legacy)
        assertEquals("", parsed.rules.single().group)
        assertTrue(parsed.rules.single().excludeLibraryClasses)
        assertFalse(parsed.rules.single().isDiscovery)
    }

    @Test fun discoveryValidationRejectsBadShapes() {
        assertNotNull(premiumRule().copy(action = Action.NULL).problem())
        assertNotNull(premiumRule().copy(selection = Selection.UNIQUE).problem())
        assertNotNull(premiumRule().copy(needle = "").problem())
        assertNotNull(premiumRule().copy(owner = "app.Premium").problem())
        assertNotNull(premiumRule().copy(maxClasses = "99").problem())
        assertNotNull(premiumRule().copy(maxTotal = "0").problem())
        assertNotNull(premiumRule().copy(group = "bad group!").problem())
        assertNotNull(syncRule().copy(action = Action.TRUE).problem())
        assertNotNull(syncRule().copy(method = "").problem())
        assertNotNull(syncRule().copy(maxClasses = "4").problem())
        assertNotNull(syncRule().copy(maxTotal = "65").problem())
        assertNotNull(syncRule().copy(condition = "{\"index\":0,\"equals\":1}").problem())
    }

    // --- Method cache: partial groups and discovery revalidation ---

    class Fixture {
        fun flag(): Boolean = true
        fun other(): Boolean = false
        fun onStart(owner: Any) {}
        fun count(): Int = 1
    }

    private val loader = requireNotNull(Fixture::class.java.classLoader)
    private val key = "studio_method_cache_discovery_test"

    @Test fun partialCacheRoundTripAndGroupRequirement() {
        val now = 1_000_000L
        val encoded = MethodCache.encodePartial(key, now)
        val entry = MethodCache.decode(encoded, key, loader, syncRule(), now)
        val partial = entry as MethodCache.Entry.Partial
        assertEquals(now + DynamicCacheRules.PARTIAL_RETRY_MS, partial.retryAfterMs)
        // A partial stamp is meaningless without a group.
        assertNull(MethodCache.decode(encoded, key, loader,
            syncRule().copy(group = ""), now))
        // Tampered retry interval is rejected.
        val tampered = JSONObject(encoded)
            .put("retryAfterMs", now + 1000).toString()
        assertNull(MethodCache.decode(tampered, key, loader, syncRule(), now))
    }

    @Test fun discoveryCacheHitRevalidatesShape() {
        val flag = Fixture::class.java.getDeclaredMethod("flag")
        val other = Fixture::class.java.getDeclaredMethod("other")
        val encoded = MethodCache.encode(
            key, listOf(flag, other), CandidateCompleteness.COMPLETE)
        val hit = MethodCache.decode(encoded, key, loader, premiumRule(), 1_000_000L)
            as MethodCache.Entry.Hit
        assertEquals(listOf<Executable>(flag, other).sortedBy { it.name },
            hit.methods.sortedBy { it.name })

        // A non-boolean method smuggled into the cache is rejected.
        val count = Fixture::class.java.getDeclaredMethod("count")
        assertNull(MethodCache.decode(
            MethodCache.encode(key, listOf(count), CandidateCompleteness.COMPLETE),
            key, loader, premiumRule(), 1_000_000L))
        // Over the per-class cap is rejected.
        assertNull(MethodCache.decode(encoded, key, loader,
            premiumRule().copy(maxPerClass = "1"), 1_000_000L))
    }

    @Test fun textNameCacheHitRevalidatesNameAndReturn() {
        val onStart = Fixture::class.java.getDeclaredMethod("onStart", Any::class.java)
        val encoded = MethodCache.encode(
            key, listOf(onStart), CandidateCompleteness.COMPLETE)
        assertTrue(MethodCache.decode(encoded, key, loader, syncRule(), 1_000_000L)
            is MethodCache.Entry.Hit)
        assertNull(MethodCache.decode(encoded, key, loader,
            syncRule().copy(method = "onStop"), 1_000_000L))
    }

    // --- Grafika parity: anchor, billing first-class, Pairip ---

    @Test fun anchorTakesFirstValidatingOwnerAndAnchorSurvivesCap() {
        val anchor = method("app.Native", "nativeIsProActive")
        val otherAnchor = method("app.ZNative", "nativeIsProActive")
        val result = DiscoveryRules.anchorClassBooleans(
            listOf(otherAnchor, anchor),
            listOf(clazz("app.Native"), clazz("app.ZNative")),
            "nativeIsProActive", maxPerClass = 64, excludeLibraryClasses = true)
        assertEquals(listOf("app.Native"), result.value.map { it.owner })
        assertTrue(result.diagnostics.any { "2 anchor owners" in it })

        // Class over the boolean cap: anchor alone still hooks.
        val capped = DiscoveryRules.anchorClassBooleans(
            listOf(anchor), listOf(clazz("app.Native", booleanCount = 65,
                extra = listOf(anchor))),
            "nativeIsProActive", maxPerClass = 64, excludeLibraryClasses = true)
        assertEquals(listOf("nativeIsProActive"),
            capped.value.single().booleanMethods)

        // Library owner never anchors, even alone.
        val libraryAnchor = method("androidx.Native", "nativeIsProActive")
        assertTrue(DiscoveryRules.anchorClassBooleans(
            listOf(libraryAnchor), listOf(clazz("androidx.Native")),
            "nativeIsProActive", 64, true).value.isEmpty())
        // Wrong name / return / abstract are rejected with reasons.
        val rejected = DiscoveryRules.anchorClassBooleans(
            listOf(method("app.A", "other"),
                method("app.B", "nativeIsProActive", returns = "int"),
                method("app.C", "nativeIsProActive",
                    modifiers = public or abstract)),
            emptyList(), "nativeIsProActive", 64, true)
        assertTrue(rejected.value.isEmpty())
        assertEquals(4, rejected.diagnostics.size)
    }

    @Test fun firstClassOnlyTakesFirstValidatingBillingClass() {
        val result = DiscoveryRules.classBooleans(
            listOf(clazz("app.BillingB"), clazz("app.BillingA"),
                clazz("app.Empty", booleanCount = 0)),
            maxClasses = 1, maxPerClass = 64, maxTotal = 128,
            excludeLibraryClasses = true, firstClassOnly = true)
        assertEquals(listOf("app.BillingA"), result.value.map { it.owner })
        assertTrue(result.diagnostics.any { "first that validates" in it })
    }

    @Test fun pairipOwnerAndNeutralizeSelection() {
        assertEquals("a.Client", DiscoveryRules.firstOwner(
            listOf("b.Client", "a.Client", "a.Client")).value)
        assertNull(DiscoveryRules.firstOwner(emptyList()).value)
        assertNull(DiscoveryRules.firstOwner(listOf("not a class")).value)

        val owner = "com.pairip.licensecheck.LicenseClient"
        val declared = listOf(
            method(owner, "checkLicense", returns = "void"),
            method(owner, "showPaywall", returns = "boolean"),
            method(owner, "showErrorDialog", returns = "java.lang.Object"),
            method(owner, "checkLicenseCount", returns = "int"),
            method(owner, "unrelated", returns = "void"),
            method(owner, "checkLicenseAbstract", returns = "void",
                modifiers = public or abstract),
            method(owner, "paywallSynthetic", returns = "void",
                modifiers = public or synthetic),
        )
        val chosen = DiscoveryRules.neutralizeMethods(
            declared, listOf("checkLicense", "Paywall", "ErrorDialog"), 32)
        assertEquals(listOf("checkLicense", "showPaywall", "showErrorDialog"),
            chosen.map { it.name })
        // Cap trims in declaration order rather than selecting none.
        assertEquals(2, DiscoveryRules.neutralizeMethods(
            declared, listOf("checkLicense", "Paywall", "ErrorDialog"), 2).size)
    }

    // --- Pydroid parity: controllers ---

    private val navClass = "com.google.android.material.navigation.NavigationView"

    private fun nav(owner: String, name: String = "setupNav",
                    modifiers: Int = public) =
        method(owner, name, params = listOf(navClass), returns = "void",
            modifiers = modifiers)

    @Test fun controllersHookEveryPlausibleController() {
        val a = clazz("app.ControllerA")
        val b = clazz("app.ControllerB")
        val result = DiscoveryRules.controllers(
            listOf(nav("app.ControllerB"), nav("app.ControllerA")),
            listOf(a, b), navClass, "Activity",
            maxClasses = 8, maxPerClass = 64, maxTotalBooleans = 128,
            excludeLibraryClasses = true)
        assertEquals(listOf("app.ControllerA", "app.ControllerB"),
            result.value.map { it.owner })
        assertEquals(listOf("setupNav"), result.value.first().navMethods)
        assertEquals(listOf("flag0", "flag1"),
            result.value.first().booleanMethods)
    }

    @Test fun controllersExcludeLibraryActivityAndBadShapes() {
        val result = DiscoveryRules.controllers(
            listOf(
                nav("androidx.Controller"),
                nav("app.MainActivity"),
                nav("app.Abstract", modifiers = public or abstract),
                method("app.Wrong", "setupNav", params = listOf("int"),
                    returns = "void"),
                method("app.WrongReturn", "setupNav",
                    params = listOf(navClass), returns = "boolean"),
            ),
            listOf(clazz("androidx.Controller"), clazz("app.MainActivity")),
            navClass, "Activity", 8, 64, 128, true)
        assertTrue(result.value.isEmpty())
        assertTrue(result.diagnostics.any { "library" in it })
        assertTrue(result.diagnostics.any { "Activity" in it })
        assertTrue(result.diagnostics.any { "abstract" in it })
    }

    @Test fun controllerNavOnlyAndCaps() {
        // No boolean getters: nav-only still hooks, as the built-in did.
        val noBool = DiscoveryRules.controllers(
            listOf(nav("app.Controller")),
            listOf(clazz("app.Controller", booleanCount = 0)),
            navClass, "Activity", 8, 64, 128, true)
        assertEquals(1, noBool.value.size)
        assertTrue(noBool.value.single().booleanMethods.isEmpty())
        // Over per-class boolean cap: nav-only fallback.
        val capped = DiscoveryRules.controllers(
            listOf(nav("app.Controller")),
            listOf(clazz("app.Controller", booleanCount = 65)),
            navClass, "Activity", 8, 64, 128, true)
        assertTrue(capped.value.single().booleanMethods.isEmpty())
        // Boolean total cap skips later controllers with a reason.
        val many = (0 until 3).map { clazz("app.Controller$it", booleanCount = 60) }
        val total = DiscoveryRules.controllers(
            many.map { nav(it.name) }, many, navClass, "Activity",
            8, 64, 128, true)
        assertEquals(2, total.value.size)
        assertTrue(total.diagnostics.any { "boolean total would exceed 128" in it })
        // Controller count cap.
        val owners = (0 until 10).map { clazz("app.Controller$it") }
        assertEquals(8, DiscoveryRules.controllers(
            owners.map { nav(it.name) }, owners, navClass, "Activity",
            8, 64, 128, true).value.size)
    }

    // --- Grafika / Pydroid configuration format ---

    private fun grafikaRules() = listOf(
        HookRule(name = "Premium (native)", lookup = Lookup.CLASS_BOOLEANS,
            selection = Selection.ALL, action = Action.TRUE, group = "grafika",
            maxClasses = "1", maxPerClass = "64", maxTotal = "128",
            anchorMethod = "nativeIsProActive", firstClassOnly = true,
            deferUntilAppInit = true),
        HookRule(name = "Premium (billing)", lookup = Lookup.CLASS_BOOLEANS,
            needle = "ITEM_ALREADY_OWNED\nITEM_NOT_OWNED",
            selection = Selection.ALL, action = Action.TRUE, group = "grafika",
            maxClasses = "1", maxPerClass = "64", maxTotal = "128",
            firstClassOnly = true, deferUntilAppInit = true),
        HookRule(name = "Pairip", lookup = Lookup.CLASS_NEUTRALIZE,
            needle = "PAYWALL_INTENT", selection = Selection.ALL,
            action = Action.FALSE, maxTotal = "32",
            excludeLibraryClasses = false,
            fallbackOwner = "com.pairip.licensecheck.LicenseClient",
            namePatterns = "checkLicense\nPaywall\nErrorDialog"),
    )

    private fun pydroidRule() = HookRule(
        name = "Premium controller", lookup = Lookup.CONTROLLER,
        selection = Selection.ALL, action = Action.TRUE, group = "pydroid",
        maxClasses = "8", maxPerClass = "64", maxTotal = "128",
        parameterClass = navClass, excludeOwnerContains = "Activity")

    @Test fun grafikaAndPydroidConfigsValidateAndRoundTrip() {
        val grafika = HookConfig(name = "Grafika Pro",
            packages = "org.picquantmedia.grafika", rules = grafikaRules())
        assertNull(grafika.problem())
        assertEquals(grafika.rules,
            HookConfig.parse(JSONObject(grafika.json().toString())).rules)
        val pydroid = HookConfig(name = "Pydroid 3 Pro",
            packages = "ru.iiec.pydroid3", rules = listOf(pydroidRule()))
        assertNull(pydroid.problem())
        assertEquals(pydroid.rules,
            HookConfig.parse(JSONObject(pydroid.json().toString())).rules)
    }

    @Test fun newDiscoveryValidationRejectsBadShapes() {
        val native = grafikaRules()[0]
        assertNotNull(native.copy(needle = "X").problem())
        assertNotNull(native.copy(anchorMethod = "not a method").problem())
        assertNotNull(native.copy(fallbackOwner = "app.Fallback").problem())
        val pairip = grafikaRules()[2]
        assertNotNull(pairip.copy(namePatterns = "").problem())
        assertNotNull(pairip.copy(action = Action.NULL).problem())
        assertNotNull(pairip.copy(fallbackOwner = "not a class").problem())
        assertNotNull(pairip.copy(maxTotal = "65").problem())
        assertNotNull(pairip.copy(needle = "", fallbackOwner = "").problem())
        assertNull(pairip.copy(needle = "").problem())
        val controller = pydroidRule()
        assertNotNull(controller.copy(parameterClass = "").problem())
        assertNotNull(controller.copy(needle = "X").problem())
        assertNotNull(controller.copy(action = Action.NULL).problem())
        assertNotNull(controller.copy(anchorMethod = "flag").problem())
        // Discovery fields on a legacy rule are rejected, not ignored.
        assertNotNull(HookRule(name = "Legacy", lookup = Lookup.TEXT,
            needle = "isPremium", returnType = "boolean",
            selection = Selection.ALL, action = Action.TRUE,
            anchorMethod = "flag").problem())
        assertNotNull(HookRule(name = "Legacy", lookup = Lookup.TEXT,
            needle = "isPremium", returnType = "boolean",
            selection = Selection.ALL, action = Action.TRUE,
            deferUntilAppInit = true).problem())
        // Grafika premium defers; Pairip installs immediately.
        assertTrue(grafikaRules()[0].deferUntilAppInit)
        assertTrue(grafikaRules()[1].deferUntilAppInit)
        assertFalse(grafikaRules()[2].deferUntilAppInit)
    }

    @Test fun deferFlagJsonIsStrictAndBackwardCompatible() {
        val rule = grafikaRules()[0]
        val json = rule.json()
        assertTrue(json.getBoolean("deferUntilAppInit"))
        assertEquals(rule, HookRule.from(JSONObject(json.toString())))
        // Absent in older configurations: defaults to immediate install.
        json.remove("deferUntilAppInit")
        assertFalse(HookRule.from(json).deferUntilAppInit)
        // A mistyped value is rejected, never coerced to immediate.
        json.put("deferUntilAppInit", "yes")
        assertThrows(IllegalArgumentException::class.java) { HookRule.from(json) }
    }

    @Test fun appInitGateQueuesUntilOpenThenRunsImmediately() {
        val gate = AppInitGate()
        val order = mutableListOf<Int>()
        assertTrue(gate.submit { order += 1 })
        assertTrue(gate.submit { order += 2 })
        assertTrue(order.isEmpty())
        gate.open()
        assertEquals(listOf(1, 2), order)
        assertFalse(gate.submit { order += 3 })
        assertEquals(listOf(1, 2, 3), order)
        gate.open()
        assertEquals(listOf(1, 2, 3), order)
        // Cleared work (detach) never runs.
        val cleared = AppInitGate()
        var ran = false
        cleared.submit { ran = true }
        cleared.clear()
        cleared.open()
        assertFalse(ran)
    }

    class NeutralizeFixture {
        fun checkLicense() {}
        fun showPaywall(): Boolean = true
        fun unrelated() {}
        fun setupNav(view: String) {}
        fun flag(): Boolean = true
    }

    @Test fun neutralizeAndControllerCacheRevalidate() {
        val loader2 = requireNotNull(NeutralizeFixture::class.java.classLoader)
        val check = NeutralizeFixture::class.java.getDeclaredMethod("checkLicense")
        val paywall = NeutralizeFixture::class.java.getDeclaredMethod("showPaywall")
        val pairip = grafikaRules()[2]
        val encoded = MethodCache.encode(
            key, listOf(check, paywall), CandidateCompleteness.COMPLETE)
        assertTrue(MethodCache.decode(encoded, key, loader2, pairip, 1_000_000L)
            is MethodCache.Entry.Hit)
        val unrelated = NeutralizeFixture::class.java.getDeclaredMethod("unrelated")
        assertNull(MethodCache.decode(
            MethodCache.encode(key, listOf(unrelated),
                CandidateCompleteness.COMPLETE),
            key, loader2, pairip, 1_000_000L))

        val controller = pydroidRule().copy(parameterClass = "java.lang.String")
        val navMethod = NeutralizeFixture::class.java
            .getDeclaredMethod("setupNav", String::class.java)
        val flag = NeutralizeFixture::class.java.getDeclaredMethod("flag")
        assertTrue(MethodCache.decode(
            MethodCache.encode(key, listOf(navMethod, flag),
                CandidateCompleteness.COMPLETE),
            key, loader2, controller, 1_000_000L) is MethodCache.Entry.Hit)
        // A boolean getter alone is fine; an unrelated void method is not.
        assertNull(MethodCache.decode(
            MethodCache.encode(key, listOf(check), CandidateCompleteness.COMPLETE),
            key, loader2, controller, 1_000_000L))
    }

    @Test fun mixedDiscoveryPrepareForcesBooleanAndNullsRest() {
        val engine = CustomHookEngine()
        val pairip = grafikaRules()[2]
        val paywall = NeutralizeFixture::class.java.getDeclaredMethod("showPaywall")
        val check = NeutralizeFixture::class.java.getDeclaredMethod("checkLicense")
        assertEquals(false, engine.prepare(pairip, paywall).constant)
        assertNull(engine.prepare(pairip, check).constant)
        val controller = pydroidRule().copy(parameterClass = "java.lang.String")
        val flag = NeutralizeFixture::class.java.getDeclaredMethod("flag")
        val navMethod = NeutralizeFixture::class.java
            .getDeclaredMethod("setupNav", String::class.java)
        assertEquals(true, engine.prepare(controller, flag).constant)
        assertNull(engine.prepare(controller, navMethod).constant)
    }
}
