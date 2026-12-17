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

    private external fun nativeAttach(source: Int): Long
    private external fun nativeDetach(source: Int)
    private external fun nativeRead(source: Int, output: FloatArray, cursor: LongArray): Int

    // Two surfaces may overlap during a player handoff. Each owns one subscription and cursor.
    class Reader internal constructor(private val source: Int, start: Long) : AutoCloseable {
        private val cursor = longArrayOf(start)
        private var closed = false

        @Synchronized
        fun read(output: FloatArray): Int = if (closed) 0 else nativeRead(source, output, cursor)

        @Synchronized
        override fun close() {
            if (closed) return
            closed = true
            nativeDetach(source)
        }
    }

    fun attach(source: Int): Reader? {
        if (source !in 1..2 || !loaded) return null
        val start = runCatching { nativeAttach(source) }.getOrNull() ?: return null
        return if (start < 0L) null else Reader(source, start)
    }
}
