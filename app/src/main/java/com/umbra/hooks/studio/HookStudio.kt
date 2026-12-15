package com.umbra.hooks.studio

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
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
    Surface(Modifier.fillMaxWidth().animateContentSize(tween(220)), shape = RoundedCornerShape(24.dp),
        color = colors.surfaceContainerLow, border = BorderStroke(1.dp, colors.outlineVariant)) {
        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LibraryPage(model: StudioLibrary) {
    var tab by rememberSaveable { mutableStateOf("Library") }
    var query by rememberSaveable { mutableStateOf("") }
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    var exporting by rememberSaveable { mutableStateOf<String?>(null) }
    var jsonId by rememberSaveable { mutableStateOf<String?>(null) }
    var menu by rememberSaveable { mutableStateOf<String?>(null) }
    var sortByName by rememberSaveable { mutableStateOf(false) }
    var templates by rememberSaveable { mutableStateOf(false) }
    var qrId by rememberSaveable { mutableStateOf<String?>(null) }
    var backingUp by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) model.importFile(uri) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (backingUp) {
            if (uri != null) model.export(uri, model.backupJson())
            backingUp = false
        } else {
            val item = model.configs.find { it.id == exporting }
            if (uri != null && item != null) model.export(uri, item.json().toString(2))
            exporting = null
        }
    }
    val restore = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) model.restoreBackup(uri)
    }
    Column(Modifier.fillMaxSize()) {
        val tabs = listOf("Library", "Sources")
        PrimaryTabRow(selectedTabIndex = tabs.indexOf(tab).coerceAtLeast(0)) {
            tabs.forEach { label ->
                Tab(selected = tab == label, onClick = { tab = label }, text = { Text(label) })
            }
        }
        Crossfade(targetState = tab, animationSpec = tween(200), label = "Hook library tabs") { currentTab ->
        if (currentTab == "Sources") SourcesPage(model)
        else {
            val filtered = model.configs.filter { it.name.contains(query, true) || it.packages.contains(query, true) }
            val items = if (sortByName) filtered.sortedBy { it.name.lowercase() } else filtered
            LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(enabled = !model.busy, onClick = { model.edit(HookConfig()) }) { IconLabel(R.drawable.tb_plus, "Create config") }
                        OutlinedButton(enabled = !model.busy, onClick = { open.launch(arrayOf("application/json", "text/*", "application/octet-stream")) }) { IconLabel(R.drawable.tb_file_import, "Import JSON") }
                        OutlinedButton(enabled = !model.busy, onClick = { templates = true }) { Text("Templates") }
                        TextButton(enabled = !model.busy, onClick = { sortByName = !sortByName }) {
                            Text(if (sortByName) "Sort: name" else "Sort: library order")
                        }
                        TextButton(enabled = !model.busy && model.configs.isNotEmpty(), onClick = {
                            backingUp = true; save.launch("umbra-library-backup.json")
                        }) { Text("Backup library") }
                        TextButton(enabled = !model.busy, onClick = {
                            restore.launch(arrayOf("application/json", "text/*", "application/octet-stream"))
                        }) { Text("Restore backup") }
                    }
                }
                if (model.configs.size > 1 || query.isNotEmpty()) item { Field("Search configurations or packages", query, { query = it }) }
                if (items.isEmpty()) item { StudioCard {
                    StudioTitle(if (query.isBlank()) "Your library is empty" else "No matches")
                    Caption(if (query.isBlank()) "Import a JSON file or create your first configuration." else "Try another name or package.")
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
                                    DropdownMenuItem(text = { Text("Share as QR") }, onClick = { menu = null; qrId = item.id })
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
                                    context.packageManager.getLaunchIntentForPackage(packageName)?.let(context::startActivity)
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
    if (templates) {
        AlertDialog(onDismissRequest = { templates = false }, title = { Text("Rule templates") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Caption("Starts a draft with a preset rule. Fill the package, class and method, then Try rule.")
                    listOf(
                        "Skip ad / interstitial (void)" to HookRule(name = "Skip ad", action = Action.SKIP),
                        "Force premium (return true)" to HookRule(name = "Premium", action = Action.TRUE, returnType = "boolean"),
                        "Block forced update (void)" to HookRule(name = "Block update", action = Action.SKIP),
                        "Trace constructor calls" to HookRule(name = "Trace constructor",
                            targetKind = TargetKind.CONSTRUCTOR, action = Action.BEFORE, value = "{}", trace = true),
                    ).forEach { (label, rule) ->
                        TextButton(onClick = {
                            templates = false
                            model.edit(HookConfig(name = label.substringBefore(" ("), rules = listOf(rule)))
                        }) { Text(label) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { templates = false }) { Text("Close") } })
    }
    model.configs.find { it.id == qrId }?.let { item ->
        val payload = remember(item.id) { item.json().toString() }
        val bitmap = remember(item.id) {
            if (payload.length > 2000) null else runCatching {
                val matrix = com.google.zxing.qrcode.QRCodeWriter()
                    .encode(payload, com.google.zxing.BarcodeFormat.QR_CODE, 512, 512)
                android.graphics.Bitmap.createBitmap(512, 512, android.graphics.Bitmap.Config.RGB_565).also { bmp ->
                    for (x in 0 until 512) for (y in 0 until 512) {
                        bmp.setPixel(x, y, if (matrix.get(x, y)) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
                    }
                }
            }.getOrNull()
        }
        AlertDialog(onDismissRequest = { qrId = null }, title = { Text("Share ${item.name}") },
            text = {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    if (bitmap != null) {
                        androidx.compose.foundation.Image(
                            bitmap = bitmap.asImageBitmap(), contentDescription = "Configuration QR code",
                            modifier = Modifier.size(260.dp))
                        Caption("Scan with any QR reader; the payload is the configuration JSON.")
                    } else Caption("This configuration is too large for a QR code. Export the JSON file instead.")
                }
            },
            confirmButton = { TextButton(onClick = { qrId = null }) { Text("Done") } })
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
private fun SourcesPage(model: StudioLibrary) {
    var address by rememberSaveable { mutableStateOf("") }
    var expanded by rememberSaveable { mutableStateOf<String?>(null) }
    var remove by rememberSaveable { mutableStateOf<String?>(null) }
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { StudioCard {
            StudioTitle("Add a source")
            Field("HTTPS catalog URL", address, { address = it })
            Button(enabled = address.isNotBlank() && !model.busy, onClick = { model.source(address.trim()) }) { Text("Load catalog") }
            Caption("Catalogs are fetched on request. Importing opens a draft for review.")
        } }
        model.catalogs.forEach { source ->
            item(key = source.url) { StudioCard {
                StudioTitle(source.name)
                Caption(source.url)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilledTonalButton(onClick = { expanded = if (expanded == source.url) null else source.url }) { Text("Entries (${source.entries.size})") }
                    TextButton(enabled = !model.busy, onClick = { model.source(source.url) }) { Text("Refresh") }
                    TextButton(enabled = !model.busy, onClick = { remove = source.url }) { Text("Remove") }
                }
            } }
            if (expanded == source.url) items(source.entries, key = { it.url }) { entry ->
                StudioCard {
                    StudioTitle(entry.name)
                    Caption((listOf(entry.version) + entry.packages).joinToString(" · "))
                    OutlinedButton(enabled = !model.busy, onClick = { model.openEntry(entry) }) { Text("Import configuration") }
                }
            }
        }
    }
    model.catalogs.find { it.url == remove }?.let { source ->
        Confirm("Remove source?", source.name, "Remove", { remove = null }) { remove = null; model.removeSource(source) }
    }
}
