package com.ambient.tv.companion

/** Only the existing digest-based save identity is sent to paired controllers, never a source path. */
internal fun companionTouchGameKey(value: String?): String? =
    value?.takeIf { it.length == 40 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }

/** A visual selection is advisory, never a native Libretro device selection. */
internal fun companionTouchVariantHint(value: String?): String? =
    value?.takeIf { it.length in 1..24 && it.all { c -> c in 'a'..'z' || c in '0'..'9' || c == '_' || c == '-' } }

/** Explicit phone game choice wins; an inherited choice follows the TV's game override, then the
 * phone's system/global preference. Invalid or unsupported hints never hide a valid fallback. */
internal fun companionTouchSelection(
    localGame: String?,
    tvGame: String?,
    inherited: String,
    variants: Set<String>,
): String {
    fun supported(value: String?): String? = companionTouchVariantHint(value)?.takeIf {
        it == "auto" || it == "retropad" || it in variants
    }
    return supported(localGame) ?: supported(tvGame) ?: inherited
}
