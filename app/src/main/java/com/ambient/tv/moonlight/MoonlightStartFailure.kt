package com.ambient.tv.moonlight

/** Why a stream did not start, as far as Moonlight's stage callback tells. */
enum class MoonlightStartFailure {
    /** Sunshine answered the launch request with an error status (503: no display or encoder). */
    LAUNCH_REJECTED,
    /** The launch request failed on the network or TLS level: Sunshine dropped or is gone. */
    LAUNCH_DROPPED,
    /** A later native stage (RTSP, control, video) failed. */
    STREAM,
}

/**
 * [launchStage] is true when the failed stage is the app launch, which Moonlight names after
 * the app. It reports a host status code there, or 0 with the HTTPS port flags for an I/O error.
 */
fun moonlightStartFailure(launchStage: Boolean, portFlags: Int, errorCode: Int): MoonlightStartFailure = when {
    !launchStage -> MoonlightStartFailure.STREAM
    errorCode in 100..999 -> MoonlightStartFailure.LAUNCH_REJECTED
    errorCode == 0 && portFlags != 0 -> MoonlightStartFailure.LAUNCH_DROPPED
    else -> MoonlightStartFailure.STREAM
}
