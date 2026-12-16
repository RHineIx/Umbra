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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.umbra.hooks.R
import com.umbra.hooks.ui.clearFocusOnBackground
import org.json.JSONObject
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.graphics.asImageBitmap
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
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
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
    val back = {
        when {
            model.busy -> Unit
            rule != null -> {
                if (rule == (config?.rules?.getOrNull(model.ruleIndex) ?: HookRule())) model.rule = null
                else discard = true
            }
            config != null -> if (config == model.original) model.closeDraft() else discard = true
            else -> close()
        }
    }
    BackHandler(onBack = back)
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(model.message) {
        val msg = model.message ?: return@LaunchedEffect
        snack.currentSnackbarData?.dismiss()
        snack.showSnackbar(msg)
        model.message = null
    }
    Scaffold(modifier = Modifier.fillMaxSize().clearFocusOnBackground().imePadding(), contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(snack) },
        topBar = {
            Column {
                TopAppBar(
                    title = {
                        Text(when {
                            rule != null -> if (model.ruleIndex < 0) "New rule" else "Edit rule"
                            config != null -> if (model.configs.any { it.id == config.id }) "Edit configuration" else "New configuration"
                            else -> "Custom hooks"
                        }, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    },
                    navigationIcon = {
                        IconButton(onClick = back, enabled = !model.busy) {
                            Icon(painterResource(R.drawable.ic_arrow_back), "Back")
                        }
                    },
                    actions = {
                        if (config == null) TextButton(enabled = model.loaded && !model.busy, onClick = {
                            scopePicker = true
                            model.readPackages()
                        }) { IconLabel(R.drawable.tb_apps, "App scope") }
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
                    !model.loaded && !model.busy -> TextButton(onClick = model::load) { Text("Retry loading library") }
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
                    currentPage == 1 -> model.draft?.let { ConfigEditor(model, it) }
                    else -> pages.SaveableStateProvider("library") { LibraryPage(model) }
                }
            }
        }
    }
    if (scopePicker) ScopePicker(model) { scopePicker = false }
    if (discard) Confirm("Discard changes?", "Your last saved version will be kept.", "Discard", { discard = false }) {
        discard = false
        if (model.rule != null) model.rule = null else model.closeDraft()
    }
}


@Composable
private fun CapsuleTabs(tabs: List<String>, selected: String, select: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val index = tabs.indexOf(selected).coerceAtLeast(0)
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
                tabs.forEach { label ->
                    val active = label == selected
                    val tint by animateColorAsState(
                        if (active) colors.onPrimaryContainer else colors.onSurfaceVariant,
                        tween(260), label = "Tab label")
                    Box(Modifier.weight(1f).height(42.dp)
                        .clickable(remember { MutableInteractionSource() }, indication = null) { select(label) },
                        contentAlignment = Alignment.Center) {
                        Text(label, color = tint, style = MaterialTheme.typography.titleSmall,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal)
                    }
                }
            }
        }
    }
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
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) model.importFile(uri) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val item = model.configs.find { it.id == exporting }
        if (uri != null && item != null) model.export(uri, item.json().toString(2))
        exporting = null
    }
    Column(Modifier.fillMaxSize()) {
        CapsuleTabs(listOf("Library", "Sources"), tab) { tab = it }
        Crossfade(targetState = tab, animationSpec = tween(200), label = "Hook library tabs") { currentTab ->
        if (currentTab == "Sources") SourcesPage(model)
        else {
            val items = model.configs
            LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(enabled = !model.busy, modifier = Modifier.weight(1f),
                            onClick = { model.edit(HookConfig()) }) { IconLabel(R.drawable.tb_plus, "Create config") }
                        OutlinedButton(enabled = !model.busy, modifier = Modifier.weight(1f),
                            onClick = { open.launch(arrayOf("application/json", "text/*", "application/octet-stream")) }) { IconLabel(R.drawable.tb_file_import, "Import JSON") }
                    }
                }
                if (items.isEmpty()) item { StudioCard {
                    StudioTitle("Your library is empty")
                    Caption("Import a JSON file or create your first configuration.")
                } }
                items(items, key = { it.id }) { item ->
                    StudioCard {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            item.targets().firstOrNull()?.let { AppIcon(it); Spacer(Modifier.width(12.dp)) }
                            Column(Modifier.weight(1f)) {
                                StudioTitle(item.name)
                                Caption("${item.rules.size} rules")
                            }
                            Box {
                                IconButton(onClick = { menu = item.id }) { Icon(painterResource(R.drawable.tb_dots_vertical), "More options for ${item.name}") }
                                DropdownMenu(expanded = menu == item.id, onDismissRequest = { menu = null }) {
                                    DropdownMenuItem(text = { Text("View or edit JSON") }, onClick = { menu = null; jsonId = item.id })
                                    DropdownMenuItem(text = { Text("Export JSON") }, onClick = {
                                        menu = null; exporting = item.id; save.launch(item.name.replace(Regex("[^A-Za-z0-9_.-]"), "_").take(64) + ".json")
                                    })
                                    DropdownMenuItem(text = { Text("Delete") }, onClick = { menu = null; deleting = item.id })
                                }
                            }
                        }
                        val otherTargets = item.targets().drop(1)
                        if (otherTargets.isNotEmpty()) Caption(otherTargets.joinToString("\n"))
                        ConfigActions(model, item)
                        item.targets().firstOrNull()?.let { packageName ->
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick = {
                                    context.packageManager.getLaunchIntentForPackage(packageName)
                                        ?.let(context::startActivity)
                                        ?: run { model.message = "This app has no launch activity." }
                                }) { Text("Open app") }
                                TextButton(onClick = {
                                    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                        Uri.fromParts("package", packageName, null)))
                                }) { Text("Force stop") }
                            }
                        }
                    }
                }
            }
        }
        }
    }
    model.configs.find { it.id == deleting }?.let { item ->
        Confirm("Delete configuration?", item.name, "Delete", { deleting = null }) { deleting = null; model.remove(item) }
    }
    model.configs.find { it.id == jsonId }?.let { item ->
        var raw by remember(item.id) { mutableStateOf(item.json().toString(2)) }
        var error by remember(item.id) { mutableStateOf<String?>(null) }
        AlertDialog(onDismissRequest = { jsonId = null },
            title = { Text("Configuration JSON") },
            text = {
                Column(Modifier.widthIn(min = 280.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = raw, onValueChange = { raw = it; error = null },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 180.dp, max = 360.dp),
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        label = { Text("JSON") }, isError = error != null)
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                }
            },
            confirmButton = { TextButton(onClick = {
                try {
                    // Bound the paste before parsing it on the main thread.
                    require(raw.toByteArray().size <= 512 * 1024) { "JSON is too large." }
                    val parsed = HookConfig.importDocument(JSONObject(raw))
                    model.edit(item)
                    model.draft = parsed.copy(id = item.id, selected = item.selected)
                    jsonId = null
                } catch (e: Exception) { error = e.localizedMessage ?: "Invalid JSON" }
            }) { Text("Review edits") } },
            dismissButton = { TextButton(onClick = { jsonId = null }) { Text("Close") } })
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
private fun SourcesPage(model: StudioLibrary) {
    var address by rememberSaveable { mutableStateOf("") }
    var expanded by rememberSaveable { mutableStateOf<String?>(null) }
    var remove by rememberSaveable { mutableStateOf<String?>(null) }
    val colors = MaterialTheme.colorScheme
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { StudioCard {
            StudioTitle("Add a source")
            Caption("Load a catalog of ready-made configurations.")
            OutlinedTextField(address, { address = it }, Modifier.fillMaxWidth(), singleLine = true,
                shape = RoundedCornerShape(14.dp), label = { Text("HTTPS catalog URL") },
                leadingIcon = { Icon(painterResource(R.drawable.tb_link), contentDescription = null, modifier = Modifier.size(20.dp)) })
            Button(enabled = address.isNotBlank() && !model.busy, modifier = Modifier.fillMaxWidth(),
                onClick = { model.source(address.trim()) }) { IconLabel(R.drawable.tb_download, "Load catalog") }
            Caption("Catalogs are fetched on request. Importing opens a draft for review, nothing is enabled automatically.")
        } }
        if (model.catalogs.isEmpty()) item { StudioCard {
            StudioTitle("No sources yet")
            Caption("Add a catalog URL above to browse configurations you can import.")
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
                        Text(if (expanded == source.url) "Hide entries" else "Entries")
                        Spacer(Modifier.width(6.dp))
                        Icon(painterResource(R.drawable.tb_chevron_down), contentDescription = null,
                            modifier = Modifier.size(16.dp).graphicsLayer(rotationZ = if (expanded == source.url) 180f else 0f))
                    }
                    TextButton(enabled = !model.busy, onClick = { model.source(source.url) }) {
                        IconLabel(R.drawable.tb_refresh, "Refresh")
                    }
                    TextButton(enabled = !model.busy, onClick = { remove = source.url },
                        colors = ButtonDefaults.textButtonColors(contentColor = colors.error)) {
                        IconLabel(R.drawable.tb_trash, "Remove")
                    }
                }
            } }
            if (expanded == source.url) items(source.entries, key = { it.url }) { entry ->
                StudioCard {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        entry.packages.firstOrNull()?.let { AppIcon(it) }
                            ?: SourceIcon(R.drawable.tb_apps)
                        Column(Modifier.weight(1f)) {
                            StudioTitle(entry.name)
                            Caption(entry.packages.joinToString("\n"))
                        }
                        Surface(shape = RoundedCornerShape(50), color = colors.surfaceContainerHighest) {
                            Text("v${entry.version}", Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                        }
                    }
                    FilledTonalButton(enabled = !model.busy, modifier = Modifier.fillMaxWidth(),
                        onClick = { model.openEntry(entry) }) { IconLabel(R.drawable.tb_file_import, "Import configuration") }
                }
            }
        }
    }
    model.catalogs.find { it.url == remove }?.let { source ->
        Confirm("Remove source?", source.name, "Remove", { remove = null }) { remove = null; model.removeSource(source) }
    }
}
