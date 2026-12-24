package com.umbra.hooks

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import com.umbra.hooks.studio.HookStudio
import com.umbra.hooks.studio.StudioLibrary
import com.umbra.hooks.ui.MainViewModel
import com.umbra.hooks.ui.ScopePackages
import com.umbra.hooks.ui.ScopeStatus
import com.umbra.hooks.ui.UmbraScreen
import com.umbra.hooks.ui.UmbraSnackbarHost
import com.umbra.hooks.ui.snackbarDuration
import com.umbra.hooks.ui.FloatingThemeTab
import com.umbra.hooks.ui.ThemeMode
import com.umbra.hooks.ui.ThemePrefs
import com.umbra.hooks.ui.UmbraTheme
import com.umbra.hooks.utils.Constants
import com.umbra.hooks.utils.PrefsManager
import com.umbra.hooks.utils.SpacebarIcon
import com.umbra.hooks.utils.SpacebarSettings
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import java.lang.ref.WeakReference

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()
    private val studio: StudioLibrary by viewModels()
    // Transient messages render as the Umbra snackbar (swipe/tap to
    // dismiss) instead of platform toasts.
    private var message by mutableStateOf<String?>(null)
    private var installedVersion = "Unknown"

    companion object {
        @Volatile
        var xposedService: XposedService? = null
            private set
        private var isListenerRegistered = false
        private var activityRef = WeakReference<MainActivity>(null)
        private val serviceListener = object : XposedServiceHelper.OnServiceListener {
            override fun onServiceBind(service: XposedService) {
                xposedService = service
                activityRef.get()?.let { activity ->
                    activity.runOnUiThread { activity.updateFramework(service) }
                }
            }
            override fun onServiceDied(service: XposedService) {
                // A stale death callback must not clear a newer binding.
                if (xposedService !== service) return
                xposedService = null
                activityRef.get()?.let { activity ->
                    activity.runOnUiThread { activity.updateFramework(null) }
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        connectService()
        installedVersion = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "Unknown"
        setContent {
            val state = viewModel.uiState.collectAsStateWithLifecycle().value
            var themeMode by remember { mutableStateOf(ThemePrefs.mode(this@MainActivity)) }
            var dynamicColor by remember {
                mutableStateOf(ThemePrefs.dynamicColor(this@MainActivity)) }
            UmbraTheme(themeMode, dynamicColor) {
                var showStudio by rememberSaveable { mutableStateOf(false) }
                val snack = remember { SnackbarHostState() }
                LaunchedEffect(message) {
                    val msg = message ?: return@LaunchedEffect
                    snack.currentSnackbarData?.dismiss()
                    snack.showSnackbar(msg, duration = snackbarDuration(msg))
                    message = null
                }
                Box(Modifier.fillMaxSize()) {
                    UmbraScreen(
                        onStudioClick = { showStudio = true },
                        onMessage = { message = it },
                        state = state,
                        version = installedVersion,
                        onUpdateClick = { update ->
                            // Same dialog + install flow as scoped apps:
                            // progress inside the dialog, PackageInstaller.
                            runCatching {
                                var dialog: android.app.Dialog? = null
                                dialog = com.umbra.hooks.update.UpdateDialog.show(
                                    this@MainActivity, installedVersion, update) {
                                    dialog?.dismiss()
                                    val token = com.umbra.hooks.update.UpdateClaims.selfGrant(update)
                                    startActivity(Intent(
                                        this@MainActivity,
                                        com.umbra.hooks.update.UpdateInstallActivity::class.java)
                                        .putExtra(com.umbra.hooks.update.UpdateInstallActivity.EXTRA_TAG, update.tag)
                                        .putExtra(com.umbra.hooks.update.UpdateInstallActivity.EXTRA_TOKEN, token))
                                }
                            }.onFailure {
                                runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(update.url))) }
                            }
                        },
                        onLogsChanged = viewModel::toggleLogs,
                        onHideIconChanged = ::toggleLauncherIcon,
                        onDeveloperClick = {
                            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://t.me/RHineIx"))) }
                                .onFailure { toast(R.string.toast_link_unavailable) }
                        },
                        readClipboardSettings = {
                            val service = xposedService
                            if (service == null || !canEditGboard()) {
                                null
                            } else {
                                PrefsManager.getInt(service, Constants.KEY_GBOARD_CLIPBOARD_LIMIT, Constants.DEFAULT_GBOARD_CLIPBOARD_LIMIT) to
                                    PrefsManager.getInt(service, Constants.KEY_GBOARD_CLIPBOARD_RETENTION_DAYS, Constants.DEFAULT_GBOARD_CLIPBOARD_RETENTION_DAYS)
                            }
                        },
                        saveClipboardSettings = { limit, days ->
                            canEditGboard() && handleGboardSettingsSaved(PrefsManager.putGboardClipboardSettings(xposedService, limit, days))
                        },
                        readSpacebarSettings = {
                            val service = xposedService
                            if (service == null || !canEditGboard()) {
                                null
                            } else {
                                SpacebarSettings(
                                    enabled = PrefsManager.getInt(service, Constants.KEY_GBOARD_SPACEBAR_ENABLED, 0) == 1,
                                    icon = SpacebarIcon.fromId(PrefsManager.getInt(service, Constants.KEY_GBOARD_SPACEBAR_ICON, SpacebarIcon.GOOGLE.id)),
                                    customImage = PrefsManager.getString(service, Constants.KEY_GBOARD_SPACEBAR_CUSTOM_IMAGE),
                                    customTint = PrefsManager.getInt(service, Constants.KEY_GBOARD_SPACEBAR_CUSTOM_TINT, 0) == 1,
                                )
                            }
                        },
                        saveSpacebarSettings = { settings ->
                            canEditGboard() && handleGboardSettingsSaved(PrefsManager.putGboardSpacebarSettings(xposedService, settings))
                        },
                    )
                    AnimatedVisibility(
                        visible = showStudio,
                        enter = slideInHorizontally(tween(340, easing = FastOutSlowInEasing)) { it } + fadeIn(tween(120)),
                        exit = slideOutHorizontally(tween(300, easing = FastOutSlowInEasing)) { it } + fadeOut(tween(120)),
                        label = "Custom hooks entrance",
                    ) {
                        HookStudio(studio) { showStudio = false }
                    }
                    UmbraSnackbarHost(snack, Modifier.align(Alignment.BottomCenter))
                    FloatingThemeTab(themeMode, dynamicColor,
                        onModeChange = { mode ->
                            themeMode = mode
                            ThemePrefs.saveMode(this@MainActivity, mode)
                        },
                        onDynamicColorChange = { enabled ->
                            dynamicColor = enabled
                            ThemePrefs.saveDynamicColor(this@MainActivity, enabled)
                        })
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        connectService()
        viewModel.checkForUpdate(applicationContext)
    }

    private fun connectService() {
        activityRef = WeakReference(this)
        if (!isListenerRegistered) {
            runCatching {
                XposedServiceHelper.registerListener(serviceListener)
                isListenerRegistered = true
            }
        }
        viewModel.checkLauncherIconState(this)
        updateFramework(xposedService)
    }

    private fun updateFramework(service: XposedService?) {
        viewModel.updateServiceStatus(service)
        studio.connect(service)
    }

    override fun onDestroy() {
        if (activityRef.get() === this) activityRef.clear()
        super.onDestroy()
    }

    private fun toggleLauncherIcon(hide: Boolean) {
        runCatching {
            packageManager.setComponentEnabledSetting(
                ComponentName(this, "$packageName.MainActivityAlias"),
                if (hide) PackageManager.COMPONENT_ENABLED_STATE_DISABLED else PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP
            )
            viewModel.updateIconState(hide)
            if (hide) toast(R.string.toast_icon_hidden)
        }.onFailure { toast(R.string.toast_settings_failed) }
    }

    private fun canEditGboard(): Boolean =
        viewModel.uiState.value.scopeStatus(ScopePackages.GBOARD) == ScopeStatus.SCOPED &&
            xposedService != null

    private fun handleGboardSettingsSaved(saved: Boolean): Boolean {
        if (saved) {
            toast(R.string.toast_gboard_saved_force_stop)
            runCatching {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", "com.google.android.inputmethod.latin", null)))
            }.onFailure { toast(R.string.toast_gboard_settings_unavailable) }
        } else toast(R.string.toast_settings_failed)
        return saved
    }

    private fun toast(message: Int) { this.message = getString(message) }
}
