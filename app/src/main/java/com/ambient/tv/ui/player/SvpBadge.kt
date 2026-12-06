package com.ambient.tv.ui.player

import androidx.compose.runtime.Composable
import com.ambient.tv.ui.mobile.LocalHandheldUi
import com.ambient.tv.ui.player.backend.SvpState
import com.ambient.tv.ui.player.backend.svpBadgeLabel

/**
 * SVP chip text for chromes that take a precomputed badge string (TVHeadend). In every codec
 * bar it takes the frame-rate slot ([PlaybackRateBadge]) while SVP interpolates.
 */
@Composable
internal fun svpBadgeText(state: SvpState?): String? = svpBadgeLabel(state, compact = LocalHandheldUi.current)
