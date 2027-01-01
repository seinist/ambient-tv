package com.ambient.tv.ui.detail

/** A NAS/service being online is not yet a playable detail. Wait across the handoff
 * from wake/access verification to metadata loading, including scheduled transient retries. */
internal enum class DetailPlayWhenReadyDecision { WAIT, PLAY, FAIL, CANCEL }

internal fun detailPlayWhenReadyDecision(
    active: Boolean,
    busy: Boolean,
    metadataVerified: Boolean,
    offline: Boolean,
    removed: Boolean,
): DetailPlayWhenReadyDecision = when {
    !active -> DetailPlayWhenReadyDecision.CANCEL
    removed -> DetailPlayWhenReadyDecision.FAIL
    busy -> DetailPlayWhenReadyDecision.WAIT
    metadataVerified && !offline -> DetailPlayWhenReadyDecision.PLAY
    else -> DetailPlayWhenReadyDecision.FAIL
}
