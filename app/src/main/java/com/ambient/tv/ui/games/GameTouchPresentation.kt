package com.ambient.tv.ui.games

import com.ambient.tv.ui.gamepad.retro.RetroPadButton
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

internal fun gameTouchVariants(systemId: String): List<Pair<String, String>> = consoleArtworkVariants(systemId)

internal fun gameTouchPresentation(systemId: String?, variant: String = ""): GameTouchPresentation {
    if (systemId.isNullOrBlank() || variant == "retropad") return GameTouchPresentation.Generic
    val variants = consoleArtworkVariants(systemId)
    val selected = variants.firstOrNull { it.first == variant }?.first ?: variants.firstOrNull()?.first.orEmpty()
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
    if (systemId == "gamecube") {
        val grid = linkedMapOf(RetroPadButton.Y to (1 to 0), RetroPadButton.B to (0 to 1),
            RetroPadButton.A to (1 to 1), RetroPadButton.X to (2 to 1))
        return GameTouchPresentation(labels, grid.keys.toList(), GameTouchFaceShape.ROW, grid,
            dualDpad = true, faceVisualScale = mapOf(RetroPadButton.B to .72f,
                RetroPadButton.X to .83f, RetroPadButton.Y to .83f), stickLabels = listOf("L", "C"))
    }
    if (systemId == "wiiu") {
        labels[RetroPadButton.L2] = "ZL"
        labels[RetroPadButton.R2] = "ZR"
    }
    // Only physical controllers with clickable sticks need L3/R3.
    if (systemId in setOf("psx", "ps2", "wiiu")) {
        labels[RetroPadButton.L3] = "L3"
        labels[RetroPadButton.R3] = "R3"
    }
    val six = systemId == "saturn" ||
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
    }, dualDpad = systemId in setOf("psx", "ps2", "wiiu"),
        stickLabels = if (systemId == "n3ds") listOf("○", "C") else listOf("L", "R"))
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
