package com.ambient.tv.ui.player.backend

import android.os.Build
import android.view.Surface

internal object MpvNativeBridge {
    const val rendererImplemented: Boolean = true

    external fun nativeVersion(): String
    external fun nativeVulkanSupport(): Int
    /** Comma-separated native patch markers ([MpvNativeFeatures]); missing in older libambientmpv builds. */
    external fun nativeFeatures(): String
    external fun nativePlaybackError(handle: Long): Int
    external fun nativeEndReason(handle: Long): Int
    external fun nativeCreate(): Long
    external fun nativeInitialize(handle: Long): Int
    external fun nativeDestroy(handle: Long)
    external fun nativeSetOptionString(handle: Long, name: String, value: String): Int
    external fun nativeSetPropertyString(handle: Long, name: String, value: String): Int
    external fun nativeSetPropertyDouble(handle: Long, name: String, value: Double): Int
    external fun nativeGetPropertyString(handle: Long, name: String): String?
    external fun nativeGetPropertyDouble(handle: Long, name: String, fallback: Double): Double
    /** Writes live display or source geometry into the caller's two-element scratch. */
    external fun nativeReadGeometry(handle: Long, display: Boolean, out: DoubleArray): Boolean
    /** Reads only the counters selected by the sample mode, in their original order. */
    external fun nativeReadRenderSample(handle: Long, mode: Int, out: DoubleArray): Boolean
    external fun nativeReadTextSample(handle: Long, mode: Int, out: Array<String?>): Boolean
    external fun nativeReadTrackSelection(handle: Long, out: Array<String?>): Boolean
    external fun nativeReadTrackEntry(handle: Long, index: Int, text: Array<String?>, numbers: DoubleArray): Boolean
    external fun nativeSetShaderList(handle: Long, paths: Array<String>): Int
    external fun nativeCommand(handle: Long, args: Array<out String>): Int
    external fun nativeAttachSurface(handle: Long, surface: Surface)
    external fun nativeDetachSurface(handle: Long)
    external fun nativePollEvent(handle: Long): Int
    /** Diagnostic log queue (see GameNativeLogRelay for games); [verbose] raises new instances to "v". */
    external fun nativeSetDiagnosticCapture(enabled: Boolean, verbose: Boolean)
    external fun nativeDrainDiagnosticLog(): Array<String>?
    /** Where these threads stand natively (pc, lr and call-checked return addresses); see ambientmpv.c. */
    external fun nativeThreadStacks(tids: IntArray, names: Array<String>): String?

    /** Bits 0–14: event, 15: flag value, 16–31: format, 32–62: observer ID. */
    external fun nativePollEventPacked(handle: Long): Long

    // Event-driven state: mpv pushes changes; the waiter wakes the MPV owner thread.
    external fun nativeObserveProperty(handle: Long, id: Long, name: String, format: Int): Int
    external fun nativeWakeupFd(handle: Long): Int
    external fun nativeWaitWakeup(fd: Int, timeoutMs: Int): Int
    external fun nativeInterruptWakeup(handle: Long)
    external fun nativeEventPropertyId(handle: Long): Long
    external fun nativeEventPropertyFormat(handle: Long): Int
    external fun nativeEventPropertyFlag(handle: Long): Boolean
    external fun nativeEventPropertyDouble(handle: Long): Double
    external fun nativeEventPropertyString(handle: Long): String?

    // mpv_format values used with nativeObserveProperty.
    const val FORMAT_NONE = 0
    const val FORMAT_STRING = 1
    const val FORMAT_FLAG = 3
    const val FORMAT_DOUBLE = 5
}

internal fun mpvPackedEventType(word: Long): Int = (word and 0x7fffL).toInt()
internal fun mpvPackedPropertyFlag(word: Long): Boolean = (word and 0x8000L) != 0L
internal fun mpvPackedPropertyFormat(word: Long): Int = ((word ushr 16) and 0xffffL).toInt()
internal fun mpvPackedPropertyId(word: Long): Int = (word ushr 32).toInt()

object NativeArmRuntime {
    const val ARM64 = "arm64-v8a"
    const val ARM32 = "armeabi-v7a"
    const val X86 = "x86"
    const val X86_64 = "x86_64"

    /** ABIs for which app-owned native engines (mpv/projectM/Spotify) are packaged. */
    val packagedAbis: Set<String> = setOf(ARM64, ARM32, X86, X86_64)

    val supportedAbis: List<String> get() = Build.SUPPORTED_ABIS?.toList().orEmpty()
    val selectedAbi: String? get() = supportedAbis.firstOrNull { it in packagedAbis }
    val isSupportedDevice: Boolean get() = selectedAbi != null
}

/** LOG_MESSAGE (2) uses the flag bit for a shared AHB import failure; legacy JNI returns false. */
internal fun mpvPackedHardAhbRejection(word: Long): Boolean =
    word >= 0L && mpvPackedEventType(word) == 2 && (word and 0x8000L) != 0L
