package com.ambient.tv.ui.settings

import android.content.Context
import com.ambient.tv.R
import com.ambient.tv.ui.gamepad.retro.RetroPadButton

/**
 * One vector material family for attached devices and emulated console pads.
 * No screenshots, per-brand color skins, bitmaps or independent focus animations.
 */
internal enum class InputArtworkShape { PAD, OVAL, THREE_GRIP, REMOTE, KEYBOARD, HANDHELD, DUAL_SCREEN, JOYSTICK, WII_REMOTE, SCREEN_PAD }
internal data class InputArtworkKey(
    val id: String, val label: String, val x: Float, val y: Float,
    val target: RetroPadButton? = null, val wide: Boolean = false,
    /** Both dimensions use the viewport WIDTH as their unit, keeping round keys round. */
    val widthFraction: Float = if (wide) .13f else .06f,
    val heightFraction: Float = .06f,
    /** Buttons outside the front view (e.g. rear triggers) get separate accessible controls. */
    val auxiliary: Boolean = false,
    /** Fixed key color (remote color keys, ARGB); the selection still uses the accent. */
    val color: Long? = null,
    /** Drawn as a glyph on its well only (remote ring arrows) until focused or selected. */
    val plain: Boolean = false,
)

/** Recessed area of the housing (stick wells, d-pad ring); center in viewport fractions, radius in widths. */
internal data class ArtworkWell(val x: Float, val y: Float, val radius: Float)
internal data class InputArtwork(
    val title: String,
    val shape: InputArtworkShape,
    val keys: List<InputArtworkKey>,
    val aspectRatio: Float = defaultArtworkAspectRatio(shape),
    val vectorId: String? = null,
    val wells: List<ArtworkWell> = emptyList(),
    /** Flat plus-shaped d-pad drawn on the housing; its arrow keys are [InputArtworkKey.plain]. */
    val dpad: ArtworkWell? = null,
)

private fun key(id: String, label: String, x: Float, y: Float, target: RetroPadButton? = null, wide: Boolean = false) =
    InputArtworkKey(id, label, x, y, target, wide)

private fun direction() = listOf(
    key("up", "▲", .255f, .39f, RetroPadButton.UP),
    key("down", "▼", .255f, .66f, RetroPadButton.DOWN),
    key("left", "◀", .185f, .525f, RetroPadButton.LEFT),
    key("right", "▶", .325f, .525f, RetroPadButton.RIGHT),
)

/** PC-engine controls are actual RetroPad actions, not a fictional console pad. */
private fun enginePad(title: String, faces: List<InputArtworkKey>, l: String, r: String,
    l2: String, r2: String, start: String, select: String, l3: String? = null,
    r3: String? = null, directions: List<InputArtworkKey> = direction()): InputArtwork =
    InputArtwork(title, InputArtworkShape.PAD,
        directions + faces + shoulderPair(l, r) + listOf(
            key("l2", l2, .21f, .12f, RetroPadButton.L2),
            key("r2", r2, .79f, .12f, RetroPadButton.R2),
        ) + listOfNotNull(
            l3?.let { key("l3", it, .34f, .76f, RetroPadButton.L3).copy(auxiliary = true) },
            r3?.let { key("r3", it, .66f, .76f, RetroPadButton.R3).copy(auxiliary = true) },
        ) + startSelect(start, select))

private fun snesKeys() = direction() + listOf(
    key("y", "Y", .672f, .535f, RetroPadButton.Y),
    key("x", "X", .755f, .395f, RetroPadButton.X),
    key("b", "B", .755f, .67f, RetroPadButton.B),
    key("a", "A", .84f, .535f, RetroPadButton.A),
    key("l", "L", .25f, .21f, RetroPadButton.L),
    key("r", "R", .75f, .21f, RetroPadButton.R),
    key("select", "−", .455f, .63f, RetroPadButton.SELECT),
    key("start", "+", .55f, .63f, RetroPadButton.START),
)

/** Every registered console system uses the same vector materials, not a distinct art style. */
internal val supportedConsoleArtworkIds: Set<String> = setOf(
    "nes", "snes", "gb", "gba", "megadrive", "pce", "ngp", "wswan", "lynx",
    "a2600", "vb", "n64", "psx", "nds", "n3ds", "gamecube", "wii", "wiiu",
    "psp", "dreamcast", "saturn", "ps2", "c64", "c128", "vic20", "plus4",
    "pet", "cbm2", "a7800", "a5200", "sega32x", "doom", "doom3", "quake", "quake2", "pokemini", "intellivision", "jaguar", "3do", "vectrex", "odyssey2", "colecovision",
    "arcade", "dos", "amiga", "atarist", "a800", "msx", "zxspectrum", "cpc", "pc98", "x68000", "pc88", "pcfx", "neogeo", "neogeocd", "tic80", "pico8", "wasm4",
    "wolf3d", "cavestory", "scummvm", "tombraider", "quake3", "cannonball", "flashback", "rickdangerous", "mrboom",
)

/**
 * A grouped system can expose multiple **visual** controller templates.
 * The emulator core, not this illustration, owns the actual Libretro controller mode/options.
 */
/**
 * Template names keep product names (Mega Drive, Classic Controller) but translate the
 * descriptive parts: the button count and the Wii Remote / Atari keypad qualifiers.
 */
internal fun localizedConsoleTitle(context: Context, title: String): String {
    CONSOLE_BUTTONS.matchEntire(title)?.let { match ->
        val count = match.groupValues[2].toInt()
        return context.resources.getQuantityString(R.plurals.input_artwork_buttons, count, match.groupValues[1], count)
    }
    return title
        .replace("(sideways)", "(" + context.getString(R.string.input_artwork_sideways) + ")")
        .replace("(Direct keypad)", "(" + context.getString(R.string.input_artwork_direct_keypad) + ")")
        .replace("(Keypad)", "(" + context.getString(R.string.input_artwork_keypad) + ")")
}

private val CONSOLE_BUTTONS = Regex("(.+) · (\\d+) buttons")

internal fun consoleArtworkVariants(systemId: String): List<Pair<String, String>> = when (systemId) {
    "megadrive" -> listOf(
        "md6" to "Mega Drive · 6 buttons",
        "md3" to "Mega Drive · 3 buttons",
        "sms" to "Master System · 2 buttons",
        "gg" to "Game Gear",
    )
    "sega32x" -> listOf(
        "md6" to "Mega Drive · 6 buttons",
        "md3" to "Mega Drive · 3 buttons",
    )
    "pce" -> listOf("pce2" to "PC Engine · 2 buttons", "pce6" to "PC Engine · 6 buttons")
    "3do" -> listOf("pad" to "3DO Control Pad", "flightstick" to "3DO Flightstick")
    "doom" -> listOf("modern" to "Doom · Modern", "classic" to "Doom · Classic",
        "heretic-modern" to "Heretic · Modern", "heretic-classic" to "Heretic · Classic",
        "hexen-modern" to "Hexen · Modern", "hexen-classic" to "Hexen · Classic")
    "quake" -> listOf("modern" to "Quake · Modern", "classic" to "Quake · Classic", "classic-alt" to "Quake · Classic Alt")
    "wii" -> listOf("remote" to "Wii Remote", "nunchuk" to "Wii Remote + Nunchuk",
        "sideways" to "Wii Remote (sideways)", "classic" to "Classic Controller",
        "classicpro" to "Classic Controller Pro", "gamecube" to "GameCube Controller")
    else -> emptyList()
}

private fun retroPair(left: String = "B", right: String = "A") = listOf(
    key("b", left, .735f, .62f, RetroPadButton.B),
    key("a", right, .835f, .48f, RetroPadButton.A),
)
private fun shoulderPair(l: String = "L", r: String = "R") = listOf(
    key("l", l, .24f, .22f, RetroPadButton.L),
    key("r", r, .76f, .22f, RetroPadButton.R),
)
private fun startSelect(start: String = "+", select: String = "−") = listOf(
    key("start", start, .58f, .75f, RetroPadButton.START, wide = start.length > 3),
    key("select", select, .42f, .75f, RetroPadButton.SELECT, wide = select.length > 3),
)
private fun fourFace(a: String = "A", b: String = "B", x: String = "X", y: String = "Y") = listOf(
    key("y", y, .68f, .54f, RetroPadButton.Y),
    key("x", x, .76f, .40f, RetroPadButton.X),
    key("b", b, .76f, .67f, RetroPadButton.B),
    key("a", a, .84f, .54f, RetroPadButton.A),
)
private fun sixFace(a: String = "A", b: String = "B", c: String = "C",
                    x: String = "X", y: String = "Y", z: String = "Z") = listOf(
    key("y", a, .625f, .69f, RetroPadButton.Y),
    key("b", b, .745f, .69f, RetroPadButton.B),
    key("a", c, .865f, .69f, RetroPadButton.A),
    key("l", x, .625f, .44f, RetroPadButton.L),
    key("x", y, .745f, .44f, RetroPadButton.X),
    key("r", z, .865f, .44f, RetroPadButton.R),
)
private fun retroKeyRows(): List<InputArtworkKey> = listOf(
    key("up", "↑", .23f, .35f, RetroPadButton.UP),
    key("left", "←", .15f, .49f, RetroPadButton.LEFT),
    key("right", "→", .31f, .49f, RetroPadButton.RIGHT),
    key("down", "↓", .23f, .64f, RetroPadButton.DOWN),
    key("b", "Fire", .73f, .53f, RetroPadButton.B, wide = true),
    key("a", "Fire 2", .90f, .53f, RetroPadButton.A, wide = true),
    key("select", "Shift", .42f, .78f, RetroPadButton.SELECT, wide = true),
    key("start", "Return", .60f, .78f, RetroPadButton.START, wide = true),
)

/**
 * Core platform IDs are resolved by GameSystems before this call.
 * Templates show familiar *positions*, not guaranteed core-provided button descriptors.
 * All registered systems have explicit artwork; a generic fallback handles future cores.
 */
internal fun consoleArtwork(systemId: String, variant: String = ""): InputArtwork =
    originalConsoleArtwork(systemId, variant).withConsoleVector(systemId, variant)

private fun originalConsoleArtwork(systemId: String, variant: String = ""): InputArtwork {
    val title = when (systemId) {
        "nes" -> "Nintendo Entertainment System"
        "snes" -> "Super Nintendo"
        "gb" -> "Game Boy / Game Boy Color"
        "gba" -> "Game Boy Advance"
        "megadrive" -> "Sega Mega Drive / Master System / Game Gear"
        "pce" -> "PC Engine"
        "ngp" -> "Neo Geo Pocket"
        "wswan" -> "WonderSwan"
        "lynx" -> "Atari Lynx"
        "a2600" -> "Atari 2600"
        "vb" -> "Virtual Boy"
        "n64" -> "Nintendo 64"
        "psx" -> "PlayStation"
        "nds" -> "Nintendo DS"
        "n3ds" -> "Nintendo 3DS"
        "gamecube" -> "Nintendo GameCube"
        "wii" -> "Nintendo Wii"
        "wiiu" -> "Nintendo Wii U"
        "psp" -> "PlayStation Portable"
        "dreamcast" -> "Sega Dreamcast"
        "saturn" -> "Sega Saturn"
        "ps2" -> "PlayStation 2"
        "c64" -> "Commodore 64"
        "c128" -> "Commodore 128"
        "vic20" -> "Commodore VIC-20"
        "plus4" -> "Commodore Plus/4"
        "pet" -> "Commodore PET"
        "cbm2" -> "Commodore CBM-II"
        "a7800" -> "Atari 7800"
        "a5200" -> "Atari 5200"
        "doom" -> "Doom"
        "doom3" -> "Doom 3"
        "quake" -> "Quake"
        "quake2" -> "Quake II"
        "wolf3d" -> "Wolfenstein 3D"
        "cavestory" -> "Cave Story"
        "scummvm" -> "ScummVM"
        "tombraider" -> "Tomb Raider"
        "quake3" -> "Quake III"
        "cannonball" -> "OutRun"
        "flashback" -> "Flashback"
        "rickdangerous" -> "Rick Dangerous"
        "mrboom" -> "Mr. Boom"
        "pokemini" -> "Pokémon Mini"
        "intellivision" -> "Intellivision"
        "vectrex" -> "Vectrex"
        "odyssey2" -> "Odyssey² / Videopac"
        "colecovision" -> "ColecoVision"
        "jaguar" -> "Atari Jaguar"
        "3do" -> "3DO"
        "sega32x" -> "Sega 32X"
        "arcade" -> "Arcade"
        "dos" -> "MS-DOS"
        "amiga" -> "Commodore Amiga"
        "atarist" -> "Atari ST"
        "a800" -> "Atari 8-bit"
        "msx" -> "MSX"
        "zxspectrum" -> "ZX Spectrum"
        "cpc" -> "Amstrad CPC"
        "pc98" -> "PC-98"
        "x68000" -> "X68000"
        "pc88" -> "PC-88"
        "pcfx" -> "PC-FX"
        "neogeo" -> "Neo Geo"
        "neogeocd" -> "Neo Geo CD"
        "tic80" -> "TIC-80"
        "pico8" -> "PICO-8"
        "wasm4" -> "WASM-4"
        else -> systemId.ifBlank { "Libretro RetroPad" }
    }
    return when (systemId) {
        "nes" -> InputArtwork(title, InputArtworkShape.OVAL,
            direction() + retroPair() + startSelect(start = "Start", select = "Select"))
        "snes" -> InputArtwork(title, InputArtworkShape.OVAL, snesKeys())
        "gb" -> InputArtwork(title, InputArtworkShape.HANDHELD, direction() + retroPair()
            + startSelect(start = "Start", select = "Select"))
        "gba" -> InputArtwork(title, InputArtworkShape.HANDHELD, direction() + retroPair()
            + shoulderPair() + startSelect())
        "megadrive", "sega32x" -> when (variant) {
            "md3" -> InputArtwork("$title · 3 buttons", InputArtworkShape.OVAL,
                direction() + sixFace().filter { it.id in setOf("y", "b", "a") } +
                listOf(key("start", "Start", .49f, .78f, RetroPadButton.START, true)))
            "sms" -> InputArtwork("Master System", InputArtworkShape.OVAL,
                direction() + retroPair("1", "2") + startSelect())
            "gg" -> InputArtwork("Game Gear", InputArtworkShape.HANDHELD,
                direction() + retroPair("1", "2") + startSelect())
            else -> InputArtwork("$title · 6 buttons", InputArtworkShape.OVAL,
                direction() + sixFace() +
                listOf(key("start", "Start", .49f, .78f, RetroPadButton.START, true)))
        }
        "pce" -> if (variant == "pce6") InputArtwork("$title · 6 buttons", InputArtworkShape.OVAL,
            direction() + sixFace("III", "II", "I", "VI", "V", "IV") + startSelect())
        else InputArtwork(title, InputArtworkShape.OVAL,
            direction() + retroPair("II", "I") + startSelect())
        "ngp" -> InputArtwork(title, InputArtworkShape.HANDHELD,
            direction() + retroPair() + startSelect(start = "Option", select = ""))
        "wswan" -> InputArtwork(title, InputArtworkShape.HANDHELD, listOf(
            key("up", "X▲", .25f, .38f, RetroPadButton.UP),
            key("left", "X◀", .17f, .49f, RetroPadButton.LEFT),
            key("right", "X▶", .33f, .49f, RetroPadButton.RIGHT),
            key("down", "X▼", .25f, .61f, RetroPadButton.DOWN),
            key("x", "Y▲", .47f, .38f, RetroPadButton.X),
            key("y", "Y◀", .40f, .49f, RetroPadButton.Y),
        ) + retroPair() + startSelect())
        "lynx" -> InputArtwork(title, InputArtworkShape.HANDHELD,
            direction() + retroPair("A", "B") + startSelect("Option 1", "Option 2"))
        "a2600" -> InputArtwork(title, InputArtworkShape.JOYSTICK, listOf(
            key("up", "↑", .41f, .25f, RetroPadButton.UP),
            key("left", "←", .30f, .37f, RetroPadButton.LEFT),
            key("right", "→", .52f, .37f, RetroPadButton.RIGHT),
            key("down", "↓", .41f, .48f, RetroPadButton.DOWN),
            key("b", "Fire", .74f, .72f, RetroPadButton.B, true),
            key("start", "Start", .46f, .80f, RetroPadButton.START, true),
        ))
        "vb" -> InputArtwork(title, InputArtworkShape.OVAL,
            direction() + fourFace() + shoulderPair() + startSelect())
        "n64" -> InputArtwork(title, InputArtworkShape.THREE_GRIP, direction() + listOf(
            key("b", "B", .70f, .63f, RetroPadButton.B),
            key("a", "A", .83f, .66f, RetroPadButton.A),
            key("x", "C▲", .84f, .40f, RetroPadButton.X),
            key("y", "C◀", .75f, .43f, RetroPadButton.Y),
            key("l", "L", .22f, .20f, RetroPadButton.L),
            key("r", "R", .78f, .20f, RetroPadButton.R),
            key("l2", "Z", .51f, .80f, RetroPadButton.L2),
            key("start", "Start", .51f, .37f, RetroPadButton.START, true),
        ))
        "psx", "ps2" -> InputArtwork(title, InputArtworkShape.PAD,
            direction() + fourFace(a = "○", b = "✕", x = "△", y = "□")
            + shoulderPair("L1", "R1") + listOf(
                key("l2", "L2", .21f, .12f, RetroPadButton.L2),
                key("r2", "R2", .79f, .12f, RetroPadButton.R2),
                key("start", "Start", .56f, .38f, RetroPadButton.START, true),
                key("select", "Select", .44f, .38f, RetroPadButton.SELECT, true),
            ))
        "nds", "n3ds" -> InputArtwork(title, InputArtworkShape.DUAL_SCREEN,
            listOf(
                key("up", "▲", .19f, .62f, RetroPadButton.UP),
                key("down", "▼", .19f, .76f, RetroPadButton.DOWN),
                key("left", "◀", .11f, .69f, RetroPadButton.LEFT),
                key("right", "▶", .27f, .69f, RetroPadButton.RIGHT),
                key("y", "Y", .73f, .69f, RetroPadButton.Y),
                key("x", "X", .81f, .62f, RetroPadButton.X),
                key("b", "B", .81f, .76f, RetroPadButton.B),
                key("a", "A", .89f, .69f, RetroPadButton.A),
                key("start", "+", .59f, .89f, RetroPadButton.START),
                key("select", "−", .41f, .89f, RetroPadButton.SELECT),
                key("l", "L", .20f, .16f, RetroPadButton.L).copy(auxiliary = true),
                key("r", "R", .80f, .16f, RetroPadButton.R).copy(auxiliary = true),
            ))
        "gamecube" -> InputArtwork(title, InputArtworkShape.PAD,
            direction() + listOf(
                key("b", "B", .70f, .63f, RetroPadButton.B),
                key("a", "A", .81f, .56f, RetroPadButton.A),
                key("x", "X", .88f, .46f, RetroPadButton.X),
                key("y", "Y", .75f, .40f, RetroPadButton.Y),
                key("l2", "L", .20f, .22f, RetroPadButton.L2),
                key("r2", "R", .80f, .22f, RetroPadButton.R2),
                key("r", "Z", .87f, .18f, RetroPadButton.R),
                key("l3", "L½", .35f, .78f, RetroPadButton.L3).copy(auxiliary = true),
                key("r3", "R½", .65f, .78f, RetroPadButton.R3).copy(auxiliary = true),
                key("start", "Start", .50f, .48f, RetroPadButton.START, true),
            ))
        "wii" -> when (variant) {
            "gamecube" -> originalConsoleArtwork("gamecube").copy(title = "$title · GameCube Controller")
            "classic", "classicpro" -> InputArtwork(
                if (variant == "classicpro") "$title · Classic Controller Pro" else "$title · Classic Controller",
                if (variant == "classicpro") InputArtworkShape.PAD else InputArtworkShape.OVAL,
                direction() + fourFace() + shoulderPair(
                    if (variant == "classicpro") "L" else "ZL",
                    if (variant == "classicpro") "R" else "ZR") +
                    listOf(
                        key("l2", if (variant == "classicpro") "ZL" else "L", .21f, .12f, RetroPadButton.L2),
                        key("r2", if (variant == "classicpro") "ZR" else "R", .79f, .12f, RetroPadButton.R2),
                        key("r3", "Home", .5f, .48f, RetroPadButton.R3, true)
                    ) + startSelect("+", "−"))
            "sideways" -> InputArtwork("$title · Remote (sideways)", InputArtworkShape.OVAL,
                direction() + retroPair("1", "2") + listOf(
                    key("x", "A", .68f, .27f, RetroPadButton.X).copy(auxiliary = true),
                    key("y", "B", .82f, .27f, RetroPadButton.Y).copy(auxiliary = true),
                    key("r2", "Shake", .80f, .12f, RetroPadButton.R2).copy(auxiliary = true),
                    key("r3", "Home", .5f, .48f, RetroPadButton.R3, true)
                ) + startSelect("+", "−"))
            else -> {
                val nunchuk = variant == "nunchuk"
                InputArtwork(if (nunchuk) "$title · Nunchuk" else "$title · Remote",
                    InputArtworkShape.WII_REMOTE, (listOf(
                        key("up", "▲", .50f, .265f, RetroPadButton.UP),
                        key("left", "◀", .25f, .34f, RetroPadButton.LEFT),
                        key("right", "▶", .75f, .34f, RetroPadButton.RIGHT),
                        key("down", "▼", .50f, .415f, RetroPadButton.DOWN),
                        key("a", "A", .50f, .53f, RetroPadButton.A),
                        key("b", "B", .50f, .63f, RetroPadButton.B).copy(auxiliary = true),
                        key("start", if (nunchuk) "1" else "+", if (nunchuk) .50f else .70f, if (nunchuk) .79f else .68f, RetroPadButton.START),
                        key("select", if (nunchuk) "2" else "−", if (nunchuk) .50f else .30f, if (nunchuk) .89f else .68f, RetroPadButton.SELECT),
                        key("x", if (nunchuk) "C" else "1", .50f, .79f, RetroPadButton.X).copy(auxiliary = nunchuk),
                        key("y", if (nunchuk) "Z" else "2", .50f, .89f, RetroPadButton.Y).copy(auxiliary = nunchuk),
                        key("r2", if (nunchuk) "Shake W" else "Shake", .50f, .95f, RetroPadButton.R2).copy(auxiliary = true),
                        key("r3", "Home", .50f, .68f, RetroPadButton.R3).copy(auxiliary = true)
                    ) + if (nunchuk) listOf(
                        key("l", "−", .30f, .68f, RetroPadButton.L).copy(auxiliary = true),
                        key("r", "+", .70f, .68f, RetroPadButton.R).copy(auxiliary = true),
                        key("l2", "Shake N", .25f, .95f, RetroPadButton.L2).copy(auxiliary = true)
                    ) else emptyList()).map { it.copy(widthFraction = .18f, heightFraction = .18f) })
            }
        }
        "wiiu" -> InputArtwork(title, InputArtworkShape.SCREEN_PAD,
            direction() + fourFace() + shoulderPair() + startSelect())
        "psp" -> InputArtwork(title, InputArtworkShape.HANDHELD,
            direction() + fourFace(a = "○", b = "✕", x = "△", y = "□")
                + shoulderPair() + startSelect("Start", "Select"))
        "dreamcast" -> InputArtwork(title, InputArtworkShape.SCREEN_PAD,
            direction() + fourFace() + shoulderPair("L", "R") + startSelect("Start", ""))
        "saturn" -> InputArtwork(title, InputArtworkShape.OVAL,
            // Six face buttons already occupy RetroPad L/R; keep the two actual Saturn
            // shoulders visually distinct and addressable as the available L2/R2 slots.
            direction() + sixFace() + listOf(
                key("l2", "L", .24f, .22f, RetroPadButton.L2),
                key("r2", "R", .76f, .22f, RetroPadButton.R2),
            ) + startSelect("Start", ""))
        "doom" -> when (variant) {
            "classic" -> enginePad(title, fourFace("Use", "Strafe", "Fire", "Run"),
                "Strafe L", "Strafe R", "Prev", "Next", "Menu", "Map", "Run", "180°")
            "heretic-modern" -> enginePad("Heretic", fourFace("Jump", "Run", "Use", "Center"),
                "Inv −", "Inv +", "Item", "Fire", "Menu", "Map", "Run", "180°")
            "heretic-classic" -> enginePad("Heretic", fourFace("Use", "Strafe", "Fire", "Run"),
                "Strafe L", "Strafe R", "Inv −", "Inv +", "Menu", "Map", "Run", "180°")
            "hexen-modern" -> enginePad("Hexen", fourFace("Jump", "Msg", "Item", "Use"),
                "Inv −", "Inv +", "Run", "Fire", "Menu", "Map", "Run", "180°",
                directions = direction().map { it.copy(label = when (it.target) {
                    RetroPadButton.UP -> "Fly ↑"
                    RetroPadButton.DOWN -> "Fly ↓"
                    RetroPadButton.LEFT -> "Prev"
                    else -> "Next"
                }) })
            "hexen-classic" -> enginePad("Hexen", fourFace("Use", "Strafe", "Fire", "Jump"),
                "Inv −", "Inv +", "Prev", "Next", "Menu", "Map", "Run", "Item")
            else -> enginePad(title, fourFace("Next", "Msg", "Prev", "Use"),
                "Load", "Save", "Run", "Fire", "Menu", "Map", "Run", "180°")
        }
        "quake" -> when (variant) {
            "classic" -> enginePad(title, fourFace("Weapon", "Jump", "Look", "Fire"),
                "Strafe L", "Strafe R", "Look ↑", "Look ↓", "Menu", "Run", "Down", "Swim ↑")
            "classic-alt" -> enginePad(title, fourFace("Look →", "Look ↓", "Look ↑", "Look ←"),
                "Jump", "Fire", "Run", "Next", "Menu", "Run", "Down", "Prev")
            else -> enginePad(title, fourFace("Strafe R", "Swim ↓", "Strafe L", "Swim ↑"),
                "Prev", "Next", "Jump", "Fire", "Menu", "Score")
        }
        // ECWolf: left stick moves and strafes, right stick turns.
        "wolf3d" -> enginePad(title, fourFace(a = "Fire", b = "Use", x = "Run", y = "Status"),
            "Strafe L", "Strafe R", "Prev", "Next", "Menu", "Map")
        // NXEngine: jump and fire on the face buttons, weapons on the shoulders.
        "cavestory" -> InputArtwork(title, InputArtworkShape.PAD, direction() +
            fourFace(a = "Fire", b = "Jump", x = "Map", y = "").filter { it.label.isNotEmpty() } +
            shoulderPair("Prev", "Next") + startSelect("Items", "Options"))
        // ScummVM with Ambient's defaults: the d-pad moves the cursor, A/B click.
        "scummvm" -> InputArtwork(title, InputArtworkShape.PAD, direction() +
            fourFace(a = "Click", b = "R-Click", x = "F5", y = "Esc") + shoulderPair("Space", "Enter") +
            startSelect("Menu", "Keys"))
        // OpenLara's pad layout (L2/R2 duck and dash from Tomb Raider III on).
        "tombraider" -> enginePad(title, fourFace(a = "Roll", b = "Action", x = "Weapon", y = "Jump"),
            "Look", "Walk", "Duck", "Dash", "Menu", "Items")
        // vitaQuake 3's modern layout: left stick moves, right stick looks.
        "quake3", "doom3" -> enginePad(title, fourFace(a = "Strafe R", b = "Swim ↓", x = "Strafe L", y = "Swim ↑"),
            "Prev", "Next", "Jump", "Fire", "Menu", "Score")
        "cannonball" -> enginePad(title, fourFace(a = "Gear Hi", b = "Gas", x = "Gear Lo", y = "Brake"),
            "View", "Back", "Brake", "Gas", "Start", "Coin")
        "flashback" -> InputArtwork(title, InputArtworkShape.PAD, direction() +
            fourFace(a = "Use", b = "Draw", x = "Action", y = "Items"))
        "rickdangerous" -> InputArtwork(title, InputArtworkShape.PAD, direction() +
            fourFace(a = "Jump", b = "Fire", x = "Stick", y = "Bomb") + startSelect("Pause", "−"))
        // Mr. Boom: B drops a bomb, A detonates remote bombs, X jumps (kangaroo); Select adds a bot.
        "mrboom" -> InputArtwork(title, InputArtworkShape.PAD, direction() +
            fourFace(a = "Trigger", b = "Bomb", x = "Jump", y = "").filter { it.label.isNotEmpty() } +
            startSelect("Start", "Add bot"))
        "quake2" -> enginePad(title, fourFace("OK", "Back", "", "Next").filter { it.label.isNotEmpty() },
            "Run", "Crouch", "Jump", "Fire", "Menu", "Help", r3 = "Drop",
            directions = direction().map { it.copy(label = when (it.target) {
                RetroPadButton.LEFT -> "Inv"
                RetroPadButton.RIGHT -> "Use"
                RetroPadButton.UP -> "Prev"
                else -> "Next"
            }) })
        "pokemini" -> InputArtwork(title, InputArtworkShape.HANDHELD,
            direction() + retroPair() + shoulderPair("Shake", "C") +
                listOf(key("select", "Power", .5f, .78f, RetroPadButton.SELECT, true)))
        "vectrex" -> InputArtwork(title, InputArtworkShape.PAD,
            direction() + fourFace("1", "2", "3", "4"))
        "odyssey2" -> InputArtwork(title, InputArtworkShape.JOYSTICK,
            direction() + listOf(
                key("b", "Action", .73f, .52f, RetroPadButton.B, true),
                key("x", "0", .70f, .31f, RetroPadButton.X),
                key("y", "Move KB", .57f, .30f, RetroPadButton.Y),
                key("select", "Keyboard", .43f, .79f, RetroPadButton.SELECT),
                // O2EM's keyboard handler consumes START as Return, even though its
                // input-descriptor table omits that slot. Keep it reachable on both phones.
                key("start", "Enter", .57f, .91f, RetroPadButton.START),
                key("l", "1", .22f, .18f, RetroPadButton.L),
                key("r", "2", .78f, .18f, RetroPadButton.R),
                key("l2", "3", .16f, .10f, RetroPadButton.L2),
                key("r2", "4", .84f, .10f, RetroPadButton.R2),
                key("l3", "5", .34f, .76f, RetroPadButton.L3),
                key("r3", "6", .66f, .76f, RetroPadButton.R3)))
        "colecovision" -> enginePad(title, fourFace("Red", "Yellow", "2", "1"),
            "3", "4", "5", "6", "*", "#", "7", "8")
        "jaguar" -> enginePad(title, fourFace("A", "B", "0", "C"),
            "1", "2", "3", "4", "Option", "Pause", "5", "6")
        "3do" -> InputArtwork(title, InputArtworkShape.OVAL,
            direction() + fourFace("C", "B", "P", "A") + shoulderPair("L", "R") +
                startSelect("P", "X") + if (variant == "flightstick")
                    listOf(key("r2", "Fire", .79f, .12f, RetroPadButton.R2).copy(auxiliary = true))
                else emptyList())
        "intellivision" -> InputArtwork(title, InputArtworkShape.PAD,
            direction() + fourFace("Left", "Right", "Key", "Top") + shoulderPair("Keypad", "Keypad")
                + listOf(key("l2", "Clear", .21f, .12f, RetroPadButton.L2),
                    key("r2", "Enter", .79f, .12f, RetroPadButton.R2),
                    key("l3", "0", .34f, .76f, RetroPadButton.L3),
                    key("r3", "5", .66f, .76f, RetroPadButton.R3))
                + startSelect("Pause", "Swap"))
        "c64", "c128", "vic20", "plus4", "pet", "cbm2" ->
            InputArtwork("$title · Tastatur/Joystick", InputArtworkShape.KEYBOARD, retroKeyRows())
        "a7800" -> InputArtwork(title, InputArtworkShape.JOYSTICK, listOf(
            key("up", "↑", .41f, .25f, RetroPadButton.UP),
            key("left", "←", .30f, .37f, RetroPadButton.LEFT),
            key("right", "→", .52f, .37f, RetroPadButton.RIGHT),
            key("down", "↓", .41f, .48f, RetroPadButton.DOWN),
            key("b", "Fire 1", .68f, .72f, RetroPadButton.B, true),
            key("a", "Fire 2", .82f, .72f, RetroPadButton.A, true),
            key("start", "Start", .48f, .83f, RetroPadButton.START, true),
        ))
        "a5200" -> InputArtwork(title, InputArtworkShape.JOYSTICK, listOf(
            key("up", "↑", .40f, .22f, RetroPadButton.UP),
            key("left", "←", .28f, .35f, RetroPadButton.LEFT),
            key("right", "→", .52f, .35f, RetroPadButton.RIGHT),
            key("down", "↓", .40f, .48f, RetroPadButton.DOWN),
            key("b", "Fire", .71f, .70f, RetroPadButton.B, true),
            key("a", "Fire 2", .84f, .70f, RetroPadButton.A, true),
            key("start", "Start", .46f, .83f, RetroPadButton.START, true),
        ))
        // FinalBurn Neo and MAME 2003-Plus: up to six buttons, Select inserts a coin.
        "arcade" -> InputArtwork(title, InputArtworkShape.OVAL, direction() + sixFace() + startSelect("Start", "Coin"))
        // DOSBox Pure's generic keyboard preset (games without a known mapping).
        "dos" -> InputArtwork(title, InputArtworkShape.PAD, direction() +
            fourFace(a = "Alt", b = "Ctrl", x = "Space", y = "Shift") + shoulderPair("1", "2") +
            startSelect("Enter", "Esc"))
        // PUAE's default RetroPad mapping: joystick fire buttons, Space and the on-screen keyboard.
        "amiga" -> InputArtwork(title, InputArtworkShape.JOYSTICK, direction() + listOf(
            key("b", "Fire", .73f, .62f, RetroPadButton.B, true),
            key("a", "Fire 2", .84f, .48f, RetroPadButton.A, true),
            key("x", "Space", .70f, .34f, RetroPadButton.X, true),
            key("select", "Keyboard", .43f, .79f, RetroPadButton.SELECT, true),
        ))
        // Hatari: joystick fire on B, the second and third buttons on Y and A.
        "atarist" -> InputArtwork(title, InputArtworkShape.JOYSTICK, direction() + listOf(
            key("b", "Fire", .73f, .62f, RetroPadButton.B, true),
            key("y", "2", .62f, .48f, RetroPadButton.Y),
            key("a", "3", .84f, .48f, RetroPadButton.A),
        ))
        // Atari800: console keys on Start/Select/L, common keys on the face buttons.
        "a800" -> InputArtwork(title, InputArtworkShape.JOYSTICK, direction() + listOf(
            key("b", "Fire", .73f, .62f, RetroPadButton.B, true),
            key("y", "Space", .62f, .40f, RetroPadButton.Y, true),
            key("x", "Return", .80f, .34f, RetroPadButton.X, true),
            key("l", "Option", .24f, .22f, RetroPadButton.L, true),
            key("l2", "Esc", .16f, .10f, RetroPadButton.L2),
            key("r2", "Help", .84f, .10f, RetroPadButton.R2),
        ) + startSelect("Start", "Select"))
        // fMSX's default joystick mapping with function keys on the remaining buttons.
        "msx" -> InputArtwork(title, InputArtworkShape.PAD, direction() +
            fourFace(a = "Fire A", b = "Fire B", x = "F3", y = "Space") + shoulderPair("F4", "F5") +
            startSelect("F1", "F2"))
        "zxspectrum" -> InputArtwork(title, InputArtworkShape.JOYSTICK, direction() + listOf(
            key("b", "Fire", .73f, .62f, RetroPadButton.B, true),
        ))
        "cpc" -> InputArtwork(title, InputArtworkShape.JOYSTICK, direction() + listOf(
            key("b", "Fire 1", .73f, .62f, RetroPadButton.B, true),
            key("a", "Fire 2", .84f, .48f, RetroPadButton.A, true),
        ))
        // Geolith and NeoCD: the Neo Geo A/B/C/D layout on the RetroPad face buttons.
        "neogeo", "neogeocd" -> InputArtwork(title, InputArtworkShape.PAD, direction() +
            fourFace(a = "B", b = "A", x = "D", y = "C") + startSelect("Start", "Select"))
        // Fantasy consoles name their own buttons; these are the cores' RetroPad bindings.
        "tic80" -> InputArtwork(title, InputArtworkShape.PAD, direction() + fourFace(a = "B", b = "A", x = "Y", y = "X"))
        "pico8" -> InputArtwork(title, InputArtworkShape.HANDHELD, direction() + retroPair(left = "X", right = "O"))
        "wasm4" -> InputArtwork(title, InputArtworkShape.HANDHELD, direction() + retroPair(left = "Z", right = "X"))
        // Beetle PC-FX: six buttons I-VI, Run and Select.
        "pcfx" -> InputArtwork(title, InputArtworkShape.PAD, direction() +
            fourFace(a = "I", b = "II", x = "III", y = "IV") + shoulderPair("V", "VI") + startSelect("Run", "Select"))
        else -> InputArtwork(title, InputArtworkShape.PAD, snesKeys())
    }
}

