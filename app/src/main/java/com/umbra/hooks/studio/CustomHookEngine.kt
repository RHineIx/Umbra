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
        val configs = try { RuntimeSnapshot.decode(document).filter { target.packageName in it.targets() } }
        catch (error: Exception) {
            module.log(Log.ERROR, StudioDiagnostics.TAG, "[${target.packageName}] Invalid runtime configuration: ${error.javaClass.simpleName}")
            return false
        }
        if (configs.isEmpty()) return false
        val diagnostics = StudioDiagnostics(PrefsManager.getHookInt(module, Constants.KEY_GLOBAL_LOGS, 0) == 1) { level, message ->
            module.log(level, StudioDiagnostics.TAG, "[${target.packageName}] $message")
        }
        val loader = target.classLoader
        val occupied = HashSet<Method>()
        var installed = 0
        var bridge: DexKitBridge? = null
        try {
            for (config in configs) {
                diagnostics.info("Configuration ${config.name}: ${config.rules.size} rules")
                for ((ruleIndex, rule) in config.rules.withIndex()) {
                    try {
                        val compiled = CompiledRule(rule)
                        val cacheKey = cacheKey(target, rule)
                        val cacheFile = cacheFile(target, config, ruleIndex)
                        val cached = readCache(cacheFile, cacheKey, loader, compiled)
                        var selected: List<Method> = cached ?: emptyList()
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
                                handles += module.hook(method).intercept { chain ->
                                    firstUse?.invoke()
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
    ): List<Method> {
        if (step == Lookup.EXACT && rule.opcodes.isBlank()) {
            return RuleSearch.exactMethods(rule, loader)
        }
        val dex = checkNotNull(bridge)
        return RuleSearch.find(dex, rule, step).asSequence()
            .mapNotNull { runCatching { it.getMethodInstance(loader) }.getOrNull() }
            .filter { compiled.matches(it) }.take(129).toList()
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
        private val action: Action,
        internal val constant: Any? = null,
        private val fields: List<Pair<Field, Boolean>> = emptyList(),
        private val replacements: List<Pair<Int, Any?>> = emptyList(),
        private val afterConstant: Any? = null,
        private val afterConstructor: Constructor<*>? = null,
        private val afterArguments: Array<Any?> = emptyArray(),
    ) {
        fun invoke(chain: XposedInterface.Chain, reportFailure: (Throwable) -> Unit): Any? = when (action) {
            Action.SKIP, Action.NULL, Action.TRUE, Action.FALSE,
            Action.INT, Action.LONG, Action.TEXT -> constant
            Action.FIELDS -> {
                try {
                    fields.forEach { (field, value) -> field.setBoolean(null, value) }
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

    internal fun prepare(rule: HookRule, method: Method): ActionPlan = when (rule.action) {
        Action.SKIP -> { require(method.returnType == Void.TYPE); ActionPlan(rule.action) }
        Action.NULL -> { require(!method.returnType.isPrimitive); ActionPlan(rule.action) }
        Action.TRUE, Action.FALSE -> {
            require(method.returnType == Boolean::class.javaPrimitiveType ||
                method.returnType == Boolean::class.javaObjectType)
            ActionPlan(rule.action, constant = rule.action == Action.TRUE)
        }
        Action.INT -> {
            require(method.returnType == Int::class.javaPrimitiveType ||
                method.returnType == Int::class.javaObjectType)
            ActionPlan(rule.action, constant = rule.value.toInt())
        }
        Action.LONG -> {
            require(method.returnType == Long::class.javaPrimitiveType ||
                method.returnType == Long::class.javaObjectType)
            ActionPlan(rule.action, constant = rule.value.toLong())
        }
        Action.TEXT -> {
            require(method.returnType.isAssignableFrom(String::class.java))
            ActionPlan(rule.action, constant = rule.value)
        }
        Action.FIELDS -> ActionPlan(rule.action, fields = resolveFields(method, rule.value))
        Action.ARGUMENTS, Action.BEFORE ->
            ActionPlan(rule.action, replacements = parseReplacements(method, rule.value))
        Action.AFTER -> afterPlan(method, rule.value)
    }

    /**
     * Static boolean fields, resolved through the superclass chain. The
     * nearest declaration shadows an inherited field of the same name, so an
     * incompatible nearest field is an error rather than a reason to keep
     * searching upwards.
     */
    internal fun resolveFields(method: Method, value: String): List<Pair<Field, Boolean>> =
        value.lines().filter(String::isNotBlank).map { line ->
            val name = line.substringBefore('=').trim()
            val assigned = line.substringAfter('=').trim().toBooleanStrict()
            var owner: Class<*>? = method.declaringClass
            var field: Field? = null
            while (owner != null && field == null) {
                field = try { owner.getDeclaredField(name) } catch (_: NoSuchFieldException) { null }
                owner = owner.superclass
            }
            val resolved = requireNotNull(field) { "No field named $name." }
            require(Modifier.isStatic(resolved.modifiers) && !Modifier.isFinal(resolved.modifiers) &&
                resolved.type == Boolean::class.javaPrimitiveType)
            resolved.isAccessible = true
            resolved to assigned
        }

    internal fun parseReplacements(method: Method, value: String): List<Pair<Int, Any?>> {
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
    ): List<Method>? = runCatching {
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
            owner.declaredMethods.single { it.name == item.getString("name") &&
                it.parameterTypes.map(Class<*>::getName) == params && compiled.matches(it) }
        }
        require(methods.distinct().size == methods.size) { "Method cache contains duplicates." }
        methods
    }.getOrNull()

    private fun writeCache(file: AtomicFile, key: String, methods: List<Method>): Boolean =
        runCatching {
            val data = JSONArray()
            methods.forEach { method -> data.put(JSONObject().put("class", method.declaringClass.name)
                .put("name", method.name).put("parameters", JSONArray(method.parameterTypes.map { it.name }))) }
            require(file.baseFile.parentFile?.mkdirs() == true || file.baseFile.parentFile?.isDirectory == true)
            val bytes = JSONObject().put("identity", key).put("methods", data).toString().toByteArray()
            require(bytes.size <= MAX_CACHE_BYTES)
            val output = file.startWrite()
            try { output.write(bytes); file.finishWrite(output) }
            catch (error: Exception) { file.failWrite(output); throw error }
            true
        }.getOrDefault(false)

    private fun signature(method: Method): String = method.declaringClass.name + "." + method.name +
        method.parameterTypes.joinToString(",", "(", ")") { it.name }

    private companion object {
        const val MAX_CACHE_BYTES = 64 * 1024
    }
}
