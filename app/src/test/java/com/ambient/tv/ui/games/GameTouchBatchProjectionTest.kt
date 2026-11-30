package com.ambient.tv.ui.games

import androidx.compose.ui.geometry.Offset
import com.ambient.tv.ui.gamepad.retro.RetroPadButton
import org.junit.Assert.*
import org.junit.Test

class GameTouchBatchProjectionTest {
    @Test fun eventAndCancellationPublishOnlyTheFinalCombinedContactState() {
        val layout = gameTouchLayout(GameTouchMode.DPAD, 400f, 300f, false)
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
        val layout = gameTouchLayout(GameTouchMode.DPAD, 400f, 300f, false)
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
