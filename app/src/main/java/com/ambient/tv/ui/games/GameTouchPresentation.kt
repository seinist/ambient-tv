package com.ambient.tv.ui.games

import com.ambient.tv.ui.gamepad.retro.RetroPadButton
import com.ambient.tv.games.GameTouchMode
import com.ambient.tv.ui.settings.consoleArtwork
import com.ambient.tv.ui.settings.consoleArtworkVariants

internal enum class GameTouchFaceShape { DIAMOND, PAIR, ROW, SIX, SINGLE }

/** One presentation contract for the editor, the playing phone and the phone controlling a TV. */
internal data class GameTouchPresentation(
    val labels: Map<RetroPadButton, String>,
    val faces: List<RetroPadButton>,
    val shape: GameTouchFaceShape,
    /** Optional original-console positions in the three-by-three thumb grid. */
    val faceGrid: Map<RetroPadButton, Pair<Int, Int>> = emptyMap(),
    /** The N64 C buttons are logical controls, not additional RetroPad buttons. */
    val n64: Boolean = false,
    /** Original dual-analog pads also have an independent digital directional pad. */
    val dualDpad: Boolean = false,
    /** Relative drawing sizes inside non-overlapping touch targets. */
    val faceVisualScale: Map<RetroPadButton, Float> = emptyMap(),
    val stickLabels: List<String> = listOf("L", "R"),
    val preferredMode: GameTouchMode? = null,
    val digitalJoystick: Boolean = false,
    val ovalFaces: Set<RetroPadButton> = emptySet(),
    val dpadActions: Map<RetroPadButton, String> = emptyMap(),
    /** Optional digital keypad directions carried on the two analog axes. */
    val stickActions: List<Map<RetroPadButton, String>> = emptyList(),
) {
    companion object {
        val Generic = GameTouchPresentation(
            RetroPadButton.entries.associateWith { when (it) {
                RetroPadButton.L -> "L1"
                RetroPadButton.R -> "R1"
                else -> it.key.uppercase(java.util.Locale.ROOT)
            } },
            listOf(RetroPadButton.X, RetroPadButton.Y, RetroPadButton.A, RetroPadButton.B),
            GameTouchFaceShape.DIAMOND,
        )
    }
}

internal fun gameTouchVariants(systemId: String): List<Pair<String, String>> = when (systemId) {
    "a5200" -> listOf("osk" to "Atari 5200 (Keypad)", "keymap" to "Atari 5200 (Direct keypad)")
    "psx" -> listOf("dualshock" to "DualShock", "digital" to "Digital Controller")
    "n3ds" -> listOf("old3ds" to "Nintendo 3DS", "new3ds" to "New Nintendo 3DS")
    "saturn" -> listOf("digital" to "Saturn Control Pad", "analog" to "Saturn 3D Control Pad")
    "wii" -> consoleArtworkVariants(systemId)
    else -> consoleArtworkVariants(systemId)
}

/** Automatic variants for combined systems use the actual ROM extension, not the parent folder. */
internal fun gameTouchVariant(systemId: String?, variant: String, filename: String? = null,
    actions: Map<RetroPadButton, String> = emptyMap()): String {
    if (systemId == null || (variant.isNotEmpty() && variant != "auto")) return variant
    if (systemId == "megadrive") {
        when (filename?.substringAfterLast('.', "")?.lowercase(java.util.Locale.ROOT)) {
            "sms", "sg" -> return "sms"
            "gg" -> return "gg"
        }
    }
    // Only these systems infer a variant by searching descriptor labels. Fixed layouts
    // and slot-specific selectors must not scan or normalize every core action.
    val names = when (systemId) {
        "megadrive", "a5200", "pce", "n3ds", "psx", "doom", "wii" ->
            actions.values.map { it.lowercase(java.util.Locale.ROOT) }
        else -> emptyList()
    }
    fun has(name: String) = name in names
    return when (systemId) {
        "megadrive" -> if (has("mode") || has("z")) "md6" else if (actions.isNotEmpty()) "md3" else "md6"
        "a5200" -> if (has("numpad 9")) "keymap" else "osk"
        "pce" -> if (has("vi")) "pce6" else "pce2"
        "n3ds" -> if (has("zl") || has("zr")) "new3ds" else "old3ds"
        "psx" -> if (actions.isNotEmpty() && !has("l3") && !has("r3")) "digital" else "dualshock"
        "3do" -> if (actions[RetroPadButton.R2].equals("Fire", true)) "flightstick" else "pad"
        "doom" -> {
            val classic = actions[RetroPadButton.X].equals("Fire", true)
            when {
                actions[RetroPadButton.R3].equals("Use Inventory Item", true) -> "hexen-classic"
                has("fly up") -> "hexen-modern"
                classic && has("cycle inventory left") -> "heretic-classic"
                has("use inventory item") -> "heretic-modern"
                classic -> "classic"
                else -> "modern"
            }
        }
        "quake" -> when {
            actions[RetroPadButton.B].equals("Jump", true) -> "classic"
            actions[RetroPadButton.B].equals("Look Down", true) -> "classic-alt"
            else -> "modern"
        }
        "wii" -> when {
            has("c") && has("z") -> "nunchuk"
            // Classic and Pro expose the same names at DIFFERENT RetroPad slots.
            actions[RetroPadButton.L2].equals("ZL", true) &&
                actions[RetroPadButton.R2].equals("ZR", true) -> "classicpro"
            actions[RetroPadButton.L].equals("ZL", true) &&
                actions[RetroPadButton.R].equals("ZR", true) -> "classic"
            has("l-analog") && has("r-analog") -> "gamecube"
            actions[RetroPadButton.B] == "1" -> "sideways"
            else -> "remote"
        }
        else -> variant
    }
}


internal fun gameTouchPresentation(systemId: String?, variant: String = ""): GameTouchPresentation {
    if (systemId.isNullOrBlank() || variant == "retropad") return GameTouchPresentation.Generic
    val variants = gameTouchVariants(systemId)
    val automatic = gameTouchVariant(systemId, variant)
    val selected = variants.firstOrNull { it.first == automatic }?.first ?: variants.firstOrNull()?.first.orEmpty()
    if (systemId == "wii" && selected == "gamecube") return gameTouchPresentation("gamecube")
    val labels = consoleArtwork(systemId, selected).keys.mapNotNull { key ->
        key.target?.takeIf { key.label.isNotBlank() }?.let { it to key.label }
    }.toMap().toMutableMap()
    // The settings artwork abbreviates small Start/Select slots as +/−. The touch capsules have
    // room for the names printed on the pad; only Wii and Wii U really label them + and −.
    if (systemId !in setOf("wii", "wiiu")) {
        for (utility in listOf(RetroPadButton.START, RetroPadButton.SELECT)) {
            if (labels[utility] in setOf("+", "−", "-")) labels[utility] = when {
                utility == RetroPadButton.SELECT -> "Select"
                systemId == "pce" -> "Run"
                else -> "Start"
            }
        }
    }
    // Original N64 uses A/B and a separate four-direction C cluster. Both registered
    // N64 cores use RetroPad B/Y for A/B and right-stick axes for standard C input.
    // L3/R3 here are visual slot identifiers only; the input projector consumes them.
    if (systemId == "n64") {
        labels.remove(RetroPadButton.A)
        labels.remove(RetroPadButton.X)
        labels.remove(RetroPadButton.Y)
        labels[RetroPadButton.B] = "A"
        labels[RetroPadButton.Y] = "B"
        return directionalFacePresentation(labels, RetroPadButton.Y, RetroPadButton.B,
            RetroPadButton.X, RetroPadButton.L3, RetroPadButton.R3, RetroPadButton.A, n64 = true)
    }
    // The pinned Beetle cores expose these second directional groups as digital inputs.
    if (systemId == "vb") {
        labels.remove(RetroPadButton.X)
        labels.remove(RetroPadButton.Y)
        return directionalFacePresentation(labels, RetroPadButton.B, RetroPadButton.A,
            RetroPadButton.L2, RetroPadButton.R2, RetroPadButton.R3, RetroPadButton.L3)
    }
    if (systemId == "wswan") {
        labels.remove(RetroPadButton.X)
        labels.remove(RetroPadButton.Y)
        labels[RetroPadButton.SELECT] = "Rotate"
        return directionalFacePresentation(labels, RetroPadButton.B, RetroPadButton.A,
            RetroPadButton.R2, RetroPadButton.L, RetroPadButton.R, RetroPadButton.L2)
    }
    // These controls follow the core input contract, not the illustration's auxiliary slots.
    fun replaceButtons(vararg keys: Pair<RetroPadButton, String>) {
        labels.keys.retainAll(setOf(RetroPadButton.UP, RetroPadButton.DOWN, RetroPadButton.LEFT, RetroPadButton.RIGHT))
        labels.putAll(keys)
    }
    when (systemId) {
        "a5200" -> {
            replaceButtons(RetroPadButton.A to "Fire 1", RetroPadButton.B to "Fire 2",
                RetroPadButton.X to "#", RetroPadButton.Y to "*", RetroPadButton.L to if (selected == "keymap") "9" else "Keypad",
                RetroPadButton.R to "0", RetroPadButton.L2 to "3", RetroPadButton.R2 to "1",
                RetroPadButton.L3 to "7", RetroPadButton.R3 to "5", RetroPadButton.SELECT to "Pause",
                RetroPadButton.START to "Start")
        }
        "c64", "c128", "vic20", "plus4", "pet", "cbm2" -> {
            replaceButtons(RetroPadButton.B to "Fire", RetroPadButton.A to "Fire 2",
                RetroPadButton.X to "Space", RetroPadButton.SELECT to "Keyboard",
                RetroPadButton.START to "Return", RetroPadButton.L2 to "Run/Stop",
                RetroPadButton.R2 to "Return", RetroPadButton.Y to "Shift")
            return GameTouchPresentation(labels, listOf(RetroPadButton.Y, RetroPadButton.X, RetroPadButton.B, RetroPadButton.A),
                GameTouchFaceShape.DIAMOND, digitalJoystick = true)
        }
        "lynx" -> {
            replaceButtons(RetroPadButton.B to "B", RetroPadButton.A to "A",
                RetroPadButton.START to "Pause", RetroPadButton.L to "Option 1", RetroPadButton.R to "Option 2",
                RetroPadButton.SELECT to "Rotate")
        }
        "megadrive" -> when (selected) {
            "sms" -> { labels.remove(RetroPadButton.SELECT); labels[RetroPadButton.START] = "Pause" }
            "gg" -> { labels.remove(RetroPadButton.SELECT); labels[RetroPadButton.START] = "Start" }
            "md6" -> labels[RetroPadButton.SELECT] = "Mode"
        }
        "n3ds" -> if (selected == "new3ds") {
            labels[RetroPadButton.L2] = "ZL"
            labels[RetroPadButton.R2] = "ZR"
        }
        "wii" -> {
            when (selected) {
                "classic", "classicpro" -> replaceButtons(
                    RetroPadButton.B to "B", RetroPadButton.A to "A", RetroPadButton.X to "X", RetroPadButton.Y to "Y",
                    RetroPadButton.START to "+", RetroPadButton.SELECT to "−",
                    RetroPadButton.L to if (selected == "classic") "ZL" else "L",
                    RetroPadButton.R to if (selected == "classic") "ZR" else "R",
                    RetroPadButton.L2 to if (selected == "classic") "L" else "ZL",
                    RetroPadButton.R2 to if (selected == "classic") "R" else "ZR", RetroPadButton.R3 to "Home")
                "nunchuk" -> replaceButtons(RetroPadButton.A to "A", RetroPadButton.B to "B",
                    RetroPadButton.X to "C", RetroPadButton.Y to "Z", RetroPadButton.SELECT to "2",
                    RetroPadButton.START to "1", RetroPadButton.L to "−", RetroPadButton.R to "+",
                    RetroPadButton.L2 to "Shake N", RetroPadButton.R2 to "Shake W", RetroPadButton.R3 to "Home")
                "sideways" -> replaceButtons(RetroPadButton.B to "1", RetroPadButton.A to "2",
                    RetroPadButton.Y to "B", RetroPadButton.X to "A", RetroPadButton.SELECT to "−",
                    RetroPadButton.START to "+", RetroPadButton.R2 to "Shake", RetroPadButton.R3 to "Home")
                else -> replaceButtons(RetroPadButton.B to "B", RetroPadButton.A to "A",
                    RetroPadButton.Y to "2", RetroPadButton.X to "1", RetroPadButton.SELECT to "−",
                    RetroPadButton.START to "+", RetroPadButton.R2 to "Shake", RetroPadButton.R3 to "Home")
            }
        }
    }
    if (systemId == "gamecube") {
        labels.remove(RetroPadButton.L)
        labels[RetroPadButton.R] = "Z"
        labels[RetroPadButton.L2] = "L"
        labels[RetroPadButton.R2] = "R"
        labels[RetroPadButton.L3] = "L½"
        labels[RetroPadButton.R3] = "R½"
        val grid = linkedMapOf(RetroPadButton.Y to (1 to 0), RetroPadButton.B to (0 to 1),
            RetroPadButton.A to (1 to 1), RetroPadButton.X to (2 to 1))
        return GameTouchPresentation(labels, grid.keys.toList(), GameTouchFaceShape.ROW, grid,
            dualDpad = true, faceVisualScale = mapOf(RetroPadButton.B to .72f,
                RetroPadButton.X to .83f, RetroPadButton.Y to .83f), stickLabels = listOf("L", "C"),
            preferredMode = GameTouchMode.DUAL, ovalFaces = setOf(RetroPadButton.X, RetroPadButton.Y))
    }
    if (systemId == "wiiu") {
        labels[RetroPadButton.L2] = "ZL"
        labels[RetroPadButton.R2] = "ZR"
    }
    // Only physical controllers with clickable sticks need L3/R3.
    if (systemId in setOf("psx", "ps2", "wiiu") && selected != "digital") {
        labels[RetroPadButton.L3] = if (systemId == "wiiu") "Home" else "L3"
        labels[RetroPadButton.R3] = "R3"
    }
    if (systemId == "vectrex") return GameTouchPresentation(labels,
        listOf(RetroPadButton.A, RetroPadButton.B, RetroPadButton.X, RetroPadButton.Y),
        GameTouchFaceShape.ROW, preferredMode = GameTouchMode.ANALOG, stickLabels = listOf("Stick", ""))
    if (systemId == "colecovision") return GameTouchPresentation(labels,
        listOf(RetroPadButton.Y, RetroPadButton.X, RetroPadButton.B, RetroPadButton.A), GameTouchFaceShape.DIAMOND,
        dualDpad = true, preferredMode = GameTouchMode.DUAL,
        stickActions = listOf(mapOf(RetroPadButton.UP to "9", RetroPadButton.RIGHT to "0"),
            mapOf(RetroPadButton.UP to "Purple", RetroPadButton.RIGHT to "Blue")))
    if (systemId == "jaguar") return GameTouchPresentation(labels,
        listOf(RetroPadButton.Y, RetroPadButton.X, RetroPadButton.B, RetroPadButton.A), GameTouchFaceShape.DIAMOND,
        dualDpad = true, preferredMode = GameTouchMode.DUAL,
        stickActions = listOf(mapOf(RetroPadButton.LEFT to "7", RetroPadButton.UP to "8", RetroPadButton.RIGHT to "9"),
            mapOf(RetroPadButton.LEFT to "*", RetroPadButton.RIGHT to "#")))
    val engineClassic = systemId in setOf("doom", "quake") && selected.contains("classic")
    val engineDual = systemId in setOf("doom", "doom3", "quake", "quake2", "quake3", "wolf3d") && !engineClassic
    val six = systemId == "saturn" || systemId == "arcade" ||
        (systemId in setOf("megadrive", "sega32x") && selected == "md6") ||
        (systemId == "pce" && selected == "pce6")
    val faceOrder = if (six) listOf(RetroPadButton.L, RetroPadButton.X, RetroPadButton.R,
        RetroPadButton.Y, RetroPadButton.B, RetroPadButton.A)
    else listOf(RetroPadButton.Y, RetroPadButton.X, RetroPadButton.B, RetroPadButton.A)
    val faces = faceOrder.filter { it in labels }
    return GameTouchPresentation(labels, faces, when (faces.size) {
        1 -> GameTouchFaceShape.SINGLE
        2 -> GameTouchFaceShape.PAIR
        3 -> GameTouchFaceShape.ROW
        6 -> GameTouchFaceShape.SIX
        else -> GameTouchFaceShape.DIAMOND
    }, dualDpad = (systemId in setOf("psx", "ps2", "wiiu") && selected != "digital") ||
        systemId == "n3ds" && selected == "new3ds" || systemId == "wii" && selected in setOf("classic", "classicpro") ||
            engineDual || systemId == "intellivision" || systemId == "3do" && selected == "flightstick",
        preferredMode = when {
            systemId == "3do" -> if (selected == "flightstick") GameTouchMode.DUAL else GameTouchMode.DPAD
            engineClassic || systemId in setOf("pokemini", "odyssey2") -> GameTouchMode.DPAD
            engineDual || systemId == "intellivision" -> GameTouchMode.DUAL
            systemId == "a5200" -> GameTouchMode.HYBRID
            systemId == "psx" && selected == "digital" -> GameTouchMode.DPAD
            systemId == "saturn" && selected == "analog" -> GameTouchMode.HYBRID
            systemId == "n3ds" && selected == "new3ds" -> GameTouchMode.DUAL
            systemId == "wii" && selected in setOf("classic", "classicpro") -> GameTouchMode.DUAL
            systemId == "wii" && selected == "nunchuk" -> GameTouchMode.HYBRID
            systemId == "wii" -> GameTouchMode.DPAD
            else -> null
        },
        digitalJoystick = systemId in setOf("ngp", "a2600", "a7800", "odyssey2", "amiga", "atarist", "a800", "zxspectrum", "cpc"),
        stickLabels = when (systemId) {
            "n3ds" -> listOf("○", "C")
            "intellivision" -> listOf("Disc", "1–9")
            "doom", "doom3", "quake", "quake2", "quake3" -> listOf("Move", "Look")
            "wolf3d" -> listOf("Move", "Turn")
            else -> listOf("L", "R")
        }, dpadActions = if (systemId == "quake2" || systemId == "doom" && selected == "hexen-modern")
            labels.filterKeys { it in setOf(RetroPadButton.UP, RetroPadButton.DOWN, RetroPadButton.LEFT, RetroPadButton.RIGHT) }
        else emptyMap())
}

/** Four directional keys and two action keys with explicit positions, rather than a generic diamond. */
private fun directionalFacePresentation(
    labels: MutableMap<RetroPadButton, String>,
    leftAction: RetroPadButton,
    rightAction: RetroPadButton,
    up: RetroPadButton,
    left: RetroPadButton,
    right: RetroPadButton,
    down: RetroPadButton,
    n64: Boolean = false,
): GameTouchPresentation {
    labels[up] = "▲"
    labels[left] = "◀"
    labels[right] = "▶"
    labels[down] = "▼"
    val grid = linkedMapOf(up to (1 to 0), left to (0 to 1), right to (2 to 1),
        leftAction to (0 to 2), down to (1 to 2), rightAction to (2 to 2))
    return GameTouchPresentation(labels, grid.keys.toList(), GameTouchFaceShape.SIX, grid, n64,
        stickLabels = if (n64) listOf("", "C") else listOf("L", "R"))
}
