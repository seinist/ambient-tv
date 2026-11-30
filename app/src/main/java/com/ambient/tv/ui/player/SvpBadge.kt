package com.ambient.tv.ui.player

import androidx.compose.runtime.Composable
import com.ambient.tv.ui.common.MetaBadge
import com.ambient.tv.ui.mobile.LocalHandheldUi
import com.ambient.tv.ui.player.backend.SvpState
import com.ambient.tv.ui.player.backend.svpBadgeLabel

/** Codec-bar chip for active SVP interpolation, identical in every player OSD. */
@Composable
internal fun SvpBadge(state: SvpState?) {
    svpBadgeLabel(state, compact = LocalHandheldUi.current)?.let { MetaBadge(it, emphasized = true) }
}

/** Label form for chromes that take a precomputed badge string (TVHeadend). */
@Composable
internal fun svpBadgeText(state: SvpState?): String? = svpBadgeLabel(state, compact = LocalHandheldUi.current)
