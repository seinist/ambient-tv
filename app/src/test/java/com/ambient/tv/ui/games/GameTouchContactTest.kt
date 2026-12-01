package com.ambient.tv.ui.games

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize
import com.ambient.tv.ui.gamepad.retro.RetroPadButton
import org.junit.Assert.*
import org.junit.Test

class GameTouchContactTest {
    private val layout = GameTouchLayout(
        Rect(0f, 0f, 100f, 100f),
        Rect(0f, 110f, 100f, 210f),
        Rect(110f, 110f, 210f, 210f),
        mapOf(RetroPadButton.A to Rect(230f, 0f, 280f, 50f),
            RetroPadButton.B to Rect(280f, 0f, 330f, 50f),
            RetroPadButton.START to Rect(230f, 60f, 280f, 110f)),
        listOf(RetroPadButton.A, RetroPadButton.B),
        GameTouchFaceShape.PAIR,
    )

    @Test fun stationaryDigitalSectorAndIgnoredStickReusePublishedState() {
        val input = GameTouchInput(layout)
        assertTrue(input.press(1, Offset(90f, 50f)))
        val digital = input.state
        repeat(1000) {
            assertTrue(input.move(1, Offset(90f + it % 10, 50f + it % 3)))
            assertSame(digital, input.state)
        }
        assertTrue(input.press(2, Offset(90f, 150f)))
        val analog = input.state
        assertSame(digital.buttons, analog.buttons)
        assertTrue(input.press(3, Offset(50f, 150f)))
        assertSame(analog, input.state)
        repeat(1000) {
            assertTrue(input.move(3, Offset(it.toFloat(), 150f)))
            assertSame(analog, input.state)
        }
        assertTrue(input.release(2))
        assertFalse(input.state.leftStickHeld)
        assertTrue(input.move(3, Offset(90f, 150f)))
        assertFalse(input.state.leftStickHeld)
        assertTrue(input.release(3))
        assertTrue(input.release(1))
        assertEquals(GameTouchInputState(), input.state)
        assertEquals(setOf(RetroPadButton.RIGHT), digital.buttons)
    }

    @Test fun overlappingButtonContactsDoNotReleaseEachOther() {
        val input = GameTouchInput(layout)
        assertTrue(input.press(1, Offset(255f, 25f)))
        val first = input.state
        assertEquals(setOf(RetroPadButton.A), first.buttons)
        assertTrue(input.press(2, Offset(255f, 25f)))
        assertSame(first, input.state)
        assertTrue(input.move(2, Offset(280f, 25f)))
        assertEquals(setOf(RetroPadButton.A, RetroPadButton.B), input.state.buttons)
        assertTrue(input.move(2, Offset(305f, 25f)))
        assertEquals(setOf(RetroPadButton.A, RetroPadButton.B), input.state.buttons)
        assertTrue(input.release(1))
        assertEquals(setOf(RetroPadButton.B), input.state.buttons)
        assertEquals(setOf(RetroPadButton.A), first.buttons)
        input.clear()
        assertEquals(GameTouchInputState(), input.state)
        assertFalse(input.release(2))
    }

    @Test fun cancelingLiveContactClearsAllButStaleCancellationDoesNotClearNewInput() {
        val input = GameTouchInput(layout)
        val a = layout.buttons.getValue(RetroPadButton.A).center
        assertTrue(input.press(1, Offset(90f, 150f)))
        assertTrue(input.press(2, a))
        assertTrue(input.state.leftStickHeld)
        assertEquals(setOf(RetroPadButton.A), input.state.buttons)
        assertTrue(input.cancelGesture(1))
        assertEquals(GameTouchInputState(), input.state)
        assertFalse(input.move(2, a))
        assertFalse(input.release(1))

        assertTrue(input.press(3, a))
        val fresh = input.state
        assertFalse(input.cancelGesture(2))
        assertSame(fresh, input.state)
        assertTrue(input.cancelGesture(3))
        assertEquals(GameTouchInputState(), input.state)
    }

    @Test fun faceAndUtilityGesturesNeverTransferOwnershipAcrossGroups() {
        val input = GameTouchInput(layout)
        val a = layout.buttons.getValue(RetroPadButton.A).center
        val b = layout.buttons.getValue(RetroPadButton.B).center
        val start = layout.buttons.getValue(RetroPadButton.START).center
        assertTrue(input.press(1, a))
        assertEquals(setOf(RetroPadButton.A), input.state.buttons)
        assertTrue(input.move(1, start))
        assertTrue(input.state.buttons.isEmpty())
        assertTrue(input.move(1, b))
        assertEquals(setOf(RetroPadButton.B), input.state.buttons)
        assertTrue(input.press(2, start))
        assertEquals(setOf(RetroPadButton.B, RetroPadButton.START), input.state.buttons)
        assertTrue(input.move(2, a))
        assertEquals(setOf(RetroPadButton.B), input.state.buttons)
        assertTrue(input.move(2, start))
        assertEquals(setOf(RetroPadButton.B, RetroPadButton.START), input.state.buttons)
        assertTrue(input.move(1, start))
        assertEquals(setOf(RetroPadButton.START), input.state.buttons)
        assertTrue(input.release(2))
        assertTrue(input.state.buttons.isEmpty())
        assertTrue(input.move(1, a))
        assertEquals(setOf(RetroPadButton.A), input.state.buttons)
        assertTrue(input.release(1))
        assertEquals(GameTouchInputState(), input.state)
    }

    @Test fun actionPadSelectsOneCommandPerContactWithoutChangingMovementDiagonals() {
        val action = GameTouchInput(layout, singleDirectionDpad = true)
        val movement = GameTouchInput(layout)
        val diagonal = Offset(90f, 90f)
        assertTrue(action.press(1, diagonal))
        assertTrue(movement.press(1, diagonal))
        assertEquals(setOf(RetroPadButton.RIGHT), action.state.buttons)
        assertEquals(setOf(RetroPadButton.RIGHT, RetroPadButton.DOWN), movement.state.buttons)
        assertTrue(action.move(1, Offset(80f, 95f)))
        assertEquals(setOf(RetroPadButton.DOWN), action.state.buttons)
        assertTrue(action.press(2, Offset(10f, 50f)))
        assertEquals(setOf(RetroPadButton.DOWN, RetroPadButton.LEFT), action.state.buttons)
        assertTrue(action.move(1, Offset(50f, 50f)))
        assertEquals(setOf(RetroPadButton.LEFT), action.state.buttons)
        assertTrue(action.release(2))
        assertEquals(GameTouchInputState(), action.state)
    }

    @Test fun aSingleKeypadAxisDoesNotSuppressAnOrdinaryAnalogStick() {
        val presentation = GameTouchPresentation.Generic.copy(
            stickActions = listOf(mapOf(RetroPadButton.RIGHT to "9")))
        val state = GameTouchInputState(leftStick = Offset(.8f, .1f), rightStick = Offset(.3f, -.6f))
        val projected = gameTouchOutputState(state, presentation, false)
        assertEquals(Offset(1f, 0f), projected.leftStick)
        assertEquals(state.rightStick, projected.rightStick)
        assertEquals(Offset.Zero, gameTouchOutputState(state.copy(leftStick = Offset(-.8f, 0f)),
            presentation, false).leftStick)
        assertEquals(state, gameTouchOutputState(state, GameTouchPresentation.Generic, false))
    }

    @Test fun invalidPositionsReleaseContributionWithoutLosingPointerOwnership() {
        val input = GameTouchInput(layout)
        val invalid = listOf(Offset.Unspecified, Offset(Float.NaN, 0f), Offset(0f, Float.NaN),
            Offset(Float.POSITIVE_INFINITY, 0f), Offset(0f, Float.NEGATIVE_INFINITY))
        for (position in invalid) {
            assertFalse(input.press(1, position))
            assertTrue(touchDpadDirections(position, IntSize(100, 100)).isEmpty())
            assertEquals(Offset.Zero, touchStickAxes(position, IntSize(100, 100)))
            assertNull(gameTouchKeypadDirection(position, mapOf(RetroPadButton.DOWN to "2")))
            assertTrue(input.press(1, Offset(90f, 50f)))
            assertTrue(input.move(1, position))
            assertTrue(input.state.buttons.isEmpty())
            assertTrue(input.release(1))
            assertTrue(input.press(2, Offset(90f, 150f)))
            assertTrue(input.move(2, position))
            assertEquals(Offset.Zero, input.state.leftStick)
            assertTrue(input.state.leftStickHeld)
            assertTrue(input.release(2))
        }
    }
}
