package com.ambient.tv.ui.player.backend

enum class PlaybackBackend(val key: String) {
    AUTO("auto"),
    MEDIA3("media3"),
    VLC("vlc"),
    MPV("mpv");

    companion object {
        fun fromKey(value: String?): PlaybackBackend = entries.firstOrNull { it.key == value } ?: AUTO
    }
}

object MpvBackendAvailability {
    val selectedAbi: String?
        get() = NativeArmRuntime.selectedAbi

    /** True when the native libmpv payload and JNI shim can be loaded for this process ABI. */
    @Volatile private var nativeStatus: Boolean? = null
    val nativeRuntimeAvailable: Boolean get() = nativeStatus == true

    /** Blocking probe: call on a worker; availability getters are snapshots. */
    @Synchronized
    internal fun probe(): Boolean {
        nativeStatus?.let { return it }
        var externalLoaded = false
        val available = if (!NativeArmRuntime.isSupportedDevice) {
            false
        } else {
            runCatching {
                // Android resolves libmpv.so/libambientmpv.so from the matching ABI directory
                // (arm64-v8a, armeabi-v7a, x86 or x86_64). No manual library path is needed.
                val external = com.ambient.tv.modules.SystemModuleHost.loadSelected(com.ambient.tv.modules.SystemModule.MPV)
                externalLoaded = external != null
                if (external == null) {
                    if (!com.ambient.tv.modules.SystemModuleAvailability.bundled(com.ambient.tv.modules.SystemModule.MPV))
                        return@runCatching false
                    System.loadLibrary("mpv")
                    System.loadLibrary("ambientmpv")
                }
                MpvNativeBridge.nativeVersion().isNotBlank()
            }.onFailure { timber.log.Timber.e(it, "MPV native runtime could not be loaded") }.getOrDefault(false)
        }
        if (available) {
            MpvNativeFeatures.probe()
            // An older downloaded mpv module lacks the sampler: the snapshot then stays /proc-only.
            com.ambient.tv.diagnostics.NativeThreadSnapshot.stackSampler = { tids, names ->
                runCatching { MpvNativeBridge.nativeThreadStacks(tids, names) }.getOrNull()
            }
        }
        nativeStatus = available
        com.ambient.tv.modules.SystemModuleAvailability.reportProbe(com.ambient.tv.modules.SystemModule.MPV, externalLoaded, available && MpvNativeBridge.rendererImplemented)
        return available
    }

    /**
     * Keep MPV disabled until the app-side controller/render surface is implemented.
     * Native libraries alone are not a usable playback backend.
     */
    val isAvailable: Boolean
        get() = nativeRuntimeAvailable && MpvNativeBridge.rendererImplemented
}

object PlaybackBackendResolver {
    fun resolve(requested: String?): PlaybackBackend = when (val backend = PlaybackBackend.fromKey(requested)) {
        PlaybackBackend.AUTO -> PlaybackBackend.MEDIA3
        PlaybackBackend.VLC -> if (VlcBackendAvailability.isAvailable) PlaybackBackend.VLC else PlaybackBackend.MEDIA3
        PlaybackBackend.MPV -> if (MpvBackendAvailability.isAvailable) PlaybackBackend.MPV else PlaybackBackend.MEDIA3
        else -> backend
    }
}
