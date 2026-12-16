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
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import androidx.compose.ui.unit.dp

@Composable
internal fun ConfigActions(model: StudioLibrary, item: HookConfig) {
    val inScope = model.scope?.containsAll(item.targets()) == true
    val pending = model.awaiting == item.id
    // Encoding validates and serializes every config; do it once per
    // library change, not on every recomposition of every card.
    val desired = remember(model.configs) {
        runCatching { RuntimeSnapshot.encode(model.configs) }.getOrNull()
    }
    val synced = model.applied == desired
    val active = item.selected && inScope && synced
    val canAct = !model.busy && model.connected

    Caption(when {
        pending -> "Waiting for approval in LSPosed…"
        !model.connected -> "Framework offline"
        active -> "Enabled · synced to LSPosed · restart app to install"
        item.selected && !inScope -> "Enabled · some target apps are outside scope"
        item.selected -> "Activation incomplete"
        inScope -> "Off · in scope"
        else -> "Off · scope approval required"
    })
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        when {
            pending -> OutlinedButton(onClick = model::cancelRequest) { Text("Cancel request") }
            active -> FilledTonalButton(enabled = !model.busy, onClick = { model.enable(item, false) }) { Text("Disable") }
            !item.selected -> Button(enabled = canAct, onClick = { model.enable(item, true) }) {
                Text(if (!inScope) "Request scope & enable" else "Enable")
            }
        }
        if (item.selected && !active && !pending)
            TextButton(enabled = !model.busy, onClick = { model.enable(item, false) }) { Text("Disable") }
        TextButton(enabled = !model.busy, onClick = { model.edit(item) }) { IconLabel(R.drawable.tb_pencil, "Edit rules") }
    }
}

private val BUILT_IN_SCOPE = setOf(
    "com.google.android.inputmethod.latin", "com.android.vending",
    "ru.iiec.pydroid3", "org.picquantmedia.grafika", "com.michaldrabik.showly2",
)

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
                        Column(Modifier.weight(1f)) {
                            Text(label, style = MaterialTheme.typography.titleSmall)
                            Caption(pkg)
                            if (pkg in BUILT_IN_SCOPE) Caption("Built-in Umbra tweak target — removing it disables that tweak too.")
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
        Confirm("Remove app from scope?", "Custom hooks will stop in this app after restart. Other targeted apps stay enabled.", "Remove", { removing = null }) {
            removing = null
            model.removePackage(pkg)
        }
    }
}

@Composable
internal fun AppIcon(packageName: String) {
    val context = LocalContext.current
    // Icon decoding is disk + raster work; keep it off the main thread.
    val bitmap by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, packageName) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                context.packageManager.getApplicationIcon(packageName).toBitmap(48, 48).asImageBitmap()
            }.getOrNull()
        }
    }
    if (bitmap != null) Image(bitmap!!, contentDescription = null, modifier = Modifier.size(40.dp))
    else {
        // Target app is not installed (or has no icon): show a custom
        // Android mark instead of leaving a blank gap in the card.
        val colors = MaterialTheme.colorScheme
        Box(Modifier.size(40.dp).background(colors.surfaceContainerHighest, RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center) {
            Icon(painterResource(R.drawable.tb_brand_android), contentDescription = null,
                tint = colors.onSurfaceVariant, modifier = Modifier.size(24.dp))
        }
    }
}
