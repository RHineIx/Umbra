package com.umbra.hooks.studio

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import com.umbra.hooks.R
import androidx.compose.ui.Modifier
import androidx.compose.material3.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import androidx.compose.ui.unit.dp

internal fun HookConfig.runtimeMask() = AdRule.selection(listOf(copy(selected = true)))

@Composable
internal fun ConfigActions(model: StudioLibrary, item: HookConfig) {
    val mask = item.runtimeMask()
    val supported = mask != 0
    val inScope = model.scope?.containsAll(item.targets()) == true
    val pending = model.awaiting == item.id
    val active = item.selected && inScope && supported && model.applied?.and(mask) == mask
    val canAct = !model.busy && model.connected

    Caption(when {
        pending -> "Waiting for approval in LSPosed…"
        !model.connected -> "Framework offline"
        active -> "Enabled · in scope"
        item.selected && supported -> "Activation incomplete"
        supported && inScope -> "Off · in scope"
        supported -> "Off · scope approval required"
        inScope -> "In scope · editor only"
        else -> "Editor only"
    })
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        when {
            pending -> OutlinedButton(onClick = model::cancelRequest) { Text("Cancel request") }
            active -> FilledTonalButton(enabled = !model.busy, onClick = { model.enable(item, false) }) { Text("Disable") }
            supported -> Button(enabled = canAct, onClick = { model.enable(item, true) }) {
                Text(if (!inScope) "Request scope & enable" else "Enable")
            }
            !inScope -> Button(enabled = canAct, onClick = { model.addScope(item) }) { Text("Request scope") }
        }
        if (item.selected && !active && !pending)
            TextButton(enabled = !model.busy, onClick = { model.enable(item, false) }) { Text("Disable") }
        TextButton(enabled = !model.busy, onClick = { model.edit(item) }) { IconLabel(R.drawable.tb_pencil, "Edit rules") }
    }
}

@Composable
internal fun ScopePicker(model: StudioLibrary, close: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var removing by rememberSaveable { mutableStateOf<String?>(null) }
    val installed = model.packages
    val granted = model.scope.orEmpty().map { pkg -> installed.find { it.second == pkg } ?: (pkg to pkg) }
    val choices = (granted + installed).distinctBy { it.second }
        .filter { it.first.contains(query, true) || it.second.contains(query, true) }
    AlertDialog(onDismissRequest = close, title = { Text("App scope") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Field("Find installed app", query, { query = it })
            if (!model.connected) Caption("Enable Umbra in LSPosed to request access.")
            if (choices.isEmpty()) Caption(if (model.busy) "Loading apps…" else "No matching launcher apps.")
            LazyColumn(Modifier.heightIn(max = 360.dp)) {
                items(choices, key = { it.second }) { (label, pkg) ->
                    val granted = model.scope?.contains(pkg) == true
                    val pending = model.awaiting == pkg
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        AppIcon(pkg)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(label, style = MaterialTheme.typography.titleSmall)
                            Caption(pkg)
                        }
                        when {
                            granted -> TextButton(enabled = !model.busy, onClick = { removing = pkg }) { Text("Remove") }
                            pending -> TextButton(onClick = model::cancelRequest) { Text("Cancel") }
                            else -> TextButton(enabled = model.connected && !model.busy, onClick = { model.addPackage(pkg) }) { Text("Add") }
                        }
                    }
                }
            }
            if (model.awaiting != null) Caption("Check the LSPosed notification to approve access.")
            model.message?.let { Caption(it) }
        }
    }, confirmButton = { TextButton(onClick = close) { Text("Done") } })
    removing?.let { pkg ->
        Confirm("Remove app from scope?", "This disables its selected custom hooks. Restart the app after removal.", "Remove", { removing = null }) {
            removing = null
            model.removePackage(pkg)
        }
    }
}

@Composable
internal fun AppIcon(packageName: String) {
    val context = LocalContext.current
    val bitmap = remember(packageName) {
        runCatching { context.packageManager.getApplicationIcon(packageName).toBitmap(48, 48).asImageBitmap() }.getOrNull()
    }
    if (bitmap != null) Image(bitmap, contentDescription = null, modifier = Modifier.size(40.dp))
}
