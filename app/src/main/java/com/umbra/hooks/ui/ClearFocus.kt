package com.umbra.hooks.ui

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager

/** Taps on unused screen space dismiss the active text field. */
@Composable
fun Modifier.clearFocusOnBackground(): Modifier {
    val focus = LocalFocusManager.current
    return pointerInput(focus) { detectTapGestures { focus.clearFocus() } }
}
