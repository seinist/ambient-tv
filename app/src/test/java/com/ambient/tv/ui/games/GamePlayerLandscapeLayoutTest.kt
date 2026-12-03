package com.ambient.tv.ui.games

import androidx.compose.ui.geometry.Rect
import com.ambient.tv.games.GameTouchMode
import com.ambient.tv.ui.gamepad.retro.TouchControlStyle
import com.ambient.tv.ui.settings.supportedConsoleArtworkIds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GamePlayerLandscapeLayoutTest {
    @Test fun ordinaryControllerGamesFitTheEntireLandscapeAreaRegardlessOfReservedControls() {
        for ((width, height) in listOf(640f to 360f, 800f to 360f, 960f to 400f)) {
            for (aspect in listOf(4f / 3f, 16f / 9f, 3f / 4f, 3f)) {
                val plan = gamePlayerLandscapeLayout(GameTouchMode.DUAL, width, height, aspect, true)
                val viewport = gameLandscapeViewport(width, height, aspect, true, false, plan.surface)
                assertEquals(gamePictureBounds(width, height, aspect), viewport)
                assertEquals(aspect, viewport.width / viewport.height, .001f)
                if (aspect <= width / height) {
                    assertEquals(0f, viewport.top, .001f)
                    assertEquals(height, viewport.bottom, .001f)
                }
                assertEquals(plan.surface, gameLandscapeViewport(width, height, aspect, true, true, plan.surface))
                assertEquals(Rect(0f, 0f, width, height),
                    gameLandscapeViewport(width, height, aspect, false, false, plan.surface))
            }
        }
    }

    @Test fun dualScreenHandheldsUseTheFullWidthSideBySideAndKeepStackedScreens() {
        for ((width, height) in listOf(640f to 360f, 880f to 400f, 960f to 400f)) {
            for (touch in listOf(true, false)) {
                // Side by side (two 256x192 screens): wider than the area between the controls.
                val wide = gamePlayerLandscapeLayout(GameTouchMode.DUAL, width, height, 8f / 3f, touch)
                val full = gameLandscapeViewport(width, height, 8f / 3f, true, true, wide.surface, pointerUnderControls = true)
                assertEquals(gamePictureBounds(width, height, 8f / 3f), full)
                assertTrue(full.width > wide.surface.width)
                // Other pointer systems keep their unobstructed surface.
                assertEquals(wide.surface, gameLandscapeViewport(width, height, 8f / 3f, true, true, wide.surface))
                // Stacked screens are height-bound: same picture as the unobstructed surface.
                for (stacked in listOf(2f / 3f, 400f / 480f)) {
                    val plan = gamePlayerLandscapeLayout(GameTouchMode.DUAL, width, height, stacked, touch)
                    val viewport = gameLandscapeViewport(width, height, stacked, true, true, plan.surface, pointerUnderControls = true)
                    assertEquals(plan.surface.width, viewport.width, .01f)
                    assertEquals(plan.surface.height, viewport.height, .01f)
                    assertEquals(plan.surface.center.x, viewport.center.x, .01f)
                    assertEquals(plan.surface.center.y, viewport.center.y, .01f)
                }
            }
        }
    }

    @Test fun landscapeIntegerScalingUsesFullAreaWithoutChangingWholeNumberRules() {
        val plan = gamePlayerLandscapeLayout(GameTouchMode.DUAL, 640f, 360f, 4f / 3f, true, fitSurface = false)
        val viewport = gameLandscapeViewport(640f, 360f, 4f / 3f, false, false, plan.surface)
        assertEquals(Rect(0f, 0f, 640f, 360f), viewport)
        val area = androidx.compose.ui.unit.IntRect(0, 0, 640, 360)
        val frame = GameContentFrame(240, 160)
        assertEquals(androidx.compose.ui.unit.IntRect(80, 20, 560, 340),
            gameIntegerPictureBounds(area, frame, false, 3f / 2f))
        assertEquals(androidx.compose.ui.unit.IntRect(50, 0, 590, 360),
            gameIntegerPictureBounds(area, frame, true, 3f / 2f))
        assertEquals(plan.surface, gameLandscapeViewport(640f, 360f, 4f / 3f, false, true, plan.surface))
    }

    @Test fun snesUsesTheFullLandscapeHeightAndExposesAmbientBehindSideControls() {
        val plan = gamePlayerLandscapeLayout(GameTouchMode.DPAD, 800f, 360f, 4f / 3f,
            touchEnabled = true, presentation = gameTouchPresentation("snes"))
        assertEquals(Rect(160f, 0f, 640f, 360f), plan.surface)
        val controls = listOfNotNull(plan.controls.dpad, plan.controls.faceButtonsBounds) +
            plan.controls.buttons.filterKeys { it !in plan.controls.faces }.values + plan.menu
        controls.forEach { assertFalse("The native surface hides a side control's ambient background: $it",
            it.overlaps(plan.surface)) }
    }

    @Test fun aspectChangesFitTheActualPictureIncludingRotatedAndWideContent() {
        for (aspect in listOf(4f / 3f, 8f / 7f, 1f, 3f / 2f, 16f / 10f, 16f / 9f, 3f / 4f)) {
            for (touch in listOf(false, true)) {
                val plan = gamePlayerLandscapeLayout(GameTouchMode.DPAD, 960f, 400f, aspect,
                    touchEnabled = touch, presentation = gameTouchPresentation("snes"))
                assertEquals(aspect, plan.surface.width / plan.surface.height, .0001f)
                assertEquals(480f, plan.surface.center.x, .001f)
                assertEquals(200f, plan.surface.center.y, .001f)
                assertTrue(plan.surface.height <= 400f + .001f)
                if (aspect <= 3f / 2f) assertEquals(400f, plan.surface.height, .001f)
                assertFalse(plan.menu.overlaps(plan.surface))
            }
        }
        assertEquals(gamePictureBounds(640f, 360f, 4f / 3f), gamePictureBounds(640f, 360f, Float.NaN))
        assertEquals(gamePictureBounds(640f, 360f, 4f / 3f), gamePictureBounds(640f, 360f, 0f))
    }

    @Test fun allSideUtilityTargetsRemainReachableWithoutCoveringThePictureOrOtherControls() {
        for ((width, height) in listOf(568f to 212f, 568f to 240f, 640f to 280f,
            568f to 320f, 640f to 360f, 800f to 360f, 960f to 480f)) {
            for (mode in GameTouchMode.entries) for (scale in listOf(100, 125, 140)) {
                for (presentation in listOf(GameTouchPresentation.Generic, gameTouchPresentation("snes"),
                    gameTouchPresentation("nes"), gameTouchPresentation("megadrive", "md6"),
                    gameTouchPresentation("n64"), gameTouchPresentation("wii"), gameTouchPresentation("n3ds"))) {
                    for (position in listOf(0, 100)) for (aspect in listOf(4f / 3f, 16f / 9f, 1f, 3f / 4f)) {
                        val plan = gamePlayerLandscapeLayout(mode, width, height, aspect, true,
                            TouchControlStyle(scalePercent = scale, landscapePosition = position), presentation)
                        val label = "$mode $width x $height scale=$scale position=$position aspect=$aspect ${presentation.shape}"
                        assertUsable(plan, width, height, label)
                    }
                }
            }
        }
    }

    @Test fun shortDualLayoutKeepsEveryButtonAndUsesTheSameInputRouter() {
        val plan = gamePlayerLandscapeLayout(GameTouchMode.DUAL, 568f, 212f, 4f / 3f, true)
        val original = gameTouchLayout(GameTouchMode.DUAL, 568f, 212f, false)
        assertEquals(original.buttons.keys, plan.controls.buttons.keys)
        assertEquals(96f, plan.controls.leftStick!!.width, .001f)
        assertEquals(96f, plan.controls.rightStick!!.width, .001f)
        val input = GameTouchInput(plan.controls)
        for ((button, bounds) in plan.controls.buttons) {
            input.press(1, bounds.center)
            assertEquals("Wrong input at compact $button", setOf(button), input.state.buttons)
            input.release(1)
            assertTrue(input.state.buttons.isEmpty())
        }
    }

    @Test fun integerScalingRetainsTheWholeCentralAreaForSourcePixels() {
        val presentation = gameTouchPresentation("snes")
        val fitted = gamePlayerLandscapeLayout(GameTouchMode.DPAD, 800f, 360f, 4f / 3f,
            true, presentation = presentation)
        val integer = gamePlayerLandscapeLayout(GameTouchMode.DPAD, 800f, 360f, 4f / 3f,
            true, presentation = presentation, fitSurface = false)
        assertEquals(360f, integer.surface.height, .001f)
        // The entire integer-scaling area must also exclude touch receivers, even when
        // that means a wide source frame has to fall back to fractional scaling.
        assertTrue(integer.surface.width >= fitted.surface.width)
        assertTrue(integer.surface.width < 640f)
        assertEquals(1, minOf(integer.surface.width / 320f, integer.surface.height / 224f).toInt())
        assertNoViewportOverlap(integer, "integer SNES")
        assertFalse(integer.menu.overlaps(integer.surface))
    }

    @Test fun allRegisteredConsoleVariantsReserveEveryTouchReceiverInBothScalingModes() {
        val presentations = listOf(GameTouchPresentation.Generic) +
            supportedConsoleArtworkIds.sorted().flatMap { system ->
                (listOf("") + gameTouchVariants(system).map { it.first }).distinct()
                    .map { gameTouchPresentation(system, it) }
            }
        for (presentation in presentations) for (mode in GameTouchMode.entries) {
            for ((width, height) in listOf(320f to 160f, 568f to 212f, 640f to 280f, 800f to 360f, 960f to 480f)) {
                for (scale in listOf(100, 140)) for (position in listOf(0, 100)) {
                    for (fit in listOf(false, true)) {
                        val plan = gamePlayerLandscapeLayout(mode, width, height, 16f / 9f, true,
                            TouchControlStyle(scalePercent = scale, landscapePosition = position),
                            presentation, fitSurface = fit)
                        val label = "${presentation.labels} $mode $width x $height $scale $position $fit"
                        assertNoViewportOverlap(plan, label)
                    }
                }
            }
        }
    }

    private fun assertNoViewportOverlap(plan: GamePlayerLandscapeLayout, label: String) {
        assertTrue("$label has no picture", plan.surface.width > 0f && plan.surface.height > 0f)
        val pad = plan.controls
        val receivers = listOfNotNull(pad.dpad, pad.leftStick, pad.rightStick, pad.faceButtonsBounds) +
            pad.buttons.values + listOf(plan.menu, plan.showTouch)
        receivers.forEach {
            assertFalse("$label touch receiver $it overlaps viewport ${plan.surface}", it.overlaps(plan.surface))
        }
    }

    private fun assertUsable(plan: GamePlayerLandscapeLayout, width: Float, height: Float, label: String) {
        assertTrue("$label has no picture", plan.surface.width > 0f && plan.surface.height > 0f)
        assertTrue("$label picture is clipped", inside(plan.surface, width, height))
        assertNoViewportOverlap(plan, label)
        val pad = plan.controls
        val utilities = pad.buttons.filterKeys { it !in pad.faces }.values + plan.menu
        utilities.forEach { assertFalse("$label utility $it covers the picture", it.overlaps(plan.surface)) }
        val targets = listOfNotNull(pad.dpad, pad.leftStick, pad.rightStick) + pad.buttons.values + plan.menu
        targets.forEach {
            assertTrue("$label target $it is clipped", inside(it, width, height))
            assertTrue("$label lost a 48 dp target: $it", it.width >= 47.999f && it.height >= 47.999f)
        }
        // The face cluster owns its inter-button rolling sectors too.
        val receivers = listOfNotNull(pad.dpad, pad.leftStick, pad.rightStick, pad.faceButtonsBounds) + utilities
        receivers.forEachIndexed { index, bounds -> receivers.drop(index + 1).forEach { other ->
            assertFalse("$label $bounds overlaps $other", bounds.overlaps(other))
        } }
        assertTrue("$label restore control is clipped", inside(plan.showTouch, width, height))
        assertFalse("$label restore control covers picture", plan.showTouch.overlaps(plan.surface))
        assertFalse("$label restore control covers menu", plan.showTouch.overlaps(plan.menu))
    }

    private fun inside(rect: Rect, width: Float, height: Float) = rect.left >= -.001f &&
        rect.top >= -.001f && rect.right <= width + .001f && rect.bottom <= height + .001f
}
