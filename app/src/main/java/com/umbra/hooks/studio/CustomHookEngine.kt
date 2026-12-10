package com.umbra.hooks.studio

import android.util.Log
import com.umbra.hooks.core.DexKitRuntime
import com.umbra.hooks.utils.Constants
import com.umbra.hooks.utils.PrefsManager
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface
import org.json.JSONObject
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.result.MethodData
import java.lang.reflect.Method
import java.lang.reflect.Modifier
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
                        val needsDex = rule.lookup != Lookup.EXACT || rule.opcodes.isNotBlank()
                        if (needsDex && bridge == null) bridge = DexKitRuntime.open(module, target.applicationInfo, loader)
                        val candidates = find(rule, loader, bridge).distinct().sortedBy(::signature)
                        val selected = select(rule, candidates)
                        diagnostics.info("${rule.name}: matched ${candidates.size}, selected ${selected.size}")
                        if (selected.isEmpty()) {
                            diagnostics.warning("${rule.name}: no unique matching method (${candidates.size} candidates)")
                            continue
                        }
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
                                        Action.ARGUMENTS -> {
                                            val args = try { changeArguments(chain.args.toTypedArray(), method, rule.value) }
                                            catch (error: Exception) {
                                                if (failureReported.compareAndSet(false, true))
                                                    diagnostics.warning("${rule.name}: argument action failed: ${error.javaClass.simpleName}")
                                                chain.args.toTypedArray()
                                            }
                                            chain.proceed(args)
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

    private fun find(rule: HookRule, loader: ClassLoader, bridge: DexKitBridge?): List<Method> {
        if (rule.lookup == Lookup.EXACT && rule.opcodes.isBlank()) {
            val owner = Class.forName(typeName(rule.owner), false, loader)
            return owner.declaredMethods.asSequence().filter { it.name == rule.method && matches(rule, it) }.take(129).toList()
        }
        val dex = checkNotNull(bridge)
        val methods: List<MethodData> = when (rule.lookup) {
            Lookup.EXACT -> dex.findMethod { matcher { declaredClass(typeName(rule.owner)); name(rule.method) } }.toList()
            Lookup.TEXT -> dex.findMethod { matcher { usingStrings(rule.needle) } }.toList()
            Lookup.CLASS_FIRST -> dex.findMethod {
                matcher { declaredClass(typeName(rule.owner)); usingStrings(rule.needle) }
            }.toList()
        }
        require(methods.size <= 512) { "Search returned too many methods; narrow the matcher." }
        return methods.asSequence().filter { it.isMethod && opcodeMatches(rule, it) }
            .mapNotNull { runCatching { it.getMethodInstance(loader) }.getOrNull() }
            .filter { matches(rule, it) }.take(129).toList()
    }

    private fun opcodeMatches(rule: HookRule, method: MethodData): Boolean {
        val wanted = rule.opcodes.lines().map(String::trim).filter(String::isNotEmpty)
        if (wanted.isEmpty()) return true
        val names = method.opNames.map(String::lowercase)
        val codes = method.opCodes.map { it.toString() }
        return wanted.all { item -> item.lowercase() in names || item in codes }
    }

    internal fun matches(rule: HookRule, method: Method): Boolean {
        if (Modifier.isAbstract(method.modifiers) || Modifier.isNative(method.modifiers)) return false
        if (rule.returnType.isNotBlank() && typeName(rule.returnType) != method.returnType.name) return false
        if (rule.count.isNotBlank() && rule.count.toInt() != method.parameterCount) return false
        val modifiers = method.modifiers
        if (rule.flags.any { flag -> when (flag) {
            "public" -> !Modifier.isPublic(modifiers)
            "protected" -> !Modifier.isProtected(modifiers)
            "private" -> !Modifier.isPrivate(modifiers)
            "static" -> !Modifier.isStatic(modifiers)
            "final" -> !Modifier.isFinal(modifiers)
            else -> true
        } }) return false
        if (rule.matchParameters) {
            val wanted = rule.parameters.lines().map(String::trim).filter(String::isNotEmpty).map(::typeName)
            val actual = method.parameterTypes.map { it.name }
            if (rule.consecutive) {
                if (actual.windowed(wanted.size).none { it == wanted }) return false
            } else if (actual != wanted) return false
        }
        return true
    }

    internal fun select(rule: HookRule, methods: List<Method>): List<Method> = when (rule.selection) {
        Selection.UNIQUE -> methods.singleOrNull()?.let(::listOf).orEmpty()
        Selection.FIRST -> methods.firstOrNull()?.let(::listOf).orEmpty()
        Selection.LAST -> methods.lastOrNull()?.let(::listOf).orEmpty()
        Selection.ALL -> methods.also { require(it.size <= 128) { "Too many matches; narrow the rule." } }
        Selection.INDEX -> methods.getOrNull(rule.index.toInt())?.let(::listOf).orEmpty()
    }

    internal fun prepare(rule: HookRule, method: Method): Any? = when (rule.action) {
        Action.SKIP -> { require(method.returnType == Void.TYPE); null }
        Action.NULL -> { require(!method.returnType.isPrimitive); null }
        Action.TRUE, Action.FALSE -> { require(method.returnType == Boolean::class.javaPrimitiveType); rule.action == Action.TRUE }
        Action.INT -> { require(method.returnType == Int::class.javaPrimitiveType); rule.value.toInt() }
        Action.LONG -> { require(method.returnType == Long::class.javaPrimitiveType); rule.value.toLong() }
        Action.TEXT -> { require(method.returnType.isAssignableFrom(String::class.java)); rule.value }
        Action.FIELDS -> { validateFields(method, rule.value); Unit }
        Action.ARGUMENTS -> { changeArguments(arrayOfNulls<Any>(method.parameterCount), method, rule.value); Unit }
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

    private fun signature(method: Method): String = method.declaringClass.name + "." + method.name +
        method.parameterTypes.joinToString(",", "(", ")") { it.name }

    private fun typeName(input: String): String {
        val value = input.trim()
        val primitives = mapOf("V" to "void", "Z" to "boolean", "B" to "byte", "S" to "short",
            "C" to "char", "I" to "int", "J" to "long", "F" to "float", "D" to "double")
        return when {
            value in primitives -> primitives.getValue(value)
            value.startsWith("L") && value.endsWith(";") -> value.substring(1, value.length - 1).replace('/', '.')
            value.startsWith("[") -> value.replace('/', '.')
            value.endsWith("[]") -> {
                val component = typeName(value.removeSuffix("[]"))
                val code = primitives.entries.firstOrNull { it.value == component }?.key
                "[" + (code ?: "L$component;")
            }
            else -> value
        }
    }
}
