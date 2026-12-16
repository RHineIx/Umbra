package com.umbra.hooks.studio

import android.content.pm.ApplicationInfo
import android.util.Log
import android.util.AtomicFile
import com.umbra.hooks.core.DexKitRuntime
import com.umbra.hooks.core.DynamicCacheRules
import com.umbra.hooks.utils.Constants
import com.umbra.hooks.utils.PrefsManager
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface
import org.json.JSONObject
import org.json.JSONArray
import org.luckypray.dexkit.DexKitBridge
import java.io.File
import java.lang.reflect.Constructor
import java.lang.reflect.Executable
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/**
 * How much of the candidate set a search actually proved.
 *
 * [COMPLETE]: every match is present. [TRUNCATED]: an ordered prefix cut at
 * the 129th candidate, so the first entry is still the true first but
 * LAST/INDEX/UNIQUE/ALL cannot be proven. [PARTIAL]: some candidates could
 * not even be resolved, so no positional selection is trustworthy.
 */
internal enum class CandidateCompleteness { COMPLETE, TRUNCATED, PARTIAL }

internal data class CandidateResult(
    val candidates: List<Executable>,
    val completeness: CandidateCompleteness,
) {
    val complete: Boolean get() = completeness == CandidateCompleteness.COMPLETE
}

/** One ordering and selection rule shared by runtime installation and preview. */
internal object CandidateSelection {
    const val LIMIT = 128

    /** Canonical order: de-duplicated, sorted by JVM descriptor. */
    fun ordered(candidates: List<Executable>): List<Executable> =
        candidates.distinct().sortedBy { RuleSearch.descriptor(it) }

    fun result(raw: List<Executable>, completeness: CandidateCompleteness): CandidateResult {
        val ordered = ordered(raw)
        // More than LIMIT raw candidates can only be a truncated prefix:
        // searches stop at LIMIT + 1 to detect exactly that.
        val effective = if (completeness == CandidateCompleteness.COMPLETE && raw.size > LIMIT)
            CandidateCompleteness.TRUNCATED else completeness
        return CandidateResult(ordered, effective)
    }

    fun select(rule: HookRule, result: CandidateResult): List<Executable> {
        val proven = when (rule.selection) {
            Selection.FIRST -> result.completeness != CandidateCompleteness.PARTIAL
            Selection.UNIQUE, Selection.LAST, Selection.ALL, Selection.INDEX -> result.complete
        }
        if (!proven) throw TooManyMatchesException(
            "${rule.selection} selection needs complete results; this search was " +
                "${result.completeness.name.lowercase()} at ${result.candidates.size} candidates. Narrow the rule.")
        return RuleSearch.select(rule, result.candidates)
    }
}

/** Logging must never break the intercepted method or abort sibling rules. */
internal fun safelyLog(block: () -> Unit) {
    try {
        block()
    } catch (error: VirtualMachineError) {
        throw error
    } catch (_: Throwable) {
        // Diagnostics are best-effort only.
    }
}

/** Hit counting exists only when a diagnostics listener will consume it. */
internal class HitCounter(private val enabled: Boolean) {
    private val hits = java.util.concurrent.atomic.AtomicLong(0)
    val count: Long get() = hits.get()
    fun next(): Long? = if (enabled) hits.incrementAndGet() else null
}

/** Installs user configurations in the target process. A bad rule never aborts its siblings. */
internal class CustomHookEngine {
    private val handles = mutableListOf<XposedInterface.HookHandle>()

    fun install(module: XposedModule, target: XposedModuleInterface.PackageReadyParam): Boolean {
        // User cache-clear request, honoured before any cached method is
        // read — and even when no configuration is currently enabled, so
        // clearing a disabled config's cache still works. Main process
        // only, like orphan cleanup, to avoid cross-process races; a
        // secondary process may use the stale cache until the main
        // process next starts and performs the wipe.
        if (isMainProcess(target.packageName)) {
            runCatching {
                val requested = PrefsManager.requestedClearGeneration(module, target.packageName)
                val dir = File(target.applicationInfo.dataDir, "files/umbra-hook-cache")
                val marker = File(dir, CLEAR_MARKER_FILE)
                val stored = marker.takeIf { it.isFile }
                    ?.readText()?.trim()?.toLongOrNull() ?: 0L
                if (com.umbra.hooks.core.CacheClearRules.shouldClear(requested, stored)) {
                    dir.listFiles()?.forEach { file ->
                        if (file.name != CLEAR_MARKER_FILE) file.delete()
                    }
                    dir.mkdirs()
                    marker.writeText(requested.toString())
                    safelyLog {
                        module.log(Log.INFO, StudioDiagnostics.TAG,
                            "[${target.packageName}] [CACHE] Cleared by user request; rediscovering.")
                    }
                }
            }
        }
        val document = try {
            module.getRemotePreferences(Constants.PREFS_FILE).getString(Constants.KEY_CUSTOM_HOOKS_CONFIG, null)
        } catch (error: Exception) {
            safelyLog { module.log(Log.ERROR, StudioDiagnostics.TAG, "[${target.packageName}] Cannot read runtime configuration: ${error.javaClass.simpleName}") }
            return false
        }
        val configs = try {
            RuntimeSnapshot.decode(document).filter {
                target.packageName in it.targets() &&
                    (!it.mainProcessOnly || isMainProcess(target.packageName))
            }
        }
        catch (error: Exception) {
            safelyLog { module.log(Log.ERROR, StudioDiagnostics.TAG, "[${target.packageName}] Invalid runtime configuration: ${error.javaClass.simpleName}") }
            return false
        }
        if (configs.isEmpty()) return false
        val diagnostics = StudioDiagnostics(PrefsManager.getHookInt(module, Constants.KEY_GLOBAL_LOGS, 0) == 1) { level, message ->
            safelyLog { module.log(level, StudioDiagnostics.TAG, "[${target.packageName}] $message") }
        }
        val loader = target.classLoader
        // Orphan slot cleanup, main process only to avoid cross-process
        // races: slots for deleted/reordered configurations are removed.
        if (isMainProcess(target.packageName)) {
            runCatching {
                val expected = configs.flatMap { config ->
                    config.rules.indices.map { cacheFile(target, config, it).baseFile.name }
                }.toSet()
                File(target.applicationInfo.dataDir, "files/umbra-hook-cache")
                    .listFiles()?.forEach { file ->
                        if (file.name.endsWith(".json") && file.name !in expected) file.delete()
                    }
            }
        }
        val occupied = HashSet<Executable>()
        var installed = 0
        var bridge: DexKitBridge? = null
        try {
            for (config in configs) {
                diagnostics.info("Configuration ${config.name}: ${config.rules.size} rules")
                for ((ruleIndex, rule) in config.rules.withIndex()) {
                    if (!rule.enabled) {
                        diagnostics.info("${rule.name}: disabled, skipped")
                        continue
                    }
                    try {
                        val compiled = CompiledRule(rule)
                        val cacheKey = cacheKey(module, target, rule)
                        val cacheFile = cacheFile(target, config, ruleIndex)
                        val cached = readCache(cacheFile, cacheKey, loader, rule)
                        if (cached is MethodCache.Entry.Negative &&
                            DynamicCacheRules.negativeActive(cached.retryAfterMs, System.currentTimeMillis())) {
                            diagnostics.info("${rule.name}: no match cached; search deferred by negative-cache backoff")
                            continue
                        }
                        val previousFailures = (cached as? MethodCache.Entry.Negative)?.failures ?: 0
                        var selected: List<Executable> =
                            (cached as? MethodCache.Entry.Hit)?.methods ?: emptyList()
                        var matched = selected.size
                        var completeness = (cached as? MethodCache.Entry.Hit)?.completeness
                            ?: CandidateCompleteness.COMPLETE
                        var path = "cache"
                        var lastFailure: String? = null
                        val searched = cached !is MethodCache.Entry.Hit
                        if (searched) {
                            selected = emptyList()
                            for (step in RuleSearch.steps(rule)) {
                                try {
                                    val needsDex = step != Lookup.EXACT || rule.opcodes.isNotBlank()
                                    if (needsDex && bridge == null) bridge = DexKitRuntime.open(module, target.applicationInfo, loader)
                                    val result = find(rule, compiled, step, loader, bridge)
                                    matched = result.candidates.size
                                    completeness = result.completeness
                                    val choice = CandidateSelection.select(rule, result)
                                    diagnostics.info("${rule.name}: ${step.name} matched $matched " +
                                        "(${completeness.name.lowercase()}), selected ${choice.size}")
                                    if (choice.isNotEmpty()) { selected = choice; path = step.name; break }
                                } catch (error: TooManyMatchesException) {
                                    // A later, narrower AUTO step may still
                                    // succeed, but the reason this step was
                                    // rejected must survive to the final report
                                    // instead of looking like zero candidates.
                                    lastFailure = error.message
                                    diagnostics.warning("${rule.name}: ${step.name} matched too many methods; narrow the rule")
                                } catch (error: Exception) {
                                    lastFailure = error.javaClass.simpleName
                                    diagnostics.warning("${rule.name}: ${step.name} search failed: ${error.javaClass.simpleName}")
                                }
                            }
                        }
                        diagnostics.info("${rule.name}: $path matched $matched " +
                            "(${completeness.name.lowercase()}), selected ${selected.size}")
                        if (selected.isEmpty()) {
                            diagnostics.warning(
                                "${rule.name}: no selected method ($matched candidates in final search" +
                                    (lastFailure?.let { "; last failure: $it" } ?: "") + ")"
                            )
                            // Negative cache with backoff: do not rescan
                            // DexKit on every process start for a rule
                            // that currently selects nothing.
                            if (searched) writeNegativeCache(cacheFile, cacheKey, previousFailures + 1)
                            continue
                        }
                        var installedForRule = 0
                        var resolutionCacheable = true
                        for (method in selected) {
                            if (method in occupied) {
                                diagnostics.warning("${rule.name}: duplicate target skipped")
                                continue
                            }
                            val plan = try {
                                prepare(rule, method)
                            } catch (error: Exception) {
                                resolutionCacheable = false
                                diagnostics.warning("${rule.name}: ${signature(method)} skipped: ${error.javaClass.simpleName}")
                                continue
                            } catch (error: LinkageError) {
                                resolutionCacheable = false
                                diagnostics.warning("${rule.name}: ${signature(method)} unavailable: ${error.javaClass.simpleName}")
                                continue
                            }
                            try {
                                val firstUse = diagnostics.firstUse(rule.name)
                                val failureReported = AtomicBoolean(false)
                                // firstUse is non-null only when diagnostics
                                // are enabled, so hits are counted only when
                                // a listener will consume them. All logging
                                // is isolated: it can never break the
                                // intercepted method.
                                val hits = HitCounter(firstUse != null)
                                handles += module.hook(method).intercept { chain ->
                                    safelyLog {
                                        firstUse?.invoke()
                                        hits.next()?.let { hit ->
                                            if (rule.trace) diagnostics.info(
                                                "${rule.name}: hit #$hit args=${chain.args.map { describeArg(it) }}")
                                            else if (hit == 10L || hit == 100L || hit == 1000L)
                                                diagnostics.info("${rule.name}: $hit hits")
                                        }
                                    }
                                    if (!plan.conditionMatches(chain.args)) {
                                        return@intercept chain.proceed()
                                    }
                                    plan.invoke(chain) { error ->
                                        safelyLog {
                                            if (failureReported.compareAndSet(false, true))
                                                diagnostics.warning("${rule.name}: action failed: ${error.javaClass.simpleName}")
                                        }
                                    }
                                }
                                occupied += method
                                installed++
                                installedForRule++
                                diagnostics.info("${rule.name}: installed on ${signature(method)}")
                            } catch (error: Exception) {
                                resolutionCacheable = false
                                diagnostics.warning("${rule.name}: ${signature(method)} skipped: ${error.javaClass.simpleName}")
                            } catch (error: LinkageError) {
                                resolutionCacheable = false
                                diagnostics.warning("${rule.name}: ${signature(method)} unavailable: ${error.javaClass.simpleName}")
                            }
                        }
                        // Only a fully installed resolution is cached. Caching
                        // a partial one would freeze a transient failure (or a
                        // duplicate owned by another rule) until the APK or
                        // the rule definition changed.
                        if (searched && resolutionCacheable && installedForRule == selected.size) {
                            if (writeCache(cacheFile, cacheKey, selected, completeness)) diagnostics.info("${rule.name}: cached for this APK and rule")
                            else diagnostics.warning("${rule.name}: could not save method cache")
                        }
                    } catch (error: Exception) {
                        diagnostics.warning("${rule.name}: skipped: ${error.javaClass.simpleName}")
                    } catch (error: LinkageError) {
                        diagnostics.warning("${rule.name}: unavailable: ${error.javaClass.simpleName}")
                    }
                }
            }
        } finally { bridge?.close() }
        diagnostics.info("Installed $installed hooks from ${configs.size} configurations")
        return true
    }

    private fun isMainProcess(packageName: String): Boolean {
        val process = if (android.os.Build.VERSION.SDK_INT >= 28) {
            android.app.Application.getProcessName()
        } else {
            runCatching {
                Class.forName("android.app.ActivityThread")
                    .getMethod("currentProcessName").invoke(null) as? String
            }.getOrNull()
        }
        // Unknown process name keeps previous behavior (install).
        return process == null || process == packageName
    }

    fun detach() {
        handles.asReversed().forEach { runCatching { it.unhook() } }
        handles.clear()
    }

    private fun find(
        rule: HookRule,
        compiled: CompiledRule,
        step: Lookup,
        loader: ClassLoader,
        bridge: DexKitBridge?,
    ): CandidateResult {
        if (step == Lookup.EXACT && rule.opcodes.isBlank()) {
            val exact = RuleSearch.exactExecutables(rule, loader)
            return CandidateSelection.result(exact,
                if (exact.size > CandidateSelection.LIMIT) CandidateCompleteness.TRUNCATED
                else CandidateCompleteness.COMPLETE)
        }
        val dex = checkNotNull(bridge)
        val data = RuleSearch.find(dex, rule, step)
        var unresolved = 0
        val resolved = data.mapNotNull { item ->
            runCatching<Executable> {
                if (item.isConstructor) item.getConstructorInstance(loader)
                else item.getMethodInstance(loader)
            }.onFailure { unresolved++ }.getOrNull()
        }.filter { compiled.matches(it) }
        // RuleSearch stops at LIMIT + 1 ordered candidates; reaching that
        // bound means the set may continue past what was returned.
        val completeness = when {
            unresolved > 0 -> CandidateCompleteness.PARTIAL
            data.size > CandidateSelection.LIMIT -> CandidateCompleteness.TRUNCATED
            else -> CandidateCompleteness.COMPLETE
        }
        return CandidateSelection.result(resolved, completeness)
    }

    private fun describeArg(value: Any?): String = when (value) {
        null -> "null"
        is Number, is Boolean, is Char -> value.toString()
        is String -> "\"" + value.take(40) + "\""
        else -> value.javaClass.simpleName
    }

    internal fun matches(rule: HookRule, method: Method): Boolean = CompiledRule(rule).matches(method)

    @Suppress("UNCHECKED_CAST")
    internal fun select(rule: HookRule, methods: List<Method>): List<Method> =
        CandidateSelection.select(rule, CandidateSelection.result(methods,
            if (methods.size > CandidateSelection.LIMIT) CandidateCompleteness.TRUNCATED
            else CandidateCompleteness.COMPLETE)) as List<Method>

    /**
     * Everything an action needs, parsed and validated once at install time.
     *
     * The intercepted call itself must stay cheap: no JSON parsing, no field
     * or constructor lookup, and no type conversion per invocation. An invalid
     * action therefore fails here, while the rule is being installed, instead
     * of silently falling back on every call.
     */
    internal class ActionPlan internal constructor(
        internal val action: Action,
        internal val constant: Any? = null,
        internal val fields: List<Pair<Field, Any?>> = emptyList(),
        private val conditionIndex: Int = -1,
        private val conditionValue: Any? = null,
        internal val replacements: List<Pair<Int, Any?>> = emptyList(),
        internal val afterConstant: Any? = null,
        internal val afterConstructor: Constructor<*>? = null,
        internal val afterArguments: Array<Any?> = emptyArray(),
    ) {
        fun conditionMatches(args: List<Any?>): Boolean {
            if (conditionIndex < 0) return true
            val actual = args.getOrNull(conditionIndex) ?: return conditionValue == null
            return when {
                conditionValue is Number && actual is Number ->
                    conditionValue.toDouble() == actual.toDouble()
                else -> conditionValue == actual
            }
        }

        fun invoke(chain: XposedInterface.Chain, reportFailure: (Throwable) -> Unit): Any? = when (action) {
            Action.SKIP, Action.NULL, Action.TRUE, Action.FALSE,
            Action.INT, Action.LONG, Action.FLOAT, Action.DOUBLE,
            Action.BYTE, Action.SHORT, Action.CHAR, Action.TEXT -> constant
            Action.FIELDS -> {
                try {
                    fields.forEach { (field, value) ->
                        // Static fields set on the class; instance fields
                        // set on the intercepted object.
                        field.set(if (Modifier.isStatic(field.modifiers)) null else chain.thisObject, value)
                    }
                } catch (error: Exception) {
                    reportFailure(error)
                }
                chain.proceed()
            }
            Action.ARGUMENTS, Action.BEFORE -> {
                val args = chain.args.toTypedArray()
                replacements.forEach { (index, value) -> args[index] = value }
                chain.proceed(args)
            }
            Action.AFTER -> {
                val result = chain.proceed()
                val constructor = afterConstructor ?: return afterConstant
                try {
                    constructor.newInstance(*afterArguments.clone())
                } catch (error: Exception) {
                    reportFailure(error)
                    result
                } catch (error: LinkageError) {
                    reportFailure(error)
                    result
                }
            }
        }
    }

    internal fun prepare(rule: HookRule, executable: Executable): ActionPlan {
        val plan = prepareAction(rule, executable)
        if (rule.condition.isBlank()) return plan
        val condition = JsonGuard.parseObject(rule.condition)
        val index = condition.getInt("index")
        require(index in executable.parameterTypes.indices) { "Condition index out of range." }
        val expected = convert(condition.get("equals"), executable.parameterTypes[index])
        return ActionPlan(plan.action, plan.constant, plan.fields, index, expected,
            plan.replacements, plan.afterConstant,
            plan.afterConstructor, plan.afterArguments)
    }

    private fun prepareAction(rule: HookRule, executable: Executable): ActionPlan {
        // A constructor cannot be skipped or made to return a value, even
        // when a search or a stale cache hands one to a return action.
        if (executable is Constructor<*>) require(
            rule.action in setOf(Action.FIELDS, Action.ARGUMENTS, Action.BEFORE)) {
            "Constructor rules support field and argument actions only."
        }
        val method = executable as? Method
        val returnType = method?.returnType ?: Void.TYPE
        return when (rule.action) {
        Action.SKIP -> { require(returnType == Void.TYPE); ActionPlan(rule.action) }
        Action.NULL -> { require(method != null && !returnType.isPrimitive); ActionPlan(rule.action) }
        Action.TRUE, Action.FALSE -> {
            require(returnType == Boolean::class.javaPrimitiveType ||
                returnType == Boolean::class.javaObjectType)
            ActionPlan(rule.action, constant = rule.action == Action.TRUE)
        }
        Action.INT -> {
            require(returnType == Int::class.javaPrimitiveType ||
                returnType == Int::class.javaObjectType)
            ActionPlan(rule.action, constant = rule.value.toInt())
        }
        Action.LONG -> {
            require(returnType == Long::class.javaPrimitiveType ||
                returnType == Long::class.javaObjectType)
            ActionPlan(rule.action, constant = rule.value.toLong())
        }
        Action.TEXT -> {
            require(returnType.isAssignableFrom(String::class.java))
            ActionPlan(rule.action, constant = rule.value)
        }
        Action.FLOAT -> {
            require(returnType == Float::class.javaPrimitiveType || returnType == Float::class.javaObjectType)
            ActionPlan(rule.action, constant = rule.value.toFloat())
        }
        Action.DOUBLE -> {
            require(returnType == Double::class.javaPrimitiveType || returnType == Double::class.javaObjectType)
            ActionPlan(rule.action, constant = rule.value.toDouble())
        }
        Action.BYTE -> {
            require(returnType == Byte::class.javaPrimitiveType || returnType == Byte::class.javaObjectType)
            ActionPlan(rule.action, constant = rule.value.toByte())
        }
        Action.SHORT -> {
            require(returnType == Short::class.javaPrimitiveType || returnType == Short::class.javaObjectType)
            ActionPlan(rule.action, constant = rule.value.toShort())
        }
        Action.CHAR -> {
            require(returnType == Char::class.javaPrimitiveType || returnType == Char::class.javaObjectType)
            ActionPlan(rule.action, constant = rule.value.single())
        }
        Action.FIELDS -> ActionPlan(rule.action, fields = resolveFields(executable, rule.value))
        Action.ARGUMENTS, Action.BEFORE ->
            ActionPlan(rule.action, replacements = parseReplacements(executable, rule.value))
        Action.AFTER -> afterPlan(requireNotNull(method) { "AFTER needs a method." }, rule.value)
        }
    }

    /**
     * Static boolean fields, resolved through the superclass chain. The
     * nearest declaration shadows an inherited field of the same name, so an
     * incompatible nearest field is an error rather than a reason to keep
     * searching upwards.
     */
    internal fun resolveFields(executable: Executable, value: String): List<Pair<Field, Any?>> =
        value.lines().filter(String::isNotBlank).map { line ->
            val name = line.substringBefore('=').trim()
            val raw = line.substringAfter('=').trim()
            var owner: Class<*>? = executable.declaringClass
            var field: Field? = null
            while (owner != null && field == null) {
                field = try { owner.getDeclaredField(name) } catch (_: NoSuchFieldException) { null }
                owner = owner.superclass
            }
            val resolved = requireNotNull(field) { "No field named $name." }
            require(!Modifier.isFinal(resolved.modifiers)) { "Field $name is final." }
            // Instance fields need an intercepted object; static methods
            // have none, so reject that combination at install time.
            require(Modifier.isStatic(resolved.modifiers) ||
                (executable as? Method)?.let { !Modifier.isStatic(it.modifiers) } != false) {
                "Instance field $name needs an instance method or constructor."
            }
            resolved.isAccessible = true
            val parsed = JsonGuard.parseObject("{\"v\":$raw}").get("v")
            resolved to convert(parsed, resolved.type)
        }

    internal fun parseReplacements(method: Executable, value: String): List<Pair<Int, Any?>> {
        val json = JsonGuard.parseObject(value)
        return json.keys().asSequence().map { key ->
            val index = key.toInt()
            require(index in method.parameterTypes.indices)
            index to convert(json.get(key), method.parameterTypes[index])
        }.toList()
    }

    internal fun changeArguments(args: Array<Any?>, method: Method, value: String): Array<Any?> {
        parseReplacements(method, value).forEach { (index, replacement) ->
            require(index in args.indices)
            args[index] = replacement
        }
        return args
    }

    private fun afterPlan(method: Method, value: String): ActionPlan {
        val input = JsonGuard.parseObject("{\"result\":$value}").get("result")
        val expected = method.returnType
        require(expected != Void.TYPE)
        if (input !is JSONObject) {
            return ActionPlan(Action.AFTER, afterConstant = convert(input, expected))
        }
        val target = Class.forName(typeName(input.getString("class")), false, method.declaringClass.classLoader)
        require(expected.isAssignableFrom(target))
        val values = input.getJSONArray("args")
        val matches = target.declaredConstructors.mapNotNull { constructor ->
            if (constructor.parameterCount != values.length()) return@mapNotNull null
            runCatching {
                val args = Array<Any?>(values.length()) { i -> convert(values.get(i), constructor.parameterTypes[i]) }
                constructor to args
            }.getOrNull()
        }
        require(matches.size == 1) { "Constructor must match exactly one overload." }
        val (constructor, args) = matches.single()
        constructor.isAccessible = true
        return ActionPlan(Action.AFTER, afterConstructor = constructor, afterArguments = args)
    }

    private fun convert(input: Any, type: Class<*>): Any? {
        if (input == JSONObject.NULL) { require(!type.isPrimitive); return null }
        return when (type) {
            Boolean::class.javaPrimitiveType, Boolean::class.javaObjectType -> input as Boolean
            Byte::class.javaPrimitiveType, Byte::class.javaObjectType -> integral(input).also { require(it in Byte.MIN_VALUE..Byte.MAX_VALUE) }.toByte()
            Short::class.javaPrimitiveType, Short::class.javaObjectType -> integral(input).also { require(it in Short.MIN_VALUE..Short.MAX_VALUE) }.toShort()
            Int::class.javaPrimitiveType, Int::class.javaObjectType -> integral(input).also { require(it in Int.MIN_VALUE..Int.MAX_VALUE) }.toInt()
            Long::class.javaPrimitiveType, Long::class.javaObjectType -> integral(input)
            Float::class.javaPrimitiveType, Float::class.javaObjectType -> (input as Number).toFloat()
            Double::class.javaPrimitiveType, Double::class.javaObjectType -> (input as Number).toDouble()
            Char::class.javaPrimitiveType, Char::class.javaObjectType -> (input as String).single()
            else -> { require(type.isInstance(input)); input }
        }
    }

    private fun integral(value: Any): Long = (value as Number).toString().toLongOrNull()
        ?: throw IllegalArgumentException("Expected an integral number")

    private fun cacheKey(
        module: XposedModule,
        target: XposedModuleInterface.PackageReadyParam,
        rule: HookRule,
    ): String {
        // The module's own APK identity stands in for its version: there is
        // no BuildConfig version in the target process, and any module
        // update changes the APK file, which must invalidate resolutions
        // made by older engine code.
        val moduleIdentity = apkIdentity(runCatching { module.moduleApplicationInfo }.getOrNull())
        val material = cacheKeyMaterial(target.packageName, apkIdentity(target.applicationInfo),
            moduleIdentity, rule)
        val hash = MessageDigest.getInstance("SHA-256").digest(material.toByteArray())
            .joinToString("") { "%02x".format(it) }
        return "studio_method_cache_$hash"
    }

    private fun apkIdentity(app: ApplicationInfo?): String {
        val paths = listOfNotNull(app?.sourceDir) + app?.splitSourceDirs.orEmpty()
        if (paths.isEmpty()) return "unknown"
        return paths.joinToString("|") { path ->
            val file = File(path)
            "$path:${file.length()}:${file.lastModified()}"
        }
    }

    /**
     * One slot per configuration and rule position. Keying the file by
     * configuration and rule names let two configurations that share those
     * names overwrite each other's cache and rescan on every start; the
     * persisted configuration id cannot collide that way. Reordering rules
     * only costs one rescan, because the identity inside the file still has
     * to match the rule definition.
     */
    private fun cacheFile(
        target: XposedModuleInterface.PackageReadyParam,
        config: HookConfig,
        ruleIndex: Int,
    ): AtomicFile {
        val slot = MessageDigest.getInstance("SHA-256")
            .digest("schema=${DynamicCacheRules.SCHEMA}|${config.id}|$ruleIndex".toByteArray())
            .joinToString("") { "%02x".format(it) }
        return AtomicFile(File(target.applicationInfo.dataDir, "files/umbra-hook-cache/$slot.json"))
    }

    private fun readCache(
        file: AtomicFile,
        key: String,
        loader: ClassLoader,
        rule: HookRule,
    ): MethodCache.Entry? = runCatching {
        // The cache lives in the target app's data directory, so its size is
        // bounded before parsing instead of trusting the file.
        val bytes = file.openRead().use { input ->
            val buffer = ByteArray(MAX_CACHE_BYTES + 1)
            var total = 0
            while (total < buffer.size) {
                val read = input.read(buffer, total, buffer.size - total)
                if (read < 0) break
                total += read
            }
            require(total <= MAX_CACHE_BYTES) { "Method cache is too large." }
            buffer.copyOf(total)
        }
        MethodCache.decode(String(bytes, Charsets.UTF_8), key, loader, rule,
            System.currentTimeMillis())
    }.getOrNull()

    private fun writeCache(
        file: AtomicFile,
        key: String,
        methods: List<Executable>,
        completeness: CandidateCompleteness,
    ): Boolean = writeCacheText(file, MethodCache.encode(key, methods, completeness))

    private fun writeNegativeCache(file: AtomicFile, key: String, failures: Int): Boolean =
        writeCacheText(file, MethodCache.encodeNegative(key, failures, System.currentTimeMillis()))

    private fun writeCacheText(file: AtomicFile, text: String): Boolean = runCatching {
        require(file.baseFile.parentFile?.mkdirs() == true || file.baseFile.parentFile?.isDirectory == true)
        val bytes = text.toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_CACHE_BYTES)
        val output = file.startWrite()
        try { output.write(bytes); file.finishWrite(output) }
        catch (error: Exception) { file.failWrite(output); throw error }
        true
    }.getOrDefault(false)

    private fun signature(method: Executable): String = method.declaringClass.name + "." + method.name +
        method.parameterTypes.joinToString(",", "(", ")") { it.name }

    private companion object {
        const val MAX_CACHE_BYTES = 64 * 1024

        /** Clear generation last honoured; not a .json slot, so orphan
         *  cleanup leaves it alone. */
        const val CLEAR_MARKER_FILE = ".umbra-clear-generation"
    }
}

/** Cache identity material; hashed before it is stored in the target app. */
internal fun cacheKeyMaterial(
    packageName: String,
    apkIdentity: String,
    moduleIdentity: String,
    rule: HookRule,
): String = "schema=${DynamicCacheRules.SCHEMA}|module=$moduleIdentity" +
    "|package=$packageName|apk=$apkIdentity|rule=${rule.json()}"

/**
 * Studio method cache document. Pure encode/decode so the semantic
 * revalidation is unit-testable without Android file APIs.
 *
 * A cached entry is trusted only after full revalidation against the rule:
 * identity and schema, target kind, owner/name constraints the lookup
 * implies, the compiled matcher, canonical ordering, selection cardinality
 * and completeness, and prepare-time action validation for every entry.
 * Anything else is a miss and the rule is searched again. Bytecode-only
 * evidence (needle text, opcodes) cannot be rechecked without DexKit; it is
 * bound by the identity, which covers the rule, the target APK and the
 * module APK.
 */
internal object MethodCache {
    sealed interface Entry {
        data class Hit(
            val methods: List<Executable>,
            val completeness: CandidateCompleteness,
        ) : Entry

        data class Negative(val failures: Int, val retryAfterMs: Long) : Entry
    }

    private const val MAX_PARAMETERS = 255
    private const val CLOCK_SKEW_MS = 5L * 60 * 1000

    fun encode(key: String, methods: List<Executable>, completeness: CandidateCompleteness): String {
        val data = JSONArray()
        CandidateSelection.ordered(methods).forEach { method ->
            data.put(JSONObject().put("class", method.declaringClass.name)
                .put("name", method.name)
                .put("kind", if (method is Constructor<*>) "constructor" else "method")
                .put("parameters", JSONArray(method.parameterTypes.map { it.name })))
        }
        return JSONObject().put("identity", key).put("schema", DynamicCacheRules.SCHEMA)
            .put("completeness", completeness.name).put("methods", data).toString()
    }

    fun encodeNegative(key: String, failures: Int, nowMs: Long): String {
        val bounded = failures.coerceIn(1, DynamicCacheRules.NEGATIVE_MAX_FAILURES)
        return JSONObject().put("identity", key).put("schema", DynamicCacheRules.SCHEMA)
            .put("negative", true).put("failures", bounded).put("writtenAtMs", nowMs)
            .put("retryAfterMs", nowMs + DynamicCacheRules.negativeDelayMs(bounded)).toString()
    }

    fun decode(
        text: String,
        key: String,
        loader: ClassLoader,
        rule: HookRule,
        nowMs: Long,
    ): Entry? = runCatching {
        val document = JsonGuard.parseObject(text)
        require(document.getString("identity") == key) { "Cache identity mismatch." }
        require(document.getInt("schema") == DynamicCacheRules.SCHEMA) { "Cache schema mismatch." }
        if (document.optBoolean("negative", false)) {
            val failures = document.getInt("failures")
            require(failures in 1..DynamicCacheRules.NEGATIVE_MAX_FAILURES)
            val writtenAt = document.getLong("writtenAtMs")
            val retryAfter = document.getLong("retryAfterMs")
            require(writtenAt <= nowMs + CLOCK_SKEW_MS) { "Negative cache is from the future." }
            require(retryAfter - writtenAt == DynamicCacheRules.negativeDelayMs(failures)) {
                "Negative cache backoff mismatch."
            }
            return@runCatching Entry.Negative(failures, retryAfter)
        }
        require(rule.problem() == null) { "Cached rule is no longer valid." }
        val completeness = CandidateCompleteness.valueOf(document.getString("completeness"))
        require(completeness != CandidateCompleteness.PARTIAL) { "Partial results are not cacheable." }
        require(rule.selection == Selection.FIRST || completeness == CandidateCompleteness.COMPLETE) {
            "Truncated results only prove FIRST."
        }
        val data = document.getJSONArray("methods")
        require(data.length() in 1..CandidateSelection.LIMIT) { "Cached method count out of range." }
        require(rule.selection == Selection.ALL || data.length() == 1) {
            "Cached cardinality does not match the selection."
        }
        val compiled = CompiledRule(rule)
        val methods = (0 until data.length()).map { i ->
            val item = data.getJSONObject(i)
            val kind = item.getString("kind")
            require(kind == "method" || kind == "constructor") { "Unknown cached kind." }
            require((kind == "constructor") == (rule.targetKind == TargetKind.CONSTRUCTOR)) {
                "Cached kind does not match the rule target."
            }
            val className = item.getString("class")
            val name = item.getString("name")
            require(className.isNotBlank() && name.isNotBlank())
            val parameterArray = item.getJSONArray("parameters")
            require(parameterArray.length() <= MAX_PARAMETERS)
            val params = (0 until parameterArray.length()).map { parameterArray.getString(it) }
            require(params.all(String::isNotBlank))
            val owner = Class.forName(className, false, loader)
            val executable: Executable = if (kind == "constructor") {
                require(name == owner.name) { "Cached constructor name mismatch." }
                owner.declaredConstructors.single {
                    it.parameterTypes.map(Class<*>::getName) == params
                }
            } else {
                require(name != "<init>" && name != "<clinit>")
                owner.declaredMethods.single {
                    it.name == name && it.parameterTypes.map(Class<*>::getName) == params
                }
            }
            require(compiled.matches(executable)) { "Cached method no longer matches the rule." }
            requireOwnerAndName(rule, executable, loader)
            // The action must still fit this exact target; a cache must
            // never resurrect a resolution prepare would now reject.
            CustomHookEngine().prepare(rule, executable)
            executable
        }
        require(methods.distinct().size == methods.size) { "Method cache contains duplicates." }
        require(methods == CandidateSelection.ordered(methods)) { "Method cache is not in canonical order." }
        Entry.Hit(methods, completeness)
    }.getOrNull()

    private fun requireOwnerAndName(rule: HookRule, executable: Executable, loader: ClassLoader) {
        when (rule.lookup) {
            Lookup.EXACT -> {
                if (rule.targetKind == TargetKind.METHOD) {
                    require(executable.name == rule.method.trim()) { "Cached name does not match the rule." }
                }
                // Exact reflection also finds inherited methods, so the
                // declaring class may be the owner or one of its supertypes.
                val owner = Class.forName(typeName(rule.owner), false, loader)
                require(executable.declaringClass == owner ||
                    executable.declaringClass.isAssignableFrom(owner)) {
                    "Cached owner does not match the rule."
                }
            }
            Lookup.CLASS_FIRST ->
                require(executable.declaringClass.name == typeName(rule.owner)) {
                    "Cached owner does not match the rule."
                }
            // TEXT, SIGNATURE and AUTO (which may resolve through any of
            // its steps) impose no owner/name constraint to recheck.
            Lookup.TEXT, Lookup.SIGNATURE, Lookup.AUTO -> Unit
        }
    }
}
