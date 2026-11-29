package com.ambient.tv.ui.player

/**
 * MediaCodec capability checks only describe the platform decoder. For AUTO, try available
 * libmpv before converting the video on a server. Explicit renderer choices and source-format
 * restrictions (in particular the Dolby Vision hardware route) remain authoritative.
 */
internal fun nativeVideoPreflightBackend(
    requested: String,
    resolved: String,
    platformVideoFallbackRecommended: Boolean,
    mpvAvailable: Boolean,
    mpvPermitted: Boolean,
): String = if (
    requested == "auto" && resolved !in setOf("mpv", "vlc") &&
    platformVideoFallbackRecommended && mpvAvailable && mpvPermitted
) "mpv" else resolved

internal enum class NativeFailureRecovery { AUTH_REQUIRED, SERVER_OFFLINE, STREAM_FAILURE }

/** A failed protected-item probe alone does not establish that the server is offline. */
internal fun nativeFailureRecovery(
    accessAllowed: Boolean,
    authRequired: Boolean,
    hasNetwork: Boolean,
    serverOffline: Boolean,
): NativeFailureRecovery = when {
    accessAllowed -> NativeFailureRecovery.STREAM_FAILURE
    authRequired -> NativeFailureRecovery.AUTH_REQUIRED
    !hasNetwork || serverOffline -> NativeFailureRecovery.SERVER_OFFLINE
    else -> NativeFailureRecovery.STREAM_FAILURE
}
