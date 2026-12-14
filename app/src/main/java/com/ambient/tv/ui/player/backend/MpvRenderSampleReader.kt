package com.ambient.tv.ui.player.backend

internal const val MPV_SAMPLE_DROPS = 0
internal const val MPV_SAMPLE_DROPS_SVP = 1
internal const val MPV_SAMPLE_SVP_RUNTIME = 2

internal fun interface MpvNativeRenderSample {
    fun read(mode: Int, out: DoubleArray): Boolean
}

internal fun interface MpvLegacyRenderSample {
    fun read(name: String, fallback: Double): Double
}

/** Reads one mpv property as a string (vf-metadata entries are strings in mpv). */
internal fun interface MpvMetadataRead {
    fun read(name: String): String?
}

/** Owner-thread scratch for live counters. A new read always replaces all slots. */
internal class MpvRenderSampleReader(
    private val nativeRead: MpvNativeRenderSample,
    private val legacyRead: MpvLegacyRenderSample,
    private val metadataRead: MpvMetadataRead? = null,
) {
    /**
     * SVP bypass/passthrough for the status display only. mpv publishes them as strings, so the
     * numeric slots below stay 0; the render watchdog deliberately keeps using those (its
     * behaviour must not change), while the OSD status shows the real state.
     */
    var statusBypass = 0
        private set
    var statusPassthrough = 0
        private set

    fun readSvpStatus() {
        val metadata = metadataRead
        statusBypass = metadata?.read("vf-metadata/plex-svp/bypass")?.trim()?.toDoubleOrNull()?.toInt() ?: 0
        statusPassthrough = metadata?.read("vf-metadata/plex-svp/passthrough")?.trim()?.toDoubleOrNull()?.toInt() ?: 0
    }

    private val values = DoubleArray(6)
    private var nativeAvailable = true

    val renderDropCount: Double get() = values[0]
    val decoderDropCount: Double get() = values[1]
    val dropped: Long get() = drop(renderDropCount) + drop(decoderDropCount)
    val bypass: Int get() = values[2].toInt()
    val nativeCost: Long get() = (cost(values[3]) + cost(values[4])).toLong()
    val passthrough: Int get() = values[5].toInt()

    fun read(mode: Int) {
        require(mode in MPV_SAMPLE_DROPS..MPV_SAMPLE_SVP_RUNTIME)
        if (nativeAvailable) {
            try {
                if (nativeRead.read(mode, values)) return
            } catch (_: UnsatisfiedLinkError) {
                nativeAvailable = false
            }
        }
        // Clear all slots even if a failed native implementation partially wrote scratch.
        values.fill(0.0)
        if (mode != MPV_SAMPLE_SVP_RUNTIME) {
            values[0] = legacyRead.read("frame-drop-count", Double.NaN)
            values[1] = legacyRead.read("decoder-frame-drop-count", Double.NaN)
        }
        if (mode != MPV_SAMPLE_DROPS) {
            values[2] = legacyRead.read("vf-metadata/plex-svp/bypass", 0.0)
            if (mode == MPV_SAMPLE_DROPS_SVP) {
                values[3] = legacyRead.read("vf-metadata/plex-svp/analysis-us", 0.0)
                values[4] = legacyRead.read("vf-metadata/plex-svp/synthesis-us", 0.0)
            } else {
                values[5] = legacyRead.read("vf-metadata/plex-svp/passthrough", 0.0)
            }
        }
    }

    private fun drop(value: Double): Long = if (value.isFinite() && value >= 0.0) value.toLong() else 0L
    private fun cost(value: Double): Double = if (value.isFinite() && value > 0.0) value else 0.0
}
