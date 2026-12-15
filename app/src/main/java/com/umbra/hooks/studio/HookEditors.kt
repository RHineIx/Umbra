package com.umbra.hooks.studio

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.umbra.hooks.R
import androidx.compose.ui.res.painterResource
import android.content.pm.PackageManager
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun ConfigEditor(model: StudioLibrary, config: HookConfig) {
    var reviewing by rememberSaveable { mutableStateOf(false) }
    var picker by rememberSaveable { mutableStateOf(false) }
    var removing by rememberSaveable { mutableIntStateOf(-1) }
    var showProblem by rememberSaveable { mutableStateOf(false) }
    val save: (Boolean) -> Unit = { selected ->
        showProblem = true
        if (config.problem() == null) model.save(selected)
    }
    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { StudioCard {
                StudioTitle("Configuration")
                Field("Name", config.name, { model.draft = config.copy(name = it) })
                Field("App packages · one per line", config.packages, { model.draft = config.copy(packages = it) }, true)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Main process only")
                        Caption("Skip secondary processes of the target app.")
                    }
                    Switch(config.mainProcessOnly, { model.draft = config.copy(mainProcessOnly = it) })
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(enabled = !model.busy, onClick = { picker = true; model.readPackages() }) { Text("Choose installed app") }
                    TextButton(enabled = config.targets().isNotEmpty(), onClick = { reviewing = true }) { Text("Review configuration") }
                }
            } }
            item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { StudioTitle("Rules (${config.rules.size})") }
                    FilledTonalButton(enabled = config.rules.size < 256 && !model.busy, onClick = {
                        model.ruleIndex = -1; model.rule = HookRule()
                    }) { IconLabel(R.drawable.tb_plus, "Add rule") }
                }
            }
            if (config.rules.isEmpty()) item { Caption("Add a rule to describe a method and its intended action.") }
            items(config.rules.size) { i ->
                val rule = config.rules[i]
                StudioCard {
                    StudioTitle(rule.name)
                    Caption("${rule.lookup.label} · ${rule.action.label}")
                    Caption(ruleStatus(config, rule))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { model.ruleIndex = i; model.rule = rule }) { Text("Edit") }
                        TextButton(onClick = { removing = i }) { Text("Remove") }
                        Spacer(Modifier.weight(1f))
                        Text(if (rule.enabled) "On" else "Off")
                        Switch(rule.enabled, { enabled ->
                            model.draft = config.copy(rules = config.rules.mapIndexed { index, item ->
                                if (index == i) item.copy(enabled = enabled) else item
                            })
                        })
                    }
                }
            }
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
            if (model.awaiting == config.id) Caption("Approve the scope request in LSPosed to continue.")
            if (showProblem) config.problem()?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!config.selected) OutlinedButton(enabled = !model.busy, onClick = { save(false) }) { Text("Save") }
                Button(enabled = !model.busy && model.connected, onClick = { save(true) }) {
                    Text(if (config.selected) "Save changes" else "Save & enable")
                }
                if (model.awaiting == config.id) TextButton(onClick = model::cancelRequest) { Text("Cancel request") }
            }
        }
    }
    if (removing in config.rules.indices) Confirm("Remove rule?", config.rules[removing].name, "Remove", { removing = -1 }) {
        model.draft = config.copy(rules = config.rules.filterIndexed { i, _ -> i != removing })
        removing = -1
    }
    if (reviewing) ConfigReview(config) { reviewing = false }
    if (picker) {
        var query by rememberSaveable { mutableStateOf("") }
        AlertDialog(onDismissRequest = { picker = false }, title = { Text("Installed apps") }, text = {
            Column {
                Field("Search name or package", query, { query = it })
                val choices = model.packages.filter { it.first.contains(query, true) || it.second.contains(query, true) }
                if (choices.isEmpty() && !model.busy) Caption("No matching launcher apps. You can also enter a package manually.")
                LazyColumn(Modifier.heightIn(max = 340.dp)) {
                    items(choices, key = { it.second }) { (label, pkg) ->
                        Column(Modifier.fillMaxWidth().clickable {
                            model.draft = config.copy(packages = (config.targets() + pkg).distinct().joinToString("\n"))
                            picker = false
                        }.padding(vertical = 10.dp)) { StudioTitle(label); Caption(pkg) }
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = { picker = false }) { Text("Close") } })
    }
}

private fun ruleStatus(config: HookConfig, rule: HookRule): String = when {
    !rule.enabled -> "Rule disabled · not installed"
    config.selected -> "Enabled in library · scope and sync state are shown on the configuration card"
    else -> "Saved in library · enable to install"
}

@Composable
private fun ConfigReview(config: HookConfig, close: () -> Unit) {
    val pm = LocalContext.current.packageManager
    val targets = config.targets()
    val versions by produceState<Map<String, String>?>(null, targets) {
        value = withContext(Dispatchers.IO) {
            targets.associateWith { pkg ->
                try { pm.getPackageInfo(pkg, 0).versionName ?: "Installed" }
                catch (_: PackageManager.NameNotFoundException) { "Unavailable on this device" }
                catch (_: SecurityException) { "Not visible to Umbra" }
            }
        }
    }
    AlertDialog(onDismissRequest = close, title = { Text("Configuration review") }, text = {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { StudioTitle("Target apps") }
            items(targets) { pkg -> Column { Text(pkg); Caption(versions?.get(pkg) ?: "Checking version…") } }
            item { HorizontalDivider(); StudioTitle("Rule definitions") }
            items(config.rules.size) { i ->
                val rule = config.rules[i]
                Column { Text(rule.name); Caption(rule.problem() ?: ruleStatus(config, rule)) }
            }
            item { Caption(config.problem() ?: "Ready to save.") }
        }
    }, confirmButton = { TextButton(onClick = close) { Text("Done") } })
}

@Composable
private fun <T> Choices(values: List<T>, current: T, label: (T) -> String, select: (T) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        values.forEach { value -> FilterChip(selected = current == value, onClick = { select(value) }, label = { Text(label(value)) }) }
    }
}

@Composable
internal fun RuleEditor(model: StudioLibrary, config: HookConfig, rule: HookRule, change: (HookRule) -> Unit, save: () -> Unit) {
    // Editor state belongs to one rule of one configuration; keying it
    // prevents validation errors and expanded sections leaking into the
    // next rule the user opens.
    val editorKey = config.id + ":" + model.ruleIndex
    var advanced by rememberSaveable(editorKey) { mutableStateOf(rule.returnType.isNotEmpty() || rule.matchParameters || rule.flags.isNotEmpty() ||
        rule.opcodes.isNotEmpty() || rule.count.isNotEmpty()) }
    var validate by rememberSaveable(editorKey) { mutableStateOf(false) }
    var testTarget by rememberSaveable(config.id) { mutableStateOf(config.targets().firstOrNull().orEmpty()) }
    val effectiveTestTarget = if (testTarget in config.targets()) testTarget
        else config.targets().firstOrNull().orEmpty()
    var targetMenu by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            StudioCard {
                Field("Rule name", rule.name, { change(rule.copy(name = it)) })
                Choices(TargetKind.entries, rule.targetKind, { it.label }) {
                    change(rule.copy(targetKind = it,
                        action = if (it == TargetKind.CONSTRUCTOR &&
                            rule.action !in setOf(Action.FIELDS, Action.ARGUMENTS, Action.BEFORE))
                            Action.BEFORE else rule.action))
                }
            }
            StudioCard {
                StudioTitle("Find method")
                Choices(Lookup.entries, rule.lookup, { it.label }) {
                    change(rule.copy(lookup = it,
                        matchParameters = if (it in setOf(Lookup.SIGNATURE, Lookup.AUTO)) true else rule.matchParameters,
                        consecutive = if (it in setOf(Lookup.SIGNATURE, Lookup.AUTO)) false else rule.consecutive))
                }
                if (rule.lookup in setOf(Lookup.EXACT, Lookup.CLASS_FIRST, Lookup.AUTO))
                    Field("Class name or descriptor", rule.owner, { change(rule.copy(owner = it)) })
                if (rule.targetKind == TargetKind.METHOD && rule.lookup in setOf(Lookup.EXACT, Lookup.AUTO))
                    Field("Method name", rule.method, { change(rule.copy(method = it)) })
                if (rule.lookup in setOf(Lookup.TEXT, Lookup.CLASS_FIRST, Lookup.AUTO))
                    Field("Text in method", rule.needle, { change(rule.copy(needle = it)) })
                if (rule.lookup == Lookup.AUTO) Caption("Tries exact first (including inherited methods), then the text inside that class, then the text anywhere, then the full signature. The first step with a selected match wins.")
                TextButton(onClick = { advanced = !advanced }) { Text(if (advanced) "Hide advanced matching" else "Advanced matching") }
                if (advanced || rule.lookup in setOf(Lookup.SIGNATURE, Lookup.AUTO)) {
                    Field(if (rule.lookup in setOf(Lookup.SIGNATURE, Lookup.AUTO)) "Return type" else "Return type (optional)", rule.returnType, { change(rule.copy(returnType = it)) })
                    Caption("Access flags")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        HookRule.allowedFlags.forEach { flag ->
                            FilterChip(selected = flag in rule.flags, onClick = {
                                val flags = if (flag in rule.flags) rule.flags - flag else rule.flags + flag
                                change(rule.copy(flags = flags))
                            }, label = { Text(flag) })
                        }
                    }
                    if (rule.lookup !in setOf(Lookup.SIGNATURE, Lookup.AUTO)) Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Match parameter types", Modifier.weight(1f))
                        Switch(rule.matchParameters, { change(rule.copy(matchParameters = it)) })
                    }
                    if (rule.matchParameters || rule.lookup in setOf(Lookup.SIGNATURE, Lookup.AUTO)) {
                        if (rule.lookup !in setOf(Lookup.SIGNATURE, Lookup.AUTO)) {
                        Choices(listOf(false,true), rule.consecutive, { if (it) "Consecutive types" else "Full signature" }) {
                            change(rule.copy(consecutive = it))
                        }
                        }
                        Field("Parameter types · one per line", rule.parameters, { change(rule.copy(parameters = it)) }, true)
                        if (rule.lookup in setOf(Lookup.SIGNATURE, Lookup.AUTO))
                            Caption("Use * for one unknown type at a fixed position. For no parameters, leave this empty and set parameter count to 0. Start with Unique match.")
                    }
                    Field("Parameter count (optional)", rule.count, { change(rule.copy(count = it)) })
                    Field("Opcodes · one per line (optional)", rule.opcodes, { change(rule.copy(opcodes = it)) }, true)
                }
            }
            StudioCard {
                StudioTitle("Match selection")
                Choices(Selection.entries, rule.selection, { it.label }) { change(rule.copy(selection = it)) }
                if (rule.selection == Selection.INDEX) Field("Index (starts at 0)", rule.index, { change(rule.copy(index = it)) })
            }
            StudioCard {
                StudioTitle("Action")
                var choosing by remember { mutableStateOf(false) }
                Box {
                    OutlinedButton(onClick = { choosing = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(rule.action.label, Modifier.weight(1f))
                        Icon(painterResource(R.drawable.tb_chevron_down), null, Modifier.size(18.dp))
                    }
                    DropdownMenu(expanded = choosing, onDismissRequest = { choosing = false }) {
                        Action.entries.filter { rule.allows(it) && (it != Action.ARGUMENTS || rule.action == Action.ARGUMENTS) }.forEach { action ->
                            DropdownMenuItem(text = { Text(action.label) }, onClick = {
                                if (action != rule.action) change(rule.copy(action = action, value = ""))
                                choosing = false
                            })
                        }
                    }
                }
                if (!rule.allows(rule.action)) Caption("Select an action compatible with the return type.")
                if (rule.action in setOf(Action.INT, Action.LONG, Action.FLOAT, Action.DOUBLE,
                        Action.BYTE, Action.SHORT, Action.CHAR, Action.TEXT))
                    Field("Value", rule.value, { change(rule.copy(value = it)) })
                if (rule.action == Action.FIELDS) Field("Fields · name=value per line (static or instance)", rule.value, { change(rule.copy(value = it)) }, true)
                Field("Condition (optional) · {\"index\":0,\"equals\":true}", rule.condition, { change(rule.copy(condition = it)) })
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Trace calls")
                        Caption("Log every hit with argument summaries. For discovery; turn off afterwards.")
                    }
                    Switch(rule.trace, { change(rule.copy(trace = it)) })
                }
                if (rule.action == Action.ARGUMENTS) Field("Arguments · JSON object keyed by index", rule.value, { change(rule.copy(value = it)) }, true)
                if (rule.action == Action.BEFORE) Field("Arguments before original call · JSON object keyed by index", rule.value, { change(rule.copy(value = it)) }, true)
                if (rule.action == Action.AFTER) {
                    Caption("Calls the original method, then replaces its result. Enter a JSON value. For an object, use {\"class\":\"android.util.Size\",\"args\":[0,0]}.")
                    Field("Replacement result · JSON", rule.value, { change(rule.copy(value = it)) }, true)
                }
            }
        }
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            if (validate) rule.problem()?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (config.targets().isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        TextButton(onClick = { targetMenu = true }) { Text("Test in: $effectiveTestTarget") }
                        DropdownMenu(expanded = targetMenu, onDismissRequest = { targetMenu = false }) {
                            config.targets().forEach { pkg -> DropdownMenuItem(text = { Text(pkg) }, onClick = { testTarget = pkg; targetMenu = false }) }
                        }
                    }
                    var browsing by rememberSaveable(editorKey) { mutableStateOf(false) }
                    var browseQuery by rememberSaveable(editorKey) { mutableStateOf("") }
                    TextButton(enabled = !model.busy && effectiveTestTarget.isNotBlank(),
                        onClick = { browsing = true }) { Text("Browse") }
                    OutlinedButton(enabled = !model.busy && effectiveTestTarget.isNotBlank(), onClick = {
                        validate = true
                        if (rule.problem() == null) model.testRule(effectiveTestTarget, rule)
                    }) { Text("Try rule") }
                    if (browsing) {
                        AlertDialog(onDismissRequest = { browsing = false; model.dismissBrowse() },
                            title = { Text("Browse $effectiveTestTarget") },
                            text = {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Field("Method or class text", browseQuery, { browseQuery = it })
                                    Button(enabled = !model.busy && browseQuery.isNotBlank(),
                                        onClick = { model.browse(effectiveTestTarget, browseQuery.trim()) }) {
                                        Text(if (model.busy) "Searching…" else "Search APK")
                                    }
                                    val results = model.browseResults
                                    if (results != null && results.isEmpty()) Caption("No matches.")
                                    LazyColumn(Modifier.heightIn(max = 340.dp)) {
                                        items(results.orEmpty(), key = { it.descriptor }) { entry ->
                                            Column(Modifier.fillMaxWidth().clickable {
                                                change(rule.copy(
                                                    owner = entry.owner,
                                                    method = if (entry.constructor) rule.method else entry.name,
                                                    targetKind = if (entry.constructor)
                                                        TargetKind.CONSTRUCTOR else TargetKind.METHOD,
                                                    lookup = Lookup.EXACT,
                                                ))
                                                browsing = false
                                                model.dismissBrowse()
                                            }.padding(vertical = 8.dp)) {
                                                Text(entry.descriptor, style = MaterialTheme.typography.bodySmall)
                                                Caption(if (entry.constructor) "Constructor" else "Method")
                                            }
                                        }
                                    }
                                }
                            },
                            confirmButton = {
                                TextButton(onClick = { browsing = false; model.dismissBrowse() }) { Text("Close") }
                            })
                    }
                }
            }
            Button(modifier = Modifier.fillMaxWidth(), onClick = { validate = true; if (rule.problem() == null) save() }) { IconLabel(R.drawable.tb_device_floppy, "Save rule") }
        }
    }
    model.testReport?.let { report ->
        AlertDialog(onDismissRequest = model::dismissTest, title = { Text("Rule preview · ${report.app}") },
            text = { Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Caption("Installed version: ${report.version}. Preview scans the APK and does not install a hook.")
                report.steps.forEach { Text(it) }
                HorizontalDivider()
                if (report.selected.isEmpty()) Caption("No methods selected. Refine the matcher or selection.")
                else { StudioTitle("Selected methods"); report.selected.forEach { Text(it, style = MaterialTheme.typography.bodySmall) } }
                if (report.matches.isNotEmpty()) {
                    StudioTitle("Matched methods")
                    report.matches.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
            } }, confirmButton = { TextButton(onClick = model::dismissTest) { Text("Done") } })
    }
}
