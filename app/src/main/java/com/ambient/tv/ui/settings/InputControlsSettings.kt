package com.ambient.tv.ui.settings

import android.view.KeyEvent
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.ambient.tv.R
import com.ambient.tv.ui.common.SettingsActionRow
import com.ambient.tv.ui.common.SettingsHint
import com.ambient.tv.ui.common.TvActionButton
import com.ambient.tv.ui.gamepad.GamepadButton
import com.ambient.tv.ui.gamepad.GamepadContext
import com.ambient.tv.ui.gamepad.GamepadInput
import com.ambient.tv.ui.keyboard.KeyAction
import com.ambient.tv.ui.keyboard.KeyBinding
import com.ambient.tv.ui.keyboard.KeyBindingScope
import com.ambient.tv.ui.keyboard.KeyBindings
import com.ambient.tv.ui.keyboard.isBindableKey
import com.ambient.tv.ui.keyboard.keyLabel
import com.ambient.tv.ui.theme.LocalUiTokens
import com.ambient.tv.util.runBestEffort

/**
 * Separate UI and playback pages, both using the same device vector, material, focus and
 * existing settings selectors. This is deliberately part of the normal SettingsHub page.
 */
internal fun LazyListScope.inputControlsItems(scope: KeyBindingScope) {
    item(key = "input-controls-${scope.name.lowercase()}") { InputControlsPage(scope) }
}

@Composable
private fun InputControlsPage(scope: KeyBindingScope) {
    val controllers = rememberConnectedControllers()
    val availableKinds = availablePlayerInputKinds(controllers.isNotEmpty())
    var requestedKind by rememberSaveable(scope) { mutableStateOf(availableKinds.first()) }
    val kind = availableInputSelection(requestedKind, availableKinds)!!
    var selectedKey by rememberSaveable(kind, scope) {
        mutableStateOf(when (kind) { "remote" -> "ok"; "keyboard" -> "Space"; else -> "a" })
    }
    var long by rememberSaveable(kind, scope) { mutableStateOf(false) }
    var controllerDescriptor by rememberSaveable(scope) { mutableStateOf("") }
    val controllerContext = if (scope == KeyBindingScope.GLOBAL) GamepadContext.MENUS else GamepadContext.PLAYER
    val availableDescriptor = availableControllerDescriptor(controllerDescriptor, controllers.map { it.descriptor })
    val selectedController = controllers.firstOrNull { it.descriptor == availableDescriptor }
    val previewController = selectedController ?: controllers.firstOrNull()
    val controllerModel = GamepadInput.config.controllerModel(previewController)
    val artwork = attachedArtwork(kind, controllerModel.labels, controllerModel = controllerModel)
    val visibleSelectedKey = selectedKey.takeIf { id -> artwork.keys.any { it.id == id } }
        ?: artwork.keys.firstOrNull()?.id.orEmpty()
    val tokens = LocalUiTokens.current
    val availableTabFocus = remember { FocusRequester() }
    var pageFocused by remember { mutableStateOf(false) }
    val recoverFocus = pageFocused && (requestedKind != kind || controllerDescriptor != availableDescriptor)
    LaunchedEffect(kind, availableDescriptor) {
        if (requestedKind != kind || controllerDescriptor != availableDescriptor) {
            requestedKind = kind
            controllerDescriptor = availableDescriptor
            if (recoverFocus) {
                withFrameNanos { }
                runBestEffort { availableTabFocus.requestFocus() }
            }
        }
    }

    Column(Modifier.fillMaxWidth().onFocusChanged { pageFocused = it.hasFocus }.focusGroup(),
        verticalArrangement = Arrangement.spacedBy(tokens.compactGap)) {
        com.ambient.tv.ui.common.SettingsPageIntro(stringResource(R.string.input_mapping_select_key))
        // The kind tab is remembered; entering the row (also when the page is reopened)
        // lands on that tab instead of the first one (Controller).
        SettingsActionRow(Modifier.focusRestorer(availableTabFocus).focusGroup()) {
            listOf(
                "controller" to R.string.input_mapping_controller,
                "remote" to R.string.input_mapping_remote,
                "keyboard" to R.string.input_mapping_keyboard,
            ).filter { it.first in availableKinds }.forEach { (id, text) ->
                TvActionButton(
                    text = stringResource(text),
                    selected = kind == id,
                    onClick = { requestedKind = id },
                    modifier = if (id == kind) Modifier.focusRequester(availableTabFocus) else Modifier,
                )
            }
        }
        if (kind == "controller" && controllers.isNotEmpty()) {
            SettingsSelect(
                label = stringResource(R.string.input_mapping_device),
                options = (listOf("" to stringResource(R.string.input_mapping_all_controllers)) +
                    controllers.map { it.descriptor to it.name }).map { (id, title) ->
                    SettingsSelectOption(text = title,
                        selected = if (id.isEmpty()) selectedController == null else selectedController?.descriptor == id,
                        onClick = { controllerDescriptor = id })
                },
            )
            previewController?.let { ControllerModelSettings(it) }
        }
        SettingsSubheader(
            stringResource(R.string.input_mapping_attached_preview, when (kind) {
                "controller" -> previewController?.name ?: artwork.title
                else -> artwork.title
            })
        )
        InputDeviceArtwork(
            artwork = artwork,
            selectedKey = visibleSelectedKey,
            onSelectKey = { selectedKey = it.id },
        )
        SettingsActionRow {
            TvActionButton(
                stringResource(R.string.input_mapping_short),
                selected = !long,
                onClick = { long = false },
            )
            TvActionButton(
                stringResource(R.string.input_mapping_long),
                selected = long,
                onClick = { long = true },
            )
        }

        if (kind == "controller") {
            val selected = GamepadButton.fromKey(visibleSelectedKey)
            if (selected == null) {
                com.ambient.tv.ui.common.StatusLine(stringResource(R.string.input_mapping_fixed_key), com.ambient.tv.ui.common.StatusTone.INFO)
            } else {
                com.ambient.tv.ui.common.StatusLine(stringResource(R.string.input_mapping_key_selected, controllerModel.label(selected)), com.ambient.tv.ui.common.StatusTone.INFO)
                // Only the selected button is shown; no 4 long unfolded lists.
                ControllerMapping(controllerContext, long, selected, selectedController?.descriptor)
            }
            if (scope == KeyBindingScope.GLOBAL) {
                ControllerStatus()
                ControllerGeneral()
            }
            ControllerReset(controllerContext, selectedController?.descriptor)
        } else {
            RemoteKeyboardMapping(scope, kind, visibleSelectedKey, long)
            // The original press-to-learn rows are still available for unfamiliar buttons.
            SettingsSubheader(stringResource(R.string.input_mapping_all_actions))
            KeyBindingSettings(scope, kind)
        }
    }
}

internal fun visualKeyCode(kind: String, key: String): Int? {
    if (kind == "companion") return com.ambient.tv.ui.gamepad.retro.RetroPadButton.fromKey(key)
        ?.let { com.ambient.tv.ui.gamepad.retro.companionControllerKey(it) }
    if (kind == "controller" || kind == "gamepad") return GamepadButton.fromKey(key)?.keyCode ?: when (key) {
        "up" -> KeyEvent.KEYCODE_DPAD_UP
        "down" -> KeyEvent.KEYCODE_DPAD_DOWN
        "left" -> KeyEvent.KEYCODE_DPAD_LEFT
        "right" -> KeyEvent.KEYCODE_DPAD_RIGHT
        else -> null
    }

    if (kind == "keyboard") return when (key) {
        "Esc" -> KeyEvent.KEYCODE_ESCAPE
        "Enter" -> KeyEvent.KEYCODE_ENTER
        "Space" -> KeyEvent.KEYCODE_SPACE
        "Tab" -> KeyEvent.KEYCODE_TAB
        "Backspace" -> KeyEvent.KEYCODE_DEL
        "Delete" -> KeyEvent.KEYCODE_FORWARD_DEL
        "Shift" -> KeyEvent.KEYCODE_SHIFT_LEFT
        "Ctrl" -> KeyEvent.KEYCODE_CTRL_LEFT
        "Alt" -> KeyEvent.KEYCODE_ALT_LEFT
        "Caps" -> KeyEvent.KEYCODE_CAPS_LOCK
        "Home" -> KeyEvent.KEYCODE_MOVE_HOME
        "End" -> KeyEvent.KEYCODE_MOVE_END
        "PageUp" -> KeyEvent.KEYCODE_PAGE_UP
        "PageDown" -> KeyEvent.KEYCODE_PAGE_DOWN
        "up" -> KeyEvent.KEYCODE_DPAD_UP
        "down" -> KeyEvent.KEYCODE_DPAD_DOWN
        "left" -> KeyEvent.KEYCODE_DPAD_LEFT
        "right" -> KeyEvent.KEYCODE_DPAD_RIGHT
        else -> when {
            key.length == 1 && key[0] in 'A'..'Z' -> KeyEvent.KEYCODE_A + key[0].code - 'A'.code
            key.length == 1 && key[0] in '0'..'9' -> KeyEvent.KEYCODE_0 + key[0].code - '0'.code
            key.startsWith("F") && key.drop(1).toIntOrNull() in 1..12 ->
                KeyEvent.KEYCODE_F1 + (key.drop(1).toInt() - 1)
            else -> null
        }
    }
    return when (key) {
        "power" -> KeyEvent.KEYCODE_POWER
        "home" -> KeyEvent.KEYCODE_HOME
        "back" -> KeyEvent.KEYCODE_BACK
        "menu" -> KeyEvent.KEYCODE_MENU
        "up" -> KeyEvent.KEYCODE_DPAD_UP
        "down" -> KeyEvent.KEYCODE_DPAD_DOWN
        "left" -> KeyEvent.KEYCODE_DPAD_LEFT
        "right" -> KeyEvent.KEYCODE_DPAD_RIGHT
        "ok" -> KeyEvent.KEYCODE_DPAD_CENTER
        "play" -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
        "red" -> KeyEvent.KEYCODE_PROG_RED
        "green" -> KeyEvent.KEYCODE_PROG_GREEN
        "yellow" -> KeyEvent.KEYCODE_PROG_YELLOW
        "blue" -> KeyEvent.KEYCODE_PROG_BLUE
        else -> null
    }
}

@Composable
private fun RemoteKeyboardMapping(scope: KeyBindingScope, kind: String, key: String, long: Boolean) {
    val context = LocalContext.current
    val code = visualKeyCode(kind, key)
    if (code == null || !isBindableKey(code)) {
        com.ambient.tv.ui.common.StatusLine(stringResource(R.string.input_mapping_fixed_key), com.ambient.tv.ui.common.StatusTone.INFO)
        return
    }
    val binding = KeyBinding(code, long)
    val selected = KeyBindings.effectiveBindingsFor(kind).entries.firstOrNull {
        it.key.scope == scope && it.value == binding
    }?.key

    SettingsSelect(
        label = stringResource(R.string.input_mapping_key_action, keyLabel(context, code)),
        options = (listOf<KeyAction?>(null) + KeyAction.entries.filter { it.scope == scope }).map { action ->
            SettingsSelectOption(
                text = action?.let { context.getString(it.titleRes) }
                    ?: context.getString(R.string.key_binding_none),
                selected = selected == action,
                onClick = {
                    if (action == null) selected?.let { KeyBindings.clearFor(kind, it) }
                    else KeyBindings.bindFor(kind, action, binding)
                },
            )
        },
    )
}
