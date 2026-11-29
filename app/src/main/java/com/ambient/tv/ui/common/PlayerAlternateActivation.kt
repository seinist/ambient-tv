package com.ambient.tv.ui.common

import android.view.ViewConfiguration
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.*

/** Only alternate-action controls defer OK until release. A held key fires the alternate
 * action once; losing focus cancels a pending short action, including a transferred key-up.
 */
internal fun Modifier.playerAlternateActivation(enabled: Boolean, onClick: () -> Unit,
    onLongClick: () -> Unit): Modifier = composed {
    val click by rememberUpdatedState(onClick)
    val longClick by rememberUpdatedState(onLongClick)
    val handheld = com.ambient.tv.ui.mobile.LocalHandheldUi.current
    val inputMode = LocalInputModeManager.current
    var downKey by remember { mutableStateOf<Key?>(null) }
    var fired by remember { mutableStateOf(false) }
    LaunchedEffect(enabled) { if (!enabled) { downKey = null; fired = false } }
    val pointer = if (handheld) Modifier.focusProperties { canFocus = inputMode.inputMode != InputMode.Touch }
        else Modifier.focusOnTvPointer(enabled)
    pointer.onFocusChanged { if (!it.hasFocus) { downKey = null; fired = false } }
        .onPreviewKeyEvent { event ->
            val key = event.key
            if (key !in listOf(Key.DirectionCenter, Key.Enter, Key.NumPadEnter, Key.Spacebar))
                return@onPreviewKeyEvent false
            if (!enabled) return@onPreviewKeyEvent true
            val native = event.nativeKeyEvent
            val held = native.eventTime - native.downTime >= ViewConfiguration.getLongPressTimeout()
            when (event.type) {
                KeyEventType.KeyDown -> {
                    if (native.repeatCount == 0) { downKey = key; fired = false }
                    else if (downKey == key && !fired && held) { fired = true; longClick() }
                }
                KeyEventType.KeyUp -> {
                    if (downKey == key && !fired) {
                        downKey = null
                        if (!native.isCanceled) { if (held) longClick() else click() }
                    } else downKey = null
                    fired = false
                }
            }
            true
        }
}
