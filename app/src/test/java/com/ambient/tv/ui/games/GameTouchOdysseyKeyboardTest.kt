package com.ambient.tv.ui.games

import com.ambient.tv.games.GameTouchMode
import com.ambient.tv.ui.gamepad.retro.RetroPadButton
import com.ambient.tv.ui.gamepad.retro.TouchControlStyle
import org.junit.Assert.*
import org.junit.Test

class GameTouchOdysseyKeyboardTest {
    @Test fun o2emKeyboardEnterIsReachableOnBothOrientations() {
        val presentation = gameTouchPresentation("odyssey2")
        assertEquals("Enter", presentation.labels[RetroPadButton.START])
        assertEquals("Keyboard", presentation.labels[RetroPadButton.SELECT])
        assertEquals("Action", presentation.labels[RetroPadButton.B])
        val required = setOf(RetroPadButton.START, RetroPadButton.SELECT,
            RetroPadButton.B, RetroPadButton.X, RetroPadButton.Y, RetroPadButton.L,
            RetroPadButton.R, RetroPadButton.L2, RetroPadButton.R2, RetroPadButton.L3, RetroPadButton.R3)
        for ((width, height) in listOf(320f to 380f, 393f to 520f, 568f to 212f, 780f to 340f)) {
            for (scale in listOf(100, 140)) for (position in listOf(0, 50, 100)) {
                val style = TouchControlStyle(scalePercent = scale, portraitPosition = position,
                    landscapePosition = position)
                val layout = gameTouchLayout(GameTouchMode.DPAD, width, height, width < height, style, presentation)
                assertTrue(layout.buttons.keys.containsAll(required))
                val enter = layout.buttons.getValue(RetroPadButton.START)
                assertTrue(enter.left >= 0f && enter.top >= 0f && enter.right <= width + .01f && enter.bottom <= height + .01f)
                assertTrue(layout.buttons.filterKeys { it != RetroPadButton.START }.values.none { it.overlaps(enter) })
                assertFalse(layout.dpad!!.overlaps(enter))
                val input = GameTouchInput(layout, style)
                assertTrue(input.press(1L, enter.center))
                assertEquals(setOf(RetroPadButton.START), input.state.buttons)
                assertTrue(input.release(1L))
                assertTrue(input.state.buttons.isEmpty())
            }
        }
    }
}
