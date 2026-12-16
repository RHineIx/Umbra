package com.umbra.hooks.ui

import android.animation.ArgbEvaluator
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.zIndex
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.abs
import kotlin.math.roundToInt
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.umbra.hooks.R
import com.umbra.hooks.utils.SpacebarIcon
import com.umbra.hooks.utils.SpacebarSettings
import com.umbra.hooks.update.AppUpdate

@Composable
fun UmbraScreen(
    state: MainViewModel.UiState,
    version: String,
    onLogsChanged: (Boolean) -> Unit,
    onHideIconChanged: (Boolean) -> Unit,
    onDeveloperClick: () -> Unit,
    readClipboardSettings: () -> Pair<Int, Int>?,
    saveClipboardSettings: (Int, Int) -> Boolean,
    readSpacebarSettings: () -> SpacebarSettings? = { null },
    saveSpacebarSettings: (SpacebarSettings) -> Boolean = { false },
    onUpdateClick: (AppUpdate) -> Unit = {},
    onStudioClick: () -> Unit = {},
    onClearCache: (String) -> Unit = {},
    onClearAllCaches: () -> Unit = {},
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    var lastAutoExpandedTag by rememberSaveable { mutableStateOf<String?>(null) }
    val update = state.availableUpdate
    LaunchedEffect(update?.tag) {
        if (update != null && lastAutoExpandedTag != update.tag) {
            lastAutoExpandedTag = update.tag
            expanded = true
        }
    }
    var gboardExpanded by rememberSaveable { mutableStateOf(false) }
    var playExpanded by rememberSaveable { mutableStateOf(false) }
    var otherHooksExpanded by rememberSaveable { mutableStateOf(false) }
    var editing by rememberSaveable { mutableStateOf(false) }
    var initialLimit by rememberSaveable { mutableIntStateOf(10) }
    var initialDays by rememberSaveable { mutableIntStateOf(3) }
    var editingSpacebar by rememberSaveable { mutableStateOf(false) }
    // Package awaiting cache-clear confirmation; "" means clear-all.
    var clearCacheTarget by rememberSaveable { mutableStateOf<String?>(null) }
    var initialSpacebarEnabled by rememberSaveable { mutableStateOf(false) }
    var initialSpacebarIcon by rememberSaveable { mutableIntStateOf(SpacebarIcon.GOOGLE.id) }
    var initialSpacebarCustomImage by rememberSaveable { mutableStateOf<String?>(null) }
    var initialSpacebarCustomTint by rememberSaveable { mutableStateOf(false) }
    val gboardScope = state.scopeStatus(ScopePackages.GBOARD)
    val playScope = state.scopeStatus(ScopePackages.GOOGLE_PLAY)
    val gboardEnabled = gboardScope == ScopeStatus.SCOPED
    // Keep drafts and the document picker alive during a transient resume check.
    // Close editors only when the refreshed scope is known to be unavailable.
    LaunchedEffect(gboardScope) {
        if (!gboardEnabled && gboardScope != ScopeStatus.CHECKING) {
            editing = false
            editingSpacebar = false
        }
    }
    val expansion = remember { Animatable(if (expanded) 1f else 0f) }
    LaunchedEffect(expanded) {
        val target = if (expanded) 1f else 0f
        // Match the original cancellable ValueAnimator, including reversal mid-flight.
        val duration = (400 * abs(target - expansion.value)).toInt().coerceAtLeast(50)
        expansion.animateTo(target, tween(duration, easing = CubicBezierEasing(.3f, 0f, .1f, 1f)))
    }
    val homeScrollState = rememberScrollState()
    val progress = remember(expansion) { { expansion.value } }
    // Reading expansion.value here would recompose the whole screen on
    // every animation frame. The reveal itself reads progress() in the
    // layout/layer phases; composition only needs the boolean edge so
    // the settings card stays composed while it collapses.
    val revealing by remember(expansion) { derivedStateOf { expansion.value > 0f } }
    if (editingSpacebar) {
        SpacebarSettingsScreen(
            initial = SpacebarSettings(initialSpacebarEnabled, SpacebarIcon.fromId(initialSpacebarIcon),
                initialSpacebarCustomImage, initialSpacebarCustomTint),
            onDismiss = { editingSpacebar = false },
            onSave = { if (saveSpacebarSettings(it)) editingSpacebar = false },
            canSave = gboardEnabled,
        )
        return
    }
    Surface(color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier.fillMaxSize().clearFocusOnBackground().safeDrawingPadding().verticalScroll(homeScrollState).padding(24.dp)
        ) {
            Column(Modifier.padding(vertical = 24.dp)) {
                val appName = stringResource(R.string.app_name)
                val titleAccent = MaterialTheme.colorScheme.primary
                Text(
                    buildAnnotatedString {
                        withStyle(SpanStyle(color = titleAccent)) {
                            append(appName.take(1))
                        }
                        append(appName.drop(1))
                    },
                    style = MaterialTheme.typography.displaySmall,
                    fontWeight = FontWeight.Black,
                )
                Text(stringResource(R.string.title_lsposed_module), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            StatusCard(state, version, expanded, progress, { expanded = !expanded }, onDeveloperClick, onUpdateClick)
            if (expanded || revealing) {
                RevealHeight(progress, slideFromBehind = true,
                    modifier = Modifier.testTag("module_settings").graphicsLayer { alpha = .3f + .7f * progress() }) {
                    Card(
                        modifier = Modifier.padding(top = 8.dp),
                        shape = RoundedCornerShape(20.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceColorAtElevation(2.dp)),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        elevation = CardDefaults.cardElevation(2.dp)
                    ) {
                        SettingRow(R.string.title_lsp_logs, if (state.logSaveFailed) R.string.logs_save_failed else R.string.desc_enable_logs, state.logsEnabled,
                            state.isServiceActive && !state.savingLogs, onLogsChanged)
                        HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .5f))
                        SettingRow(R.string.title_hide_icon, R.string.desc_hide_icon, state.isIconHidden,
                            true, onHideIconChanged)
                        HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .5f))
                        Row(
                            Modifier.fillMaxWidth()
                                .clickable(enabled = state.isServiceActive, role = Role.Button) { clearCacheTarget = "" }
                                .padding(horizontal = 24.dp, vertical = 16.dp)
                                .alpha(if (state.isServiceActive) 1f else .45f),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                                Text(stringResource(R.string.clear_all_caches), style = MaterialTheme.typography.titleMedium)
                                Text(stringResource(R.string.clear_all_caches_summary), Modifier.padding(top = 2.dp),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Icon(painterResource(R.drawable.tb_trash), contentDescription = null,
                                modifier = Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            ExpandableHookCard(
                title = R.string.title_gboard,
                description = gboardScope.description(R.string.gboard_card_description),
                expanded = gboardExpanded,
                onToggle = { gboardExpanded = !gboardExpanded },
                tag = "gboard",
            ) {
                GboardActionRow(R.drawable.ic_clipboard, R.string.gboard_clipboard_title,
                    R.string.desc_gboard_features, gboardEnabled) {
                    readClipboardSettings()?.let { (limit, days) ->
                        initialLimit = limit
                        initialDays = days
                        editing = true
                    }
                }
                GboardActionRow(R.drawable.tb_trash, R.string.clear_cache,
                    R.string.clear_cache_summary, state.isServiceActive) {
                    clearCacheTarget = ScopePackages.GBOARD
                }
                GboardActionRow(R.drawable.ic_spacebar, R.string.spacebar_icon_title,
                    R.string.gboard_spacebar_summary, gboardEnabled) {
                    readSpacebarSettings()?.let { settings ->
                        initialSpacebarEnabled = settings.enabled
                        initialSpacebarIcon = settings.icon.id
                        initialSpacebarCustomImage = settings.customImage
                        initialSpacebarCustomTint = settings.customTint
                        editingSpacebar = true
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            ExpandableHookCard(
                title = R.string.billing_title,
                description = playScope.description(R.string.billing_summary),
                expanded = playExpanded,
                onToggle = { playExpanded = !playExpanded },
                tag = "google_play",
            ) {
                GooglePlaySettingsContent(playScope)
                GboardActionRow(R.drawable.tb_trash, R.string.clear_cache,
                    R.string.clear_cache_summary, state.isServiceActive) {
                    clearCacheTarget = ScopePackages.GOOGLE_PLAY
                }
            }
            Spacer(Modifier.height(16.dp))
            Surface(onClick = onStudioClick, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(stringResource(R.string.studio_custom_hooks), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                        Text(stringResource(R.string.studio_custom_hooks_summary), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Icon(painterResource(R.drawable.ic_chevron_right), null, Modifier.size(20.dp))
                }
            }
            Spacer(Modifier.height(16.dp))
            ExpandableHookCard(
                title = R.string.other_hooks_title,
                description = R.string.other_hooks_description,
                expanded = otherHooksExpanded,
                onToggle = { otherHooksExpanded = !otherHooksExpanded },
                tag = "other_hooks",
            ) {
                val otherHooks = HookRegistry.getOtherHooks()
                Column(
                    Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    otherHooks.forEach { hook ->
                        OtherHookRow(hook, state.scopeStatus(hook.packageName), state.isServiceActive) {
                            clearCacheTarget = hook.packageName
                        }
                    }
                }
            }
        }
    }
    clearCacheTarget?.let { target ->
        val appName = when (target) {
            ScopePackages.GBOARD -> stringResource(R.string.title_gboard)
            ScopePackages.GOOGLE_PLAY -> stringResource(R.string.billing_title)
            ScopePackages.PYDROID -> stringResource(R.string.title_pydroid)
            ScopePackages.GRAFIKA -> stringResource(R.string.title_grafika)
            ScopePackages.SHOWLY -> stringResource(R.string.title_showly)
            else -> target
        }
        AlertDialog(
            onDismissRequest = { clearCacheTarget = null },
            title = { Text(stringResource(
                if (target.isEmpty()) R.string.clear_all_caches_confirm_title
                else R.string.clear_cache_confirm_title)) },
            text = { Text(stringResource(
                if (target.isEmpty()) R.string.clear_all_caches_confirm_body
                else R.string.clear_cache_confirm_body, appName)) },
            confirmButton = {
                TextButton(onClick = {
                    clearCacheTarget = null
                    if (target.isEmpty()) onClearAllCaches() else onClearCache(target)
                }) { Text(stringResource(R.string.clear_cache)) }
            },
            dismissButton = {
                TextButton(onClick = { clearCacheTarget = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
    if (editing) {
        ClipboardSettingsSheet(initialLimit, initialDays, { editing = false }, canSave = gboardEnabled) { limit, days ->
            if (saveClipboardSettings(limit, days)) editing = false
        }
    }
}

@Composable
private fun StatusCard(
    state: MainViewModel.UiState,
    version: String,
    expanded: Boolean,
    progress: () -> Float,
    onClick: () -> Unit,
    onDeveloperClick: () -> Unit,
    onUpdateClick: (AppUpdate) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val activeFraction by animateFloatAsState(
        if (state.isServiceActive) 1f else 0f,
        tween(250, easing = Easing { ((cos((it + 1f) * PI) / 2.0) + .5).toFloat() }),
        label = "status activation",
    )
    val evaluator = remember { ArgbEvaluator() }
    val darkTheme = isSystemInDarkTheme()
    // Soften only the light status containers using the current Material You palette.
    val inactiveContainer = if (darkTheme) colors.errorContainer else lerp(colors.errorContainer, colors.surface, .60f)
    val activeContainer = if (darkTheme) colors.primaryContainer else lerp(colors.primaryContainer, colors.surface, .60f)
    val background = Color(evaluator.evaluate(activeFraction, inactiveContainer.toArgb(), activeContainer.toArgb()) as Int)
    val foreground = Color(evaluator.evaluate(activeFraction, colors.onErrorContainer.toArgb(), colors.onPrimaryContainer.toArgb()) as Int)
    val expansionLabel = stringResource(if (expanded) R.string.status_expanded else R.string.status_collapsed)
    // Same edge-only read as the settings reveal: progress() itself is
    // consumed by RevealHeight in the layout phase.
    val detailsRevealing by remember(progress) { derivedStateOf { progress() > 0f } }
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().zIndex(1f).testTag("module_status").semantics { stateDescription = expansionLabel },
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = background, contentColor = foreground),
        elevation = CardDefaults.cardElevation(4.dp),
    ) {
        Box(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(24.dp)) {
                Text(stringResource(if (state.isServiceActive) R.string.title_module_activated else R.string.title_module_inactive),
                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                Text(
                    if (state.isServiceActive) stringResource(R.string.desc_module_running_format,
                        state.frameworkName ?: stringResource(R.string.unknown_value),
                        state.frameworkVersion ?: stringResource(R.string.unknown_value),
                        state.frameworkVersionCode?.takeIf { it > 0 }?.toString()
                            ?: stringResource(R.string.unknown_value))
                    else stringResource(R.string.desc_module_enable_reboot),
                    style = MaterialTheme.typography.bodyMedium
                )
                if (expanded || detailsRevealing) {
                    RevealHeight(progress, modifier = Modifier.testTag("module_details")) {
                        Column(Modifier.padding(top = 16.dp).alpha(.9f)) {
                            Text(stringResource(R.string.developer_info),
                                modifier = Modifier.clickable(role = Role.Button, onClick = onDeveloperClick),
                                style = MaterialTheme.typography.bodySmall)
                            val update = state.availableUpdate
                            if (update == null) {
                                Text(stringResource(R.string.app_version_format, version), Modifier.padding(top = 4.dp),
                                    style = MaterialTheme.typography.bodySmall)
                            } else {
                                // Keep the original details layout and use its existing
                                // reveal animation. Wrap gracefully on narrow screens.
                                val updateColor = if (background.luminance() > .35f)
                                    Color(0xFF166534) else Color(0xFF86EFAC)
                                FlowRow(
                                    modifier = Modifier.padding(top = 4.dp).testTag("update_version"),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    verticalArrangement = Arrangement.Center,
                                ) {
                                    Text(stringResource(R.string.app_version_format, version),
                                        style = MaterialTheme.typography.bodySmall)
                                    Row(
                                        modifier = Modifier.clickable(role = Role.Button) { onUpdateClick(update) },
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Text("→", style = MaterialTheme.typography.bodySmall)
                                        Text(stringResource(R.string.update_available, update.tag),
                                            color = updateColor,
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight = FontWeight.Medium)
                                        Icon(
                                            painter = painterResource(R.drawable.ic_update_link),
                                            contentDescription = null,
                                            tint = updateColor,
                                            modifier = Modifier.size(14.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            // A decorative watermark must not impose its 100dp height on the card.
            // Otherwise the first part of the details reveal is swallowed by that minimum.
            Box(Modifier.matchParentSize()) {
                Box(Modifier.align(Alignment.BottomEnd).offset(x = 24.dp, y = 24.dp)
                    .wrapContentSize(Alignment.BottomEnd, unbounded = true)) {
                    StatusWatermark(state.isServiceActive, foreground,
                        Modifier.requiredSize(100.dp).testTag("status_watermark").alpha(if (darkTheme) .6f else .35f))
                }
            }
        }
    }
}

/** One measured height and one shared progress value, as in the original View animator.
 * Details reveal without fading; settings slide out from behind the higher status card.
 */
@Composable
private fun RevealHeight(
    fraction: () -> Float,
    modifier: Modifier = Modifier,
    slideFromBehind: Boolean = false,
    content: @Composable () -> Unit,
) {
    Layout(
        content = { Box { content() } },
        modifier = if (slideFromBehind) modifier else modifier.clipToBounds(),
    ) { measurables, constraints ->
        val child = measurables.single().measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity))
        val progress = fraction().coerceIn(0f, 1f)
        val revealed = (child.height * progress).roundToInt()
        layout(child.width, constraints.constrainHeight(revealed)) {
            val offset = if (slideFromBehind) -(child.height * (1f - progress)).roundToInt() else 0
            child.placeRelative(0, offset)
        }
    }
}

/** Draw and morph the original cross/check paths without embedding a View. */
@Composable
private fun StatusWatermark(active: Boolean, color: Color, modifier: Modifier) {
    val fraction by animateFloatAsState(if (active) 1f else 0f, tween(400), label = "status symbol")
    Canvas(modifier) {
        val scale = size.minDimension / 100f
        drawCircle(color, radius = 42f * scale, center = Offset(50f * scale, 50f * scale), style = Stroke(8f * scale))
        val off = listOf(Offset(35f,35f), Offset(65f,65f), Offset(50f,50f), Offset(65f,35f), Offset(35f,65f))
        val on = listOf(Offset(28f,52f), Offset(43f,65f), Offset(43f,65f), Offset(72f,34f), Offset(43f,65f))
        val path = Path()
        off.zip(on).forEachIndexed { index, (a, b) ->
            val p = (a + (b - a) * fraction) * scale
            if (index == 0) path.moveTo(p.x,p.y) else path.lineTo(p.x,p.y)
        }
        drawPath(path, color, style = Stroke(8f * scale, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
private fun SettingRow(title: Int, description: Int, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = 24.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(description), Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun ExpandableHookCard(
    title: Int,
    description: Int,
    expanded: Boolean,
    onToggle: () -> Unit,
    tag: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val rotation by animateFloatAsState(
        targetValue = if (expanded) 90f else 0f,
        animationSpec = tween(220),
        label = "hook chevron",
    )
    val expansionLabel = stringResource(if (expanded) R.string.status_expanded else R.string.status_collapsed)
    Card(
        modifier = Modifier.fillMaxWidth().testTag("hook_" + tag),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = colors.surfaceContainerLow),
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Surface(
            onClick = onToggle,
            modifier = Modifier.fillMaxWidth().testTag("hook_" + tag + "_header")
                .semantics { stateDescription = expansionLabel },
            color = Color.Transparent,
        ) {
            Row(
                Modifier.fillMaxWidth().padding(20.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(title), style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold)
                    Text(stringResource(description), style = MaterialTheme.typography.bodySmall,
                        color = scopeDescriptionColor(description))
                }
                Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null,
                    modifier = Modifier.size(20.dp).graphicsLayer { rotationZ = rotation },
                    tint = colors.onSurfaceVariant)
            }
        }
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(animationSpec = tween(260)) + fadeIn(animationSpec = tween(180)),
            exit = shrinkVertically(animationSpec = tween(220)) + fadeOut(animationSpec = tween(140)),
        ) {
            Column(
                Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                content = content,
            )
        }
    }
}

@Composable
private fun OtherHookRow(hook: HookItem, scope: ScopeStatus, canClearCache: Boolean, onClearCache: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = colors.surfaceContainerHigh,
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(hook.titleResId), style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold)
            val description = scope.description(hook.descriptionResId)
            Text(stringResource(description), style = MaterialTheme.typography.bodySmall,
                color = scopeDescriptionColor(description))
            TextButton(onClick = onClearCache, enabled = canClearCache,
                contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp)) {
                Icon(painterResource(R.drawable.tb_trash), contentDescription = null,
                    modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.clear_cache))
            }
        }
    }
}

@Composable
private fun GboardActionRow(icon: Int, title: Int, description: Int, enabled: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(onClick = onClick, enabled = enabled, shape = RoundedCornerShape(16.dp), color = colors.surfaceContainerHigh) {
        Row(Modifier.fillMaxWidth().alpha(if (enabled) 1f else .45f).padding(14.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(22.dp), tint = colors.primary)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(stringResource(title), style = MaterialTheme.typography.titleSmall)
                Text(stringResource(description), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null,
                modifier = Modifier.size(20.dp), tint = colors.onSurfaceVariant)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ClipboardSettingsSheet(initialLimit: Int, initialDays: Int, onDismiss: () -> Unit, canSave: Boolean, onSave: (Int, Int) -> Unit) {
    var limit by rememberSaveable { mutableStateOf(initialLimit.toString()) }
    var days by rememberSaveable { mutableStateOf(initialDays.toString()) }
    var submitted by rememberSaveable { mutableStateOf(false) }
    val invalidLimit = submitted && limit.toIntOrNull()?.let { it in 1..1000 } != true
    val invalidDays = submitted && days.toIntOrNull()?.let { it in 1..3650 } != true
    val focusManager = LocalFocusManager.current
    val save = {
        submitted = true
        val parsedLimit = limit.toIntOrNull()
        val parsedDays = days.toIntOrNull()
        if (canSave && parsedLimit != null && parsedLimit in 1..1000 && parsedDays != null && parsedDays in 1..3650) {
            focusManager.clearFocus()
            onSave(parsedLimit, parsedDays)
        }
    }
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedContainerColor = MaterialTheme.colorScheme.surfaceColorAtElevation(1.dp),
        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceColorAtElevation(1.dp),
    )
    GboardSettingsSheet(
        title = stringResource(R.string.gboard_clipboard_title),
        onDismiss = onDismiss,
        onSave = { save() },
        saveEnabled = canSave,
    ) {
        val sheetFocusManager = LocalFocusManager.current
        Text(stringResource(R.string.gboard_settings_description), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(
                value = limit,
                onValueChange = { limit = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.gboard_clipboard_limit_label)) },
                suffix = { Text(stringResource(R.string.gboard_entries_unit)) },
                shape = RoundedCornerShape(14.dp),
                colors = fieldColors,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next),
                keyboardActions = KeyboardActions(onNext = { sheetFocusManager.moveFocus(FocusDirection.Down) }),
                isError = invalidLimit,
                supportingText = { Text(stringResource(if (invalidLimit) R.string.gboard_limit_invalid else R.string.gboard_limit_range)) },
            )
            OutlinedTextField(
                value = days,
                onValueChange = { days = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.gboard_retention_days_label)) },
                suffix = { Text(stringResource(R.string.gboard_days_unit)) },
                shape = RoundedCornerShape(14.dp),
                colors = fieldColors,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { save() }),
                isError = invalidDays,
                supportingText = { Text(stringResource(if (invalidDays) R.string.gboard_days_invalid else R.string.gboard_days_range)) },
            )
        }
        GboardRestartNote()
    }
}

@Preview(showBackground = true)
@Composable
private fun InactivePreview() {
    UmbraTheme { UmbraScreen(MainViewModel.UiState(), "3.7.1", {}, {}, {}, { 10 to 3 }, { _, _ -> true }) }
}
