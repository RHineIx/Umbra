package com.umbra.hooks.ui

import android.app.Activity
import android.content.Context
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.TextUnit
import androidx.core.view.WindowCompat

enum class ThemeMode { SYSTEM, LIGHT, DARK }

/** Persisted appearance choices (theme mode + floating tab position). */
object ThemePrefs {
    private const val FILE = "umbra_ui"
    private const val KEY_MODE = "theme_mode"
    private const val KEY_TAB_FRACTION = "theme_tab_fraction"
    private const val KEY_DYNAMIC_COLOR = "dynamic_color"

    fun mode(context: Context): ThemeMode =
        runCatching {
            ThemeMode.valueOf(
                context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
                    .getString(KEY_MODE, ThemeMode.SYSTEM.name) ?: ThemeMode.SYSTEM.name,
            )
        }.getOrDefault(ThemeMode.SYSTEM)

    fun saveMode(context: Context, mode: ThemeMode) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putString(KEY_MODE, mode.name).apply()
    }

    /** Wallpaper dynamic color; off (the default) uses Umbra's identity. */
    fun dynamicColor(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getBoolean(KEY_DYNAMIC_COLOR, false)

    fun saveDynamicColor(context: Context, enabled: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_DYNAMIC_COLOR, enabled).apply()
    }

    /** Floating tab vertical position as a fraction of the screen height. */
    fun tabFraction(context: Context): Float =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getFloat(KEY_TAB_FRACTION, 0.24f)

    fun saveTabFraction(context: Context, fraction: Float) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putFloat(KEY_TAB_FRACTION, fraction).apply()
    }
}

/** True when the resolved theme is dark, whatever the mode/system says. */
val LocalUmbraDark = compositionLocalOf { true }

// The original screen used platform TextViews: natural font metrics and font padding,
// rather than Compose's larger explicit Material line-height boxes.
private fun TextStyle.legacyMetrics() = copy(
    lineHeight = TextUnit.Unspecified,
    platformStyle = PlatformTextStyle(includeFontPadding = true),
)

private val UmbraTypography = Typography().let {
    it.copy(
        displaySmall = it.displaySmall.legacyMetrics(),
        titleLarge = it.titleLarge.legacyMetrics(),
        titleMedium = it.titleMedium.legacyMetrics(),
        bodyMedium = it.bodyMedium.legacyMetrics(),
        bodySmall = it.bodySmall.legacyMetrics(),
    )
}

// One identity for the whole app, from Rhine's Custom hooks design:
// near-black blue-grey surfaces with a periwinkle accent in the dark,
// the same hues derived onto light surfaces for the light theme.
private val UmbraDarkScheme = darkColorScheme(
    primary = Color(0xFFBDCDF9), onPrimary = Color(0xFF243556),
    primaryContainer = Color(0xFF303B53), onPrimaryContainer = Color(0xFFD6E2FF),
    secondary = Color(0xFFBDCDF9), onSecondary = Color(0xFF243556),
    secondaryContainer = Color(0xFF29344A), onSecondaryContainer = Color(0xFFD6E2FF),
    tertiary = Color(0xFFA9D9BA), onTertiary = Color(0xFF243556),
    background = Color(0xFF101114), onBackground = Color(0xFFE8E9F1),
    surface = Color(0xFF101114), onSurface = Color(0xFFE8E9F1),
    surfaceVariant = Color(0xFF20232B), onSurfaceVariant = Color(0xFFA0A4B2),
    surfaceContainerLowest = Color(0xFF101114), surfaceContainerLow = Color(0xFF181A1F),
    surfaceContainer = Color(0xFF181A1F), surfaceContainerHigh = Color(0xFF20232B),
    surfaceContainerHighest = Color(0xFF262A33),
    outline = Color(0xFF30343E), outlineVariant = Color(0xFF30343E),
    error = Color(0xFFF2B8B5), onError = Color(0xFF3A1D1B),
    errorContainer = Color(0xFF4A2A28), onErrorContainer = Color(0xFFF2B8B5),
    inverseSurface = Color(0xFF20232B), inverseOnSurface = Color(0xFFE8E9F1),
    inversePrimary = Color(0xFFBDCDF9),
)

private val UmbraLightScheme = lightColorScheme(
    primary = Color(0xFF3D5490), onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDCE5FA), onPrimaryContainer = Color(0xFF243556),
    secondary = Color(0xFF3D5490), onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE3E9F7), onSecondaryContainer = Color(0xFF2C3A5C),
    tertiary = Color(0xFF2E7D4F), onTertiary = Color(0xFFFFFFFF),
    background = Color(0xFFF3F4F8), onBackground = Color(0xFF191B22),
    surface = Color(0xFFF3F4F8), onSurface = Color(0xFF191B22),
    surfaceVariant = Color(0xFFE7EAF1), onSurfaceVariant = Color(0xFF5B6070),
    surfaceContainerLowest = Color(0xFFFFFFFF), surfaceContainerLow = Color(0xFFFFFFFF),
    surfaceContainer = Color(0xFFF8F9FC), surfaceContainerHigh = Color(0xFFE7EAF1),
    surfaceContainerHighest = Color(0xFFDFE3ED),
    outline = Color(0xFFB9BECB), outlineVariant = Color(0xFFD5D8E2),
    error = Color(0xFFB3261E), onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFF9DEDC), onErrorContainer = Color(0xFF7A1A15),
    inverseSurface = Color(0xFF20232B), inverseOnSurface = Color(0xFFE8E9F1),
    inversePrimary = Color(0xFFBDCDF9),
)

@Composable
fun UmbraTheme(mode: ThemeMode = ThemeMode.SYSTEM, dynamicColor: Boolean = false,
    content: @Composable () -> Unit) {
    val dark = when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    // Keep the system bars readable when the mode overrides the system.
    val view = LocalView.current
    val context = LocalContext.current
    SideEffect {
        (context as? Activity)?.window?.let { window ->
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
    }
    // Dynamic color follows the wallpaper (Android 12+); with it off the
    // app keeps its own identity schemes above, in both light and dark.
    val scheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> UmbraDarkScheme
        else -> UmbraLightScheme
    }
    // The UI is English-only by design: force LTR so an Arabic (or any
    // RTL) system locale cannot mirror the layout, tabs, floating theme
    // tab or slide animations. Dialogs and menus inherit this from here.
    CompositionLocalProvider(
        LocalUmbraDark provides dark,
        LocalLayoutDirection provides LayoutDirection.Ltr,
    ) {
        MaterialTheme(
            colorScheme = scheme,
            typography = UmbraTypography,
            content = content,
        )
    }
}
