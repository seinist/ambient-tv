package com.ambient.tv.ui.gamepad

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.Window
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import com.ambient.tv.ui.display.UiRenderInputRoot
import com.ambient.tv.ui.display.findUiRenderWindow
import com.ambient.tv.ui.input.prepareForUiKeyEvent
import com.ambient.tv.ui.keyboard.KeyAction

/** Dialogs own a separate Android/embedded input root, so they cannot rely on MainActivity. */
internal class GameDialogInputHandler(
    private val dispatchTranslatedKey: (KeyEvent) -> Boolean,
    private val prepareUiKeyEvent: (KeyEvent) -> Unit = {},
) {
    private val handler = Handler(Looper.getMainLooper())
    private var forwarding = false
    private var disposed = false
    private val host = object : GamepadHost {
        override val playerForeground = false
        override val gameInputMode: GameInputMode?
            get() = when (GameInputRouting.mode) {
                null -> null
                GameInputMode.MENU, GameInputMode.DIALOG -> GameInputMode.DIALOG
                else -> GameInputMode.BLOCKED
            }
        override val gameInputGeneration get() = GameInputRouting.generation
        override val gameInputTransitions get() = GameInputRouting.transitions
        override val recordingKey get() = com.ambient.tv.ui.keyboard.KeyBindings.capture != null
        override fun now() = SystemClock.uptimeMillis()
        override fun schedule(delayMs: Long, task: () -> Unit): () -> Unit {
            val runnable = Runnable(task)
            handler.postDelayed(runnable, delayMs)
            return { handler.removeCallbacks(runnable) }
        }
        override fun emitKey(event: KeyEvent) {
            if (disposed || !gameInputMode.isGameMenu) return
            prepareUiKeyEvent(event)
            if (GameInputRouting.handleKey(event)) return
            forwarding = true
            try { val _ = dispatchTranslatedKey(event) } finally { forwarding = false }
        }
        override fun perform(action: KeyAction) { GameInputRouting.perform(action) }
        // Game-menu commands contain no volume actions; real volume keys go to the window.
        override fun volume(command: GamepadVolumeCommand) = Unit
    }
    private val controller = GamepadController(host, rawSink = { null })
    private val observer = GameInputRouting.observeChanges { controller.notifyGameInputChanged() }

    fun key(event: KeyEvent, dispatch: () -> Boolean): Boolean {
        if (disposed || forwarding || !GameInputRouting.active) return dispatch()
        if (controller.handleKey(event)) return true
        com.ambient.tv.ui.keyboard.KeyBindings.capture?.let { if (it(event)) return true }
        if (host.gameInputMode.isGameMenu) prepareUiKeyEvent(event)
        if (GameInputRouting.handleKey(event)) return true
        return dispatch()
    }

    fun motion(event: MotionEvent, dispatch: () -> Boolean): Boolean =
        if (!disposed && GameInputRouting.active && controller.handleMotion(event)) true else dispatch()

    fun focusLost() {
        if (disposed) return
        if (GameInputRouting.active) GameInputRouting.transitions.quarantineHeld()
        controller.releaseAll()
    }
    fun dispose() {
        if (disposed) return
        disposed = true
        GameInputRouting.removeObserver(observer)
        controller.releaseAll()
    }
}

/** A single native callback per Window, even during overlapping Compose/embedded roots. */
private class GameDialogInputRegistration(val callback: Window.Callback) {
    private val inputs = mutableListOf<GameDialogInputHandler>()
    val input: GameDialogInputHandler? get() = inputs.lastOrNull()

    val bridge = object : Window.Callback by callback {
        override fun dispatchKeyEvent(event: KeyEvent): Boolean =
            input?.key(event) { callback.dispatchKeyEvent(event) } ?: callback.dispatchKeyEvent(event)
        override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean =
            input?.motion(event) { callback.dispatchGenericMotionEvent(event) } ?: callback.dispatchGenericMotionEvent(event)
        override fun onWindowFocusChanged(hasFocus: Boolean) {
            if (!hasFocus) input?.focusLost()
            callback.onWindowFocusChanged(hasFocus)
        }
    }

    fun add(next: GameDialogInputHandler) {
        input?.focusLost()
        inputs += next
    }

    fun remove(old: GameDialogInputHandler): Boolean {
        val wasActive = input === old
        if (!inputs.remove(old)) return false
        if (wasActive && GameInputRouting.active) GameInputRouting.transitions.quarantineHeld()
        old.dispose()
        return inputs.isEmpty()
    }
}

private val gameDialogInputs = mutableMapOf<Window, GameDialogInputRegistration>()

/** The newest root owns input; disposal order must not resurrect a disposed callback. */
internal fun registerGameDialogInput(
    window: Window,
    create: (Window.Callback) -> GameDialogInputHandler,
): (() -> Unit)? {
    val existing = gameDialogInputs[window]
    val registration = existing ?: GameDialogInputRegistration(window.callback ?: return null)
    val input = create(registration.callback)
    registration.add(input)
    if (existing == null) {
        gameDialogInputs[window] = registration
        window.callback = registration.bridge
    }
    return {
        if (registration.remove(input) && gameDialogInputs[window] === registration) {
            gameDialogInputs.remove(window)
            // Do not overwrite another subsystem's newer native callback.
            if (window.callback === registration.bridge) window.callback = registration.callback
        }
    }
}

/** Embedded windows use the same bridge before their own Back/text-input dispatch. */
internal fun dispatchGameDialogKey(window: Window, event: KeyEvent, dispatch: () -> Boolean): Boolean =
    gameDialogInputs[window]?.input?.key(event, dispatch) ?: dispatch()

internal fun dispatchGameDialogMotion(window: Window, event: MotionEvent, dispatch: () -> Boolean): Boolean =
    gameDialogInputs[window]?.input?.motion(event, dispatch) ?: dispatch()

/** Preserve the dialog's Back dispatcher owner when its Window.Callback is wrapped. */
internal fun gameDialogWindowCallback(window: Window): Window.Callback? =
    gameDialogInputs[window]?.callback ?: window.callback

/** Installed once for a focusable dialog; inactive outside games, restored when it is removed. */
@Composable
internal fun GameDialogInputSurface() {
    if (!GameInputRouting.active) return
    val view = LocalView.current
    val window = remember(view) { view.findUiRenderWindow() }
    DisposableEffect(window, view) {
        if (window == null) return@DisposableEffect onDispose { }
        // Re-evaluate ancestry: a render-resolution fallback can move this same ComposeView.
        fun embeddedRoot() = generateSequence(view) { it.parent as? View }
            .filterIsInstance<UiRenderInputRoot>().firstOrNull()
            ?.takeIf { it.isAttachedToWindow && it.isShown }
        val dispose = registerGameDialogInput(window) { delegate ->
            GameDialogInputHandler(
                dispatchTranslatedKey = { event ->
                    embeddedRoot()?.dispatchKeyEvent(event) ?: delegate.dispatchKeyEvent(event)
                },
                prepareUiKeyEvent = { event ->
                    (embeddedRoot() ?: window.decorView).prepareForUiKeyEvent(event)
                },
            )
        }
        onDispose { dispose?.invoke() }
    }
}
