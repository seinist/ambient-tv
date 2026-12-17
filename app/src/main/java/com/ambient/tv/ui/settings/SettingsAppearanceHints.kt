package com.ambient.tv.ui.settings

import androidx.annotation.StringRes
import com.ambient.tv.R
import com.ambient.tv.ui.performance.PerformanceMode
import com.ambient.tv.ui.theme.AccentGesture
import com.ambient.tv.ui.theme.AccentStyle

@StringRes
internal fun uiPerformanceHintRes(mode: String): Int = when (PerformanceMode.fromKey(mode)) {
    PerformanceMode.AUTO -> R.string.settings_ui_performance_auto_hint
    PerformanceMode.BALANCED -> R.string.settings_ui_performance_balanced_hint
    PerformanceMode.MAXIMUM -> R.string.settings_ui_performance_maximum_hint
    PerformanceMode.LOW -> R.string.settings_ui_performance_low_hint
}

@StringRes
internal fun playbackPerformanceHintRes(mode: String): Int = when (PerformanceMode.fromKey(mode)) {
    PerformanceMode.AUTO -> R.string.settings_playback_performance_auto_hint
    PerformanceMode.BALANCED -> R.string.settings_playback_performance_balanced_hint
    PerformanceMode.MAXIMUM -> R.string.settings_playback_performance_maximum_hint
    PerformanceMode.LOW -> R.string.settings_playback_performance_low_hint
}

@StringRes
internal fun accentStyleHintRes(style: AccentStyle): Int = when (style) {
    AccentStyle.SATIN -> R.string.settings_accent_style_satin_hint
    AccentStyle.GLASS -> R.string.settings_accent_style_glass_hint
    AccentStyle.GLOW -> R.string.settings_accent_style_glow_hint
    AccentStyle.PEARL -> R.string.settings_accent_style_pearl_hint
    AccentStyle.CERAMIC -> R.string.settings_accent_style_ceramic_hint
    AccentStyle.CHROME -> R.string.settings_accent_style_chrome_hint
    AccentStyle.FACET -> R.string.settings_accent_style_facet_hint
    AccentStyle.LIGHT -> R.string.settings_accent_style_light_hint
    AccentStyle.SMOKE -> R.string.settings_accent_style_smoke_hint
    AccentStyle.LACQUER -> R.string.settings_accent_style_lacquer_hint
    AccentStyle.GUILLOCHE -> R.string.settings_accent_style_guilloche_hint
    AccentStyle.VELVET -> R.string.settings_accent_style_velvet_hint
    AccentStyle.FILIGREE -> R.string.settings_accent_style_filigree_hint
    AccentStyle.ANODIZED -> R.string.settings_accent_style_anodized_hint
}

@StringRes
internal fun accentGestureHintRes(gesture: AccentGesture): Int = when (gesture) {
    AccentGesture.BREATH -> R.string.settings_accent_gesture_breath_hint
    AccentGesture.SHEEN -> R.string.settings_accent_gesture_sheen_hint
    AccentGesture.GLINT -> R.string.settings_accent_gesture_glint_hint
    AccentGesture.FLASH -> R.string.settings_accent_gesture_flash_hint
    AccentGesture.HALO -> R.string.settings_accent_gesture_halo_hint
    AccentGesture.IRIDESCENCE -> R.string.settings_accent_gesture_iridescence_hint
    AccentGesture.LAMP -> R.string.settings_accent_gesture_lamp_hint
    AccentGesture.SPARKLE -> R.string.settings_accent_gesture_sparkle_hint
    AccentGesture.SMOKE -> R.string.settings_accent_gesture_smoke_hint
    AccentGesture.GLOSS -> R.string.settings_accent_gesture_gloss_hint
    AccentGesture.ENGRAVING -> R.string.settings_accent_gesture_engraving_hint
    AccentGesture.NAP -> R.string.settings_accent_gesture_nap_hint
    AccentGesture.SPARK -> R.string.settings_accent_gesture_spark_hint
    AccentGesture.BRUSHED -> R.string.settings_accent_gesture_brushed_hint
}

@StringRes
internal fun audioVisualizerHintRes(mode: String): Int = when (mode) {
    "projectm" -> R.string.settings_audio_visualizer_projectm_hint
    com.ambient.tv.ui.common.shadertoy.SHADERTOY_MODE -> R.string.settings_audio_visualizer_shadertoy_hint
    "off" -> R.string.settings_audio_visualizer_off_hint
    else -> R.string.settings_audio_visualizer_spectrum_hint
}
