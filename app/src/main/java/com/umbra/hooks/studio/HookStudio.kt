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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.border
import androidx.compose.ui.draw.drawBehind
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
import com.umbra.hooks.ui.LocalUmbraDark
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


// Design palette, resolved from the app theme (UmbraTheme holds the
// dark identity and its derived light counterpart), so Custom hooks
// follows the chosen System/Light/Dark mode like the rest of the app.
internal val DesignBg: Color @Composable get() = MaterialTheme.colorScheme.background
internal val DesignSurface: Color @Composable get() = MaterialTheme.colorScheme.surfaceContainerLow
internal val DesignSurface2: Color @Composable get() = MaterialTheme.colorScheme.surfaceContainerHigh
internal val DesignLine: Color @Composable get() = MaterialTheme.colorScheme.outlineVariant
internal val DesignText: Color @Composable get() = MaterialTheme.colorScheme.onSurface
internal val DesignMuted: Color @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant
internal val DesignAccent: Color @Composable get() = MaterialTheme.colorScheme.primary
internal val DesignOnAccent: Color @Composable get() = MaterialTheme.colorScheme.onPrimary
internal val DesignGreen: Color @Composable get() = MaterialTheme.colorScheme.tertiary
internal val DesignAmber: Color
    @Composable get() = if (LocalUmbraDark.current) Color(0xFFEFD08B) else Color(0xFF9A6B12)
internal val DesignRed: Color @Composable get() = MaterialTheme.colorScheme.error
internal val DesignTonal: Color @Composable get() = MaterialTheme.colorScheme.primaryContainer
internal val DesignTag: Color @Composable get() = MaterialTheme.colorScheme.secondaryContainer
internal val DesignPendingBorder: Color
    @Composable get() = if (LocalUmbraDark.current) Color(0xFF5E4E31) else Color(0xFFD8B978)

@Composable
internal fun IconLabel(@androidx.annotation.DrawableRes icon: Int, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(18.dp))
        Text(label)
    }
}

@Composable
internal fun StudioCard(modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    spacing: androidx.compose.ui.unit.Dp = 8.dp,
    borderColor: Color? = null,
    content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier.fillMaxWidth().animateContentSize(tween(220)), shape = RoundedCornerShape(20.dp),
        color = DesignSurface, border = BorderStroke(1.dp, borderColor ?: DesignLine)) {
        Column(Modifier.fillMaxWidth().padding(contentPadding),
            verticalArrangement = Arrangement.spacedBy(spacing), content = content)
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
                        }), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            fontSize = 23.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.65).sp)
                    },
                    navigationIcon = {
                        IconButton(onClick = back, enabled = !model.busy) {
                            Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.action_back))
                        }
                    },
                    actions = {
                        if (config == null) OutlinedButton(enabled = model.loaded && !model.busy,
                            modifier = Modifier.height(44.dp),
                            border = BorderStroke(1.dp, DesignLine),
                            contentPadding = PaddingValues(horizontal = 12.dp),
                            onClick = {
                                scopePicker = true
                                model.readPackages()
                            }) { IconLabel(R.drawable.tb_apps, stringResource(R.string.studio_app_scope)) }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = DesignBg),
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


/**
 * Design tabs: icon + label + count badge, active in accent with a
 * short 64dp underline bar sliding beneath it.
 */
@Composable
private fun DesignTabs(
    tabs: List<Triple<String, String, Int>>, icons: List<Int>,
    selected: String, select: (String) -> Unit,
) {
    val index = tabs.indexOfFirst { it.first == selected }.coerceAtLeast(0)
    val slide by animateFloatAsState(index.toFloat(), tween(300, easing = FastOutSlowInEasing),
        label = "Tab underline")
    Column {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            val gap = 20.dp
            val tabWidth = (maxWidth - gap) / tabs.size
            Box(Modifier.width(64.dp).height(3.dp)
                .align(Alignment.BottomStart)
                .offset { IntOffset(
                    (tabWidth * slide + gap * slide + (tabWidth - 64.dp) / 2).roundToPx(), 0) }
                .background(DesignAccent, RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp)))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                tabs.forEachIndexed { i, (key, label, count) ->
                    val active = key == selected
                    val tint by animateColorAsState(
                        if (active) DesignAccent else DesignMuted, tween(200), label = "Tab label")
                    Box(Modifier.weight(1f).height(50.dp)
                        .clickable(remember { MutableInteractionSource() }, indication = null) { select(key) },
                        contentAlignment = Alignment.Center) {
                        Row(verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(painterResource(icons[i]), contentDescription = null,
                                tint = tint, modifier = Modifier.size(20.dp))
                            Text(label, color = tint, fontWeight = FontWeight.SemiBold,
                                style = MaterialTheme.typography.bodyMedium)
                            Surface(shape = RoundedCornerShape(9.dp), color = DesignSurface2) {
                                Text("$count", Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                                    style = MaterialTheme.typography.labelSmall, color = DesignMuted)
                            }
                        }
                    }
                }
            }
        }
        HorizontalDivider(color = DesignLine)
    }
}

@Composable
private fun DesignSearchField(
    value: String, change: (String) -> Unit, placeholder: String,
    modifier: Modifier = Modifier, leadingIcon: Int = R.drawable.tb_search,
    clearable: Boolean = true,
) {
    OutlinedTextField(value, change, modifier.heightIn(min = 52.dp), singleLine = true,
        shape = RoundedCornerShape(15.dp),
        placeholder = { Text(placeholder, color = DesignMuted) },
        leadingIcon = { Icon(painterResource(leadingIcon), contentDescription = null,
            tint = DesignMuted, modifier = Modifier.size(20.dp)) },
        trailingIcon = if (clearable && value.isNotEmpty()) {
            {
                IconButton(onClick = { change("") }, modifier = Modifier.size(40.dp)) {
                    Icon(painterResource(R.drawable.tb_x),
                        stringResource(R.string.studio_clear_search),
                        tint = DesignMuted, modifier = Modifier.size(18.dp))
                }
            }
        } else null,
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = DesignSurface, unfocusedContainerColor = DesignSurface,
            focusedBorderColor = DesignAccent, unfocusedBorderColor = DesignLine,
            focusedTextColor = DesignText, unfocusedTextColor = DesignText,
            cursorColor = DesignAccent))
}

@Composable
private fun DesignEmpty(title: String, body: String, modifier: Modifier = Modifier) {
    val line = DesignLine
    Box(modifier.fillMaxWidth()
        .drawBehind {
            drawRoundRect(color = line, style = Stroke(width = 1.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f))),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(18.dp.toPx()))
        }
        .background(DesignSurface, RoundedCornerShape(18.dp))
        .padding(horizontal = 15.dp, vertical = 30.dp),
        contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(painterResource(R.drawable.tb_search), contentDescription = null,
                tint = DesignMuted, modifier = Modifier.size(32.dp))
            Text(title, style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold, color = DesignText)
            Text(body, style = MaterialTheme.typography.bodyMedium, color = DesignMuted)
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
    var menu by rememberSaveable { mutableStateOf<String?>(null) }
    var exporting by rememberSaveable { mutableStateOf<String?>(null) }
    var jsonId by rememberSaveable { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf("all") }
    val context = LocalContext.current
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) model.importFile(uri) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val item = model.configs.find { it.id == exporting }
        if (uri != null && item != null) model.export(uri, item.json().toString(2))
        exporting = null
    }
    Column(Modifier.fillMaxSize()) {
        DesignTabs(
            listOf(
                Triple("Library", stringResource(R.string.studio_tab_library), model.configs.size),
                Triple("Sources", stringResource(R.string.studio_tab_sources), model.catalogs.size)),
            listOf(R.drawable.tb_stack_2, R.drawable.tb_world), tab) { tab = it }
        Crossfade(targetState = tab, modifier = Modifier.weight(1f),
            animationSpec = tween(200), label = "Hook library tabs") { currentTab ->
        if (currentTab == "Sources") SourcesPage(model) { pkg ->
            query = pkg; filter = "all"; tab = "Library"
        }
        else {
            val items = model.configs
            // One encode for the whole library, not one per card: it
            // validates and serializes every enabled config.
            val desired = remember(items) { runCatching { RuntimeSnapshot.encode(items) } }
            val synced = isSnapshotSynced(model.applied, desired.getOrNull())
            val syncError = desired.exceptionOrNull()?.message
            fun inScope(item: HookConfig) =
                item.targets().isNotEmpty() && model.scope?.containsAll(item.targets()) == true
            fun attention(item: HookConfig) = model.awaiting == item.id || !inScope(item) ||
                (item.selected && (!synced || syncError != null))
            val visible = items.filter { item ->
                (query.isBlank() || item.name.contains(query, true) ||
                    item.targets().any { it.contains(query, true) } ||
                    item.origin?.author?.contains(query, true) == true) &&
                when (filter) {
                    "enabled" -> item.selected && inScope(item)
                    "attention" -> attention(item)
                    "off" -> !item.selected
                    else -> true
                }
            }
            LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 18.dp, bottom = 40.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(9.dp),
                        modifier = Modifier.padding(top = 4.dp)) {
                        Button(enabled = !model.busy, modifier = Modifier.weight(1f).height(48.dp),
                            shape = RoundedCornerShape(24.dp),
                            onClick = { model.edit(HookConfig()) }) {
                            IconLabel(R.drawable.tb_plus, stringResource(R.string.studio_create_config)) }
                        OutlinedButton(enabled = !model.busy, modifier = Modifier.weight(1f).height(48.dp),
                            shape = RoundedCornerShape(24.dp),
                            border = BorderStroke(1.dp, DesignLine),
                            onClick = { open.launch(arrayOf("application/json", "text/*", "application/octet-stream")) }) {
                            IconLabel(R.drawable.tb_file_import, stringResource(R.string.studio_import_json)) }
                    }
                }
                item {
                    DesignSearchField(query, { query = it },
                        stringResource(R.string.studio_search_configurations),
                        Modifier.fillMaxWidth().padding(top = 4.dp))
                }
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(7.dp),
                        modifier = Modifier.padding(top = 2.dp, bottom = 6.dp)) {
                        listOf("all" to R.string.studio_filter_all,
                            "enabled" to R.string.studio_filter_enabled,
                            "attention" to R.string.studio_filter_attention,
                            "off" to R.string.studio_filter_off).forEach { (key, label) ->
                            FilterChip(selected = filter == key, onClick = { filter = key },
                                label = { Text(stringResource(label), fontSize = 12.sp) },
                                shape = RoundedCornerShape(12.dp),
                                border = FilterChipDefaults.filterChipBorder(
                                    enabled = true, selected = filter == key,
                                    borderColor = DesignLine, selectedBorderColor = Color.Transparent),
                                colors = FilterChipDefaults.filterChipColors(
                                    containerColor = Color.Transparent, labelColor = DesignMuted,
                                    selectedContainerColor = DesignTonal,
                                    selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer))
                        }
                    }
                }
                item {
                    Row(Modifier.fillMaxWidth().padding(top = 4.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.studio_configurations),
                            fontSize = 16.sp, fontWeight = FontWeight.Bold,
                            letterSpacing = (-0.2).sp, color = DesignText,
                            modifier = Modifier.weight(1f))
                        Text(stringResource(R.string.studio_visible_of_total,
                            visible.size, items.size),
                            style = MaterialTheme.typography.bodySmall, color = DesignMuted)
                    }
                }
                if (visible.isEmpty()) item {
                    if (items.isEmpty())
                        DesignEmpty(stringResource(R.string.studio_library_empty),
                            stringResource(R.string.studio_library_empty_body))
                    else
                        DesignEmpty(stringResource(R.string.studio_no_configurations_found),
                            stringResource(R.string.studio_try_different_search))
                }
                items(visible, key = { it.id }) { item ->
                    val targets = remember(item) { item.targets() }
                    val scoped = inScope(item)
                    StudioCard(
                        modifier = Modifier.animateItem(fadeInSpec = tween(220),
                            placementSpec = tween(280, easing = FastOutSlowInEasing),
                            fadeOutSpec = tween(160)),
                        contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 8.dp),
                        spacing = 0.dp,
                        borderColor = if (!scoped) DesignPendingBorder else DesignLine) {
                        Row(verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            targets.firstOrNull()?.let { AppIcon(it) }
                                ?: SourceIcon(R.drawable.tb_apps)
                            Column(Modifier.weight(1f)) {
                                Text(item.name, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                                    letterSpacing = (-0.25).sp, color = DesignText)
                                Spacer(Modifier.height(5.dp))
                                Caption(buildString {
                                    if (item.origin?.template == true)
                                        targets.firstOrNull()?.let {
                                            append(it.split('.').takeLast(2).joinToString("."))
                                            append(" · ")
                                        }
                                    append(stringResource(R.string.studio_rules_count, item.rules.size))
                                    item.origin?.version?.let { append(" · v$it") }
                                })
                            }
                            ConfigSwitch(model, item, scoped)
                        }
                        ConfigActions(model, item,
                            inScope = scoped,
                            synced = synced, syncError = syncError,
                            targetPackage = targets.firstOrNull(),
                            trailingLabel = item.origin?.testedAppVersion
                                ?.takeIf(String::isNotEmpty)
                                ?.let { stringResource(R.string.studio_tested_on, it) }
                                ?: if (item.origin?.template == true)
                                    stringResource(R.string.studio_template)
                                else stringResource(R.string.studio_custom),
                            update = model.configUpdates[item.id],
                            menu = {
                                Box {
                                    IconButton(onClick = { menu = item.id },
                                        modifier = Modifier.size(44.dp)) {
                                        Icon(painterResource(R.drawable.tb_dots_vertical),
                                            stringResource(R.string.studio_more_options, item.name),
                                            tint = DesignMuted)
                                    }
                                    DropdownMenu(expanded = menu == item.id,
                                        onDismissRequest = { menu = null }) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.studio_view_edit_json)) },
                                            leadingIcon = { Icon(painterResource(R.drawable.tb_terminal_2), null) },
                                            onClick = { menu = null; jsonId = item.id })
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.studio_export_json)) },
                                            leadingIcon = { Icon(painterResource(R.drawable.tb_download), null) },
                                            onClick = {
                                                menu = null; exporting = item.id
                                                save.launch(item.name.replace(Regex("[^A-Za-z0-9_.-]"), "_").take(64) + ".json")
                                            })
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.studio_submit_catalog)) },
                                            leadingIcon = { Icon(painterResource(R.drawable.tb_upload), null) },
                                            onClick = { menu = null; submitToCatalog(context, item, model) })
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.action_delete), color = DesignRed) },
                                            leadingIcon = { Icon(painterResource(R.drawable.tb_trash), null, tint = DesignRed) },
                                            onClick = { menu = null; deleting = item.id })
                                    }
                                }
                            })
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
    Box(Modifier.size(46.dp).background(DesignSurface2, RoundedCornerShape(13.dp)),
        contentAlignment = Alignment.Center) {
        Icon(painterResource(icon), contentDescription = null,
            tint = DesignAccent, modifier = Modifier.size(22.dp))
    }
}

@Composable
private fun EntryChip(text: String) {
    Surface(shape = RoundedCornerShape(8.dp), color = DesignTag) {
        Text(text, Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
            style = MaterialTheme.typography.labelSmall, color = DesignAccent,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * Design Sources: intro, one-line add-source form and search, then a
 * card per source (entries status, expand chevron) with
 * Refresh/Remove in its foot; expanded entries follow as Templates
 * then Configurations cards. Searching filters across sources and
 * expands every source that still has a match.
 */
@Composable
private fun SourcesPage(model: StudioLibrary, viewInLibrary: (String) -> Unit) {
    var address by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    // Null until the user toggles a source: the first source starts open.
    var expanded by rememberSaveable { mutableStateOf<List<String>?>(null) }
    var remove by rememberSaveable { mutableStateOf<String?>(null) }
    var applying by remember { mutableStateOf<Pair<Catalog, CatalogEntry>?>(null) }
    val searching = query.isNotBlank()
    fun matches(entry: CatalogEntry) = !searching ||
        entry.name.contains(query, true) || entry.description.contains(query, true) ||
        entry.author.contains(query, true) ||
        entry.packages.any { it.contains(query, true) }
    val visible = model.catalogs.map { source ->
        source to source.entries.filter(::matches)
    }.filter { (_, entries) -> !searching || entries.isNotEmpty() }
    val addressValid = remember(address) {
        runCatching {
            val uri = java.net.URI(address.trim())
            uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.userInfo == null
        }.getOrDefault(false)
    }
    LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 18.dp, bottom = 40.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Text(stringResource(R.string.studio_sources_intro),
                fontSize = 13.sp, lineHeight = 20.sp, color = DesignMuted,
                modifier = Modifier.padding(bottom = 4.dp))
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                DesignSearchField(address, { address = it },
                    stringResource(R.string.studio_catalog_url),
                    Modifier.weight(1f), leadingIcon = R.drawable.tb_link, clearable = false)
                Button(enabled = addressValid && !model.busy,
                    shape = RoundedCornerShape(24.dp),
                    modifier = Modifier.height(52.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp),
                    onClick = { model.source(address.trim()); address = "" }) {
                    IconLabel(R.drawable.tb_plus, stringResource(R.string.studio_add))
                }
            }
        }
        item {
            DesignSearchField(query, { query = it },
                stringResource(R.string.studio_search_configurations),
                Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 6.dp))
        }
        item {
            Row(Modifier.fillMaxWidth().padding(top = 10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.studio_catalog_sources),
                    fontSize = 16.sp, fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.2).sp, color = DesignText,
                    modifier = Modifier.weight(1f))
                Text(stringResource(R.string.studio_connected_count, model.catalogs.size),
                    style = MaterialTheme.typography.bodySmall, color = DesignMuted)
            }
        }
        if (model.catalogs.isEmpty()) item {
            DesignEmpty(stringResource(R.string.studio_no_sources),
                stringResource(R.string.studio_no_sources_body))
        }
        if (searching && visible.isEmpty()) item {
            DesignEmpty(stringResource(R.string.studio_no_configurations_found),
                stringResource(R.string.studio_try_different_search))
        }
        visible.forEach { (source, entries) ->
            val open = searching || source.url in (expanded
                ?: listOfNotNull(model.catalogs.firstOrNull()?.url))
            item(key = source.url) {
                val chevron by animateFloatAsState(if (open) 180f else 0f,
                    tween(260, easing = FastOutSlowInEasing), label = "Source chevron")
                StudioCard(
                    modifier = Modifier.animateItem(fadeInSpec = tween(220),
                        placementSpec = tween(280, easing = FastOutSlowInEasing),
                        fadeOutSpec = tween(160)),
                    contentPadding = PaddingValues(14.dp), spacing = 0.dp) {
                    Row(verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(source.name, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                                letterSpacing = (-0.25).sp, color = DesignText)
                            Spacer(Modifier.height(5.dp))
                            Text(source.url.removePrefix("https://"),
                                style = MaterialTheme.typography.bodySmall,
                                color = DesignMuted, maxLines = 1,
                                overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(7.dp))
                            Row(verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                                Box(Modifier.size(7.dp).background(DesignGreen, CircleShape))
                                Text(if (source.entries.isEmpty())
                                    stringResource(R.string.studio_no_entries_cached)
                                    else stringResource(R.string.studio_entries_cached,
                                        source.entries.size),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = DesignGreen)
                            }
                        }
                        IconButton(modifier = Modifier.size(48.dp), onClick = {
                            val current = expanded
                                ?: listOfNotNull(model.catalogs.firstOrNull()?.url)
                            expanded = if (source.url in current) current - source.url
                                else current + source.url
                        }) {
                            Icon(painterResource(R.drawable.tb_chevron_down),
                                stringResource(if (open) R.string.studio_collapse_catalog
                                    else R.string.studio_expand_catalog),
                                tint = DesignMuted,
                                modifier = Modifier.graphicsLayer(rotationZ = chevron))
                        }
                    }
                    HorizontalDivider(color = DesignLine,
                        modifier = Modifier.padding(top = 10.dp))
                    Row(Modifier.fillMaxWidth().padding(top = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        TextButton(enabled = !model.busy,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                            modifier = Modifier.height(44.dp).offset(x = (-8).dp),
                            onClick = { model.source(source.url) }) {
                            Icon(painterResource(R.drawable.tb_refresh), contentDescription = null,
                                tint = DesignAccent, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.action_refresh), fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold, color = DesignAccent)
                        }
                        Spacer(Modifier.weight(1f))
                        TextButton(enabled = !model.busy,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                            modifier = Modifier.height(44.dp),
                            onClick = { remove = source.url }) {
                            Icon(painterResource(R.drawable.tb_trash), contentDescription = null,
                                tint = DesignRed, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.action_remove), fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold, color = DesignRed)
                        }
                    }
                }
            }
            if (open) {
                val templates = entries.filter { it.template }
                val configurations = entries.filterNot { it.template }
                item(key = source.url + "#templates") {
                    SectionTitle(stringResource(R.string.studio_templates), templates.size,
                        Modifier.animateItem(fadeInSpec = tween(220),
                            placementSpec = tween(280, easing = FastOutSlowInEasing),
                            fadeOutSpec = tween(160)))
                }
                if (templates.isEmpty()) item(key = source.url + "#templates-empty") {
                    DesignEmpty(stringResource(R.string.studio_no_templates),
                        stringResource(R.string.studio_no_matching_templates),
                        Modifier.animateItem(fadeInSpec = tween(220),
                            placementSpec = tween(280, easing = FastOutSlowInEasing),
                            fadeOutSpec = tween(160)))
                }
                items(templates, key = { source.url + it.url }) { entry ->
                    TemplateCard(model, source, entry,
                        Modifier.animateItem(fadeInSpec = tween(220),
                            placementSpec = tween(280, easing = FastOutSlowInEasing),
                            fadeOutSpec = tween(160))) {
                        applying = source to entry
                        model.readPackages()
                    }
                }
                item(key = source.url + "#configurations") {
                    SectionTitle(stringResource(R.string.studio_configurations),
                        configurations.size,
                        Modifier.animateItem(fadeInSpec = tween(220),
                            placementSpec = tween(280, easing = FastOutSlowInEasing),
                            fadeOutSpec = tween(160)))
                }
                if (configurations.isEmpty()) item(key = source.url + "#configurations-empty") {
                    DesignEmpty(stringResource(R.string.studio_no_configurations_found),
                        stringResource(R.string.studio_no_matching_configurations_short),
                        Modifier.animateItem(fadeInSpec = tween(220),
                            placementSpec = tween(280, easing = FastOutSlowInEasing),
                            fadeOutSpec = tween(160)))
                }
                items(configurations, key = { source.url + it.url }) { entry ->
                    CatalogCard(model, source, entry, viewInLibrary,
                        Modifier.animateItem(fadeInSpec = tween(220),
                            placementSpec = tween(280, easing = FastOutSlowInEasing),
                            fadeOutSpec = tween(160)))
                }
            }
        }
    }
    model.catalogs.find { it.url == remove }?.let { source ->
        Confirm(stringResource(R.string.studio_remove_source_title), source.name,
            stringResource(R.string.action_remove), { remove = null }) {
            remove = null; model.removeSource(source)
        }
    }
    applying?.let { (source, entry) ->
        TemplateTargetPicker(model, source, entry) { applying = null }
    }
}

@Composable
private fun SectionTitle(title: String, count: Int, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().padding(top = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(title, fontSize = 16.sp, fontWeight = FontWeight.Bold,
            letterSpacing = (-0.2).sp, color = DesignText, modifier = Modifier.weight(1f))
        Text("$count", style = MaterialTheme.typography.bodySmall, color = DesignMuted)
    }
}

@Composable
private fun CatalogCard(
    model: StudioLibrary, source: Catalog, entry: CatalogEntry,
    viewInLibrary: (String) -> Unit, modifier: Modifier = Modifier,
) {
    val imported = model.configs.any { config ->
        config.origin?.entryUrl == entry.url ||
            (config.name.equals(entry.name, true) &&
                config.targets().toSet() == entry.packages.toSet())
    }
    StudioCard(modifier,
        contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 12.dp),
        spacing = 0.dp) {
        Row(verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            entry.packages.firstOrNull()?.let { AppIcon(it) }
                ?: SourceIcon(R.drawable.tb_apps)
            Column(Modifier.weight(1f)) {
                Text(entry.name, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                    letterSpacing = (-0.25).sp, color = DesignText)
                Spacer(Modifier.height(5.dp))
                Caption(if (entry.author.isNotEmpty())
                    stringResource(R.string.studio_version_by, entry.version, entry.author)
                else stringResource(R.string.studio_version, entry.version))
            }
            if (imported) EntryChip(stringResource(R.string.studio_imported))
        }
        if (entry.description.isNotEmpty()) Text(entry.description,
            fontSize = 13.sp, lineHeight = 20.sp, color = DesignMuted,
            modifier = Modifier.padding(vertical = 12.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.padding(top = if (entry.description.isEmpty()) 12.dp else 0.dp)) {
            EntryChip(if (entry.testedAppVersion.isNotEmpty())
                stringResource(R.string.studio_tested_on, entry.testedAppVersion)
            else stringResource(R.string.studio_configuration))
        }
        if (imported) OutlinedButton(
            modifier = Modifier.fillMaxWidth().height(44.dp).padding(top = 10.dp),
            shape = RoundedCornerShape(24.dp),
            border = BorderStroke(1.dp, DesignLine),
            onClick = { viewInLibrary(entry.packages.firstOrNull() ?: entry.name) }) {
            IconLabel(R.drawable.tb_check, stringResource(R.string.studio_view_in_library))
        } else FilledTonalButton(enabled = !model.busy,
            modifier = Modifier.fillMaxWidth().height(44.dp).padding(top = 10.dp),
            shape = RoundedCornerShape(24.dp),
            colors = ButtonDefaults.filledTonalButtonColors(
                containerColor = DesignTonal, contentColor = MaterialTheme.colorScheme.onPrimaryContainer),
            onClick = { model.openEntry(source, entry) }) {
            IconLabel(R.drawable.tb_file_import,
                stringResource(R.string.studio_import_configuration))
        }
    }
}

@Composable
private fun TemplateCard(
    model: StudioLibrary, source: Catalog, entry: CatalogEntry,
    modifier: Modifier = Modifier, apply: () -> Unit,
) {
    val applied = templateInstances(model.configs, source.url, entry).size
    StudioCard(modifier,
        contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 12.dp),
        spacing = 0.dp) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            SourceIcon(R.drawable.tb_template)
            Column(Modifier.weight(1f)) {
                Text(entry.name, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                    letterSpacing = (-0.25).sp, color = DesignText)
                Spacer(Modifier.height(5.dp))
                Caption(if (entry.author.isNotEmpty())
                    stringResource(R.string.studio_version_by, entry.version, entry.author)
                else stringResource(R.string.studio_version, entry.version))
            }
        }
        if (entry.description.isNotEmpty()) Text(entry.description,
            fontSize = 13.sp, lineHeight = 20.sp, color = DesignMuted,
            modifier = Modifier.padding(vertical = 12.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.padding(top = if (entry.description.isEmpty()) 12.dp else 0.dp)) {
            EntryChip(stringResource(R.string.studio_template_any_app))
            if (applied == 1) EntryChip(stringResource(R.string.studio_applied_to_one_app))
            else if (applied > 1) EntryChip(stringResource(R.string.studio_applied_to_apps, applied))
        }
        FilledTonalButton(enabled = !model.busy,
            modifier = Modifier.fillMaxWidth().height(44.dp).padding(top = 10.dp),
            shape = RoundedCornerShape(24.dp),
            colors = ButtonDefaults.filledTonalButtonColors(
                containerColor = DesignTonal, contentColor = MaterialTheme.colorScheme.onPrimaryContainer),
            onClick = apply) {
            IconLabel(R.drawable.tb_plus, stringResource(R.string.studio_apply_to_app))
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
