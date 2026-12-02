package com.umbra.hooks.ui

import com.umbra.hooks.R

internal fun ScopeStatus.description(default: Int): Int = when (this) {
    ScopeStatus.SCOPED -> default
    ScopeStatus.NOT_IN_SCOPE -> R.string.scope_not_selected
    ScopeStatus.MODULE_INACTIVE -> R.string.scope_module_inactive
    ScopeStatus.CHECKING -> R.string.scope_checking
    ScopeStatus.UNAVAILABLE -> R.string.scope_unavailable
}
