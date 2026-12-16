package com.ambient.tv.ui.player.backend

/**
 * The native players' in-process PCM tap (libambientaudiotap.so, part of every APK): VLC (1)
 * and MPV (2) hand it their decoded output, visualizers read from it. It belongs to no module,
 * so projectM, Shadertoy, VLC and MPV stay independent of one another. Reading never blocks
 * the audio thread; without the library every call does nothing.
 */
internal object NativePcmTap {
    private val loaded: Boolean by lazy {
        runCatching { System.loadLibrary("ambientaudiotap") }
            .onFailure { timber.log.Timber.w(it, "Native PCM tap unavailable") }
            .isSuccess
    }

    /**
     * Loads the tap before any player or visualizer starts: the players and projectM's module
     * only find a library that is already loaded (dlopen with RTLD_NOLOAD).
     */
    fun ensureLoaded(): Boolean = loaded

    private external fun nativeAttach(source: Int): Boolean
    private external fun nativeDetach(source: Int)
    private external fun nativeRead(source: Int, output: FloatArray): Int

    /** Starts reading [source] (1 = VLC, 2 = MPV); false without the library. */
    fun attach(source: Int): Boolean = source in 1..2 && loaded && runCatching { nativeAttach(source) }.getOrDefault(false)

    fun detach(source: Int) {
        if (source in 1..2 && loaded) runCatching { nativeDetach(source) }
    }

    /** Stereo frames since the last read, interleaved into [output]; returns the frame count. */
    fun read(source: Int, output: FloatArray): Int =
        if (loaded) runCatching { nativeRead(source, output) }.getOrDefault(0) else 0
}
