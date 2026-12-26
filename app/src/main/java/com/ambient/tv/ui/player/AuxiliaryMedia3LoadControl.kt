package com.ambient.tv.ui.player

/** Small auxiliary players (theme music, animated weather) share the same process heap. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun auxiliaryMedia3LoadControl(audioOnly: Boolean): androidx.media3.exoplayer.DefaultLoadControl {
    val runtime = Runtime.getRuntime()
    return androidx.media3.exoplayer.DefaultLoadControl.Builder()
        .setTargetBufferBytes(media3TargetBufferBytes(runtime.maxMemory(), runtime.totalMemory() - runtime.freeMemory(),
            heapShare = 8, audioOnly = audioOnly,
            defaultVideoBytes = androidx.media3.exoplayer.DefaultLoadControl.DEFAULT_VIDEO_BUFFER_SIZE))
        .setPrioritizeTimeOverSizeThresholds(false)
        .build()
}
