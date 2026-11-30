package com.ambient.tv.ui.games

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import com.ambient.tv.ui.gamepad.retro.RetroPadButton
import com.ambient.tv.games.GameTouchMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GameTouchControlsTest {
    @Test fun dpadSupportsDiagonalsAndReturnsNeutralAtCenter() {
        val size = IntSize(100, 100)
        assertEquals(emptySet<RetroPadButton>(), touchDpadDirections(Offset(50f, 50f), size))
        assertEquals(setOf(RetroPadButton.LEFT, RetroPadButton.UP), touchDpadDirections(Offset(0f, 0f), size))
        assertEquals(setOf(RetroPadButton.RIGHT, RetroPadButton.DOWN), touchDpadDirections(Offset(99f, 99f), size))
        assertEquals(setOf(RetroPadButton.UP), touchDpadDirections(Offset(50f, 0f), size))
    }

    @Test fun touchSticksClampAndReturnToCenter() {
        val size = IntSize(100, 100)
        assertEquals(Offset.Zero, touchStickAxes(Offset(50f, 50f), size))
        val topLeft = touchStickAxes(Offset(-200f, -200f), size)
        assertTrue(topLeft.x in -1f..0f)
        assertTrue(topLeft.y in -1f..0f)
        assertTrue(topLeft.getDistance() <= 1.01f)
        assertEquals(Offset.Zero, touchStickAxes(Offset.Zero, IntSize.Zero))
    }

    @Test fun invalidOrCollapsedConstraintsNeverCreateTouchTargets() {
        val style = com.ambient.tv.ui.gamepad.retro.TouchControlStyle()
        val p = GameTouchPresentation.Generic
        val invalid = listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY,
            -1f, 0f, .5f, Float.MAX_VALUE)
        for (size in invalid) {
            assertEquals(0f, gameTouchDeckHeight(GameTouchMode.DUAL, size, style, p), 0f)
            assertEquals(0f, gamePortraitDeckHeight(GameTouchMode.DUAL, size, 500f, 1f, style, p), 0f)
            assertEquals(0f, gamePortraitDeckHeight(GameTouchMode.DUAL, 360f, size, 1f, style, p), 0f)
            for (mode in GameTouchMode.entries) for (portrait in listOf(true, false)) {
                for ((width, height) in listOf(size to 380f, 568f to size)) {
                    val result = gameTouchLayout(mode, width, height, portrait, style, p)
                    assertTrue(result.buttons.isEmpty() && result.faces.isEmpty())
                    assertEquals(null, result.dpad)
                    assertEquals(null, result.leftStick)
                    assertEquals(null, result.rightStick)
                }
            }
        }
        // A valid viewport still yields controls immediately after the transient collapse.
        assertTrue(gameTouchLayout(GameTouchMode.DUAL, 360f, 420f, true, style, p).buttons.isNotEmpty())
    }

    @Test fun portraitDeckKeepsEveryControlReachableAndSeparateOnNarrowPhones() {
        for (width in listOf(320f, 360f, 393f, 480f)) {
            for (mode in GameTouchMode.entries) {
                assertUsableLayout(mode, width, gameTouchDeckHeight(mode, width), portrait = true)
            }
        }
    }

    @Test fun portraitPlayerCompactsDeckToFitFullWidthBeforeShrinkingThePicture() {
        val style = com.ambient.tv.ui.gamepad.retro.TouchControlStyle(scalePercent = 140)
        for (width in listOf(320f, 360f, 393f)) {
            for (mode in GameTouchMode.entries) {
                val presentation = GameTouchPresentation.Generic
                val height = 680f
                val aspect = 4f / 3f
                val deck = gamePortraitDeckHeight(mode, width, height, aspect, style, presentation)
                val picture = gamePictureBounds(width, height - deck, aspect)
                assertEquals(0f, picture.left, .001f)
                assertEquals(width, picture.right, .001f)
                assertTrue(deck <= gameTouchDeckHeight(mode, width, style, presentation))
                val layout = gameTouchLayout(mode, width, deck, true, style, presentation)
                val targets = listOfNotNull(layout.dpad, layout.leftStick, layout.rightStick) + layout.buttons.values
                assertTrue(targets.isNotEmpty())
                targets.forEach {
                    assertTrue(it.left >= -.01f && it.right <= width + .01f)
                    assertTrue(it.top >= -.01f && it.bottom <= deck + .01f)
                    assertTrue(it.width >= 35.99f && it.height >= 35.99f)
                }
            }
        }
    }

    @Test fun portraitPlayerDoesNotNeedlesslyCompactDeckOrCollapseControlsForTallContent() {
        val mode = GameTouchMode.DUAL
        val style = com.ambient.tv.ui.gamepad.retro.TouchControlStyle()
        val p = GameTouchPresentation.Generic
        val preferred = gameTouchDeckHeight(mode, 360f, style, p)
        assertEquals(preferred, gamePortraitDeckHeight(mode, 360f, 1000f, 4f / 3f, style, p), .001f)
        val compact = gamePortraitDeckHeight(mode, 360f, 500f, 3f / 4f, style, p)
        assertTrue(compact in 200f..499f)
        assertEquals(0f, gamePortraitDeckHeight(mode, 0f, 500f, 1f, style, p), .001f)
    }

    @Test fun landscapeTargetsDoNotCoverTheMenuOrEachOther() {
        for ((width, height) in listOf(568f to 212f, 568f to 240f, 640f to 280f, 780f to 340f)) {
            for (mode in GameTouchMode.entries) {
                val layout = assertUsableLayout(mode, width, height, portrait = false)
                val menu = androidx.compose.ui.geometry.Rect(12f, 12f, 60f, 60f)
                assertTrue(layout.buttons.values.none { it.overlaps(menu) })
                assertTrue(listOfNotNull(layout.dpad, layout.leftStick, layout.rightStick).none { it.overlaps(menu) })
            }
        }
    }

    @Test fun shortRemotePortraitDeckStillFitsDualStickAndUtilityButtons() {
        for (width in listOf(320f, 360f, 393f)) {
            for (mode in GameTouchMode.entries) {
                assertUsableLayout(mode, width, 380f, portrait = true)
            }
        }
    }

    private fun assertUsableLayout(mode: GameTouchMode, width: Float, height: Float, portrait: Boolean): GameTouchLayout {
        val layout = gameTouchLayout(mode, width, height, portrait)
        val targets = listOfNotNull(layout.dpad, layout.leftStick, layout.rightStick) + layout.buttons.values
        targets.forEach { bounds ->
            assertTrue("$mode $width x $height: $bounds is clipped",
                bounds.left >= 0f && bounds.top >= 0f && bounds.right <= width && bounds.bottom <= height)
            assertTrue("$mode: undersized target $bounds", bounds.width >= 48f && bounds.height >= 48f)
        }
        targets.forEachIndexed { index, bounds ->
            targets.drop(index + 1).forEach { other ->
                assertTrue("$mode $width x $height: $bounds covers $other", !bounds.overlaps(other))
            }
        }
        return layout
    }
}
