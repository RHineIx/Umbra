package com.umbra.hooks.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.AbsoluteRoundedCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.umbra.hooks.R
import kotlin.math.roundToInt

/**
 * Floating theme tab on the screen edge (after UmbraProxy's toolbar,
 * slimmed down): drag it vertically, tap to open the System/Light/Dark
 * panel. The position and the choice both persist; the tab rests
 * semi-transparent so it stays out of the content's way, and tapping
 * anywhere outside the panel closes it.
 */
@Composable
fun FloatingThemeTab(mode: ThemeMode, dynamicColor: Boolean,
    onModeChange: (ThemeMode) -> Unit,
    onDynamicColorChange: (Boolean) -> Unit) {
    val context = LocalContext.current
    val density = LocalDensity.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    var dragging by remember { mutableStateOf(false) }
    var panelHeightPx by remember { mutableFloatStateOf(0f) }
    val tabAlpha by animateFloatAsState(
        if (expanded || dragging) 1f else 0.62f, tween(220), label = "Theme tab alpha")

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val heightPx = with(density) { maxHeight.toPx() }
        val safeTop = WindowInsets.safeDrawing.getTop(density).toFloat()
        val safeBottom = WindowInsets.safeDrawing.getBottom(density).toFloat()
        val edge = with(density) { 10.dp.toPx() }
        val tabHeightPx = with(density) { 54.dp.toPx() }
        val minY = safeTop + edge
        val maxY = (heightPx - safeBottom - tabHeightPx - edge).coerceAtLeast(minY)
        var offsetY by rememberSaveable {
            mutableFloatStateOf(ThemePrefs.tabFraction(context) * heightPx)
        }
        val y = offsetY.coerceIn(minY, maxY)
        val panelHeight = if (panelHeightPx > 0f) panelHeightPx else with(density) { 372.dp.toPx() }
        val panelY = y.coerceAtMost(
            (heightPx - safeBottom - panelHeight - edge).coerceAtLeast(minY))

        if (expanded) {
            // Tap-outside-to-close scrim (invisible, under tab and panel).
            Box(Modifier.fillMaxSize().clickable(
                remember { MutableInteractionSource() }, indication = null,
            ) { expanded = false })
        }

        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn(tween(180)) +
                scaleIn(tween(220), initialScale = 0.88f,
                    transformOrigin = TransformOrigin(1f, 0.5f)) +
                slideInHorizontally(tween(220)) { it / 3 },
            exit = fadeOut(tween(150)) +
                scaleOut(tween(180), targetScale = 0.92f,
                    transformOrigin = TransformOrigin(1f, 0.5f)) +
                slideOutHorizontally(tween(180)) { it / 4 },
            modifier = Modifier.align(Alignment.TopEnd)
                .offset { IntOffset(0, panelY.roundToInt()) }
                .padding(end = 44.dp),
        ) {
            Surface(
                modifier = Modifier.width(248.dp)
                    .onGloballyPositioned { panelHeightPx = it.size.height.toFloat() },
                shape = RoundedCornerShape(22.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                shadowElevation = 10.dp,
            ) {
                Column(Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(start = 8.dp, top = 4.dp, bottom = 6.dp)) {
                        Icon(painterResource(R.drawable.tb_palette), contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.theme_title),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    ThemeOption(R.drawable.tb_device_desktop, R.string.theme_system,
                        mode == ThemeMode.SYSTEM) { onModeChange(ThemeMode.SYSTEM); expanded = false }
                    ThemeOption(R.drawable.tb_sun, R.string.theme_light,
                        mode == ThemeMode.LIGHT) { onModeChange(ThemeMode.LIGHT); expanded = false }
                    ThemeOption(R.drawable.tb_moon, R.string.theme_dark,
                        mode == ThemeMode.DARK) { onModeChange(ThemeMode.DARK); expanded = false }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant,
                        modifier = Modifier.padding(vertical = 4.dp))
                    Row(Modifier.fillMaxWidth()
                        .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        // The live accent: wallpaper color when dynamic is
                        // on, Umbra's identity periwinkle when it is off.
                        Box(Modifier.size(19.dp).clip(RoundedCornerShape(50))
.background(MaterialTheme.colorScheme.primary))
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.theme_dynamic_color), maxLines = 1,
                                style = MaterialTheme.typography.bodyMedium)
                            Text(stringResource(
                                if (dynamicColor) R.string.theme_dynamic_wallpaper
                                else R.string.theme_dynamic_identity), maxLines = 1,
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = dynamicColor,
                            onCheckedChange = onDynamicColorChange,
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                                checkedTrackColor = MaterialTheme.colorScheme.primary,
                                checkedBorderColor = MaterialTheme.colorScheme.primary))
                    }
                }
            }
        }

        Surface(
            onClick = { expanded = !expanded },
            modifier = Modifier.align(Alignment.TopEnd)
                .offset { IntOffset(with(density) { 8.dp.roundToPx() }, y.roundToInt()) }
                .alpha(tabAlpha)
                .pointerInput(minY, maxY) {
                    detectDragGestures(
                        onDragStart = { dragging = true },
                        onDragEnd = {
                            dragging = false
                            if (heightPx > 0f) {
                                ThemePrefs.saveTabFraction(context, offsetY.coerceIn(minY, maxY) / heightPx)
                            }
                        },
                        onDragCancel = { dragging = false },
                    ) { change, dragAmount ->
                        change.consume()
                        offsetY = (offsetY + dragAmount.y).coerceIn(minY, maxY)
                    }
                },
            shape = AbsoluteRoundedCornerShape(topLeft = 14.dp, bottomLeft = 14.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ) {
            Box(Modifier.size(width = 44.dp, height = 54.dp).padding(end = 8.dp),
                contentAlignment = Alignment.Center) {
                Icon(painterResource(R.drawable.tb_palette),
                    contentDescription = stringResource(R.string.theme_title),
                    modifier = Modifier.size(20.dp))
            }
        }
    }
}

@Composable
private fun ThemeOption(icon: Int, label: Int, selected: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(15.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer
            else MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
            else MaterialTheme.colorScheme.onSurface,
    ) {
        Row(Modifier.fillMaxWidth().height(46.dp).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(painterResource(icon), contentDescription = null,
                modifier = Modifier.size(19.dp),
                tint = if (selected) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant)
            Text(stringResource(label), modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
            if (selected) Icon(painterResource(R.drawable.tb_check),
                contentDescription = null, modifier = Modifier.size(17.dp),
                tint = MaterialTheme.colorScheme.primary)
        }
    }
}
