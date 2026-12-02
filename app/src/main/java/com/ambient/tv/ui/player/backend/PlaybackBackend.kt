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
    private val engine = com.ambient.tv.modules.SystemModule.MPV

    /**
     * Whether MPV may be mentioned anywhere in the UI: the engine is on this installation.
     * Always true in the Full build. In a Modular build without the engine it is false, and
     * every list, hint and credit that names MPV leaves it out.
     */
    val shown: Boolean
        get() = com.ambient.tv.modules.SystemModuleAvailability.present(engine) &&
            // MPV links against FFmpeg; without it MPV cannot run and is not shown either.
            com.ambient.tv.modules.SystemModuleAvailability.present(com.ambient.tv.modules.SystemModule.FFMPEG)

    /**
     * A stored renderer choice as the UI shows it: "mpv" or "vlc" reads as the standard player
     * while that engine is not on this installation.
     */
    fun displayed(key: String): String =
        if ((key == "mpv" && !shown) || (key == "vlc" && !VlcEngine.present)) "media3" else key

    /** Renderer keys the UI offers: without "mpv" / "vlc" while that engine is not on this installation. */
    fun <T> offered(options: List<T>, key: (T) -> String): List<T> =
        if (shown && VlcEngine.present) options
        else options.filter { (key(it) != "mpv" || shown) && (key(it) != "vlc" || VlcEngine.present) }

    val selectedAbi: String?
        get() = NativeArmRuntime.selectedAbi

    /** True when the native libmpv payload and JNI shim can be loaded for this process ABI. */
    val nativeRuntimeAvailable: Boolean by lazy {
        // Engine not on this installation (Modular build): nothing to try and nothing to log.
        if (!NativeArmRuntime.isSupportedDevice || !shown) {
            false
        } else {
            var external = false
            runCatching {
                // A verified, downloaded engine package replaces the embedded libraries for this
                // process. Without one (the normal case) they load exactly as before.
                external = com.ambient.tv.modules.SystemModuleHost.loadSelected(engine) != null
                if (!external) {
                    // Android resolves libmpv.so/libambientmpv.so from the matching ABI directory
                    // (arm64-v8a, armeabi-v7a, x86 or x86_64). No manual library path is needed.
                    System.loadLibrary("mpv")
                    System.loadLibrary("ambientmpv")
                }
                MpvNativeBridge.nativeVersion().isNotBlank()
            }.onFailure { timber.log.Timber.e(it, "MPV native runtime could not be loaded") }.getOrDefault(false).also { loaded ->
                if (external) com.ambient.tv.modules.SystemModuleAvailability.reportProbe(engine, external = true, success = loaded)
                else com.ambient.tv.modules.SystemModuleAvailability.reportBundledProbe(engine, loaded)
            }
        }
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
        PlaybackBackend.MPV -> if (MpvBackendAvailability.isAvailable) PlaybackBackend.MPV else PlaybackBackend.MEDIA3
        // VLC not on this installation (Modular build): the standard player.
        PlaybackBackend.VLC -> if (VlcEngine.present) PlaybackBackend.VLC else PlaybackBackend.MEDIA3
        else -> backend
    }
}
