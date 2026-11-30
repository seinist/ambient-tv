package com.ambient.tv.ui.games

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.ambient.tv.games.GameTouchMode
import com.ambient.tv.ui.gamepad.retro.RetroInputConfig
import com.ambient.tv.ui.gamepad.retro.RetroPadButton
import com.ambient.tv.ui.gamepad.retro.TouchControlStyle
import com.ambient.tv.ui.settings.supportedConsoleArtworkIds
import org.junit.Assert.*
import org.junit.Test

class GameTouchCustomizationTest {
    @Test fun sharedStyleAndSystemVariantsRoundTripThroughTheExistingBackupEnvelope() {
        val config = RetroInputConfig(touchStyle = TouchControlStyle(130, 50, 0, 50, 20, 2, true, buttonHaptics = true),
            touchVariants = mapOf("megadrive" to "md3", "n64" to "retropad"))
        assertEquals(config, RetroInputConfig.decode(config.encode()))
        assertEquals(TouchControlStyle(), RetroInputConfig.decode(emptyMap()).touchStyle)
        assertEquals(TouchControlStyle(), TouchControlStyle.decode("100,75,0,0,NaN,1,1"))
        assertEquals(TouchControlStyle(140, 25, 0, 100, 35, 0, true),
            TouchControlStyle.decode("999,-20,-10,200,50,-1,1"))
    }

    @Test fun oldTouchPreferencesKeepTheirValuesAndLeaveButtonHapticsOff() {
        val previous = TouchControlStyle(130, 50, 0, 50, 20, 2, true)
        val restored = RetroInputConfig.decode(mapOf("touch_style" to "130,50,0,50,20,2,1")).touchStyle
        assertEquals(previous, restored)
        assertFalse(restored.buttonHaptics)
        assertFalse(TouchControlStyle().buttonHaptics)
        assertEquals(previous, TouchControlStyle.decode(previous.encode()))
        assertEquals(previous.copy(buttonHaptics = true), TouchControlStyle.decode("130,50,0,50,20,2,1,1"))
        for (invalid in listOf("130,50,0,50,20,2,1,2", "130,50,0,50,20,2,1,-1",
            "130,50,0,50,20,2,1,true", "130,50,0,50,20,2,1,1,0")) {
            assertEquals(TouchControlStyle(), TouchControlStyle.decode(invalid))
        }
    }

    @Test fun portableSettingsKeepTheLegacyTouchWireValueForOlderPairedClients() {
        val legacy = TouchControlStyle(130, 50, 0, 50, 20, 2, true)
        for (enabled in listOf(false, true)) {
            val config = RetroInputConfig(touchStyle = legacy.copy(buttonHaptics = enabled))
            val encoded = config.encode()
            assertEquals("130,50,0,50,20,2,1", encoded["touch_style"])
            assertEquals(if (enabled) "1" else "0", encoded["touch_button_haptics"])
            assertEquals(config, RetroInputConfig.decode(encoded))
            // An older client reads this unchanged seven-field value and ignores the new key.
            assertEquals(legacy, TouchControlStyle.decode(encoded.getValue("touch_style")))
        }
        assertFalse(RetroInputConfig.decode(mapOf("touch_style" to "130,50,0,50,20,2,1",
            "touch_button_haptics" to "invalid")).touchStyle.buttonHaptics)
    }

    @Test fun consoleFacesUseTheEditorTargetsAndRecognizableLabels() {
        val nes = gameTouchPresentation("nes")
        assertEquals(listOf(RetroPadButton.B, RetroPadButton.A), nes.faces)
        assertEquals(GameTouchFaceShape.PAIR, nes.shape)
        assertFalse(nes.labels.containsKey(RetroPadButton.L2))
        val ps = gameTouchPresentation("psx")
        assertEquals("✕", ps.labels[RetroPadButton.B])
        assertEquals("△", ps.labels[RetroPadButton.X])
        val sega = gameTouchPresentation("megadrive", "md6")
        assertEquals(GameTouchFaceShape.SIX, sega.shape)
        assertEquals("A", sega.labels[RetroPadButton.Y])
        assertEquals("X", sega.labels[RetroPadButton.L])
        assertEquals("Z", sega.labels[RetroPadButton.R])
        assertEquals(3, gameTouchPresentation("megadrive", "md3").faces.size)
        assertEquals(2, gameTouchPresentation("megadrive", "sms").faces.size)
        assertEquals(GameTouchPresentation.Generic, gameTouchPresentation("nes", "retropad"))
    }

    @Test fun allConsoleTargetsRemainReachableAcrossSizeAndPositionExtremes() {
        var cases = 0
        for (system in supportedConsoleArtworkIds) {
            for (variant in listOf("") + gameTouchVariants(system).map { it.first }) {
                for (mode in GameTouchMode.entries) {
                    for ((width, height) in listOf(320f to 380f, 393f to 520f, 480f to 700f,
                        568f to 212f, 780f to 340f, 980f to 480f)) {
                        val portrait = width < height
                        for (scale in listOf(100, 140)) for (position in listOf(0, 50, 100)) {
                            val style = TouchControlStyle(scalePercent = scale, portraitPosition = position,
                                landscapePosition = position)
                            val layout = gameTouchLayout(mode, width, height, portrait, style,
                                gameTouchPresentation(system, variant))
                            val targets = listOfNotNull(layout.dpad, layout.leftStick, layout.rightStick) + layout.buttons.values
                            targets.forEach { bounds ->
                                assertTrue("$system/$variant $mode $width x $height scale=$scale $position: $bounds",
                                    bounds.left >= -.01f && bounds.top >= -.01f && bounds.right <= width + .01f && bounds.bottom <= height + .01f)
                                assertTrue(bounds.width >= 47.99f && bounds.height >= 47.99f)
                            }
                            targets.forEachIndexed { index, bounds -> targets.drop(index + 1).forEach { other ->
                                assertFalse("$system/$variant $mode $width x $height scale=$scale $position: $bounds overlaps $other",
                                    bounds.overlaps(other))
                            } }
                            if (!portrait) {
                                val menu = Rect(12f, 12f, 60f, 60f)
                                assertTrue(targets.none { it.overlaps(menu) })
                            }
                            cases++
                        }
                    }
                }
            }
        }
        assertTrue(cases >= 5_000)
    }

    @Test fun portraitStartSelectShareTheShoulderRowWhenThereIsRoom() {
        val snes = gameTouchPresentation("snes")
        val height = gameTouchDeckHeight(GameTouchMode.DPAD, 360f, presentation = snes)
        val layout = gameTouchLayout(GameTouchMode.DPAD, 360f, height, true, presentation = snes)
        val l = layout.buttons.getValue(RetroPadButton.L)
        val r = layout.buttons.getValue(RetroPadButton.R)
        val select = layout.buttons.getValue(RetroPadButton.SELECT)
        val start = layout.buttons.getValue(RetroPadButton.START)
        // One row under the clusters: L, Select, Start, R; centred, and no extra bottom row.
        for (utility in listOf(select, start)) assertEquals(l.top, utility.top, .01f)
        assertTrue(l.right <= select.left && select.right <= start.left && start.right <= r.left)
        assertEquals(180f, (select.left + start.right) / 2f, .5f)
        assertEquals(height - 8f, maxOf(l.bottom, r.bottom, start.bottom), .5f)
        // PlayStation-style pads with four shoulders keep a separate row on narrow phones only.
        val ps = gameTouchPresentation("psx")
        assertTrue(gameTouchDeckHeight(GameTouchMode.DPAD, 360f, presentation = ps) > height)
        assertEquals(gameTouchDeckHeight(GameTouchMode.DPAD, 412f, presentation = snes),
            gameTouchDeckHeight(GameTouchMode.DPAD, 412f, presentation = ps), .5f)
        // Artwork shorthand becomes the printed names; Wii keeps its real + and −.
        assertEquals("Start", snes.labels[RetroPadButton.START])
        assertEquals("Select", snes.labels[RetroPadButton.SELECT])
        assertEquals("+", gameTouchPresentation("wii").labels[RetroPadButton.START])
    }

    @Test fun twoAndSixFacePadsSupportRollingChordsWithoutPhantomButtons() {
        for ((system, variant) in listOf("nes" to "", "megadrive" to "md3", "megadrive" to "md6")) {
            val layout = gameTouchLayout(GameTouchMode.DPAD, 360f, 380f, true,
                presentation = gameTouchPresentation(system, variant))
            val input = GameTouchInput(layout)
            val first = layout.faces[0]
            val second = layout.faces[1]
            val a = layout.buttons.getValue(first).center
            val b = layout.buttons.getValue(second).center
            input.press(1, a)
            assertEquals(setOf(first), input.state.buttons)
            input.move(1, (a + b) / 2f)
            assertEquals(setOf(first, second), input.state.buttons)
            input.move(1, b)
            assertEquals(setOf(second), input.state.buttons)
            input.release(1)
            assertTrue(input.state.buttons.isEmpty())
        }
    }

    @Test fun userDeadzoneAndDiagonalWidthChangeOnlyTheirInputAreas() {
        val layout = gameTouchLayout(GameTouchMode.HYBRID, 360f, 450f, true)
        val narrow = GameTouchInput(layout, TouchControlStyle(stickDeadzonePercent = 30, diagonalSensitivity = 0))
        val wide = GameTouchInput(layout, TouchControlStyle(stickDeadzonePercent = 0, diagonalSensitivity = 2))
        val stick = layout.leftStick!!
        val nearCenter = stick.center + Offset(stick.width * .08f, 0f)
        narrow.press(1, nearCenter); wide.press(1, nearCenter)
        assertEquals(Offset.Zero, narrow.state.leftStick)
        assertTrue(wide.state.leftStick.x > 0f)
        val direction = layout.dpad!!.let { it.center + Offset(it.width * .4f, it.height * .2f) }
        narrow.press(2, direction); wide.press(2, direction)
        assertEquals(setOf(RetroPadButton.RIGHT), narrow.state.buttons)
        assertEquals(setOf(RetroPadButton.RIGHT, RetroPadButton.DOWN), wide.state.buttons)
    }

    @Test fun originalN64HasSixFaceKeysAndProjectsEveryDirectionWithoutPhantomButtons() {
        val n64 = gameTouchPresentation("n64")
        assertTrue(n64.n64)
        assertEquals(6, n64.faces.size)
        assertEquals("A", n64.labels[RetroPadButton.B])
        assertEquals("B", n64.labels[RetroPadButton.Y])
        val directions = mapOf(
            RetroPadButton.X to Offset(0f, -1f),
            RetroPadButton.A to Offset(0f, 1f),
            RetroPadButton.L3 to Offset(-1f, 0f),
            RetroPadButton.R3 to Offset(1f, 0f),
        )
        for ((key, axis) in directions) {
            val raw = GameTouchInputState(buttons = setOf(key, RetroPadButton.B))
            val projected = gameTouchOutputState(raw, n64, false)
            assertEquals(setOf(RetroPadButton.B), projected.buttons)
            assertEquals(axis, projected.rightStick)
        }
        val diagonal = GameTouchInputState(buttons = setOf(RetroPadButton.X, RetroPadButton.R3))
        assertEquals(Offset(1f, -1f), gameTouchOutputState(diagonal, n64, false).rightStick)
        assertEquals(GameTouchInputState(), gameTouchOutputState(GameTouchInputState(), n64, false))
        val alternate = GameTouchInputState(buttons = setOf(RetroPadButton.L3, RetroPadButton.L, RetroPadButton.R))
        val projectedAlternate = gameTouchOutputState(alternate, n64, true)
        assertEquals(setOf(RetroPadButton.SELECT, RetroPadButton.R2), projectedAlternate.buttons)
        assertEquals(Offset(-1f, 0f), projectedAlternate.rightStick)
        val generic = gameTouchPresentation("n64", "retropad")
        assertFalse(generic.n64)
        assertEquals(diagonal, gameTouchOutputState(diagonal, generic, false))
    }

    @Test fun originalDirectionGroupsAndAnalogDefaultsAreSystemSpecific() {
        assertEquals(GameTouchMode.HYBRID, GameTouchMode.defaultForSystem("n64"))
        assertEquals(GameTouchMode.HYBRID, GameTouchMode.defaultForSystem("psp"))
        assertEquals(GameTouchMode.HYBRID, GameTouchMode.defaultForSystem("dreamcast"))
        assertEquals(GameTouchMode.DPAD, GameTouchMode.defaultForSystem("snes"))
        assertEquals(GameTouchMode.DPAD, GameTouchMode.defaultForSystem("nds"))
        assertEquals(GameTouchMode.ANALOG, GameTouchMode.defaultForSystem("a5200"))
        for (system in listOf("n64", "vb", "wswan")) {
            val p = gameTouchPresentation(system)
            assertEquals(6, p.faces.size)
            assertEquals(6, p.faceGrid.values.toSet().size)
            assertTrue(listOf("▲", "▼", "◀", "▶").all { it in p.labels.values })
        }
        val wiiu = gameTouchPresentation("wiiu")
        assertEquals("ZL", wiiu.labels[RetroPadButton.L2])
        assertEquals("ZR", wiiu.labels[RetroPadButton.R2])
    }

    @Test fun controllerProfileInheritanceAndBackupRoundTripPreserveExplicitOriginal() {
        val gameKey = "game/save-key"
        val defaults = RetroInputConfig().withTouchVariant(null, variant = "retropad")
        assertEquals("retropad", defaults.touchVariant("n64"))
        val system = defaults.withTouchVariant("n64", variant = "auto")
        assertEquals("auto", system.touchVariant("n64", gameKey))
        assertEquals("retropad", system.touchVariant("snes"))
        val game = system.withTouchVariant("n64", gameKey, "retropad")
        assertEquals("retropad", game.touchVariant("n64", gameKey))
        assertEquals("auto", game.touchVariant("n64", "other"))
        assertEquals(game, RetroInputConfig.decode(game.encode()))
        assertEquals("auto", game.withTouchVariant("n64", gameKey, "").touchVariant("n64", gameKey))
        assertEquals("retropad", system.withTouchVariant("n64", variant = "").touchVariant("n64"))
    }

    @Test fun originalDualAnalogPadsRetainDigitalDirectionAndBothAnalogAxes() {
        for (system in listOf("psx", "ps2", "gamecube", "wiiu")) {
            val p = gameTouchPresentation(system)
            assertTrue(system, p.dualDpad)
            for ((width, height) in listOf(360f to 460f, 800f to 360f, 568f to 212f)) {
                val layout = if (width < height) gameTouchLayout(GameTouchMode.DUAL, width, height, true,
                    presentation = p) else gamePlayerLandscapeLayout(GameTouchMode.DUAL, width, height, 4f / 3f,
                    true, presentation = p).controls
                val dpad = layout.dpad!!
                val left = layout.leftStick!!
                val right = layout.rightStick!!
                assertFalse(dpad.overlaps(left))
                assertFalse(dpad.overlaps(right))
                assertFalse(left.overlaps(right))
                val input = GameTouchInput(layout)
                input.press(1, dpad.center + Offset(0f, -dpad.height * .4f))
                input.press(2, left.center + Offset(left.width * .4f, 0f))
                input.press(3, right.center + Offset(0f, right.height * .4f))
                assertTrue(RetroPadButton.UP in input.state.buttons)
                assertTrue(input.state.leftStick.x > 0f)
                assertTrue(input.state.rightStick.y > 0f)
                input.clear()
                assertEquals(GameTouchInputState(), input.state)
            }
        }
        assertFalse(gameTouchPresentation("gamecube", "retropad").dualDpad)
    }

    @Test fun vectrexOdysseyAndColecoProfilesUseNativeInputSlots() {
        val vecx = gameTouchPresentation("vectrex")
        assertEquals(GameTouchMode.ANALOG, vecx.preferredMode)
        assertEquals("1", vecx.labels[RetroPadButton.A])
        assertEquals("4", vecx.labels[RetroPadButton.Y])
        val o2 = gameTouchPresentation("odyssey2")
        assertEquals(GameTouchMode.DPAD, o2.preferredMode)
        assertEquals("Action", o2.labels[RetroPadButton.B])
        assertEquals("Keyboard", o2.labels[RetroPadButton.SELECT])
        assertEquals("6", o2.labels[RetroPadButton.R3])
        val coleco = gameTouchPresentation("colecovision")
        assertEquals(GameTouchMode.DUAL, coleco.preferredMode)
        assertTrue(coleco.dualDpad)
        assertEquals("Red", coleco.labels[RetroPadButton.A])
        assertEquals("Yellow", coleco.labels[RetroPadButton.B])
        assertEquals("*", coleco.labels[RetroPadButton.START])
        assertEquals("#", coleco.labels[RetroPadButton.SELECT])
        assertEquals("9", coleco.stickActions[0][RetroPadButton.UP])
        assertEquals("0", coleco.stickActions[0][RetroPadButton.RIGHT])
        assertEquals("Blue", coleco.stickActions[1][RetroPadButton.RIGHT])
    }

    @Test fun newCoreProfilesExposeTheirActualInputsAndAutomaticVariants() {
        val doom = gameTouchPresentation("doom")
        assertEquals(GameTouchMode.DUAL, doom.preferredMode)
        assertEquals("Fire", doom.labels[RetroPadButton.R2])
        assertEquals("Use", doom.labels[RetroPadButton.Y])
        assertEquals("classic", gameTouchVariant("doom", "auto", actions = mapOf(RetroPadButton.X to "Fire")))
        assertEquals(GameTouchMode.DPAD, gameTouchPresentation("doom", "classic").preferredMode)
        assertEquals("heretic-modern", gameTouchVariant("doom", "auto",
            actions = mapOf(RetroPadButton.L2 to "Use Inventory Item")))
        assertEquals("hexen-modern", gameTouchVariant("doom", "auto",
            actions = mapOf(RetroPadButton.UP to "Fly Up")))
        assertEquals("Fly ↑", gameTouchPresentation("doom", "hexen-modern").dpadActions[RetroPadButton.UP])
        val quake = gameTouchPresentation("quake")
        assertEquals("Swim ↑", quake.labels[RetroPadButton.Y])
        assertEquals("classic-alt", gameTouchVariant("quake", "auto",
            actions = mapOf(RetroPadButton.B to "Look Down")))
        assertEquals("Jump", gameTouchPresentation("quake", "classic").labels[RetroPadButton.B])
        val quake2 = gameTouchPresentation("quake2")
        assertEquals("Inv", quake2.dpadActions[RetroPadButton.LEFT])
        assertEquals("Use", quake2.dpadActions[RetroPadButton.RIGHT])
        assertFalse(RetroPadButton.X in quake2.labels)
        val mini = gameTouchPresentation("pokemini")
        assertEquals(GameTouchMode.DPAD, mini.preferredMode)
        assertEquals("Shake", mini.labels[RetroPadButton.L])
        assertEquals("Power", mini.labels[RetroPadButton.SELECT])
        assertEquals(setOf(RetroPadButton.A, RetroPadButton.B), mini.faces.toSet())
        val intv = gameTouchPresentation("intellivision")
        assertEquals(listOf("Disc", "1–9"), intv.stickLabels)
        assertEquals("Left", intv.labels[RetroPadButton.A])
        assertEquals("Right", intv.labels[RetroPadButton.B])
        assertEquals("Keypad", intv.labels[RetroPadButton.L])
        assertEquals("Enter", intv.labels[RetroPadButton.R2])
        for (system in listOf("doom", "quake", "quake2", "pokemini", "intellivision")) {
            for (variant in listOf("") + gameTouchVariants(system).map { it.first }) {
                val p = gameTouchPresentation(system, variant)
                assertNotEquals(GameTouchPresentation.Generic, p)
                val mode = p.preferredMode ?: GameTouchMode.DPAD
                val layout = gameTouchLayout(mode, 393f, 520f, true, presentation = p)
                assertEquals(p.labels.keys - setOf(RetroPadButton.UP, RetroPadButton.DOWN,
                    RetroPadButton.LEFT, RetroPadButton.RIGHT), layout.buttons.keys)
            }
        }
    }

    @Test fun wiiExtensionsUseTheActualDolphinButtonSlotsOnBothTouchSurfaces() {
        assertEquals("classic", gameTouchVariant("wii", "auto", actions = mapOf(
            RetroPadButton.L to "ZL", RetroPadButton.R to "ZR")))
        assertEquals("classicpro", gameTouchVariant("wii", "auto", actions = mapOf(
            RetroPadButton.L2 to "ZL", RetroPadButton.R2 to "ZR")))
        assertEquals("gamecube", gameTouchVariant("wii", "auto", actions = mapOf(
            RetroPadButton.L3 to "L-Analog", RetroPadButton.R3 to "R-Analog")))
        assertEquals(gameTouchPresentation("gamecube"), gameTouchPresentation("wii", "gamecube"))
        assertEquals(GameTouchMode.DPAD, gameTouchPresentation("wii", "sideways").preferredMode)
        assertEquals(GameTouchMode.HYBRID, gameTouchPresentation("wii", "nunchuk").preferredMode)
        for (variant in listOf("remote", "sideways", "nunchuk", "classic", "classicpro")) {
            val artwork = com.ambient.tv.ui.settings.consoleArtwork("wii", variant)
            val touch = gameTouchPresentation("wii", variant)
            for (key in artwork.keys.filter { it.target != null && it.target !in setOf(
                    RetroPadButton.UP, RetroPadButton.DOWN, RetroPadButton.LEFT, RetroPadButton.RIGHT) }) {
                // Both paths describe the same input slot, including triggers and extension keys.
                val expected = when (key.label) {
                    "Shake W" -> if (variant == "remote") "Shake" else "Shake W"
                    else -> key.label
                }
                assertEquals("$variant/${key.id}", expected, touch.labels[key.target!!])
            }
        }
    }

    @Test fun variantDefaultsAndSpecialControllerButtonsFollowTheCoreContract() {
        assertEquals("sms", gameTouchVariant("megadrive", "auto", "game.sms"))
        assertEquals("gg", gameTouchVariant("megadrive", "auto", "game.gg"))
        assertEquals("md6", gameTouchVariant("megadrive", "md6", "game.sms"))
        assertEquals(GameTouchMode.DPAD, gameTouchPresentation("psx", "digital").preferredMode)
        assertFalse(gameTouchPresentation("psx", "digital").dualDpad)
        assertEquals(GameTouchMode.DUAL, gameTouchPresentation("n3ds", "new3ds").preferredMode)
        assertEquals("ZL", gameTouchPresentation("n3ds", "new3ds").labels[RetroPadButton.L2])
        assertEquals("Home", gameTouchPresentation("wii", "remote").labels[RetroPadButton.R3])
        assertEquals("C", gameTouchPresentation("wii", "nunchuk").labels[RetroPadButton.X])
        assertEquals("Keypad", gameTouchPresentation("a5200", "osk").labels[RetroPadButton.L])
        assertEquals("9", gameTouchPresentation("a5200", "keymap").labels[RetroPadButton.L])
        assertEquals("Fire 1", gameTouchPresentation("a5200").labels[RetroPadButton.A])
        for (system in listOf("c64", "c128", "vic20", "plus4", "pet", "cbm2")) {
            val p = gameTouchPresentation(system)
            assertTrue(p.digitalJoystick)
            assertEquals("Keyboard", p.labels[RetroPadButton.SELECT])
        }
    }
}
