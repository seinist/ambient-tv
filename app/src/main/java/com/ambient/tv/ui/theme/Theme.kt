package com.ambient.tv.ui.theme

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.darkColorScheme
import com.ambient.tv.ui.common.TvBringIntoViewSpec


val LocalAccentModeKey = staticCompositionLocalOf { "gold" }

/** Hue-preserving material accent; Theme.primary remains contrast-safe for text. */
val LocalAccentMaterialColor = staticCompositionLocalOf<Color?> { null }

/**
 * Only very dark custom accents need a small luminance lift for non-text focus borders.
 * Stop at 3.8:1 (not the 4.5:1 text target) to avoid the near-white material rims.
 */
internal fun visibleMaterialAccent(raw: Color, readable: Color, surface: Color): Color {
    val opaque = raw.copy(alpha = 1f)
    if (contrastRatio(opaque, surface) >= 3.8f) return opaque
    for (step in 1..32) {
        val candidate = lerp(opaque, readable.copy(alpha = 1f), step / 32f)
        if (contrastRatio(candidate, surface) >= 3.8f) return candidate
    }
    return readable.copy(alpha = 1f)
}

@Composable
internal fun materialAccentFor(semanticColor: Color): Color {
    val material = LocalAccentMaterialColor.current ?: return semanticColor
    // Explicit neutral, custom and playback colors must remain untouched.
    return if (semanticColor.copy(alpha = 1f) == MaterialTheme.colorScheme.primary.copy(alpha = 1f))
        material.copy(alpha = semanticColor.alpha) else semanticColor
}

enum class AppThemeMode(val key: String) {
    DARK("dark"), OLED("oled"), DIM("dim");

    companion object {
        fun fromKey(key: String): AppThemeMode = entries.firstOrNull { it.key == key } ?: DARK
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AmbientTvTheme(
    uiScale: Float = 1f,
    accentColorKey: String = "gold",
    customAccentHex: String = "#E5A00D",
    themeModeKey: String = "dark",
    accentStyleKey: String = AccentStyle.DEFAULT,
    complementaryPlayback: Boolean = false,
    customPlaybackAccentHex: String? = null,
    accentMotionKey: String = AccentMotionMode.DEFAULT,
    accentGestureKey: String = AccentGesture.MATCH_MATERIAL,
    content: @Composable () -> Unit,
) {
    val handheld = com.ambient.tv.ui.mobile.LocalHandheldUi.current
    val accent = remember(accentColorKey, customAccentHex) { accentColorFor(accentColorKey, customAccentHex) }
    val mode = AppThemeMode.fromKey(themeModeKey)
    val background = when (mode) {
        AppThemeMode.DARK -> AppBackground
        AppThemeMode.OLED -> Color.Black
        AppThemeMode.DIM -> Color(0xFF111318)
    }
    val surface = when (mode) {
        AppThemeMode.DARK -> AppSurface
        AppThemeMode.OLED -> Color(0xFF090909)
        AppThemeMode.DIM -> Color(0xFF1A1D22)
    }
    val raised = when (mode) {
        AppThemeMode.DARK -> AppSurfaceRaised
        AppThemeMode.OLED -> Color(0xFF151515)
        AppThemeMode.DIM -> Color(0xFF252930)
    }

    val usableAccent = remember(accent, surface) { accessibleAccent(accent, surface) }
    val onAccent = remember(usableAccent) { contentOnAccent(usableAccent) }
    val playback = remember(complementaryPlayback, accentColorKey, customPlaybackAccentHex, customAccentHex, usableAccent) {
        if (complementaryPlayback) {
            playbackAccentColorFor(accentColorKey, customPlaybackAccentHex, customAccentHex)
        } else usableAccent
    }
    val tvTypography = remember(handheld) {
        if (handheld) androidx.tv.material3.Typography(
            displaySmall = androidx.compose.ui.text.TextStyle(fontSize = 28.sp, lineHeight = 34.sp),
            headlineLarge = androidx.compose.ui.text.TextStyle(fontSize = 28.sp, lineHeight = 34.sp),
            headlineMedium = androidx.compose.ui.text.TextStyle(fontSize = 24.sp, lineHeight = 30.sp),
            headlineSmall = androidx.compose.ui.text.TextStyle(fontSize = 22.sp, lineHeight = 28.sp),
            bodyLarge = androidx.compose.ui.text.TextStyle(fontSize = 16.sp, lineHeight = 24.sp),
            bodySmall = androidx.compose.ui.text.TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
            labelSmall = androidx.compose.ui.text.TextStyle(fontSize = 12.sp, lineHeight = 16.sp),
            labelMedium = androidx.compose.ui.text.TextStyle(fontSize = 14.sp, lineHeight = 18.sp),
        ) else androidx.tv.material3.Typography(
            bodySmall = androidx.compose.ui.text.TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
            labelSmall = androidx.compose.ui.text.TextStyle(fontSize = 12.sp, lineHeight = 16.sp),
            labelMedium = androidx.compose.ui.text.TextStyle(fontSize = 14.sp, lineHeight = 18.sp),
        )
    }
    val baseDensity = LocalDensity.current
    val effectiveScale = com.ambient.tv.data.local.UiScalePolicy.normalize(uiScale)
    val scaledDensity = remember(baseDensity.density, baseDensity.fontScale, effectiveScale) {
        Density(density = baseDensity.density * effectiveScale, fontScale = baseDensity.fontScale)
    }
    val tokens = remember(effectiveScale, handheld) {
        if (handheld) UiTokens(screenPadding = 16.dp, sectionGap = 16.dp, itemGap = 10.dp) else UiTokens(
            screenPadding = 32.dp,
            sectionGap = if (effectiveScale < 0.8f) 20.dp else 24.dp,
            itemGap = if (effectiveScale < 0.8f) 10.dp else 12.dp,
        )
    }

    val accentStyle = AccentStyle.fromKey(accentStyleKey)
    val gestureChoice = AccentGesture.choiceFromKey(accentGestureKey)
    val design = remember(accent, usableAccent, onAccent, background, surface, raised, playback, accentStyle) {
        AmbientPaletteDesign(accent, usableAccent, onAccent, background, surface, raised, playback, accentStyle)
    }
    val headroom = com.ambient.tv.ui.display.LocalUiHdrState.current?.headroom ?: 1f
    val bringIntoViewSpec = if (handheld) LocalBringIntoViewSpec.current else TvBringIntoViewSpec
    CompositionLocalProvider(
        com.ambient.tv.ui.common.LocalScrollListActions provides remember { com.ambient.tv.ui.common.ScrollListActions() },
        LocalDensity provides scaledDensity,
        LocalUiTokens provides tokens,
        LocalAccentModeKey provides accentColorKey,
        LocalAccentStyle provides accentStyle,
        LocalAccentGestureChoice provides gestureChoice,
        LocalAmbientPaletteDesign provides design,
        LocalAccentMotionMode provides AccentMotionMode.fromKey(accentMotionKey),
        LocalBringIntoViewSpec provides bringIntoViewSpec,
    ) {
        AmbientPaletteTheme(design, headroom, tvTypography, content)
    }
}

/** Exact SDR source colors, not a reconstruction from clipped HDR output. */
@androidx.compose.runtime.Immutable
private data class AmbientPaletteDesign(
    val accent: Color,
    val usableAccent: Color,
    val onAccent: Color,
    val background: Color,
    val surface: Color,
    val raised: Color,
    val playback: Color,
    val accentStyle: AccentStyle,
)

private val LocalAmbientPaletteDesign = staticCompositionLocalOf<AmbientPaletteDesign?> { null }

/** Skeleton artwork uses the original dark theme colors, not HDR-lifted surfaces. */
@Composable
internal fun sdrArtworkSkeletonColors(): Pair<Color, Color> {
    val design = LocalAmbientPaletteDesign.current
    return (design?.background ?: AppBackground) to (design?.raised ?: AppSurfaceRaised)
}

/**
 * A known SDR popup keeps its existing SDR design without resetting the owning
 * Activity's HDR mode or video conversion. Retain the conservative global
 * suspension for callers outside AmbientTvTheme, where exact colors are unknown.
 * Only color providers are replaced: density, navigation and focus stay inherited.
 */
@Composable
internal fun IndependentSdrPopupContent(content: @Composable () -> Unit) {
    val design = LocalAmbientPaletteDesign.current
    if (design == null) {
        com.ambient.tv.ui.display.SuspendUiHdrForPopup()
        content()
        return
    }
    val typography = MaterialTheme.typography
    CompositionLocalProvider(com.ambient.tv.ui.display.LocalUiHdrState provides null) {
        AmbientPaletteTheme(design, 1f, typography) {
            CompositionLocalProvider(
                androidx.tv.material3.LocalContentColor provides MaterialTheme.colorScheme.onSurface,
                androidx.compose.material3.LocalContentColor provides androidx.compose.material3.MaterialTheme.colorScheme.onSurface,
                content = content,
            )
        }
    }
}

@Composable
private fun AmbientPaletteTheme(
    design: AmbientPaletteDesign,
    headroom: Float,
    tvTypography: androidx.tv.material3.Typography,
    content: @Composable () -> Unit,
) {
    val (accent, usableAccent, onAccent, background, surface, raised, playback, accentStyle) = design
    // Design colors stay sRGB 0–1. While the HDR window is active, scale them into
    // extended sRGB so text, surfaces and gradients sit above SDR white. Black stays black.
    fun Color.lift() = com.ambient.tv.ui.display.uiHdrHighlight(this, headroom)
    val materialDesign = remember(accent, usableAccent, raised) {
        visibleMaterialAccent(accent, usableAccent, raised)
    }
    val materialAccent = remember(materialDesign, headroom) { materialDesign.lift() }
    // Parent/session recomposition must not recreate typography, color-space conversions or
    // theme objects when the effective design inputs and HDR headroom have not changed.
    val tvScheme = remember(usableAccent, onAccent, background, surface, raised, headroom) {
        darkColorScheme(
            primary = usableAccent.lift(),
            onPrimary = onAccent.lift(),
            primaryContainer = usableAccent.lift(),
            onPrimaryContainer = onAccent.lift(),
            secondary = usableAccent.lift(),
            onSecondary = onAccent.lift(),
            background = background.lift(),
            surface = surface.lift(),
            surfaceVariant = raised.lift(),
            onSurface = AppOnSurface.lift(),
            onSurfaceVariant = AppOnSurfaceMuted.lift(),
        )
    }
    val materialScheme = remember(usableAccent, onAccent, background, surface, raised, headroom) {
        androidx.compose.material3.darkColorScheme(
            primary = usableAccent.lift(),
            onPrimary = onAccent.lift(),
            primaryContainer = usableAccent.lift(),
            onPrimaryContainer = onAccent.lift(),
            secondary = usableAccent.lift(),
            onSecondary = onAccent.lift(),
            background = background.lift(),
            surface = surface.lift(),
            surfaceVariant = raised.lift(),
            onSurface = AppOnSurface.lift(),
            onSurfaceVariant = AppOnSurfaceMuted.lift(),
            outline = AppOutline.lift(),
        )
    }
    val controls = remember(
        tvScheme.surface, tvScheme.surfaceVariant, tvScheme.onSurface, tvScheme.onSurfaceVariant,
        tvScheme.primary, materialAccent, accentStyle, headroom, design, materialDesign,
    ) {
        controlPalette(
            surface = tvScheme.surface,
            raisedSurface = tvScheme.surfaceVariant,
            content = tvScheme.onSurface,
            mutedContent = tvScheme.onSurfaceVariant,
            accent = tvScheme.primary,
            style = accentStyle,
            headroom = headroom,
            materialAccent = materialAccent,
            design = ControlDesignColors(surface, raised, AppOnSurface, usableAccent, materialDesign),
        )
    }

    val playbackColors = remember(playback, surface, headroom) {
        PlaybackAccent(indicator = playback.lift(), text = accessibleAccent(playback, surface).lift())
    }
    CompositionLocalProvider(
        LocalAccentMaterialColor provides materialAccent,
        LocalControlPalette provides controls,
        LocalPlaybackAccent provides playbackColors,
    ) {
        androidx.compose.material3.MaterialTheme(colorScheme = materialScheme) {
            MaterialTheme(colorScheme = tvScheme, typography = tvTypography, content = content)
        }
    }
}
