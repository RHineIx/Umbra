package com.umbra.hooks.studio

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.umbra.hooks.R
import com.umbra.hooks.ui.UmbraSnackbarHost
import com.umbra.hooks.ui.clearFocusOnBackground
import com.umbra.hooks.ui.snackbarDuration
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextOverflow

@Composable
internal fun IconLabel(@androidx.annotation.DrawableRes icon: Int, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(18.dp))
        Text(label)
    }
}

@Composable
internal fun StudioCard(content: @Composable ColumnScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth().animateContentSize(tween(220)), shape = RoundedCornerShape(20.dp),
        color = colors.surfaceContainerLow, border = BorderStroke(1.dp, colors.outlineVariant)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

@Composable
internal fun Caption(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun StudioTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
}

@Composable
internal fun Field(label: String, value: String, change: (String) -> Unit, multiline: Boolean = false) {
    OutlinedTextField(value, change, Modifier.fillMaxWidth(), singleLine = !multiline,
        maxLines = if (multiline) 8 else 1, shape = RoundedCornerShape(14.dp), label = { Text(label) })
}

@Composable
internal fun Confirm(title: String, body: String, action: String, close: () -> Unit, accept: () -> Unit) {
    AlertDialog(onDismissRequest = close, title = { Text(title) }, text = { Text(body) },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.action_cancel)) } },
        confirmButton = { TextButton(onClick = accept) { Text(action) } })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HookStudio(model: StudioLibrary, close: () -> Unit) {
    val pages = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    val config = model.draft
    val rule = model.rule
    var scopePicker by rememberSaveable { mutableStateOf(false) }
    var discard by rememberSaveable { mutableStateOf(false) }
    // The config editor debounces draft persistence; it registers a flush
    // here so Back judges (and can discard) the text actually on screen,
    // not a draft that is still waiting out the debounce.
    val draftFlush = remember { mutableStateOf<(() -> Unit)?>(null) }
    val back = {
        if (model.rule == null && model.draft != null) draftFlush.value?.invoke()
        val currentRule = model.rule
        val currentConfig = model.draft
        when {
            model.busy -> Unit
            currentRule != null -> {
                if (currentRule == (currentConfig?.rules?.getOrNull(model.ruleIndex) ?: HookRule()))
                    model.rule = null
                else discard = true
            }
            currentConfig != null ->
                if (currentConfig == model.original) model.closeDraft() else discard = true
            else -> close()
        }
    }
    BackHandler(onBack = back)
    // Opening Custom hooks is the update-check moment: refresh the
    // added catalogs once and badge tracked configs with newer
    // versions. No background polling, no notifications.
    LaunchedEffect(model.loaded) { if (model.loaded) model.checkConfigUpdates() }
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(model.message) {
        val msg = model.message ?: return@LaunchedEffect
        snack.currentSnackbarData?.dismiss()
        snack.showSnackbar(msg, duration = snackbarDuration(msg))
        model.message = null
    }
    Scaffold(modifier = Modifier.fillMaxSize().clearFocusOnBackground().imePadding(), contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { UmbraSnackbarHost(snack) },
        topBar = {
            Column {
                TopAppBar(
                    title = {
                        Text(stringResource(when {
                            rule != null -> if (model.ruleIndex < 0) R.string.studio_new_rule else R.string.studio_edit_rule
                            config != null -> if (model.configs.any { it.id == config.id }) R.string.studio_edit_configuration else R.string.studio_new_configuration
                            else -> R.string.studio_custom_hooks
                        }), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    },
                    navigationIcon = {
                        IconButton(onClick = back, enabled = !model.busy) {
                            Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.action_back))
                        }
                    },
                    actions = {
                        if (config == null) TextButton(enabled = model.loaded && !model.busy, onClick = {
                            scopePicker = true
                            model.readPackages()
                        }) { IconLabel(R.drawable.tb_apps, stringResource(R.string.studio_app_scope)) }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                )
                if (model.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                else HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
        }) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            val page = when {
                model.rule != null && model.draft != null -> 2
                model.draft != null -> 1
                else -> 0
            }
            AnimatedContent(targetState = page, transitionSpec = {
                val forward = targetState > initialState
                (slideInHorizontally(tween(230)) { if (forward) it / 6 else -it / 6 } + fadeIn(tween(210))) togetherWith
                    (slideOutHorizontally(tween(180)) { if (forward) -it / 6 else it / 6 } + fadeOut(tween(150)))
            }, label = "Hook editor navigation") { currentPage ->
                when {
                    !model.loaded && !model.busy -> TextButton(onClick = model::load) { Text(stringResource(R.string.studio_retry_loading)) }
                    !model.loaded -> Unit
                    currentPage == 2 -> model.rule?.let { currentRule ->
                        model.draft?.let { currentConfig ->
                            RuleEditor(model, currentConfig, currentRule, { model.rule = it }) {
                                val rules = currentConfig.rules.toMutableList()
                                if (model.ruleIndex < 0) rules.add(currentRule) else rules[model.ruleIndex] = currentRule
                                model.draft = currentConfig.copy(rules = rules)
                                model.rule = null
                            }
                        }
                    }
                    currentPage == 1 -> model.draft?.let { ConfigEditor(model, it) { flush -> draftFlush.value = flush } }
                    else -> pages.SaveableStateProvider("library") { LibraryPage(model) }
                }
            }
        }
    }
    if (scopePicker) ScopePicker(model) { scopePicker = false }
    if (discard) Confirm(stringResource(R.string.studio_discard_title),
        stringResource(R.string.studio_discard_body), stringResource(R.string.studio_discard),
        { discard = false }) {
        discard = false
        if (model.rule != null) model.rule = null else model.closeDraft()
    }
}


@Composable
private fun CapsuleTabs(tabs: List<Pair<String, String>>, selected: String, select: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val index = tabs.indexOfFirst { it.first == selected }.coerceAtLeast(0)
    val slide by animateFloatAsState(index.toFloat(), tween(340, easing = FastOutSlowInEasing), label = "Tab capsule")
    Surface(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        shape = RoundedCornerShape(50), color = colors.surfaceContainerLow,
        border = BorderStroke(1.dp, colors.outlineVariant)) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(5.dp)) {
            val capsuleWidth = maxWidth / tabs.size
            Box(Modifier.width(capsuleWidth).height(42.dp)
                .offset { IntOffset((capsuleWidth * slide).roundToPx(), 0) }
                .background(colors.primaryContainer, RoundedCornerShape(50)))
            Row(Modifier.fillMaxWidth()) {
                tabs.forEach { (key, label) ->
                    val active = key == selected
                    val tint by animateColorAsState(
                        if (active) colors.onPrimaryContainer else colors.onSurfaceVariant,
                        tween(260), label = "Tab label")
                    Box(Modifier.weight(1f).height(42.dp)
                        .clickable(remember { MutableInteractionSource() }, indication = null) { select(key) },
                        contentAlignment = Alignment.Center) {
                        Text(label, color = tint, style = MaterialTheme.typography.titleSmall,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal)
                    }
                }
            }
        }
    }
}

/**
 * Opens the catalog submit page pre-filled with this configuration. Very
 * large configurations would overflow a safe URL length, so those are
 * copied to the clipboard and the empty page opens for pasting instead.
 */
private fun submitToCatalog(context: android.content.Context, item: HookConfig, model: StudioLibrary) {
    val json = item.json().toString()
    val url = SubmitLink.build(json)
    if (url == null) {
        val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
        clipboard?.setPrimaryClip(android.content.ClipData.newPlainText(item.name, json))
        model.message = context.getString(R.string.studio_submit_too_large)
    }
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url ?: SubmitLink.PAGE)))
    }.onFailure { model.message = context.getString(R.string.studio_no_browser) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LibraryPage(model: StudioLibrary) {
    var tab by rememberSaveable { mutableStateOf("Library") }
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    var exporting by rememberSaveable { mutableStateOf<String?>(null) }
    var jsonId by rememberSaveable { mutableStateOf<String?>(null) }
    var menu by rememberSaveable { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) model.importFile(uri) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val item = model.configs.find { it.id == exporting }
        if (uri != null && item != null) model.export(uri, item.json().toString(2))
        exporting = null
    }
    Column(Modifier.fillMaxSize()) {
        CapsuleTabs(listOf("Library" to stringResource(R.string.studio_tab_library),
            "Sources" to stringResource(R.string.studio_tab_sources)), tab) { tab = it }
        Crossfade(targetState = tab, animationSpec = tween(200), label = "Hook library tabs") { currentTab ->
        if (currentTab == "Sources") SourcesPage(model)
        else {
            val items = model.configs
            // One encode for the whole library, not one per card: it
            // validates and serializes every enabled config.
            val desired = remember(items) { runCatching { RuntimeSnapshot.encode(items) } }
            val synced = isSnapshotSynced(model.applied, desired.getOrNull())
            val syncError = desired.exceptionOrNull()?.message
            LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(enabled = !model.busy, modifier = Modifier.weight(1f),
                            onClick = { model.edit(HookConfig()) }) { IconLabel(R.drawable.tb_plus, stringResource(R.string.studio_create_config)) }
                        OutlinedButton(enabled = !model.busy, modifier = Modifier.weight(1f),
                            onClick = { open.launch(arrayOf("application/json", "text/*", "application/octet-stream")) }) { IconLabel(R.drawable.tb_file_import, stringResource(R.string.studio_import_json)) }
                    }
                }
                if (items.isEmpty()) item { StudioCard {
                    StudioTitle(stringResource(R.string.studio_library_empty))
                    Caption(stringResource(R.string.studio_library_empty_body))
                } }
                items(items, key = { it.id }) { item ->
                    val targets = remember(item) { item.targets() }
                    StudioCard {
                        Row(verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            targets.firstOrNull()?.let { AppIcon(it) }
                                ?: SourceIcon(R.drawable.tb_apps)
                            Column(Modifier.weight(1f)) {
                                StudioTitle(item.name)
                                Caption(item.origin?.let { origin ->
                                    if (origin.author.isNotEmpty()) stringResource(
                                        R.string.studio_rules_count_version_by,
                                        item.rules.size, origin.version, origin.author)
                                    else stringResource(R.string.studio_rules_count_version,
                                        item.rules.size, origin.version)
                                } ?: stringResource(R.string.studio_rules_count, item.rules.size))
                            }
                            Box {
                                IconButton(onClick = { menu = item.id }) {
                                    Icon(painterResource(R.drawable.tb_dots_vertical),
                                        stringResource(R.string.studio_more_options, item.name))
                                }
                                DropdownMenu(expanded = menu == item.id, onDismissRequest = { menu = null }) {
                                    DropdownMenuItem(text = { Text(stringResource(R.string.studio_view_edit_json)) }, onClick = { menu = null; jsonId = item.id })
                                    DropdownMenuItem(text = { Text(stringResource(R.string.studio_export_json)) }, onClick = {
                                        menu = null; exporting = item.id; save.launch(item.name.replace(Regex("[^A-Za-z0-9_.-]"), "_").take(64) + ".json")
                                    })
                                    DropdownMenuItem(text = { Text(stringResource(R.string.studio_submit_catalog)) },
                                        onClick = { menu = null; submitToCatalog(context, item, model) })
                                    DropdownMenuItem(text = { Text(stringResource(R.string.action_delete)) }, onClick = { menu = null; deleting = item.id })
                                }
                            }
                        }
                        if (targets.isNotEmpty() || item.origin?.testedAppVersion?.isNotEmpty() == true ||
                            item.origin?.template == true)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                if (item.origin?.template == true)
                                    EntryChip(stringResource(R.string.studio_template))
                                item.origin?.testedAppVersion?.takeIf(String::isNotEmpty)?.let {
                                    EntryChip(stringResource(R.string.studio_tested_on, it))
                                }
                                targets.forEach { EntryChip(it) }
                            }
                        model.configUpdates[item.id]?.let { update ->
                            Row(verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Surface(shape = RoundedCornerShape(50), color = colors.primaryContainer) {
                                    Text(stringResource(R.string.studio_update_available, update.entry.version),
                                        Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = colors.onPrimaryContainer)
                                }
                                Spacer(Modifier.weight(1f))
                                FilledTonalButton(enabled = !model.busy,
                                    onClick = { model.updateConfig(item) }) {
                                    IconLabel(R.drawable.tb_download, stringResource(R.string.studio_update))
                                }
                            }
                        }
                        ConfigActions(model, item,
                            inScope = model.scope?.containsAll(targets) == true,
                            synced = synced, syncError = syncError)
                        targets.firstOrNull()?.let { packageName ->
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick = {
                                    context.packageManager.getLaunchIntentForPackage(packageName)
                                        ?.let(context::startActivity)
                                        ?: run { model.message = context.getString(R.string.studio_no_launch_activity) }
                                }) { Text(stringResource(R.string.studio_open_app)) }
                                TextButton(onClick = {
                                    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                        Uri.fromParts("package", packageName, null)))
                                }) { Text(stringResource(R.string.studio_force_stop)) }
                            }
                        }
                    }
                }
            }
        }
        }
    }
    model.configs.find { it.id == deleting }?.let { item ->
        Confirm(stringResource(R.string.studio_delete_configuration_title), item.name,
            stringResource(R.string.action_delete), { deleting = null }) { deleting = null; model.remove(item) }
    }
    model.configs.find { it.id == jsonId }?.let { item ->
        var raw by remember(item.id) { mutableStateOf(item.json().toString(2)) }
        var error by remember(item.id) { mutableStateOf<String?>(null) }
        AlertDialog(onDismissRequest = { jsonId = null },
            title = { Text(stringResource(R.string.studio_configuration_json)) },
            text = {
                Column(Modifier.widthIn(min = 280.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = raw, onValueChange = { raw = it; error = null },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 180.dp, max = 360.dp),
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        label = { Text(stringResource(R.string.studio_json)) }, isError = error != null)
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                }
            },
            confirmButton = { TextButton(onClick = {
                try {
                    // Bound the paste before parsing it on the main thread.
                    require(raw.toByteArray().size <= 512 * 1024) { context.getString(R.string.studio_json_too_large) }
                    val parsed = HookConfig.importDocument(JsonGuard.parseObject(raw))
                    model.edit(item)
                    model.draft = parsed.copy(id = item.id, selected = item.selected,
                        origin = item.origin)
                    jsonId = null
                } catch (e: Exception) { error = e.localizedMessage ?: context.getString(R.string.studio_invalid_json) }
            }) { Text(stringResource(R.string.studio_review_edits)) } },
            dismissButton = { TextButton(onClick = { jsonId = null }) { Text(stringResource(R.string.action_close)) } })
    }
}

@Composable
private fun SourceIcon(@androidx.annotation.DrawableRes icon: Int) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.size(44.dp).background(colors.primaryContainer, CircleShape), contentAlignment = Alignment.Center) {
        Icon(painterResource(icon), contentDescription = null, tint = colors.onPrimaryContainer, modifier = Modifier.size(22.dp))
    }
}

@Composable
private fun EntryChip(text: String) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(50), color = colors.surfaceContainerHighest) {
        Text(text, Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun SourcesPage(model: StudioLibrary) {
    var address by rememberSaveable { mutableStateOf("") }
    var expanded by rememberSaveable { mutableStateOf<String?>(null) }
    var remove by rememberSaveable { mutableStateOf<String?>(null) }
    var applying by remember { mutableStateOf<Pair<Catalog, CatalogEntry>?>(null) }
    val colors = MaterialTheme.colorScheme
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { StudioCard {
            StudioTitle(stringResource(R.string.studio_add_source))
            Caption(stringResource(R.string.studio_add_source_body))
            OutlinedTextField(address, { address = it }, Modifier.fillMaxWidth(), singleLine = true,
                shape = RoundedCornerShape(14.dp), label = { Text(stringResource(R.string.studio_catalog_url)) },
                leadingIcon = { Icon(painterResource(R.drawable.tb_link), contentDescription = null, modifier = Modifier.size(20.dp)) })
            Button(enabled = address.isNotBlank() && !model.busy, modifier = Modifier.fillMaxWidth(),
                onClick = { model.source(address.trim()) }) { IconLabel(R.drawable.tb_download, stringResource(R.string.studio_load_catalog)) }
            Caption(stringResource(R.string.studio_catalog_note))
        } }
        if (model.catalogs.isEmpty()) item { StudioCard {
            StudioTitle(stringResource(R.string.studio_no_sources))
            Caption(stringResource(R.string.studio_no_sources_body))
        } }
        model.catalogs.forEach { source ->
            item(key = source.url) { StudioCard {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f)) {
                        StudioTitle(source.name)
                        Text(source.url.removePrefix("https://"), style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Surface(shape = RoundedCornerShape(50), color = colors.secondaryContainer) {
                        Text("${source.entries.size}", Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.labelMedium, color = colors.onSecondaryContainer)
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    FilledTonalButton(onClick = { expanded = if (expanded == source.url) null else source.url }) {
                        Text(stringResource(if (expanded == source.url) R.string.studio_hide_entries else R.string.studio_entries))
                        Spacer(Modifier.width(6.dp))
                        Icon(painterResource(R.drawable.tb_chevron_down), contentDescription = null,
                            modifier = Modifier.size(16.dp).graphicsLayer(rotationZ = if (expanded == source.url) 180f else 0f))
                    }
                    TextButton(enabled = !model.busy, onClick = { model.source(source.url) }) {
                        IconLabel(R.drawable.tb_refresh, stringResource(R.string.action_refresh))
                    }
                    TextButton(enabled = !model.busy, onClick = { remove = source.url },
                        colors = ButtonDefaults.textButtonColors(contentColor = colors.error)) {
                        IconLabel(R.drawable.tb_trash, stringResource(R.string.action_remove))
                    }
                }
            } }
            if (expanded == source.url) {
                val templates = source.entries.filter { it.template }
                val configurations = source.entries.filterNot { it.template }
                if (templates.isNotEmpty()) {
                    item(key = source.url + "#templates") {
                        StudioTitle(stringResource(R.string.studio_templates))
                    }
                    items(templates, key = { it.url }) { entry ->
                        TemplateCard(model, source, entry) {
                            applying = source to entry
                            model.readPackages()
                        }
                    }
                }
                if (templates.isNotEmpty() && configurations.isNotEmpty())
                    item(key = source.url + "#configurations") {
                        StudioTitle(stringResource(R.string.studio_configurations))
                    }
                items(configurations, key = { it.url }) { entry ->
                    StudioCard {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            entry.packages.firstOrNull()?.let { AppIcon(it) }
                                ?: SourceIcon(R.drawable.tb_apps)
                            Column(Modifier.weight(1f)) {
                                StudioTitle(entry.name)
                                Caption(if (entry.author.isNotEmpty())
                                    stringResource(R.string.studio_version_by, entry.version, entry.author)
                                else stringResource(R.string.studio_version, entry.version))
                            }
                        }
                        if (entry.description.isNotEmpty()) Text(entry.description,
                            style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (entry.testedAppVersion.isNotEmpty())
                                EntryChip(stringResource(R.string.studio_tested_on, entry.testedAppVersion))
                            entry.packages.forEach { EntryChip(it) }
                        }
                        FilledTonalButton(enabled = !model.busy, modifier = Modifier.fillMaxWidth(),
                            onClick = { model.openEntry(source, entry) }) { IconLabel(R.drawable.tb_file_import, stringResource(R.string.studio_import_configuration)) }
                    }
                }
            }
        }
    }
    model.catalogs.find { it.url == remove }?.let { source ->
        Confirm(stringResource(R.string.studio_remove_source_title), source.name,
            stringResource(R.string.action_remove), { remove = null }) { remove = null; model.removeSource(source) }
    }
    applying?.let { (source, entry) ->
        TemplateTargetPicker(model, source, entry) { applying = null }
    }
}

@Composable
private fun TemplateCard(
    model: StudioLibrary, source: Catalog, entry: CatalogEntry, apply: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val applied = templateInstances(model.configs, source.url, entry).size
    StudioCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            SourceIcon(R.drawable.tb_template)
            Column(Modifier.weight(1f)) {
                StudioTitle(entry.name)
                Caption(if (entry.author.isNotEmpty())
                    stringResource(R.string.studio_version_by, entry.version, entry.author)
                else stringResource(R.string.studio_version, entry.version))
            }
        }
        if (entry.description.isNotEmpty()) Text(entry.description,
            style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            EntryChip(stringResource(R.string.studio_template))
            EntryChip(stringResource(R.string.studio_any_app))
            if (applied == 1) EntryChip(stringResource(R.string.studio_applied_to_one_app))
            else if (applied > 1) EntryChip(stringResource(R.string.studio_applied_to_apps, applied))
        }
        FilledTonalButton(enabled = !model.busy, modifier = Modifier.fillMaxWidth(),
            onClick = apply) {
            IconLabel(R.drawable.tb_ad_off, stringResource(R.string.studio_apply_to_app))
        }
    }
}

/**
 * Picks the one target app for a template instance: an installed
 * launcher app, or a package typed by hand for apps without one.
 * Targets the template already covers are shown but not selectable.
 */
@Composable
private fun TemplateTargetPicker(
    model: StudioLibrary, source: Catalog, entry: CatalogEntry, close: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var manual by rememberSaveable { mutableStateOf("") }
    val installed = model.packages
    val choices = installed
        .filter { it.first.contains(query, true) || it.second.contains(query, true) }
    val manualValid = isValidPackageName(manual)
    val manualApplied = manualValid &&
        isTemplateApplied(model.configs, source.url, entry, manual.trim())
    AlertDialog(onDismissRequest = close,
        title = { Text(stringResource(R.string.studio_choose_target_app)) }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Caption(stringResource(R.string.studio_template_target_body, entry.name))
                Field(stringResource(R.string.studio_search_app), query, { query = it })
                if (choices.isEmpty()) Caption(stringResource(
                    if (model.busy) R.string.studio_loading_apps else R.string.studio_no_matching_apps))
                LazyColumn(Modifier.heightIn(max = 300.dp)) {
                    items(choices, key = { it.second }) { (label, pkg) ->
                        val already = isTemplateApplied(model.configs, source.url, entry, pkg)
                        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            AppIcon(pkg)
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(label, style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Caption(pkg)
                            }
                            if (already) Caption(stringResource(R.string.studio_already_applied))
                            else TextButton(enabled = !model.busy, onClick = {
                                model.applyTemplate(source, entry, pkg); close()
                            }) { Text(stringResource(R.string.studio_apply)) }
                        }
                    }
                }
                OutlinedTextField(manual, { manual = it }, Modifier.fillMaxWidth(), singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    label = { Text(stringResource(R.string.studio_manual_package)) },
                    isError = manual.isNotBlank() && !manualValid,
                    supportingText = {
                        when {
                            manual.isNotBlank() && !manualValid ->
                                Text(stringResource(R.string.studio_invalid_package))
                            manualApplied ->
                                Text(stringResource(R.string.studio_already_applied))
                        }
                    })
                Button(enabled = manualValid && !manualApplied && !model.busy,
                    modifier = Modifier.fillMaxWidth(), onClick = {
                        model.applyTemplate(source, entry, manual.trim()); close()
                    }) { IconLabel(R.drawable.tb_template, stringResource(R.string.studio_apply_to_app)) }
            }
        },
        confirmButton = {
            TextButton(onClick = close) { Text(stringResource(R.string.action_cancel)) }
        })
}
