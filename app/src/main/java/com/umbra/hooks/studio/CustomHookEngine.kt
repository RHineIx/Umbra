package com.umbra.hooks.studio

import android.util.Log
import android.util.AtomicFile
import com.umbra.hooks.core.DexKitRuntime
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

/** Installs user configurations in the target process. A bad rule never aborts its siblings. */
internal class CustomHookEngine {
    private val handles = mutableListOf<XposedInterface.HookHandle>()

    fun install(module: XposedModule, target: XposedModuleInterface.PackageReadyParam): Boolean {
        val document = try {
            module.getRemotePreferences(Constants.PREFS_FILE).getString(Constants.KEY_CUSTOM_HOOKS_CONFIG, null)
        } catch (error: Exception) {
            module.log(Log.ERROR, StudioDiagnostics.TAG, "[${target.packageName}] Cannot read runtime configuration: ${error.javaClass.simpleName}")
            return false
        }
        val configs = try {
            RuntimeSnapshot.decode(document).filter {
                target.packageName in it.targets() &&
                    (!it.mainProcessOnly || isMainProcess(target.packageName))
            }
        }
        catch (error: Exception) {
            module.log(Log.ERROR, StudioDiagnostics.TAG, "[${target.packageName}] Invalid runtime configuration: ${error.javaClass.simpleName}")
            return false
        }
        if (configs.isEmpty()) return false
        val diagnostics = StudioDiagnostics(PrefsManager.getHookInt(module, Constants.KEY_GLOBAL_LOGS, 0) == 1) { level, message ->
            module.log(level, StudioDiagnostics.TAG, "[${target.packageName}] $message")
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
                        val cacheKey = cacheKey(target, rule)
                        val cacheFile = cacheFile(target, config, ruleIndex)
                        val cached = readCache(cacheFile, cacheKey, loader, compiled)
                        var selected: List<Executable> = cached ?: emptyList()
                        var matched = selected.size
                        var path = "cache"
                        var lastFailure: String? = null
                        if (cached == null) {
                            selected = emptyList()
                            for (step in RuleSearch.steps(rule)) {
                                try {
                                    val needsDex = step != Lookup.EXACT || rule.opcodes.isNotBlank()
                                    if (needsDex && bridge == null) bridge = DexKitRuntime.open(module, target.applicationInfo, loader)
                                    val candidates = find(rule, compiled, step, loader, bridge).distinct().sortedBy(::signature)
                                    matched = candidates.size
                                    val choice = RuleSearch.select(rule, candidates)
                                    diagnostics.info("${rule.name}: ${step.name} matched $matched, selected ${choice.size}")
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
                        diagnostics.info("${rule.name}: $path matched $matched, selected ${selected.size}")
                        if (selected.isEmpty()) {
                            diagnostics.warning(
                                "${rule.name}: no selected method ($matched candidates in final search" +
                                    (lastFailure?.let { "; last failure: $it" } ?: "") + ")"
                            )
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
                                val hits = java.util.concurrent.atomic.AtomicLong(0)
                                handles += module.hook(method).intercept { chain ->
                                    firstUse?.invoke()
                                    val hit = hits.incrementAndGet()
                                    if (rule.trace) diagnostics.info(
                                        "${rule.name}: hit #$hit args=${chain.args.map { describeArg(it) }}")
                                    else if (hit == 10L || hit == 100L || hit == 1000L)
                                        diagnostics.info("${rule.name}: $hit hits")
                                    if (!plan.conditionMatches(chain.args)) {
                                        return@intercept chain.proceed()
                                    }
                                    plan.invoke(chain) { error ->
                                        if (failureReported.compareAndSet(false, true))
                                            diagnostics.warning("${rule.name}: action failed: ${error.javaClass.simpleName}")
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
                        if (cached == null && resolutionCacheable && installedForRule == selected.size) {
                            if (writeCache(cacheFile, cacheKey, selected)) diagnostics.info("${rule.name}: cached for this APK and rule")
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
    ): List<Executable> {
        if (step == Lookup.EXACT && rule.opcodes.isBlank()) {
            return RuleSearch.exactExecutables(rule, loader)
        }
        val dex = checkNotNull(bridge)
        return RuleSearch.find(dex, rule, step).asSequence()
            .mapNotNull { data ->
                runCatching<Executable> {
                    if (data.isConstructor) data.getConstructorInstance(loader)
                    else data.getMethodInstance(loader)
                }.getOrNull()
            }
            .filter { compiled.matches(it) }.take(129).toList()
    }

    private fun describeArg(value: Any?): String = when (value) {
        null -> "null"
        is Number, is Boolean, is Char -> value.toString()
        is String -> "\"" + value.take(40) + "\""
        else -> value.javaClass.simpleName
    }

    internal fun matches(rule: HookRule, method: Method): Boolean = CompiledRule(rule).matches(method)

    internal fun select(rule: HookRule, methods: List<Method>): List<Method> = RuleSearch.select(rule, methods)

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
        val condition = JSONObject(rule.condition)
        val index = condition.getInt("index")
        require(index in executable.parameterTypes.indices) { "Condition index out of range." }
        val expected = convert(condition.get("equals"), executable.parameterTypes[index])
        return ActionPlan(plan.action, plan.constant, plan.fields, index, expected,
            plan.replacements, plan.afterConstant,
            plan.afterConstructor, plan.afterArguments)
    }

    private fun prepareAction(rule: HookRule, executable: Executable): ActionPlan {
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
            val parsed = JSONObject("{\"v\":$raw}").get("v")
            resolved to convert(parsed, resolved.type)
        }

    internal fun parseReplacements(method: Executable, value: String): List<Pair<Int, Any?>> {
        val json = JSONObject(value)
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
        val input = JSONObject("{\"result\":$value}").get("result")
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

    private fun cacheKey(target: XposedModuleInterface.PackageReadyParam, rule: HookRule): String {
        val app = target.applicationInfo
        val apkIdentity = (listOf(app.sourceDir) + app.splitSourceDirs.orEmpty()).joinToString("|") { path ->
            val file = File(path)
            "$path:${file.length()}:${file.lastModified()}"
        }
        val data = "v2|${target.packageName}|$apkIdentity|${rule.json()}"
        val hash = MessageDigest.getInstance("SHA-256").digest(data.toByteArray())
            .joinToString("") { "%02x".format(it) }
        return "studio_method_cache_$hash"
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
            .digest("v2|${config.id}|$ruleIndex".toByteArray()).joinToString("") { "%02x".format(it) }
        return AtomicFile(File(target.applicationInfo.dataDir, "files/umbra-hook-cache/$slot.json"))
    }

    private fun readCache(
        file: AtomicFile,
        key: String,
        loader: ClassLoader,
        compiled: CompiledRule,
    ): List<Executable>? = runCatching {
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
        val document = JSONObject(String(bytes, Charsets.UTF_8))
        require(document.getString("identity") == key)
        val data = document.getJSONArray("methods")
        require(data.length() in 1..128)
        val methods = (0 until data.length()).map { i ->
            val item = data.getJSONObject(i)
            val owner = Class.forName(item.getString("class"), false, loader)
            val params = (0 until item.getJSONArray("parameters").length())
                .map { item.getJSONArray("parameters").getString(it) }
            if (item.optString("kind") == "constructor") {
                owner.declaredConstructors.single {
                    it.parameterTypes.map(Class<*>::getName) == params && compiled.matches(it)
                }
            } else {
                owner.declaredMethods.single { it.name == item.getString("name") &&
                    it.parameterTypes.map(Class<*>::getName) == params && compiled.matches(it) }
            }
        }
        require(methods.distinct().size == methods.size) { "Method cache contains duplicates." }
        methods
    }.getOrNull()

    private fun writeCache(file: AtomicFile, key: String, methods: List<Executable>): Boolean =
        runCatching {
            val data = JSONArray()
            methods.forEach { method -> data.put(JSONObject().put("class", method.declaringClass.name)
                .put("name", method.name)
                .put("kind", if (method is Constructor<*>) "constructor" else "method")
                .put("parameters", JSONArray(method.parameterTypes.map { it.name }))) }
            require(file.baseFile.parentFile?.mkdirs() == true || file.baseFile.parentFile?.isDirectory == true)
            val bytes = JSONObject().put("identity", key).put("methods", data).toString().toByteArray()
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
    }
}
