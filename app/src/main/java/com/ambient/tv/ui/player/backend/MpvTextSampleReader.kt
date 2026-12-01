package com.ambient.tv.ui.player.backend

internal const val MPV_TEXT_TRANSFER = 0
internal const val MPV_TEXT_ROUTE = 1
internal const val MPV_TEXT_DECODER = 2
internal const val MPV_TEXT_HDR_TARGET = 3

private val textSampleNames = arrayOf(
    arrayOf("video-params/gamma", "video-dec-params/gamma"),
    arrayOf("current-vo", "gpu-api"),
    arrayOf("hwdec-current", "video-codec-name"),
    arrayOf("video-target-params/gamma", "video-target-params/primaries", "video-target-params/pixelformat"),
)

internal fun interface MpvNativeTextSample {
    fun read(mode: Int, out: Array<String?>): Boolean
}

internal fun interface MpvLegacyTextSample {
    fun read(name: String): String?
}

/** Owner-thread scratch; native and legacy paths preserve null and empty strings. */
internal class MpvTextSampleReader(
    private val nativeRead: MpvNativeTextSample,
    private val legacyRead: MpvLegacyTextSample,
) {
    private val values = arrayOfNulls<String>(3)
    private var nativeAvailable = true
    val first: String? get() = values[0]
    val second: String? get() = values[1]
    val third: String? get() = values[2]

    fun read(mode: Int) {
        require(mode in textSampleNames.indices)
        if (nativeAvailable) {
            try {
                if (nativeRead.read(mode, values)) return
            } catch (_: UnsatisfiedLinkError) {
                nativeAvailable = false
            }
        }
        values.fill(null)
        val names = textSampleNames[mode]
        for (i in names.indices) values[i] = legacyRead.read(names[i])
    }
}
