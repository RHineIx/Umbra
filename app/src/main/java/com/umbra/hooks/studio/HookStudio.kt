package com.umbra.hooks.studio

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import io.github.libxposed.service.XposedService
import com.umbra.hooks.ui.ScopeStatus
import com.umbra.hooks.R
import org.json.JSONObject

@Composable
internal fun StudioCard(content: @Composable ColumnScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp),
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

@Composable
internal fun HookStudio(model: StudioLibrary, service: XposedService?, scope: ScopeStatus, close: () -> Unit) {
    val pages = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    val config = model.draft
    val rule = model.rule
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
    Scaffold(modifier = Modifier.fillMaxSize().safeDrawingPadding().imePadding(), contentWindowInsets = WindowInsets(0),
        snackbarHost = { SnackbarHost(snack) },
        topBar = {
            Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = back) { Icon(painterResource(R.drawable.ic_arrow_back), "Back") }
                Column(Modifier.weight(1f)) {
                    Caption("Umbra")
                    Text(when {
                        rule != null -> if (model.ruleIndex < 0) "New rule" else "Edit rule"
                        config != null -> "Configuration"
                        else -> "Custom hooks"
                    }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                }
                if (model.busy) CircularProgressIndicator(Modifier.padding(12.dp).size(20.dp), strokeWidth = 2.dp)
            }
        }) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when {
                !model.loaded && !model.busy -> TextButton(onClick = model::load) { Text("Retry loading library") }
                !model.loaded -> Unit
                rule != null && config != null -> RuleEditor(rule, { model.rule = it }) {
                    val list = config.rules.toMutableList()
                    if (model.ruleIndex < 0) list.add(rule) else list[model.ruleIndex] = rule
                    model.draft = config.copy(rules = list)
                    model.rule = null
                }
                config != null -> ConfigEditor(model, config)
                else -> pages.SaveableStateProvider("library") { LibraryPage(model, service, scope) }
            }
        }
    }
    if (discard) Confirm("Discard changes?", "Your last saved version will be kept.", "Discard", { discard = false }) {
        discard = false
        if (model.rule != null) model.rule = null else model.closeDraft()
    }
}

@Composable
private fun LibraryPage(model: StudioLibrary, service: XposedService?, scope: ScopeStatus) {
    var tab by rememberSaveable { mutableStateOf("Library") }
    var query by rememberSaveable { mutableStateOf("") }
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    var exporting by rememberSaveable { mutableStateOf<String?>(null) }
    var jsonId by rememberSaveable { mutableStateOf<String?>(null) }
    var menu by rememberSaveable { mutableStateOf<String?>(null) }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) model.importFile(uri) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val item = model.configs.find { it.id == exporting }
        if (uri != null && item != null) model.export(uri, item.json().toString(2))
        exporting = null
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("Library", "Selected", "Sources").forEach { label ->
                FilterChip(selected = tab == label, onClick = { tab = label }, label = { Text(label) })
            }
        }
        if (tab == "Sources") SourcesPage(model)
        else {
            val items = model.configs.filter { (tab != "Selected" || it.selected) &&
                (it.name.contains(query, true) || it.packages.contains(query, true)) }
            LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(enabled = !model.busy, onClick = { model.edit(HookConfig()) }) { Text("Create config") }
                        OutlinedButton(enabled = !model.busy, onClick = { open.launch(arrayOf("application/json", "text/*", "application/octet-stream")) }) { Text("Import JSON") }
                    }
                }
                if (tab == "Selected") item { DarkTunnelControls(model, service, scope) }
                else item {
                    OutlinedButton(enabled = !model.busy, onClick = { model.edit(AdRule.preset()) }) {
                        Text("Use Dark Tunnel 1.0.26 preset")
                    }
                }
                item { Field("Search configurations or packages", query, { query = it }) }
                if (items.isEmpty()) item { StudioCard {
                    StudioTitle(when { query.isNotBlank() -> "No matches"; tab == "Selected" -> "No selected configurations"; else -> "Your library is empty" })
                    Caption(when { query.isNotBlank() -> "Try a different name or app package."
                        tab == "Selected" -> "Select a saved configuration from your library."
                        else -> "Create your first configuration or import an Umbra JSON file." })
                } }
                items(items, key = { it.id }) { item ->
                    StudioCard {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                StudioTitle(item.name)
                                Caption("${item.rules.size} rules · ${if (item.selected) "Selected" else "Draft"}")
                            }
                            Box {
                                TextButton(onClick = { menu = item.id }) { Text("More") }
                                DropdownMenu(expanded = menu == item.id, onDismissRequest = { menu = null }) {
                                    DropdownMenuItem(text = { Text("View or edit JSON") }, onClick = { menu = null; jsonId = item.id })
                                    DropdownMenuItem(text = { Text("Export JSON") }, onClick = {
                                        menu = null; exporting = item.id; save.launch(item.name.replace(Regex("[^A-Za-z0-9_.-]"), "_").take(64) + ".json")
                                    })
                                    DropdownMenuItem(text = { Text("Delete") }, onClick = { menu = null; deleting = item.id })
                                }
                            }
                        }
                        Caption(item.targets().joinToString("\n"))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilledTonalButton(enabled = !model.busy, onClick = { model.edit(item) }) { Text("Edit rules") }
                            OutlinedButton(enabled = !model.busy, onClick = { model.choose(item) }) {
                                Text(if (item.selected) "Deselect" else "Select")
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
        var error by remember { mutableStateOf<String?>(null) }
        AlertDialog(onDismissRequest = { jsonId = null }, title = { Text("Configuration JSON") }, text = {
            Column { Field("Umbra JSON", raw, { raw = it }, true); error?.let { Text(it, color = MaterialTheme.colorScheme.error) } }
        }, confirmButton = { TextButton(onClick = {
            try {
                val parsed = HookConfig.parse(JSONObject(raw))
                model.edit(item)
                model.draft = parsed.copy(id = item.id, selected = item.selected)
                jsonId = null
            } catch (e: Exception) { error = e.localizedMessage }
        }) { Text("Review edits") } }, dismissButton = { TextButton(onClick = { jsonId = null }) { Text("Close") } })
    }
}

@Composable
private fun SourcesPage(model: StudioLibrary) {
    var address by rememberSaveable { mutableStateOf("https://xviphook.github.io/provider.json") }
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
            if (expanded == source.url) items(source.entries) { entry ->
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
