package com.ambient.tv.ui.games

import com.ambient.tv.games.GameTouchMode
import com.ambient.tv.ui.gamepad.retro.RetroPadButton
import com.ambient.tv.ui.gamepad.retro.TouchControlStyle
import org.junit.Assert.*
import org.junit.Test

class GameTouchVectrexLayoutTest {
    @Test fun allFourNumberedButtonsStayInsideTheClusterAndReceiveTheirOwnInput() {
        val presentation = gameTouchPresentation("vectrex")
        assertEquals(listOf(RetroPadButton.A, RetroPadButton.B, RetroPadButton.X, RetroPadButton.Y), presentation.faces)
        for ((width, height) in listOf(320f to 380f, 393f to 520f, 568f to 212f, 780f to 340f)) {
            for (mode in GameTouchMode.entries) for (scale in listOf(100, 140)) for (position in listOf(0, 50, 100)) {
                val style = TouchControlStyle(scalePercent = scale, portraitPosition = position,
                    landscapePosition = position)
                val layout = gameTouchLayout(mode, width, height, width < height, style, presentation)
                val faceBounds = layout.faces.map { layout.buttons.getValue(it) }
                assertEquals(4, faceBounds.size)
                val cluster = layout.faceButtonsBounds!!
                assertTrue(cluster.left >= -.01f && cluster.right <= width + .01f)
                assertTrue(cluster.top >= -.01f && cluster.bottom <= height + .01f)
                val otherTargets = listOfNotNull(layout.dpad, layout.leftStick, layout.rightStick) +
                    layout.buttons.filterKeys { it !in layout.faces }.values
                faceBounds.forEachIndexed { index, bounds ->
                    assertTrue(bounds.width > 0f && bounds.height > 0f)
                    assertTrue(otherTargets.none { it.overlaps(bounds) })
                    assertTrue(faceBounds.drop(index + 1).none { it.overlaps(bounds) })
                    val input = GameTouchInput(layout, style)
                    assertTrue(input.press(1L, bounds.center))
                    assertEquals(setOf(layout.faces[index]), input.state.buttons)
                    assertTrue(input.release(1L))
                    assertTrue(input.state.buttons.isEmpty())
                }
                // Neighboring buttons can still be held independently by two fingers.
                val input = GameTouchInput(layout, style)
                assertTrue(input.press(1L, faceBounds[0].center))
                assertTrue(input.press(2L, faceBounds[1].center))
                assertEquals(setOf(layout.faces[0], layout.faces[1]), input.state.buttons)
                input.clear()
                assertTrue(input.state.buttons.isEmpty())
            }
        }
    }

    @Test fun threeButtonRowRetainsItsOriginalOrderAndNonOverlappingTargets() {
        val p = gameTouchPresentation("megadrive", "md3")
        val layout = gameTouchLayout(GameTouchMode.DPAD, 780f, 340f, false, presentation = p)
        assertEquals(3, layout.faces.size)
        val faces = layout.faces.map { layout.buttons.getValue(it) }
        assertTrue(faces.zipWithNext().all { (a, b) -> a.right <= b.left && a.top > b.top })
        assertTrue(faces.all { it.right <= 780f })
    }
}
