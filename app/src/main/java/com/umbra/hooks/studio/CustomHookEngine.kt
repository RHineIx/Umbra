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
                for (rule in config.rules) {
                    try {
                        val cacheKey = cacheKey(target, rule)
                        val cacheFile = cacheFile(target, config, rule)
                        val cached = readCache(cacheFile, cacheKey, loader, rule)
                        var selected: List<Method> = cached ?: emptyList()
                        var matched = selected.size
                        var path = "cache"
                        if (cached == null) {
                            selected = emptyList()
                            for (step in RuleSearch.steps(rule)) {
                                try {
                                    val needsDex = step != Lookup.EXACT || rule.opcodes.isNotBlank()
                                    if (needsDex && bridge == null) bridge = DexKitRuntime.open(module, target.applicationInfo, loader)
                                    val candidates = find(rule, step, loader, bridge).distinct().sortedBy(::signature)
                                    matched = candidates.size
                                    val choice = RuleSearch.select(rule, candidates)
                                    diagnostics.info("${rule.name}: ${step.name} matched $matched, selected ${choice.size}")
                                    if (choice.isNotEmpty()) { selected = choice; path = step.name; break }
                                } catch (error: Exception) {
                                    diagnostics.warning("${rule.name}: ${step.name} search failed: ${error.javaClass.simpleName}")
                                }
                            }
                        }
                        diagnostics.info("${rule.name}: $path matched $matched, selected ${selected.size}")
                        if (selected.isEmpty()) {
                            diagnostics.warning("${rule.name}: no selected method ($matched candidates in final search)")
                            continue
                        }
                        val installedBefore = installed
                        for (method in selected) {
                            if (method in occupied) {
                                diagnostics.warning("${rule.name}: duplicate target skipped")
                                continue
                            }
                            try {
                                val action = prepare(rule, method)
                                val firstUse = diagnostics.firstUse(rule.name)
                                val failureReported = AtomicBoolean(false)
                                handles += module.hook(method).intercept { chain ->
                                    firstUse?.invoke()
                                    when (rule.action) {
                                        Action.SKIP, Action.NULL, Action.TRUE, Action.FALSE, Action.INT, Action.LONG, Action.TEXT -> action
                                        Action.FIELDS -> {
                                            try { setFields(method, rule.value) }
                                            catch (error: Exception) {
                                                if (failureReported.compareAndSet(false, true))
                                                    diagnostics.warning("${rule.name}: field action failed: ${error.javaClass.simpleName}")
                                            }
                                            chain.proceed()
                                        }
                                        Action.ARGUMENTS, Action.BEFORE -> {
                                            val args = try { changeArguments(chain.args.toTypedArray(), method, rule.value) }
                                            catch (error: Exception) {
                                                if (failureReported.compareAndSet(false, true))
                                                    diagnostics.warning("${rule.name}: before action failed: ${error.javaClass.simpleName}")
                                                chain.args.toTypedArray()
                                            }
                                            chain.proceed(args)
                                        }
                                        Action.AFTER -> {
                                            val result = chain.proceed()
                                            try { afterValue(method, rule.value) }
                                            catch (error: Exception) {
                                                if (failureReported.compareAndSet(false, true))
                                                    diagnostics.warning("${rule.name}: after action failed: ${error.javaClass.simpleName}")
                                                result
                                            }
                                        }
                                    }
                                }
                                occupied += method
                                installed++
                                diagnostics.info("${rule.name}: installed on ${signature(method)}")
                            } catch (error: Exception) {
                                diagnostics.warning("${rule.name}: ${signature(method)} skipped: ${error.javaClass.simpleName}")
                            } catch (error: LinkageError) {
                                diagnostics.warning("${rule.name}: ${signature(method)} unavailable: ${error.javaClass.simpleName}")
                            }
                        }
                        if (cached == null && installed > installedBefore) {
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

    private fun find(rule: HookRule, step: Lookup, loader: ClassLoader, bridge: DexKitBridge?): List<Method> {
        if (step == Lookup.EXACT && rule.opcodes.isBlank()) {
            val owner = Class.forName(typeName(rule.owner), false, loader)
            return owner.declaredMethods.asSequence().filter { it.name == rule.method && matches(rule, it) }.take(129).toList()
        }
        val dex = checkNotNull(bridge)
        return RuleSearch.find(dex, rule, step).asSequence()
            .mapNotNull { runCatching { it.getMethodInstance(loader) }.getOrNull() }
            .filter { matches(rule, it) }.take(129).toList()
    }

    internal fun matches(rule: HookRule, method: Method): Boolean {
        if (Modifier.isAbstract(method.modifiers) || Modifier.isNative(method.modifiers)) return false
        if (rule.returnType.isNotBlank() && typeName(rule.returnType) != method.returnType.name) return false
        if (rule.count.isNotBlank() && rule.count.toInt() != method.parameterCount) return false
        val modifiers = method.modifiers
        if (!RuleSearch.flagsMatch(rule, modifiers)) return false
        if (rule.matchParameters) {
            val wanted = rule.parameters.lines().map(String::trim).filter(String::isNotEmpty).map(::typeName)
            val actual = method.parameterTypes.map { it.name }
            if (rule.consecutive) {
                if (actual.windowed(wanted.size).none { window ->
                        window.indices.all { wanted[it] == "*" || wanted[it] == window[it] } }) return false
            } else if (actual.size != wanted.size || actual.indices.any { wanted[it] != "*" && actual[it] != wanted[it] }) return false
        }
        return true
    }

    internal fun select(rule: HookRule, methods: List<Method>): List<Method> = RuleSearch.select(rule, methods)

    internal fun prepare(rule: HookRule, method: Method): Any? = when (rule.action) {
        Action.SKIP -> { require(method.returnType == Void.TYPE); null }
        Action.NULL -> { require(!method.returnType.isPrimitive); null }
        Action.TRUE, Action.FALSE -> { require(method.returnType == Boolean::class.javaPrimitiveType); rule.action == Action.TRUE }
        Action.INT -> { require(method.returnType == Int::class.javaPrimitiveType); rule.value.toInt() }
        Action.LONG -> { require(method.returnType == Long::class.javaPrimitiveType); rule.value.toLong() }
        Action.TEXT -> { require(method.returnType.isAssignableFrom(String::class.java)); rule.value }
        Action.FIELDS -> { validateFields(method, rule.value); Unit }
        Action.ARGUMENTS, Action.BEFORE -> { changeArguments(arrayOfNulls<Any>(method.parameterCount), method, rule.value); Unit }
        Action.AFTER -> { afterValue(method, rule.value, false); Unit }
    }

    private fun validateFields(method: Method, value: String) {
        value.lines().filter(String::isNotBlank).forEach { line ->
            val field = method.declaringClass.getDeclaredField(line.substringBefore('=').trim())
            require(Modifier.isStatic(field.modifiers) && !Modifier.isFinal(field.modifiers) &&
                field.type == Boolean::class.javaPrimitiveType)
        }
    }

    private fun setFields(method: Method, value: String) {
        value.lines().filter(String::isNotBlank).forEach { line ->
            val field = method.declaringClass.getDeclaredField(line.substringBefore('=').trim())
            field.isAccessible = true
            field.setBoolean(null, line.substringAfter('=').trim().toBooleanStrict())
        }
    }

    internal fun changeArguments(args: Array<Any?>, method: Method, value: String): Array<Any?> {
        val json = JSONObject(value)
        json.keys().forEach { key ->
            val index = key.toInt()
            require(index in args.indices)
            val type = method.parameterTypes[index]
            val input = json.get(key)
            val replacement: Any? = when {
                input == JSONObject.NULL -> null
                type == Boolean::class.javaPrimitiveType || type == Boolean::class.javaObjectType -> input as Boolean
                type == Byte::class.javaPrimitiveType || type == Byte::class.javaObjectType -> integral(input).also {
                    require(it in Byte.MIN_VALUE..Byte.MAX_VALUE)
                }.toByte()
                type == Short::class.javaPrimitiveType || type == Short::class.javaObjectType -> integral(input).also {
                    require(it in Short.MIN_VALUE..Short.MAX_VALUE)
                }.toShort()
                type == Int::class.javaPrimitiveType || type == Int::class.javaObjectType -> integral(input).also {
                    require(it in Int.MIN_VALUE..Int.MAX_VALUE)
                }.toInt()
                type == Long::class.javaPrimitiveType || type == Long::class.javaObjectType -> integral(input)
                type == Float::class.javaPrimitiveType || type == Float::class.javaObjectType -> (input as Number).toFloat()
                type == Double::class.javaPrimitiveType || type == Double::class.javaObjectType -> (input as Number).toDouble()
                type == Char::class.javaPrimitiveType || type == Char::class.javaObjectType -> (input as String).single()
                type.isAssignableFrom(String::class.java) -> input as String
                else -> throw IllegalArgumentException("Unsupported argument type")
            }
            require(replacement != null || !type.isPrimitive)
            args[index] = replacement
        }
        return args
    }

    private fun integral(value: Any): Long = (value as Number).toString().toLongOrNull()
        ?: throw IllegalArgumentException("Expected an integral number")

    private fun afterValue(method: Method, value: String, instantiate: Boolean = true): Any? {
        val input = JSONObject("{\"result\":$value}").get("result")
        val expected = method.returnType
        require(expected != Void.TYPE)
        if (input is JSONObject) {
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
            if (!instantiate) return Unit
            val (constructor, args) = matches.single()
            constructor.isAccessible = true
            return constructor.newInstance(*args)
        }
        return convert(input, expected)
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

    private fun cacheKey(target: XposedModuleInterface.PackageReadyParam, rule: HookRule): String {
        val app = target.applicationInfo
        val apkIdentity = (listOf(app.sourceDir) + app.splitSourceDirs.orEmpty()).joinToString("|") { path ->
            val file = File(path)
            "$path:${file.length()}:${file.lastModified()}"
        }
        val data = "v1|${target.packageName}|$apkIdentity|${rule.json()}"
        val hash = MessageDigest.getInstance("SHA-256").digest(data.toByteArray())
            .joinToString("") { "%02x".format(it) }
        return "studio_method_cache_$hash"
    }

    private fun cacheFile(target: XposedModuleInterface.PackageReadyParam, config: HookConfig, rule: HookRule): AtomicFile {
        val slot = MessageDigest.getInstance("SHA-256")
            .digest("${config.name}|${rule.name}".toByteArray()).joinToString("") { "%02x".format(it) }
        return AtomicFile(File(target.applicationInfo.dataDir, "files/umbra-hook-cache/$slot.json"))
    }

    private fun readCache(file: AtomicFile, key: String, loader: ClassLoader, rule: HookRule): List<Method>? =
        runCatching {
            val document = file.openRead().use { JSONObject(it.bufferedReader().readText()) }
            require(document.getString("identity") == key)
            val data = document.getJSONArray("methods")
            require(data.length() in 1..128)
            (0 until data.length()).map { i ->
                val item = data.getJSONObject(i)
                val owner = Class.forName(item.getString("class"), false, loader)
                val params = (0 until item.getJSONArray("parameters").length()).map { item.getJSONArray("parameters").getString(it) }
                owner.declaredMethods.single { it.name == item.getString("name") &&
                    it.parameterTypes.map(Class<*>::getName) == params && matches(rule, it) }
            }
        }.getOrNull()

    private fun writeCache(file: AtomicFile, key: String, methods: List<Method>): Boolean =
        runCatching {
            val data = JSONArray()
            methods.forEach { method -> data.put(JSONObject().put("class", method.declaringClass.name)
                .put("name", method.name).put("parameters", JSONArray(method.parameterTypes.map { it.name }))) }
            require(file.baseFile.parentFile?.mkdirs() == true || file.baseFile.parentFile?.isDirectory == true)
            val bytes = JSONObject().put("identity", key).put("methods", data).toString().toByteArray()
            val output = file.startWrite()
            try { output.write(bytes); file.finishWrite(output) }
            catch (error: Exception) { file.failWrite(output); throw error }
            true
        }.getOrDefault(false)

    private fun signature(method: Method): String = method.declaringClass.name + "." + method.name +
        method.parameterTypes.joinToString(",", "(", ")") { it.name }

}
