package com.ambient.tv.moonlight

import kotlinx.serialization.Serializable

/** A streaming profile; the native engine also validates device decoder and display capabilities. */
@Serializable
data class MoonlightStreamProfile(
    val width: Int = 1920,
    val height: Int = 1080,
    val fps: Int = 60,
    /** Network bitrate in kbit/s, as expected by Moonlight's StreamConfiguration. */
    val bitrateKbps: Int = 20000,
    val codec: String = "auto",
    /** Auto negotiates HDR10 only with a capable app, display and 10-bit hardware decoder. */
    val hdrMode: String = "auto",
    val audioChannels: Int = 2,
    /** Physical display output, independent of the encoded GameStream resolution/FPS. */
    val matchDisplayRefresh: Boolean = false,
    val displayOutputMode: String = DISPLAY_SYSTEM,
    val preferDoubleDisplayRefresh: Boolean = false,
    val pacing: String = "balanced",
    val adaptiveQuality: Boolean = false,
    /** Opt-in API 30+ block-model decoder; standard input remains the default. */
    val experimentalLinearBlock: Boolean = false,
    /**
     * Touchscreen control on phones: a mouse at the finger ([TOUCH_MOUSE]), a relative trackpad
     * ([TOUCH_TRACKPAD]) or Sunshine's native multi-touch ([TOUCH_NATIVE]), which only works when
     * the host desktop maps a virtual touchscreen. Unknown stored values fall back to the mouse.
     */
    val touchMode: String = TOUCH_MOUSE,
    /** The display's game mode (ALLM / low-latency panel mode) while streaming; on by default. */
    val lowLatencyDisplay: Boolean = true,
) {
    fun validated(): MoonlightStreamProfile {
        require(width in 640..7680 && height in 360..4320)
        require(width % 2 == 0 && height % 2 == 0)
        require(width.toLong() * height <= 33_177_600L)
        require(fps in 24..240)
        require(bitrateKbps in 1000..150_000)
        require(codec in CODECS)
        require(hdrMode in HDR_MODES)
        require(audioChannels in setOf(2, 6, 8))
        require(pacing in PACING_MODES)
        require(displayOutputMode in DISPLAY_POLICIES || isFixedDisplayMode(displayOutputMode))
        if (touchMode !in TOUCH_MODES) return copy(touchMode = TOUCH_MOUSE)
        return this
    }
    /** Reconnect-only fallback; never silently alter the stored host profile or game resolution. */
    fun reducedNetworkBitrate(): MoonlightStreamProfile {
        if (!adaptiveQuality || bitrateKbps <= 1000) return this
        return copy(bitrateKbps = (bitrateKbps * 3 / 4).coerceAtLeast(1000))
    }

    companion object {
        val CODECS = setOf("auto", "h264", "hevc", "av1")
        val HDR_MODES = setOf("auto", "on", "off")
        val PACING_MODES = setOf("latency", "balanced", "smooth")
        const val TOUCH_MOUSE = "mouse"
        const val TOUCH_TRACKPAD = "trackpad"
        const val TOUCH_NATIVE = "touch"
        val TOUCH_MODES = setOf(TOUCH_MOUSE, TOUCH_TRACKPAD, TOUCH_NATIVE)
        const val DISPLAY_SYSTEM = "system"
        const val DISPLAY_STREAM = "stream"
        const val DISPLAY_FULL = "full"
        const val DISPLAY_PERFORMANCE = "performance"
        val DISPLAY_POLICIES = setOf(DISPLAY_SYSTEM, DISPLAY_STREAM, DISPLAY_FULL, DISPLAY_PERFORMANCE)
        private val displayKey = Regex("[1-9][0-9]{1,4}x[1-9][0-9]{1,4}@[0-9]{1,3}\\.[0-9]{3}")
        fun isFixedDisplayMode(key: String): Boolean = displayKey.matches(key) &&
            key.substringAfter('@').toFloatOrNull()?.let { it.isFinite() && it in 1f..999f } == true
    }
}

enum class MoonlightStreamPhase { IDLE, CONNECTING, STREAMING, STOPPING, ENDED, FAILED }

/**
 * Explicit control-state transitions. A delayed callback from an old connection is ignored by
 * an owner-generation guard in the native implementation; STOPPING cannot be resurrected.
 */
fun moonlightNextPhase(current: MoonlightStreamPhase, event: String): MoonlightStreamPhase = when (event) {
    "connect" -> if (current in setOf(MoonlightStreamPhase.IDLE, MoonlightStreamPhase.ENDED, MoonlightStreamPhase.FAILED))
        MoonlightStreamPhase.CONNECTING else current
    "started" -> if (current == MoonlightStreamPhase.CONNECTING) MoonlightStreamPhase.STREAMING else current
    "stop" -> if (current in setOf(MoonlightStreamPhase.CONNECTING, MoonlightStreamPhase.STREAMING))
        MoonlightStreamPhase.STOPPING else current
    "ended" -> if (current in setOf(MoonlightStreamPhase.CONNECTING, MoonlightStreamPhase.STREAMING, MoonlightStreamPhase.STOPPING))
        MoonlightStreamPhase.ENDED else current
    "failed" -> if (current in setOf(MoonlightStreamPhase.CONNECTING, MoonlightStreamPhase.STREAMING, MoonlightStreamPhase.STOPPING))
        MoonlightStreamPhase.FAILED else current
    else -> current
}
