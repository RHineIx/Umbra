package com.umbra.hooks.ui

/** Scope membership is not evidence that a target's hooks were installed. */
enum class ScopeStatus {
    SCOPED, NOT_IN_SCOPE, MODULE_INACTIVE, CHECKING, UNAVAILABLE;

    companion object {
        fun resolve(serviceActive: Boolean, checking: Boolean, packages: Set<String>?, packageName: String): ScopeStatus = when {
            !serviceActive -> MODULE_INACTIVE
            checking -> CHECKING
            packages == null -> UNAVAILABLE
            packageName in packages -> SCOPED
            else -> NOT_IN_SCOPE
        }
    }
}

internal object ScopePackages {
    const val GBOARD = "com.google.android.inputmethod.latin"
    const val GOOGLE_PLAY = "com.android.vending"
    const val PYDROID = "ru.iiec.pydroid3"
    const val GRAFIKA = "org.picquantmedia.grafika"
    const val SHOWLY = "com.michaldrabik.showly2"
}
