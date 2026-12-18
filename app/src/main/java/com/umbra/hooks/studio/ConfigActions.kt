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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextOverflow
import android.content.Intent
import android.net.Uri
import android.provider.Settings

/**
 * Synced means LSPosed actually holds the desired snapshot: [applied] is
 * only set after a committed remote-preferences write or read back from
 * LSPosed, and [desired] must have encoded successfully. Two nulls (never
 * confirmed + encode failed over the runtime limits) are not a sync.
 */
internal fun isSnapshotSynced(applied: String?, desired: String?): Boolean =
    applied != null && desired != null && applied == desired

internal enum class ConfigStatus {
    WAITING, OFFLINE, SYNCED, OUT_OF_SCOPE, SYNC_FAILED, SYNCING, NOT_SYNCED,
    OFF_IN_SCOPE, OFF_NEEDS_SCOPE,
}

internal fun configStatus(
    pending: Boolean, connected: Boolean, selected: Boolean, inScope: Boolean,
    synced: Boolean, syncFailed: Boolean, busy: Boolean,
): ConfigStatus = when {
    pending -> ConfigStatus.WAITING
    !connected -> ConfigStatus.OFFLINE
    selected && inScope && synced -> ConfigStatus.SYNCED
    selected && !inScope -> ConfigStatus.OUT_OF_SCOPE
    selected && syncFailed -> ConfigStatus.SYNC_FAILED
    selected && busy -> ConfigStatus.SYNCING
    selected -> ConfigStatus.NOT_SYNCED
    inScope -> ConfigStatus.OFF_IN_SCOPE
    else -> ConfigStatus.OFF_NEEDS_SCOPE
}

/**
 * [synced] and [syncError] are computed once for the whole library by the
 * caller: encoding the runtime snapshot validates and serializes every
 * config, so it must not run per card.
 */
@Composable
internal fun ConfigActions(
    model: StudioLibrary, item: HookConfig, inScope: Boolean,
    synced: Boolean, syncError: String?, targetPackage: String?,
) {
    val context = LocalContext.current
    val pending = model.awaiting == item.id
    val active = item.selected && inScope && synced
    val canAct = !model.busy && model.connected

    Caption(when (configStatus(pending, model.connected, item.selected, inScope,
        synced, syncError != null, model.busy)) {
        ConfigStatus.WAITING -> stringResource(R.string.studio_status_waiting)
        ConfigStatus.OFFLINE -> stringResource(R.string.studio_status_offline)
        ConfigStatus.SYNCED -> stringResource(R.string.studio_status_synced)
        ConfigStatus.OUT_OF_SCOPE -> stringResource(R.string.studio_status_out_of_scope)
        ConfigStatus.SYNC_FAILED -> stringResource(R.string.studio_status_sync_failed, syncError.orEmpty())
        ConfigStatus.SYNCING -> stringResource(R.string.studio_status_syncing)
        ConfigStatus.NOT_SYNCED -> stringResource(R.string.studio_status_not_synced)
        ConfigStatus.OFF_IN_SCOPE -> stringResource(R.string.studio_status_off_in_scope)
        ConfigStatus.OFF_NEEDS_SCOPE -> stringResource(R.string.studio_status_off_needs_scope)
    })
    // Quick actions in one row: enable/disable, edit, force stop, with
    // the open-app icon fixed at the row's end corner. Rarer actions
    // live in the card's overflow menu. Every label is single-line and
    // the paddings are compact so a long primary label (scope request)
    // can never squeeze Force stop onto two lines or push the open
    // icon out of the row.
    val primaryPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
    val textPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        when {
            pending -> OutlinedButton(onClick = model::cancelRequest,
                contentPadding = primaryPadding) {
                Text(stringResource(R.string.studio_cancel_request),
                    maxLines = 1, softWrap = false)
            }
            active -> FilledTonalButton(enabled = !model.busy,
                contentPadding = primaryPadding,
                onClick = { model.enable(item, false) }) {
                Text(stringResource(R.string.studio_disable),
                    maxLines = 1, softWrap = false)
            }
            !item.selected -> Button(enabled = canAct, contentPadding = primaryPadding,
                onClick = { model.enable(item, true) }) {
                Text(stringResource(
                    if (!inScope) R.string.studio_request_scope else R.string.studio_enable),
                    maxLines = 1, softWrap = false)
            }
        }
        if (item.selected && !active && !pending)
            TextButton(enabled = !model.busy, contentPadding = textPadding,
                onClick = { model.enable(item, false) }) {
                Text(stringResource(R.string.studio_disable),
                    maxLines = 1, softWrap = false)
            }
        TextButton(enabled = !model.busy, contentPadding = textPadding,
            onClick = { model.edit(item) }) {
            Text(stringResource(R.string.studio_edit_rules),
                maxLines = 1, softWrap = false)
        }
        targetPackage?.let { packageName ->
            TextButton(contentPadding = textPadding, onClick = {
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", packageName, null)))
            }) {
                Text(stringResource(R.string.studio_force_stop),
                    maxLines = 1, softWrap = false)
            }
            Spacer(Modifier.weight(1f))
            IconButton(modifier = Modifier.size(40.dp), onClick = {
                context.packageManager.getLaunchIntentForPackage(packageName)
                    ?.let(context::startActivity)
                    ?: run { model.message = context.getString(R.string.studio_no_launch_activity) }
            }) {
                Icon(painterResource(R.drawable.tb_external_link),
                    stringResource(R.string.studio_open_app),
                    tint = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

private val BUILT_IN_SCOPE = setOf(
    "com.google.android.inputmethod.latin", "com.android.vending", "org.picquantmedia.grafika",
)

@Composable
internal fun ScopePicker(model: StudioLibrary, close: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var removing by rememberSaveable { mutableStateOf<String?>(null) }
    val installed = model.packages
    val granted = model.scope.orEmpty().map { pkg -> installed.find { it.second == pkg } ?: (pkg to pkg) }
    val choices = (granted + installed).distinctBy { it.second }
        .filter { it.first.contains(query, true) || it.second.contains(query, true) }
    AlertDialog(onDismissRequest = close, title = { Text(stringResource(R.string.studio_app_scope)) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Field(stringResource(R.string.studio_find_installed_app), query, { query = it })
            if (!model.connected) Caption(stringResource(R.string.studio_enable_lsposed_scope))
            if (choices.isEmpty()) Caption(stringResource(if (model.busy) R.string.studio_loading_apps else R.string.studio_no_matching_launcher))
            LazyColumn(Modifier.heightIn(max = 360.dp)) {
                items(choices, key = { it.second }) { (label, pkg) ->
                    val granted = model.scope?.contains(pkg) == true
                    val pending = model.awaiting == pkg
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        AppIcon(pkg)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(label, style = MaterialTheme.typography.titleSmall,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Caption(pkg)
                            if (pkg in BUILT_IN_SCOPE) Caption(stringResource(R.string.studio_builtin_target_note))
                        }
                        when {
                            granted -> TextButton(enabled = !model.busy, onClick = { removing = pkg }) { Text(stringResource(R.string.action_remove)) }
                            pending -> TextButton(onClick = model::cancelRequest) { Text(stringResource(R.string.action_cancel)) }
                            else -> TextButton(enabled = model.connected && !model.busy, onClick = { model.addPackage(pkg) }) { Text(stringResource(R.string.studio_add)) }
                        }
                    }
                }
            }
            if (model.awaiting != null) Caption(stringResource(R.string.studio_check_lsposed_notification))
            model.message?.let { Caption(it) }
        }
    }, confirmButton = { TextButton(onClick = close) { Text(stringResource(R.string.action_done)) } })
    removing?.let { pkg ->
        Confirm(stringResource(R.string.studio_remove_scope_title),
            stringResource(R.string.studio_remove_scope_body),
            stringResource(R.string.action_remove), { removing = null }) {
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
    if (bitmap != null) Image(bitmap!!, contentDescription = null, modifier = Modifier.size(44.dp))
    else {
        // Target app is not installed (or has no icon): show a custom
        // Android mark instead of leaving a blank gap in the card.
        val colors = MaterialTheme.colorScheme
        Box(Modifier.size(44.dp).background(colors.surfaceContainerHighest, RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center) {
            Icon(painterResource(R.drawable.tb_brand_android), contentDescription = null,
                tint = colors.onSurfaceVariant, modifier = Modifier.size(24.dp))
        }
    }
}
