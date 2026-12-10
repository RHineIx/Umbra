package com.umbra.hooks.studio

import androidx.compose.material3.*
import androidx.compose.runtime.*
import com.umbra.hooks.ui.ScopeStatus
import com.umbra.hooks.utils.Constants
import io.github.libxposed.service.XposedService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun DarkTunnelControls(model: StudioLibrary, service: XposedService?, scopeStatus: ScopeStatus) {
    val desired = remember(model.configs) { AdRule.selection(model.configs) }
    var applied by remember(service) { mutableStateOf<Int?>(null) }
    var error by remember(service) { mutableStateOf<String?>(null) }
    var writing by remember { mutableStateOf(false) }
    val jobs = rememberCoroutineScope()
    LaunchedEffect(service, scopeStatus) {
        if (service != null) {
            try {
                applied = withContext(Dispatchers.IO) {
                    service.getRemotePreferences(Constants.PREFS_FILE).getInt(DARK_TUNNEL_SELECTION, 0)
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { applied = null; error = "Could not read framework settings." }
        }
    }
    StudioCard {
        StudioTitle("Dark Tunnel · 1.0.26")
        Caption("Selected ad rules: ${Integer.bitCount(desired)}/6. " +
            (applied?.let { "Saved to framework: ${Integer.bitCount(it)}/6." } ?: "Framework settings unavailable."))
        Caption(when (scopeStatus) {
            ScopeStatus.SCOPED -> "In scope. Restart Dark Tunnel after applying changes."
            ScopeStatus.CHECKING -> "Checking framework scope…"
            ScopeStatus.MODULE_INACTIVE -> "Enable Umbra in your Xposed manager."
            else -> "Add Dark Tunnel to Umbra’s scope in your Xposed manager."
        })
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Button(enabled = !model.busy && !writing && service != null && applied != desired &&
            (scopeStatus == ScopeStatus.SCOPED || desired == 0), onClick = {
            if (service != null) jobs.launch {
                writing = true
                error = null
                try {
                    val ok = withContext(Dispatchers.IO) {
                        service.getRemotePreferences(Constants.PREFS_FILE).edit().putInt(DARK_TUNNEL_SELECTION, desired).commit()
                    }
                    if (ok) { applied = desired; model.message = "Saved to framework. Restart Dark Tunnel." }
                    else error = "Framework did not confirm the change. Retry."
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { error = "Could not update framework settings." }
                finally { writing = false }
            }
        }) { Text(if (desired == 0) "Disable ad rules" else "Apply selected ad rules") }
    }
}
