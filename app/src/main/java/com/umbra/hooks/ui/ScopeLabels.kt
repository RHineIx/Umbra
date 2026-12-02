package com.umbra.hooks.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.umbra.hooks.R

internal fun ScopeStatus.description(default: Int): Int = when (this) {
    ScopeStatus.SCOPED -> default
    ScopeStatus.NOT_IN_SCOPE -> R.string.scope_not_selected
    ScopeStatus.MODULE_INACTIVE -> R.string.scope_module_inactive
    ScopeStatus.CHECKING -> R.string.scope_checking
    ScopeStatus.UNAVAILABLE -> R.string.scope_unavailable
}

/** Keep the out-of-scope warning consistent with the current theme. */
@Composable
internal fun scopeDescriptionColor(description: Int): Color =
    if (description == R.string.scope_not_selected) MaterialTheme.colorScheme.error
    else MaterialTheme.colorScheme.onSurfaceVariant
