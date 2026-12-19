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
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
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
 * Design switch in the card head: checked only when enabled and in
 * scope. Turning it on requests scope when needed; while a request is
 * pending, tapping it cancels the request.
 */
@Composable
internal fun ConfigSwitch(model: StudioLibrary, item: HookConfig, inScope: Boolean) {
    val pending = model.awaiting == item.id
    Switch(
        checked = item.selected && inScope,
        onCheckedChange = { on ->
            when {
                pending -> model.cancelRequest()
                on -> model.enable(item, true)
                else -> model.enable(item, false)
            }
        },
        enabled = pending || (!model.busy && (model.connected || item.selected)),
        colors = SwitchDefaults.colors(
            checkedThumbColor = DesignOnAccent, checkedTrackColor = DesignAccent,
            checkedBorderColor = DesignAccent,
            uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant,
            uncheckedTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            uncheckedBorderColor = MaterialTheme.colorScheme.outline),
    )
}

/**
 * [synced] and [syncError] are computed once for the whole library by the
 * caller: encoding the runtime snapshot validates and serializes every
 * config, so it must not run per card.
 *
 * Design layout: a state line (icon + status, tested/template/custom on
 * the right), then a divider foot with Edit rules always, Request scope
 * in amber when out of scope (Force stop when in scope), and the
 * open/menu icons at the end.
 */
@Composable
internal fun ConfigActions(
    model: StudioLibrary, item: HookConfig, inScope: Boolean,
    synced: Boolean, syncError: String?, targetPackage: String?,
    trailingLabel: String, update: ConfigUpdate?,
    menu: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val pending = model.awaiting == item.id
    val status = configStatus(pending, model.connected, item.selected, inScope,
        synced, syncError != null, model.busy)
    val (statusText, statusColor, statusIcon) = when (status) {
        ConfigStatus.WAITING -> Triple(stringResource(R.string.studio_status_waiting),
            DesignAmber, R.drawable.tb_info_circle)
        ConfigStatus.OFFLINE -> Triple(stringResource(R.string.studio_status_offline),
            DesignMuted, R.drawable.tb_info_circle)
        ConfigStatus.SYNCED -> Triple(stringResource(R.string.studio_status_enabled_synced_short),
            DesignGreen, R.drawable.tb_check)
        ConfigStatus.OUT_OF_SCOPE -> Triple(stringResource(R.string.studio_status_scope_required),
            DesignAmber, R.drawable.tb_info_circle)
        ConfigStatus.SYNC_FAILED -> Triple(
            stringResource(R.string.studio_status_sync_failed, syncError.orEmpty()),
            DesignRed, R.drawable.tb_info_circle)
        ConfigStatus.SYNCING -> Triple(stringResource(R.string.studio_status_syncing),
            DesignAmber, R.drawable.tb_info_circle)
        ConfigStatus.NOT_SYNCED -> Triple(stringResource(R.string.studio_status_not_synced_short),
            DesignAmber, R.drawable.tb_info_circle)
        ConfigStatus.OFF_IN_SCOPE -> Triple(stringResource(R.string.studio_status_disabled_short),
            DesignMuted, R.drawable.tb_info_circle)
        ConfigStatus.OFF_NEEDS_SCOPE -> Triple(stringResource(R.string.studio_status_scope_required),
            DesignAmber, R.drawable.tb_info_circle)
    }
    Row(Modifier.fillMaxWidth().padding(top = 9.dp).heightIn(min = 30.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Icon(painterResource(statusIcon), contentDescription = null,
            tint = statusColor, modifier = Modifier.size(15.dp))
        Text(statusText, fontSize = 12.sp, fontWeight = FontWeight.Medium,
            color = statusColor, modifier = Modifier.weight(1f),
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(trailingLabel, fontSize = 11.sp, color = DesignMuted,
            maxLines = 1, softWrap = false)
    }
    update?.let {
        Row(Modifier.fillMaxWidth().padding(top = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Surface(shape = RoundedCornerShape(8.dp), color = DesignTag) {
                Text(stringResource(R.string.studio_update_available, it.entry.version),
                    Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                    style = MaterialTheme.typography.labelSmall, color = DesignAccent)
            }
            Spacer(Modifier.weight(1f))
            FilledTonalButton(enabled = !model.busy, modifier = Modifier.height(40.dp),
                shape = RoundedCornerShape(24.dp),
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = DesignTonal, contentColor = MaterialTheme.colorScheme.onPrimaryContainer),
                onClick = { model.updateConfig(item) }) {
                IconLabel(R.drawable.tb_download, stringResource(R.string.studio_update))
            }
        }
    }
    HorizontalDivider(color = DesignLine, modifier = Modifier.padding(top = 6.dp))
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        val footPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
        // Edit rules lives here in every state (the More menu no longer
        // duplicates it or Disable, which the switch already covers).
        TextButton(enabled = !model.busy, contentPadding = footPadding,
            modifier = Modifier.height(44.dp).offset(x = (-8).dp),
            onClick = { model.edit(item) }) {
            Icon(painterResource(R.drawable.tb_pencil), contentDescription = null,
                tint = DesignAccent, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.studio_edit_rules), fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold, color = DesignAccent,
                maxLines = 1, softWrap = false)
        }
        when {
            pending -> TextButton(onClick = model::cancelRequest, contentPadding = footPadding,
                modifier = Modifier.height(44.dp)) {
                Text(stringResource(R.string.studio_cancel_request), fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold, color = DesignAmber,
                    maxLines = 1, softWrap = false)
            }
            !inScope -> TextButton(enabled = !model.busy && model.connected,
                contentPadding = footPadding,
                modifier = Modifier.height(44.dp),
                onClick = { model.enable(item, true) }) {
                Icon(painterResource(R.drawable.tb_apps), contentDescription = null,
                    tint = DesignAmber, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.studio_request_scope), fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold, color = DesignAmber,
                    maxLines = 1, softWrap = false)
            }
            else -> targetPackage?.let { packageName ->
                TextButton(contentPadding = footPadding, modifier = Modifier.height(44.dp),
                    onClick = {
                        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", packageName, null)))
                    }) {
                    Icon(painterResource(R.drawable.tb_refresh), contentDescription = null,
                        tint = DesignAccent, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.studio_force_stop), fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold, color = DesignAccent,
                        maxLines = 1, softWrap = false)
                }
            }
        }
        Spacer(Modifier.weight(1f))
        targetPackage?.let { packageName ->
            IconButton(modifier = Modifier.size(44.dp), onClick = {
                context.packageManager.getLaunchIntentForPackage(packageName)
                    ?.let(context::startActivity)
                    ?: run { model.message = context.getString(R.string.studio_no_launch_activity) }
            }) {
                Icon(painterResource(R.drawable.tb_external_link),
                    stringResource(R.string.studio_open_app), tint = DesignMuted)
            }
        }
        menu()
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

// Rendered app icons, keyed by package + pixel size. 64 entries at
// 92px ARGB is roughly 2 MB worst case; icons repeat across Library,
// Sources and the pickers, so this avoids re-decoding on every scroll.
private val appIconCache = android.util.LruCache<String, androidx.compose.ui.graphics.ImageBitmap>(64)

@Composable
internal fun AppIcon(packageName: String) {
    val context = LocalContext.current
    // The icon is shown at 46dp. Rendering at a fixed 48px and upscaling
    // to 46dp (~150px on a 3x screen) is what made icons blurry, but full
    // physical resolution costs decode time and memory for little visible
    // gain at this size, so render at 2x the display size (92px): sharp
    // enough, roughly half the pixels of a full-density render.
    val sizePx = 92
    // Icon decoding is disk + raster work; keep it off the main thread.
    val bitmap by produceState<androidx.compose.ui.graphics.ImageBitmap?>(
        appIconCache.get("$packageName@$sizePx"), packageName, sizePx) {
        if (value == null) {
            value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    val pm = context.packageManager
                    // Ask for the highest-density variant the target app
                    // ships; getApplicationIcon may hand back a low-density
                    // drawable that stays soft even when rendered large.
                    val info = pm.getApplicationInfo(packageName, 0)
                    val drawable = if (info.icon != 0) {
                        pm.getResourcesForApplication(info).getDrawableForDensity(
                            info.icon, android.util.DisplayMetrics.DENSITY_XXXHIGH, null)
                    } else null
                    (drawable ?: pm.getApplicationIcon(packageName))
                        .toBitmap(sizePx, sizePx).asImageBitmap()
                        .also { appIconCache.put("$packageName@$sizePx", it) }
                }.getOrNull()
            }
        }
    }
    if (bitmap != null) Image(bitmap!!, contentDescription = null,
        filterQuality = androidx.compose.ui.graphics.FilterQuality.High,
        modifier = Modifier.size(46.dp).clip(RoundedCornerShape(13.dp)))
    else {
        // Target app is not installed (or has no icon): show a custom
        // Android mark instead of leaving a blank gap in the card.
        val colors = MaterialTheme.colorScheme
        Box(Modifier.size(46.dp).background(DesignSurface2, RoundedCornerShape(13.dp)),
            contentAlignment = Alignment.Center) {
            Icon(painterResource(R.drawable.tb_brand_android), contentDescription = null,
                tint = DesignAccent, modifier = Modifier.size(24.dp))
        }
    }
}
