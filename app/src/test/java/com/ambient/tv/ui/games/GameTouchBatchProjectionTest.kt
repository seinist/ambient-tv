package com.ambient.tv.ui.games

import androidx.compose.ui.geometry.Offset
import com.ambient.tv.games.GameTouchMode
import com.ambient.tv.ui.gamepad.retro.RetroPadButton
import org.junit.Assert.*
import org.junit.Test

class GameTouchBatchProjectionTest {
    @Test fun eventAndCancellationPublishOnlyTheFinalCombinedContactState() {
        val layout = gameTouchLayout(GameTouchMode.DPAD, 360f, gameTouchDeckHeight(GameTouchMode.DPAD, 360f), portrait = true)
        val input = GameTouchInput(layout)
        val a = requireNotNull(layout.buttons[RetroPadButton.A]).center
        val b = requireNotNull(layout.buttons[RetroPadButton.B]).center
        val neutral = input.state
        input.batch {
            assertTrue(input.press(1, a))
            assertSame(neutral, input.state)
            input.batch {
                assertTrue(input.press(2, b))
                assertSame(neutral, input.state)
            }
            assertSame(neutral, input.state)
        }
        assertTrue(RetroPadButton.A in input.state.buttons)
        assertTrue(RetroPadButton.B in input.state.buttons)
        val held = input.state
        input.batch {
            input.release(1)
            input.press(3, a)
        }
        assertSame(held, input.state)
        input.batch {
            input.release(2)
            input.release(3)
        }
        assertEquals(neutral, input.state)
        val released = input.state
        input.clear()
        assertSame(released, input.state)
    }

    @Test fun nestedBatchExceptionStillPublishesFinalContactState() {
        val layout = gameTouchLayout(GameTouchMode.DPAD, 360f, gameTouchDeckHeight(GameTouchMode.DPAD, 360f), portrait = true)
        val input = GameTouchInput(layout)
        val a = requireNotNull(layout.buttons[RetroPadButton.A]).center
        try {
            input.batch {
                input.batch {
                    input.press(1, a)
                    error("cancel")
                }
            }
            fail("exception swallowed")
        } catch (expected: IllegalStateException) {
            assertEquals("cancel", expected.message)
        }
        assertTrue(RetroPadButton.A in input.state.buttons)
        input.clear()
        assertTrue(input.state.buttons.isEmpty())
    }

    @Test fun heldFlagsAndEquivalentKeypadTravelReuseFramesWithoutLosingN64Hints() {
        val generic = GameTouchProjection(GameTouchInputState(), GameTouchPresentation.Generic, false)
        val neutral = generic.frame
        generic.update(GameTouchInputState(leftStickHeld = true))
        assertTrue(generic.output.leftStickHeld)
        assertSame(neutral, generic.frame)
        for (independent in listOf(false, true)) {
            val presentation = gameTouchPresentation("n64")
            val analog = GameTouchInputState(rightStick = Offset(-1f, 0f))
            val projection = GameTouchProjection(analog, presentation, independent)
            val previous = projection.frame
            val digital = analog.copy(buttons = setOf(RetroPadButton.L3))
            projection.update(digital)
            assertEquals(previous.rightX, projection.frame.rightX, 0f)
            assertEquals(0x10, projection.frame.digitalDirections)
            assertNotSame(previous, projection.frame)
            projection.update(analog)
            assertEquals(0, projection.frame.digitalDirections)
        }
        for (system in listOf("jaguar", "colecovision")) {
            val presentation = gameTouchPresentation(system)
            val raw = GameTouchInputState(leftStick = Offset(-.75f, 0f))
            val projection = GameTouchProjection(raw, presentation, false)
            val previous = projection.frame
            val next = raw.copy(leftStick = Offset(-.9f, .05f), leftStickHeld = true)
            projection.update(next)
            assertEquals(gameTouchFrame(next, gameTouchOutputState(next, presentation, false), presentation),
                projection.frame)
            assertSame(previous, projection.frame)
        }
    }

    @Test fun n64ButtonProjectionIsReusedAcrossAnalogTravelAndCSlotChanges() {
        val n64 = gameTouchPresentation("n64")
        for (independent in listOf(false, true)) {
            val raw = GameTouchInputState(setOf(RetroPadButton.B, RetroPadButton.L, RetroPadButton.L3))
            val projection = GameTouchProjection(raw, n64, independent)
            val mapped = projection.output.buttons
            for (step in 0..100) {
                val next = raw.copy(leftStick = Offset(step / 100f, 0f))
                projection.update(next)
                assertEquals(gameTouchOutputState(next, n64, independent), projection.output)
                assertSame(mapped, projection.output.buttons)
            }
            projection.update(raw.copy(buttons = raw.buttons - RetroPadButton.L3 + RetroPadButton.R3))
            assertSame(mapped, projection.output.buttons)
            assertEquals(0x20, projection.frame.digitalDirections)
            projection.update(raw.copy(buttons = raw.buttons - RetroPadButton.B))
            assertNotSame(mapped, projection.output.buttons)
            assertEquals(if (independent) setOf(RetroPadButton.SELECT) else setOf(RetroPadButton.L),
                projection.output.buttons)
        }
    }

    @Test fun projectionCacheMatchesStatelessContractAndReusesFrames() {
        val presentation = GameTouchPresentation.Generic
        val neutral = GameTouchInputState()
        val projection = GameTouchProjection(neutral, presentation, false)
        val first = projection.frame
        projection.update(neutral.copy())
        assertSame(first, projection.frame)
        val samples = listOf(
            neutral.copy(buttons = setOf(RetroPadButton.A, RetroPadButton.B)),
            neutral.copy(leftStick = Offset(.5f, -.25f), leftStickHeld = true),
            neutral.copy(rightStick = Offset(-1f, 0f), rightStickHeld = true),
            neutral,
        )
        for (raw in samples) {
            projection.update(raw)
            val expected = gameTouchOutputState(raw, presentation, false)
            assertEquals(expected, projection.output)
            assertEquals(gameTouchFrame(raw, expected, presentation), projection.frame)
            val frame = projection.frame
            assertSame(frame, projection.frame)
        }
    }
}
