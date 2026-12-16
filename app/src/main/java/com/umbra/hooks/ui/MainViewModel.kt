package com.umbra.hooks.ui

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import com.umbra.hooks.update.AppUpdate
import com.umbra.hooks.update.UpdateRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.umbra.hooks.utils.Constants
import com.umbra.hooks.utils.PrefsManager
import io.github.libxposed.service.XposedService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class MainViewModel : ViewModel() {

    data class UiState(
        val isServiceActive: Boolean = false,
        val frameworkName: String? = null,
        val frameworkVersion: String? = null,
        val frameworkVersionCode: Long? = null,
        val logsEnabled: Boolean = false,
        val savingLogs: Boolean = false,
        val logSaveFailed: Boolean = false,
        val isIconHidden: Boolean = false,
        val availableUpdate: AppUpdate? = null,
        val scopePackages: Set<String>? = null,
        val isScopeChecking: Boolean = false,
    ) {
        fun scopeStatus(packageName: String): ScopeStatus =
            ScopeStatus.resolve(isServiceActive, isScopeChecking, scopePackages, packageName)
    }

    private val _uiState = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    private var xposedService: XposedService? = null
    private var logRevision = 0L
    private var scopeJob: Job? = null
    private var updateJob: Job? = null
    private var nextUpdateCheckAt = 0L

    // Called only by the module's own Activity. No polling or network work in
    // hooked processes. Throttle repeat resumes and retry failures quietly.
    fun checkForUpdate(context: Context) {
        if (updateJob?.isActive == true || SystemClock.elapsedRealtime() < nextUpdateCheckAt) return
        updateJob = viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { UpdateRepository.check(context.applicationContext) }.getOrNull() }
            nextUpdateCheckAt = SystemClock.elapsedRealtime() +
                if (result == null) 60_000L else 6 * 60 * 60 * 1000L
            if (result != null) _uiState.update { it.copy(availableUpdate = result.update) }
        }
    }


    // Read the current physical state of the launcher icon from the Android system
    fun checkLauncherIconState(context: Context) {
        val componentName = ComponentName(context, "com.umbra.hooks.MainActivityAlias")
        val isHidden = context.packageManager.getComponentEnabledSetting(componentName) == PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        _uiState.update { it.copy(isIconHidden = isHidden) }
    }

    // Force update the UI state immediately to prevent visual desync before the OS propagates the change
    fun updateIconState(isHidden: Boolean) {
        _uiState.update { it.copy(isIconHidden = isHidden) }
    }

    fun updateServiceStatus(service: XposedService?) {
        scopeJob?.cancel()
        val changed = xposedService !== service
        if (changed) logRevision++
        val revision = logRevision
        xposedService = service
        if (service == null) {
            _uiState.update {
                it.copy(isServiceActive = false, frameworkName = null, frameworkVersion = null,
                    frameworkVersionCode = null, scopePackages = null, isScopeChecking = false,
                    savingLogs = false, logsEnabled = false, logSaveFailed = false)
            }
            return
        }

        _uiState.update {
            // A resume with the same service refreshes scope in the
            // background; showing Checking again would flash over the
            // already-known membership. Only a new service or a scope we
            // have never read counts as checking.
            it.copy(isServiceActive = true,
                isScopeChecking = scopeCheckingOnConnect(changed, it.scopePackages),
                savingLogs = !changed && it.savingLogs, logSaveFailed = !changed && it.logSaveFailed,
                scopePackages = if (changed) null else it.scopePackages)
        }
        scopeJob = viewModelScope.launch {
            val snapshot = withContext(Dispatchers.IO) {
                val scope = runCatching { service.getScope().toSet() }.getOrNull()
                val framework = runCatching {
                    Triple(service.frameworkName, service.frameworkVersion, service.frameworkVersionCode)
                }.getOrNull()
                val logs = PrefsManager.getInt(service, Constants.KEY_GLOBAL_LOGS, 0) == 1
                Triple(scope, framework, logs)
            }
            if (xposedService !== service) return@launch
            _uiState.update {
                it.copy(scopePackages = snapshot.first, isScopeChecking = false,
                    frameworkName = snapshot.second?.first, frameworkVersion = snapshot.second?.second,
                    frameworkVersionCode = snapshot.second?.third, logsEnabled = if (logRevision == revision && !it.savingLogs) snapshot.third else it.logsEnabled)
            }
        }
    }

    fun toggleLogs(enabled: Boolean) {
        val service = xposedService ?: return
        if (uiState.value.savingLogs) return
        logRevision++
        _uiState.update { it.copy(savingLogs = true, logSaveFailed = false) }
        viewModelScope.launch {
            val saved = withContext(Dispatchers.IO) {
                PrefsManager.putInt(service, Constants.KEY_GLOBAL_LOGS, if (enabled) 1 else 0)
            }
            if (xposedService === service) {
                logRevision++
                _uiState.update { it.copy(savingLogs = false, logsEnabled = if (saved) enabled else it.logsEnabled,
                    logSaveFailed = !saved) }
            }
        }
    }
}

/** True only when there is no trustworthy scope to keep showing. */
internal fun scopeCheckingOnConnect(serviceChanged: Boolean, knownPackages: Set<String>?): Boolean =
    serviceChanged || knownPackages == null
