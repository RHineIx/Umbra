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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.umbra.hooks.R
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import android.content.pm.PackageManager
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * Debounces draft persistence. Assigning `StudioLibrary.draft` serializes
 * the whole config to SharedPreferences, so text fields keep their value
 * locally and only commit after a pause in typing. [flush] commits
 * synchronously before any action that reads the draft (save, Back,
 * opening a rule, leaving the editor); it is a no-op when nothing is
 * pending, so flushing twice never writes twice.
 */
internal class DraftDebouncer(
    private val scope: CoroutineScope,
    private val delayMs: Long = 400L,
    private val commit: (name: String, packages: String) -> Unit,
) {
    private var job: Job? = null
    private var pending: Pair<String, String>? = null

    fun schedule(name: String, packages: String) {
        pending = name to packages
        job?.cancel()
        job = scope.launch {
            delay(delayMs)
            flush()
        }
    }

    fun flush() {
        job?.cancel()
        job = null
        val value = pending ?: return
        pending = null
        commit(value.first, value.second)
    }

    fun flush(name: String, packages: String) {
        pending = name to packages
        flush()
    }

    /** Drop a pending commit, e.g. the text was edited back to the draft. */
    fun cancel() {
        job?.cancel()
        job = null
        pending = null
    }
}

@Composable
internal fun ConfigEditor(
    model: StudioLibrary, config: HookConfig,
    registerDraftFlush: ((() -> Unit)?) -> Unit = {},
) {
    var reviewing by rememberSaveable { mutableStateOf(false) }
    var picker by rememberSaveable { mutableStateOf(false) }
    var removing by rememberSaveable { mutableIntStateOf(-1) }
    var showProblem by rememberSaveable { mutableStateOf(false) }
    // Name/packages live locally while typing; the draft (and its
    // SharedPreferences write) only updates through the debouncer.
    // Plain remember, not rememberSaveable: a discarded edit must not be
    // restored over the saved draft when the same config is reopened.
    // Rotation/process death recover from the persisted draft instead,
    // and disposal flushes any pending text first.
    var name by remember(config.id) { mutableStateOf(config.name) }
    var packages by remember(config.id) { mutableStateOf(config.packages) }
    val scope = rememberCoroutineScope()
    val debouncer = remember(config.id) {
        DraftDebouncer(scope) { newName, newPackages ->
            // Merge onto the latest draft so a switch/rule toggle made
            // during the debounce window is not overwritten, and never
            // resurrect a draft that was already closed (discard/save).
            val current = model.draft
            if (current != null && current.id == config.id &&
                (current.name != newName || current.packages != newPackages)) {
                model.draft = current.copy(name = newName, packages = newPackages)
            }
        }
    }
    LaunchedEffect(name, packages) {
        val current = model.draft
        if (current != null && current.id == config.id &&
            (current.name != name || current.packages != packages)) {
            debouncer.schedule(name, packages)
        } else {
            // Edited back to the draft value: no write is owed.
            debouncer.cancel()
        }
    }
    // Keep the parent's Back handler able to flush the on-screen text.
    SideEffect { registerDraftFlush { debouncer.flush(name, packages) } }
    DisposableEffect(debouncer) {
        onDispose {
            debouncer.flush()
            registerDraftFlush(null)
        }
    }
    val merged = config.copy(name = name, packages = packages)
    val flushDraft = { debouncer.flush(name, packages) }
    val save: (Boolean) -> Unit = { selected ->
        flushDraft()
        showProblem = true
        if ((model.draft ?: merged).problem() == null) model.save(selected)
    }
    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { StudioCard {
                StudioTitle(stringResource(R.string.studio_configuration))
                Field(stringResource(R.string.studio_name), name, { name = it })
                Field(stringResource(R.string.studio_packages_label), packages, { packages = it }, true)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.studio_main_process_only))
                        Caption(stringResource(R.string.studio_main_process_only_body))
                    }
                    Switch(config.mainProcessOnly, { enabled ->
                        flushDraft()
                        model.draft = (model.draft ?: merged).copy(mainProcessOnly = enabled)
                    })
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(enabled = !model.busy, onClick = { picker = true; model.readPackages() }) { Text(stringResource(R.string.studio_choose_installed_app)) }
                    TextButton(enabled = merged.targets().isNotEmpty(), onClick = { reviewing = true }) { Text(stringResource(R.string.studio_review_configuration)) }
                }
            } }
            item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { StudioTitle(stringResource(R.string.studio_rules_title, config.rules.size)) }
                    FilledTonalButton(enabled = config.rules.size < 256 && !model.busy, onClick = {
                        flushDraft()
                        model.ruleIndex = -1; model.rule = HookRule()
                    }) { IconLabel(R.drawable.tb_plus, stringResource(R.string.studio_add_rule)) }
                }
            }
            if (config.rules.isEmpty()) item { Caption(stringResource(R.string.studio_rules_empty_hint)) }
            items(config.rules.size) { i ->
                val rule = config.rules[i]
                StudioCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            StudioTitle(rule.name)
                            Caption("${rule.lookup.label} · ${rule.action.label}" +
                                if (rule.enabled) "" else stringResource(R.string.studio_disabled_suffix))
                        }
                        Switch(rule.enabled, { enabled ->
                            flushDraft()
                            val current = model.draft ?: merged
                            model.draft = current.copy(rules = current.rules.mapIndexed { index, item ->
                                if (index == i) item.copy(enabled = enabled) else item
                            })
                        })
                    }
                    Row {
                        TextButton(onClick = { flushDraft(); model.ruleIndex = i; model.rule = rule }) { Text(stringResource(R.string.action_edit)) }
                        TextButton(onClick = { removing = i }) { Text(stringResource(R.string.action_remove)) }
                    }
                }
            }
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
            if (model.awaiting == config.id) Caption(stringResource(R.string.studio_approve_scope_continue))
            if (showProblem) merged.problem()?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!config.selected) OutlinedButton(enabled = !model.busy, onClick = { save(false) }) { Text(stringResource(R.string.action_save)) }
                Button(enabled = !model.busy && model.connected, onClick = { save(true) }) {
                    Text(stringResource(if (config.selected) R.string.studio_save_changes else R.string.studio_save_and_enable))
                }
                if (model.awaiting == config.id) TextButton(onClick = model::cancelRequest) { Text(stringResource(R.string.studio_cancel_request)) }
            }
        }
    }
    if (removing in config.rules.indices) Confirm(stringResource(R.string.studio_remove_rule_title),
        config.rules[removing].name, stringResource(R.string.action_remove), { removing = -1 }) {
        flushDraft()
        val current = model.draft ?: merged
        model.draft = current.copy(rules = current.rules.filterIndexed { i, _ -> i != removing })
        removing = -1
    }
    if (reviewing) ConfigReview(merged) { reviewing = false }
    if (picker) {
        var query by rememberSaveable { mutableStateOf("") }
        AlertDialog(onDismissRequest = { picker = false }, title = { Text(stringResource(R.string.studio_installed_apps)) }, text = {
            Column {
                Field(stringResource(R.string.studio_search_app), query, { query = it })
                val choices = model.packages.filter { it.first.contains(query, true) || it.second.contains(query, true) }
                if (choices.isEmpty() && !model.busy) Caption(stringResource(R.string.studio_no_matching_apps))
                LazyColumn(Modifier.heightIn(max = 340.dp)) {
                    items(choices, key = { it.second }) { (label, pkg) ->
                        Column(Modifier.fillMaxWidth().clickable {
                            val updated = (merged.targets() + pkg).distinct().joinToString("\n")
                            packages = updated
                            debouncer.flush(name, updated)
                            picker = false
                        }.padding(vertical = 10.dp)) { StudioTitle(label); Caption(pkg) }
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = { picker = false }) { Text(stringResource(R.string.action_close)) } })
    }
}


@androidx.annotation.StringRes
private fun ruleStatus(config: HookConfig, rule: HookRule): Int = when {
    !rule.enabled -> R.string.studio_rule_disabled_not_installed
    config.selected -> R.string.studio_enabled
    else -> R.string.studio_saved_enable_to_install
}

@Composable
private fun ConfigReview(config: HookConfig, close: () -> Unit) {
    val context = LocalContext.current
    val pm = context.packageManager
    val targets = config.targets()
    val versions by produceState<Map<String, String>?>(null, targets) {
        value = withContext(Dispatchers.IO) {
            targets.associateWith { pkg ->
                try { pm.getPackageInfo(pkg, 0).versionName ?: context.getString(R.string.studio_installed) }
                catch (_: PackageManager.NameNotFoundException) { context.getString(R.string.studio_unavailable_on_device) }
                catch (_: SecurityException) { context.getString(R.string.studio_not_visible) }
            }
        }
    }
    AlertDialog(onDismissRequest = close, title = { Text(stringResource(R.string.studio_configuration_review)) }, text = {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { StudioTitle(stringResource(R.string.studio_target_apps)) }
            items(targets) { pkg -> Column { Text(pkg); Caption(versions?.get(pkg) ?: stringResource(R.string.studio_checking_version)) } }
            item { HorizontalDivider(); StudioTitle(stringResource(R.string.studio_rule_definitions)) }
            items(config.rules.size) { i ->
                val rule = config.rules[i]
                Column { Text(rule.name); Caption(rule.problem() ?: stringResource(ruleStatus(config, rule))) }
            }
            item { Caption(config.problem() ?: stringResource(R.string.studio_ready_to_save)) }
        }
    }, confirmButton = { TextButton(onClick = close) { Text(stringResource(R.string.action_done)) } })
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
    val consecutiveLabel = stringResource(R.string.studio_consecutive_types)
    val fullSignatureLabel = stringResource(R.string.studio_full_signature)
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            StudioCard {
                Field(stringResource(R.string.studio_rule_name), rule.name, { change(rule.copy(name = it)) })
                Choices(TargetKind.entries, rule.targetKind, { it.label }) {
                    change(rule.copy(targetKind = it,
                        action = if (it == TargetKind.CONSTRUCTOR &&
                            rule.action !in setOf(Action.FIELDS, Action.ARGUMENTS, Action.BEFORE))
                            Action.BEFORE else rule.action))
                }
            }
            StudioCard {
                StudioTitle(stringResource(R.string.studio_find_method))
                Choices(Lookup.entries, rule.lookup, { it.label }) {
                    change(rule.copy(lookup = it,
                        matchParameters = if (it in setOf(Lookup.SIGNATURE, Lookup.AUTO)) true else rule.matchParameters,
                        consecutive = if (it in setOf(Lookup.SIGNATURE, Lookup.AUTO)) false else rule.consecutive))
                }
                if (rule.lookup in setOf(Lookup.EXACT, Lookup.CLASS_FIRST, Lookup.AUTO))
                    Field(stringResource(R.string.studio_class_name), rule.owner, { change(rule.copy(owner = it)) })
                if (rule.targetKind == TargetKind.METHOD && rule.lookup in setOf(Lookup.EXACT, Lookup.AUTO, Lookup.TEXT_NAME))
                    Field(stringResource(R.string.studio_method_name), rule.method, { change(rule.copy(method = it)) })
                if (rule.lookup in setOf(Lookup.TEXT, Lookup.CLASS_FIRST, Lookup.AUTO, Lookup.CLASS_BOOLEANS, Lookup.TEXT_NAME, Lookup.CLASS_NEUTRALIZE))
                    Field(stringResource(R.string.studio_text_in_method), rule.needle, { change(rule.copy(needle = it)) }, rule.isDiscovery)
                if (rule.lookup == Lookup.CLASS_BOOLEANS)
                    Field(stringResource(R.string.studio_anchor_method), rule.anchorMethod, { change(rule.copy(anchorMethod = it)) })
                if (rule.lookup == Lookup.CLASS_NEUTRALIZE) {
                    Field(stringResource(R.string.studio_fallback_class), rule.fallbackOwner, { change(rule.copy(fallbackOwner = it)) })
                    Field(stringResource(R.string.studio_name_patterns), rule.namePatterns, { change(rule.copy(namePatterns = it)) }, true)
                }
                if (rule.lookup == Lookup.CONTROLLER) {
                    Field(stringResource(R.string.studio_parameter_class), rule.parameterClass, { change(rule.copy(parameterClass = it)) })
                    Field(stringResource(R.string.studio_exclude_owner), rule.excludeOwnerContains, { change(rule.copy(excludeOwnerContains = it)) })
                }
                if (rule.isDiscovery) Caption(stringResource(R.string.studio_discovery_hint))
                if (rule.lookup == Lookup.AUTO) Caption(stringResource(R.string.studio_auto_lookup_hint))
                TextButton(onClick = { advanced = !advanced }) { Text(stringResource(if (advanced) R.string.studio_hide_advanced_matching else R.string.studio_advanced_matching)) }
                if (advanced || rule.lookup in setOf(Lookup.SIGNATURE, Lookup.AUTO)) {
                    Field(stringResource(if (rule.lookup in setOf(Lookup.SIGNATURE, Lookup.AUTO)) R.string.studio_return_type else R.string.studio_return_type_optional), rule.returnType, { change(rule.copy(returnType = it)) })
                    Caption(stringResource(R.string.studio_access_flags))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        HookRule.allowedFlags.forEach { flag ->
                            FilterChip(selected = flag in rule.flags, onClick = {
                                val flags = if (flag in rule.flags) rule.flags - flag else rule.flags + flag
                                change(rule.copy(flags = flags))
                            }, label = { Text(flag) })
                        }
                    }
                    if (rule.lookup !in setOf(Lookup.SIGNATURE, Lookup.AUTO)) Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.studio_match_parameter_types), Modifier.weight(1f))
                        Switch(rule.matchParameters, { change(rule.copy(matchParameters = it)) })
                    }
                    if (rule.matchParameters || rule.lookup in setOf(Lookup.SIGNATURE, Lookup.AUTO)) {
                        if (rule.lookup !in setOf(Lookup.SIGNATURE, Lookup.AUTO)) {
                        Choices(listOf(false,true), rule.consecutive, { consecutive ->
                                // Labels resolved below via stringResource in composition
                                if (consecutive) consecutiveLabel else fullSignatureLabel
                            }) {
                            change(rule.copy(consecutive = it))
                        }
                        }
                        Field(stringResource(R.string.studio_parameter_types), rule.parameters, { change(rule.copy(parameters = it)) }, true)
                        if (rule.lookup in setOf(Lookup.SIGNATURE, Lookup.AUTO))
                            Caption(stringResource(R.string.studio_signature_hint))
                    }
                    Field(stringResource(R.string.studio_parameter_count), rule.count, { change(rule.copy(count = it)) })
                    Field(stringResource(R.string.studio_opcodes), rule.opcodes, { change(rule.copy(opcodes = it)) }, true)
                    Field(stringResource(R.string.studio_group), rule.group, { change(rule.copy(group = it)) })
                    if (rule.lookup in setOf(Lookup.CLASS_BOOLEANS, Lookup.CONTROLLER)) {
                        Field(stringResource(R.string.studio_max_classes), rule.maxClasses, { change(rule.copy(maxClasses = it)) })
                        Field(stringResource(R.string.studio_max_per_class), rule.maxPerClass, { change(rule.copy(maxPerClass = it)) })
                    }
                    if (rule.lookup == Lookup.CLASS_BOOLEANS) Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.studio_first_class_only), Modifier.weight(1f))
                        Switch(rule.firstClassOnly, { change(rule.copy(firstClassOnly = it)) })
                    }
                    if (rule.isDiscovery) {
                        Field(stringResource(R.string.studio_max_total), rule.maxTotal, { change(rule.copy(maxTotal = it)) })
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.studio_exclude_library), Modifier.weight(1f))
                            Switch(rule.excludeLibraryClasses, { change(rule.copy(excludeLibraryClasses = it)) })
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.studio_defer_until_app_init), Modifier.weight(1f))
                            Switch(rule.deferUntilAppInit, { change(rule.copy(deferUntilAppInit = it)) })
                        }
                    }
                }
            }
            StudioCard {
                StudioTitle(stringResource(R.string.studio_match_selection))
                Choices(Selection.entries, rule.selection, { it.label }) { change(rule.copy(selection = it)) }
                if (rule.selection == Selection.INDEX) Field(stringResource(R.string.studio_index_label), rule.index, { change(rule.copy(index = it)) })
            }
            StudioCard {
                StudioTitle(stringResource(R.string.studio_action))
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
                if (!rule.allows(rule.action)) Caption(stringResource(R.string.studio_action_incompatible))
                if (rule.action in setOf(Action.INT, Action.LONG, Action.FLOAT, Action.DOUBLE,
                        Action.BYTE, Action.SHORT, Action.CHAR, Action.TEXT))
                    Field(stringResource(R.string.studio_value), rule.value, { change(rule.copy(value = it)) })
                if (rule.action == Action.FIELDS) Field(stringResource(R.string.studio_fields_label), rule.value, { change(rule.copy(value = it)) }, true)
                Field(stringResource(R.string.studio_condition_label), rule.condition, { change(rule.copy(condition = it)) })
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.studio_trace_calls))
                        Caption(stringResource(R.string.studio_trace_calls_body))
                    }
                    Switch(rule.trace, { change(rule.copy(trace = it)) })
                }
                if (rule.action == Action.ARGUMENTS) Field(stringResource(R.string.studio_arguments_json), rule.value, { change(rule.copy(value = it)) }, true)
                if (rule.action == Action.BEFORE) Field(stringResource(R.string.studio_arguments_before), rule.value, { change(rule.copy(value = it)) }, true)
                if (rule.action == Action.AFTER) {
                    Caption(stringResource(R.string.studio_after_hint))
                    Field(stringResource(R.string.studio_replacement_result), rule.value, { change(rule.copy(value = it)) }, true)
                }
            }
        }
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            if (validate) rule.problem()?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (config.targets().isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        TextButton(onClick = { targetMenu = true }) { Text(stringResource(R.string.studio_test_in, effectiveTestTarget)) }
                        DropdownMenu(expanded = targetMenu, onDismissRequest = { targetMenu = false }) {
                            config.targets().forEach { pkg -> DropdownMenuItem(text = { Text(pkg) }, onClick = { testTarget = pkg; targetMenu = false }) }
                        }
                    }
                    var browsing by rememberSaveable(editorKey) { mutableStateOf(false) }
                    var browseQuery by rememberSaveable(editorKey) { mutableStateOf("") }
                    TextButton(enabled = !model.busy && effectiveTestTarget.isNotBlank(),
                        onClick = { browsing = true }) { Text(stringResource(R.string.studio_browse)) }
                    OutlinedButton(enabled = !model.busy && effectiveTestTarget.isNotBlank(), onClick = {
                        validate = true
                        if (rule.problem() == null) model.testRule(effectiveTestTarget, rule)
                    }) { Text(stringResource(R.string.studio_try_rule)) }
                    if (browsing) {
                        AlertDialog(onDismissRequest = { browsing = false; model.dismissBrowse() },
                            title = { Text(stringResource(R.string.studio_browse_title, effectiveTestTarget)) },
                            text = {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Field(stringResource(R.string.studio_browse_query), browseQuery, { browseQuery = it })
                                    Button(enabled = !model.busy && browseQuery.isNotBlank(),
                                        onClick = { model.browse(effectiveTestTarget, browseQuery.trim()) }) {
                                        Text(stringResource(if (model.busy) R.string.studio_searching else R.string.studio_search_apk))
                                    }
                                    val results = model.browseResults
                                    if (results != null && results.isEmpty()) Caption(stringResource(R.string.studio_no_matches))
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
                                                Caption(stringResource(if (entry.constructor) R.string.studio_constructor else R.string.studio_method))
                                            }
                                        }
                                    }
                                }
                            },
                            confirmButton = {
                                TextButton(onClick = { browsing = false; model.dismissBrowse() }) { Text(stringResource(R.string.action_close)) }
                            })
                    }
                }
            }
            Button(modifier = Modifier.fillMaxWidth(), onClick = { validate = true; if (rule.problem() == null) save() }) { IconLabel(R.drawable.tb_device_floppy, stringResource(R.string.studio_save_rule)) }
        }
    }
    model.testReport?.let { report ->
        AlertDialog(onDismissRequest = model::dismissTest, title = { Text(stringResource(R.string.studio_rule_preview, report.app)) },
            text = { Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Caption(stringResource(R.string.studio_preview_version, report.version))
                report.steps.forEach { Text(it) }
                HorizontalDivider()
                if (report.selected.isEmpty()) Caption(stringResource(R.string.studio_no_methods_selected))
                else { StudioTitle(stringResource(R.string.studio_selected_methods)); report.selected.forEach { Text(it, style = MaterialTheme.typography.bodySmall) } }
                if (report.matches.isNotEmpty()) {
                    StudioTitle(stringResource(R.string.studio_matched_methods))
                    report.matches.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
            } }, confirmButton = { TextButton(onClick = model::dismissTest) { Text(stringResource(R.string.action_done)) } })
    }
}
