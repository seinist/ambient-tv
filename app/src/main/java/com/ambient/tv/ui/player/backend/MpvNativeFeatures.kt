package com.ambient.tv.ui.player.backend

/**
 * Patch markers of the bundled native libraries, read at runtime from libambientmpv
 * ([MpvNativeBridge.nativeFeatures]). The Kotlin code may be newer than the prebuilt libraries
 * (jniLibs are not versioned with the sources); a feature only counts when the loaded libraries
 * really contain its patch. Older libraries without the JNI entry report none: the old
 * behaviour applies (`dolbyvision=1`, no `hw_min_height`, no EGL PQ route).
 */
internal object MpvNativeFeatures {
    /** libavcodec mediacodec `dolbyvision` accepts 2 (base-layer routing, ffmpeg-dolby-vision-routing.patch). */
    const val DV_ROUTING = "ffmpeg-dv-routing"
    /** libavcodec mediacodec `hw_min_height` (ffmpeg-mediacodec-sd-software.patch). */
    const val SD_SOFTWARE = "ffmpeg-sd-software"
    /** libavcodec mediacodec `color_info` (ffmpeg-mediacodec-color-info.patch). */
    const val COLOR_INFO = "ffmpeg-color-info"
    /** libavcodec mediacodec `source_trc` etc. (ffmpeg-mediacodec-source-colour.patch). */
    const val SOURCE_COLOUR = "ffmpeg-source-colour"
    /** libmpv tags its EGL window surface BT2020_PQ (mpv-android-egl-hdr-surface.patch). */
    const val EGL_HDR_SURFACE = "mpv-egl-hdr-surface"
    const val SVP_RESIDENT = "mpv-svp-resident"
    const val PLANES_RESIDENT = "mpv-planes-resident"
    /** "mediacodec-svp-half-vulkan": RGB zero-copy at half width/height for SVP on slow GPUs. */
    const val SVP_HALF_RESIDENT = "mpv-svp-half-resident"
    /** vf_ambientsvp accepts `seamless=1|2` (hold the start; 2 also pipelines the host path). */
    const val SVP_SEAMLESS = "mpv-svp-seamless"
    /** vf_ambientsvp also accepts `seamless=3`: originals play while SVP warms up behind them. */
    const val SVP_SEAMLESS_WARM = "mpv-svp-seamless-warm"
    /** vf_ambientsvp accepts `parallel=1`: the motion search runs one pair ahead on its own thread. */
    const val SVP_PARALLEL = "mpv-svp-parallel"
    /**
     * vf_ambientsvp accepts `codecmv=1` and libavcodec mediacodec `h264_sw_max_height`: SVP
     * analysis seeded by the software H.264 decoder's motion vectors.
     */
    const val SVP_CODEC_VECTORS = "mpv-svp-codec-vectors"
    /** vf_ambientsvp accepts `gpumotion=1`: the motion search runs on the GPU instead of the CPU. */
    const val SVP_GPU_MOTION = "mpv-svp-gpu-motion"
    /** vf_ambientsvp accepts `frames=0..2` / `sceneblend=1` and the engine knows them (copying path). */
    const val SVP_FRAME_MODE = "mpv-svp-frame-mode"
    /** vf_ambientsvp also times the GPU-resident route with `frames=` (experimental switch). */
    const val SVP_FRAME_MODE_RESIDENT = "mpv-svp-frame-mode-resident"
    const val DOVI_RESIDENT = "mpv-dovi-resident"
    const val DOVI_FEL_RESIDENT = "mpv-dovi-fel-resident"
    const val DOVI_AV1_RESIDENT = "mpv-dovi-av1-resident"
    const val HDRPLUS_RESIDENT = "mpv-hdrplus-resident"
    const val BWDIF_VULKAN = "bwdif-vulkan"
    const val WOVEN_RESIDENT = "mpv-woven-resident"

    @Volatile private var features: Set<String> = emptySet()
    val current: Set<String> get() = features

    /** Read once during the native IO probe; an early UI read cannot freeze an empty result. */
    internal fun probe() {
        // UnsatisfiedLinkError (an older libambientmpv) is caught: no features.
        features = runCatching { parseMpvNativeFeatures(MpvNativeBridge.nativeFeatures()) }
            .onFailure { timber.log.Timber.w("MPV native features unavailable (%s); old option set", it.javaClass.simpleName) }
            .getOrDefault(emptySet())
            .also { timber.log.Timber.i("MPV native features %s", it.sorted()) }
    }
}

internal fun parseMpvNativeFeatures(raw: String?): Set<String> =
    raw.orEmpty().split(',', ' ', '\n').map(String::trim).filter(String::isNotEmpty).toSet()
