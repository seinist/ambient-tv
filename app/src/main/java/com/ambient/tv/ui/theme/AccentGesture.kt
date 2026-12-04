package com.ambient.tv.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * The light gesture of the optional accent motion, chosen independently of the material.
 * Every gesture draws on any material and any outline; [AccentStyle.gesture] keeps the
 * historic pairing for the default "match the material" choice.
 */
enum class AccentGesture(val key: String) {
    BREATH("breath"),
    SHEEN("sheen"),
    GLINT("glint"),
    FLASH("flash"),
    HALO("halo"),
    IRIDESCENCE("iridescence"),
    LAMP("lamp"),
    SPARKLE("sparkle"),
    SMOKE("smoke"),
    GLOSS("gloss"),
    ENGRAVING("engraving"),
    NAP("nap"),
    SPARK("spark"),
    BRUSHED("brushed");

    companion object {
        /** Stored key of the default choice: each material keeps its own gesture. */
        const val MATCH_MATERIAL = "material"

        /** Null for "match the material"; unknown keys fall back to it. */
        fun choiceFromKey(key: String?): AccentGesture? = entries.firstOrNull { it.key == key }

        /** Normalized stored key: a known gesture or [MATCH_MATERIAL]. */
        fun normalizedKey(key: String?): String = choiceFromKey(key)?.key ?: MATCH_MATERIAL

        fun resolve(choiceKey: String?, style: AccentStyle): AccentGesture = choiceFromKey(choiceKey) ?: style.gesture
    }
}

/** The gesture each material shows when the motion choice matches the material. */
val AccentStyle.gesture: AccentGesture
    get() = when (this) {
        AccentStyle.LIGHT -> AccentGesture.BREATH
        AccentStyle.SATIN -> AccentGesture.SHEEN
        AccentStyle.GLASS -> AccentGesture.GLINT
        AccentStyle.CHROME -> AccentGesture.FLASH
        AccentStyle.GLOW -> AccentGesture.HALO
        AccentStyle.PEARL -> AccentGesture.IRIDESCENCE
        AccentStyle.CERAMIC -> AccentGesture.LAMP
        AccentStyle.FACET -> AccentGesture.SPARKLE
        AccentStyle.SMOKE -> AccentGesture.SMOKE
        AccentStyle.LACQUER -> AccentGesture.GLOSS
        AccentStyle.GUILLOCHE -> AccentGesture.ENGRAVING
        AccentStyle.VELVET -> AccentGesture.NAP
        AccentStyle.FILIGREE -> AccentGesture.SPARK
        AccentStyle.ANODIZED -> AccentGesture.BRUSHED
    }

/** Stored gesture choice; null follows [LocalAccentStyle]. */
val LocalAccentGestureChoice = staticCompositionLocalOf<AccentGesture?> { null }

/** The gesture that focused controls animate with under the current material. */
val currentAccentGesture: AccentGesture
    @Composable @ReadOnlyComposable
    get() = LocalAccentGestureChoice.current ?: LocalAccentStyle.current.gesture

/**
 * Glow keeps its static halo whatever the gesture; the Halo gesture adds a breathing halo
 * to any material. Null when no halo stroke is drawn at all.
 */
internal fun accentHaloAlpha(
    style: AccentStyle,
    gesture: AccentGesture,
    base: Float,
    swing: Float,
    strength: Float,
): Float {
    val static = if (style == AccentStyle.GLOW) base else 0f
    val breathing = if (gesture == AccentGesture.HALO) (if (style == AccentStyle.GLOW) swing else base + swing) * strength else 0f
    return static + breathing
}

internal fun accentHaloDrawn(style: AccentStyle, gesture: AccentGesture): Boolean =
    style == AccentStyle.GLOW || gesture == AccentGesture.HALO
