package com.ambient.tv.ui.gamepad

import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.os.SystemClock
import com.ambient.tv.ui.input.PointerVisibility
import com.ambient.tv.ui.keyboard.KeyBindings
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class GameDialogInputTest {
    private val owner = Any()
    private val handlers = mutableListOf<GameDialogInputHandler>()

    @After fun reset() {
        handlers.forEach { it.dispose() }
        GameInputRouting.detach(owner)
        GameInputRouting.transitions.removeDevice(7)
        GamepadInput.capture = null
        KeyBindings.capture = null
        PointerVisibility.stop(owner)
    }

    private fun event(code: Int, action: Int = KeyEvent.ACTION_DOWN, time: Long = 10) =
        KeyEvent(time, time, action, code, 0, 0, 7, 0, 0, InputDevice.SOURCE_GAMEPAD)

    private fun input(target: (KeyEvent) -> Boolean = { true }) =
        GameDialogInputHandler(target).also { handlers += it }

    @Test fun guideAndStartStayGameLocalInANativeDialog() {
        var menus = 0
        GameInputRouting.attach(owner, GameInputMode.DIALOG, { menus++ })
        val input = input { fail("Menu key reached the dialog content"); false }
        for (code in listOf(KeyEvent.KEYCODE_BUTTON_MODE, KeyEvent.KEYCODE_BUTTON_START)) {
            assertTrue(input.key(event(code)) { fail("Controller key escaped the bridge"); false })
            assertTrue(input.key(event(code, KeyEvent.ACTION_UP)) { false })
        }
        assertEquals(2, menus)
    }

    @Test fun confirmAndBackAreDeliveredToTheDialogRootNotTheUnderlyingPlayer() {
        GameInputRouting.attach(owner, GameInputMode.DIALOG, {})
        val sent = mutableListOf<Pair<Int, Int>>()
        val input = input { sent += it.keyCode to it.action; true }
        for (code in listOf(KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B)) {
            input.key(event(code)) { false }
            input.key(event(code, KeyEvent.ACTION_UP)) { false }
        }
        assertEquals(listOf(
            KeyEvent.KEYCODE_DPAD_CENTER to KeyEvent.ACTION_DOWN,
            KeyEvent.KEYCODE_DPAD_CENTER to KeyEvent.ACTION_UP,
            KeyEvent.KEYCODE_BACK to KeyEvent.ACTION_DOWN,
            KeyEvent.KEYCODE_BACK to KeyEvent.ACTION_UP,
        ), sent)
    }

    @Test fun translatedConfirmPreparesNavigationBeforeDialogDispatch() {
        GameInputRouting.attach(owner, GameInputMode.DIALOG, {})
        val order = mutableListOf<String>()
        val input = GameDialogInputHandler(
            dispatchTranslatedKey = { order += "dispatch:${it.keyCode}"; true },
            prepareUiKeyEvent = { order += "prepare:${it.keyCode}" },
        ).also { handlers += it }
        assertTrue(input.key(event(KeyEvent.KEYCODE_BUTTON_A)) { false })
        assertEquals(listOf("prepare:${KeyEvent.KEYCODE_DPAD_CENTER}",
            "dispatch:${KeyEvent.KEYCODE_DPAD_CENTER}"), order)
    }

    @Test fun physicalDpadPreparesNavigationBeforeNativeDialogDispatch() {
        GameInputRouting.attach(owner, GameInputMode.DIALOG, {})
        val order = mutableListOf<String>()
        val input = GameDialogInputHandler(
            dispatchTranslatedKey = { fail("A physical D-pad key must not be translated"); false },
            prepareUiKeyEvent = { order += "prepare:${it.keyCode}" },
        ).also { handlers += it }
        assertTrue(input.key(event(KeyEvent.KEYCODE_DPAD_DOWN)) { order += "native"; true })
        assertEquals(listOf("prepare:${KeyEvent.KEYCODE_DPAD_DOWN}", "native"), order)
    }

    @Test fun controllerMenuPreparesNavigationBeforeGameMenuCallback() {
        val order = mutableListOf<String>()
        GameInputRouting.attach(owner, GameInputMode.DIALOG, { order += "menu" })
        val input = GameDialogInputHandler(
            dispatchTranslatedKey = { fail("Menu key reached the dialog content"); false },
            prepareUiKeyEvent = { order += "prepare:${it.keyCode}" },
        ).also { handlers += it }
        assertTrue(input.key(event(KeyEvent.KEYCODE_BUTTON_MODE)) { false })
        assertEquals(listOf("prepare:${KeyEvent.KEYCODE_MENU}", "menu"), order)
    }

    @Test fun capturedOrBlockedInputDoesNotPrepareNavigation() {
        GameInputRouting.attach(owner, GameInputMode.DIALOG, {})
        var prepared = 0
        val input = GameDialogInputHandler(
            dispatchTranslatedKey = { fail("Captured or blocked input reached the dialog"); false },
            prepareUiKeyEvent = { prepared++ },
        ).also { handlers += it }
        GamepadInput.capture = { true }
        assertTrue(input.key(event(KeyEvent.KEYCODE_BUTTON_A)) { false })
        assertTrue(input.key(event(KeyEvent.KEYCODE_DPAD_DOWN)) { false })
        GamepadInput.capture = null
        GameInputRouting.update(owner, GameInputMode.BLOCKED)
        assertTrue(input.key(event(KeyEvent.KEYCODE_BUTTON_A, time = 100)) { false })
        assertTrue(input.key(event(KeyEvent.KEYCODE_DPAD_DOWN, time = 100)) { false })
        assertEquals(0, prepared)
    }

    @Test fun textAndRealSystemKeysRetainNativeWindowHandling() {
        GameInputRouting.attach(owner, GameInputMode.DIALOG, {})
        val input = input()
        var native = 0
        for (code in listOf(KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_HOME, KeyEvent.KEYCODE_VOLUME_UP)) {
            assertTrue(input.key(event(code)) { native++; true })
        }
        assertEquals(3, native)
    }

    @Test fun dialogAndActivityShareHeldInputUntilRelease() {
        GameInputRouting.attach(owner, GameInputMode.DIALOG, {})
        val input = input()
        input.key(event(KeyEvent.KEYCODE_BUTTON_A)) { false }
        GameInputRouting.update(owner, GameInputMode.RUNNING)
        // A different root (the activity) still sees the same hold as quarantined.
        assertTrue(GameInputRouting.transitions.key(event(KeyEvent.KEYCODE_BUTTON_A, KeyEvent.ACTION_UP)))
        assertFalse(GameInputRouting.transitions.key(event(KeyEvent.KEYCODE_BUTTON_A, time = 100)))
    }

    @Test fun aFreshPressWorksWhenAndroidOmittedTheOldReleaseWhileBackgrounded() {
        GameInputRouting.attach(owner, GameInputMode.DIALOG, {})
        val input = input()
        input.key(event(KeyEvent.KEYCODE_BUTTON_A)) { false }
        GameInputRouting.update(owner, GameInputMode.BLOCKED)
        GameInputRouting.update(owner, GameInputMode.MENU)
        assertFalse(GameInputRouting.transitions.key(event(KeyEvent.KEYCODE_BUTTON_A, time = 100)))
    }

    @Test fun lateReleaseAndRepeatCannotRetireANewerPressAcrossInputRoots() {
        GameInputRouting.attach(owner, GameInputMode.DIALOG, {})
        val input = input()
        input.key(event(KeyEvent.KEYCODE_BUTTON_A, time = 10)) { false }
        GameInputRouting.update(owner, GameInputMode.RUNNING)
        val transitions = GameInputRouting.transitions
        assertFalse(transitions.key(event(KeyEvent.KEYCODE_BUTTON_A, time = 100)))
        val staleRepeat = KeyEvent(10, 110, KeyEvent.ACTION_DOWN,
            KeyEvent.KEYCODE_BUTTON_A, 1, 0, 7, 0, 0, InputDevice.SOURCE_GAMEPAD)
        assertTrue(transitions.key(staleRepeat))
        assertTrue(transitions.key(event(KeyEvent.KEYCODE_BUTTON_A, KeyEvent.ACTION_UP, 10)))
        GameInputRouting.update(owner, GameInputMode.MENU)
        assertTrue(transitions.key(event(KeyEvent.KEYCODE_BUTTON_A, KeyEvent.ACTION_UP, 100)))
        assertFalse(transitions.key(event(KeyEvent.KEYCODE_BUTTON_A, time = 200)))
    }

    @Test fun gameLayoutKeyCaptureStillTakesTheUntranslatedControllerButton() {
        GameInputRouting.attach(owner, GameInputMode.DIALOG, {})
        val seen = mutableListOf<Int>()
        GamepadInput.capture = { seen += it.keyCode; true }
        val input = input { fail("Captured button was translated"); false }
        assertTrue(input.key(event(KeyEvent.KEYCODE_BUTTON_Y)) { false })
        assertEquals(listOf(KeyEvent.KEYCODE_BUTTON_Y), seen)
    }

    @Test fun overlappingWindowRootsUseOneBridgeAndNeverRestoreADisposedHandler() {
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup()
        try {
            val window = activity.get().window
            val original = checkNotNull(window.callback)
            var native = 0
            val delegate = object : android.view.Window.Callback by original {
                override fun dispatchKeyEvent(event: KeyEvent): Boolean { native++; return true }
            }
            window.callback = delegate
            GameInputRouting.attach(owner, GameInputMode.DIALOG, {})
            val seen = mutableListOf<String>()
            fun install(label: String): () -> Unit = checkNotNull(registerGameDialogInput(window) {
                assertSame(delegate, it)
                input { key -> if (key.action == KeyEvent.ACTION_DOWN) seen += label; true }
            })
            fun confirm(time: Long) {
                assertTrue(checkNotNull(window.callback).dispatchKeyEvent(event(KeyEvent.KEYCODE_BUTTON_A, time = time)))
                assertTrue(checkNotNull(window.callback).dispatchKeyEvent(event(KeyEvent.KEYCODE_BUTTON_A, KeyEvent.ACTION_UP, time)))
            }
            val first = install("first")
            val bridge = window.callback
            val second = install("second")
            try {
                assertSame(bridge, window.callback)
                assertSame(delegate, gameDialogWindowCallback(window))
                confirm(100)
                second()
                assertSame(bridge, window.callback)
                confirm(200)
                val third = install("third")
                try {
                    first() // Out-of-order removal must leave the newest handler installed.
                    assertSame(bridge, window.callback)
                    confirm(300)
                    assertTrue(checkNotNull(window.callback).dispatchKeyEvent(event(KeyEvent.KEYCODE_A, time = 400)))
                    assertEquals(1, native)
                } finally { third() }
                assertSame(delegate, window.callback)
                assertEquals(listOf("second", "first", "third"), seen)
            } finally { second(); first() }
        } finally { activity.pause().stop().destroy() }
    }

    @Test fun sameModeWindowHandoffQuarantinesHeldKeysUntilPhysicalRelease() {
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup()
        try {
            val window = activity.get().window
            GameInputRouting.attach(owner, GameInputMode.DIALOG, {})
            val seen = mutableListOf<String>()
            fun install(label: String) = checkNotNull(registerGameDialogInput(window) {
                input { key -> if (key.action == KeyEvent.ACTION_DOWN) seen += label; true }
            })
            fun key(code: Int, time: Long, action: Int = KeyEvent.ACTION_DOWN, repeat: Int = 0) {
                assertTrue(checkNotNull(window.callback).dispatchKeyEvent(
                    KeyEvent(time, time + repeat, action, code, repeat, 0, 7, 0, 0, InputDevice.SOURCE_GAMEPAD)))
            }
            val first = install("first")
            try {
                key(KeyEvent.KEYCODE_BUTTON_A, 100)
                val generation = GameInputRouting.generation
                val second = install("second")
                try {
                    assertEquals(generation, GameInputRouting.generation)
                    key(KeyEvent.KEYCODE_BUTTON_A, 100, repeat = 1)
                    key(KeyEvent.KEYCODE_BUTTON_A, 100, KeyEvent.ACTION_UP)
                    key(KeyEvent.KEYCODE_BUTTON_A, 200)
                } finally { second() }
                assertEquals(generation, GameInputRouting.generation)
                key(KeyEvent.KEYCODE_BUTTON_A, 200, repeat = 1)
                key(KeyEvent.KEYCODE_BUTTON_A, 200, KeyEvent.ACTION_UP)
                key(KeyEvent.KEYCODE_BUTTON_A, 300)
                key(KeyEvent.KEYCODE_BUTTON_A, 300, KeyEvent.ACTION_UP)
                assertEquals(listOf("first", "second", "first"), seen)
            } finally { first() }
        } finally { activity.pause().stop().destroy() }
    }

    @Test fun disposalDoesNotClobberAReplacementNativeWindowCallback() {
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup()
        try {
            val window = activity.get().window
            val original = checkNotNull(window.callback)
            val dispose = checkNotNull(registerGameDialogInput(window) { input() })
            val replacement = object : android.view.Window.Callback by original {}
            try {
                window.callback = replacement
                dispose()
                assertSame(replacement, window.callback)
                assertSame(replacement, gameDialogWindowCallback(window))
            } finally { dispose() }
        } finally { activity.pause().stop().destroy() }
    }

    @Test fun consumedDialogKeysHideTheMouseBeforeCaptureAndMenuCallbacks() {
        PointerVisibility.start(owner, 2)
        var callbacks = 0
        fun handled(): Boolean {
            assertTrue("The dialog consumed this key before a content observer could see it",
                PointerVisibility.hideNativePointer)
            callbacks++
            return true
        }
        fun showMouse(x: Float) {
            val now = SystemClock.uptimeMillis()
            val mouse = MotionEvent.obtain(now, now, MotionEvent.ACTION_HOVER_MOVE, x, 30f, 0)
                .apply { source = InputDevice.SOURCE_MOUSE }
            try { PointerVisibility.onMotionEvent(mouse) } finally { mouse.recycle() }
            assertFalse(PointerVisibility.hideNativePointer)
        }
        GameInputRouting.attach(owner, GameInputMode.DIALOG, { handled() })
        val input = input { fail("Consumed key reached the dialog content"); false }

        showMouse(10f)
        GamepadInput.capture = { handled() }
        assertTrue(input.key(event(KeyEvent.KEYCODE_BUTTON_Y)) { fail("Gamepad capture escaped"); false })
        GamepadInput.capture = null

        showMouse(20f)
        KeyBindings.capture = { handled() }
        assertTrue(input.key(event(KeyEvent.KEYCODE_A)) { fail("Keyboard capture escaped"); false })
        KeyBindings.capture = null

        showMouse(30f)
        assertTrue(input.key(event(KeyEvent.KEYCODE_BUTTON_MODE)) { fail("Menu key escaped"); false })
        assertEquals(3, callbacks)
    }
}
