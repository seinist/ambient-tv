package com.ambient.tv.ui.common.projectm

/**
 * Decoded PCM of the native players (1 = VLC, 2 = MPV) for visualizers other than projectM.
 * Their patches hand audio to libambientprojectm, so the tap exists while projectM's runtime is
 * loaded ([ProjectMAvailability]). Every call is cheap; [nativeRead] never blocks the audio thread.
 */
internal object ProjectMAudioTap {
    external fun nativeAttach(source: Int): Boolean
    external fun nativeDetach(source: Int)
    /** Stereo frames since the last read, interleaved into [output]; returns the frame count. */
    external fun nativeRead(source: Int, output: FloatArray): Int

    /** Attaches when the runtime is there; false without projectM (the picture then has no audio). */
    fun attach(source: Int): Boolean = source in 1..2 && ProjectMAvailability.isAvailable &&
        runCatching { nativeAttach(source) }.getOrDefault(false)

    fun detach(source: Int) {
        if (source in 1..2 && ProjectMAvailability.isAvailable) runCatching { nativeDetach(source) }
    }

    fun read(source: Int, output: FloatArray): Int = runCatching { nativeRead(source, output) }.getOrDefault(0)
}
