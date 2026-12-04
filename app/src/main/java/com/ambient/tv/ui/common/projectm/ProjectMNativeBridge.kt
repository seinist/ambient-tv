package com.ambient.tv.ui.common.projectm

import com.ambient.tv.util.runBestEffort

internal object ProjectMNativeBridge {
    external fun nativeCreate(): Long
    external fun nativeSetAudioSource(handle: Long, source: Int)
    external fun nativeDestroy(handle: Long)
    external fun nativeResize(handle: Long, width: Int, height: Int, meshX: Int, meshY: Int)
    /** 0 = frame rendered; 1 = the direct HDR output could not be prepared (HDR must be revoked). */
    external fun nativeRender(handle: Long): Int
    /** GL thread only. Direct BT.2020 PQ output into the current (10-bit, PQ) window surface. */
    external fun nativeSetHdrOutput(handle: Long, enabled: Boolean, peakNits: Float, referenceWhiteNits: Float, vivid: Float)
    /** Process-wide persistent GL program-binary cache; null disables persistence. */
    external fun nativeSetProgramCacheDir(path: String?)
    external fun nativeSetFps(handle: Long, fps: Int)
    external fun nativeFeedPcm(handle: Long, samples: FloatArray)
    external fun nativeLoadPreset(handle: Long, presetData: String, smooth: Boolean)
    external fun nativeSetTexturePath(handle: Long, path: String)
    external fun nativeSetPresetDuration(handle: Long, seconds: Double)
    external fun nativeSetSoftCutDuration(handle: Long, seconds: Double)
    external fun nativeSetBeatSensitivity(handle: Long, sensitivity: Float)
    external fun nativeSetLocked(handle: Long, locked: Boolean)
    /** Developer-only PGO export; returns false in regular builds. */
    external fun nativeWriteProfile(path: String): Boolean
    external fun nativeVersion(): String
}

internal data class ProjectMRuntimeStatus(
    val available: Boolean,
    val version: String? = null,
    val error: String? = null,
)

internal fun probeProjectMRuntime(
    abiSupported: Boolean,
    loadLibrary: (String) -> Unit,
    readVersion: () -> String,
): ProjectMRuntimeStatus {
    if (!abiSupported) return ProjectMRuntimeStatus(false, error = "unsupported ABI")
    // projectM itself uses libc++_shared. Android normally resolves it transitively, but explicitly
    // loading the packaged runtime first also covers devices whose linker namespace does not make
    // that dependency visible until another native engine has run.
    runBestEffort { loadLibrary("c++_shared") }
    return runCatching {
        loadLibrary("projectM-4")
        loadLibrary("ambientprojectm")
        readVersion().trim().takeIf(String::isNotBlank)
            ?.let { ProjectMRuntimeStatus(true, version = it) }
            ?: ProjectMRuntimeStatus(false, error = "native version probe returned empty")
    }.getOrElse { error ->
        ProjectMRuntimeStatus(
            available = false,
            error = buildString {
                append(error.javaClass.simpleName)
                error.message?.takeIf(String::isNotBlank)?.let { append(": "); append(it) }
            },
        )
    }
}

object ProjectMAvailability {
    /** Configuration is meaningful for every ABI the app ships projectM for, even if this run's
     * native probe failed. That keeps the handheld UI reachable and lets playback fall back safely. */
    val canConfigure: Boolean
        get() = com.ambient.tv.ui.player.backend.NativeArmRuntime.isSupportedDevice && shown

    private val engine = com.ambient.tv.modules.SystemModule.PROJECTM

    /**
     * Whether projectM may be mentioned anywhere in the UI: the engine is on this installation.
     * Always true in the Full build. In a Modular build without the engine every list, hint and
     * credit that names projectM leaves it out.
     */
    val shown: Boolean
        get() = com.ambient.tv.modules.SystemModuleAvailability.present(engine)

    /** A stored visualizer choice as the UI shows it: "projectm" reads as the spectrum while not shown. */
    fun displayed(mode: String): String = if (mode == "projectm" && !shown) "spectrum" else mode

    /** Visualizer modes the UI offers: without "projectm" while projectM is not shown. */
    fun offered(modes: List<String>): List<String> = if (shown) modes else modes.filter { it != "projectm" }

    @Volatile private var loadedPack: java.io.File? = null

    /**
     * The preset pack of the loaded engine package, or null to read presets from the APK. Only
     * where a package can be involved does this load the engine first; a build that embeds
     * projectM and never downloaded anything reads its APK assets without loading any library.
     */
    fun presetPack(): java.io.File? {
        if (com.ambient.tv.modules.SystemModuleAvailability.external(engine) ||
            com.ambient.tv.modules.SystemModuleHost.hasPackageStorage) status
        return loadedPack
    }

    private val status: ProjectMRuntimeStatus by lazy {
        // A verified, downloaded engine package replaces the embedded libraries for this process.
        // Without one (the normal case) they load exactly as before. The players find projectM's
        // audio tap only in an already loaded library, so there is never a second copy.
        var external = false
        val packageFailure = runCatching {
            val loaded = if (shown) com.ambient.tv.modules.SystemModuleHost.loadSelected(engine) else null
            external = loaded != null
            loadedPack = loaded?.assets?.let { java.io.File(it, "projectm/pack.zip") }?.takeIf { it.isFile }
        }.exceptionOrNull()
        val load: (String) -> Unit = if (external) { _: String -> } else System::loadLibrary
        (if (packageFailure != null) ProjectMRuntimeStatus(false, error = "engine package: ${packageFailure.javaClass.simpleName}")
        else probeProjectMRuntime(
            abiSupported = canConfigure,
            loadLibrary = load,
            readVersion = ProjectMNativeBridge::nativeVersion,
        )).also { result ->
            if (external || packageFailure != null)
                com.ambient.tv.modules.SystemModuleAvailability.reportProbe(engine, external = true, success = result.available)
            else if (shown) com.ambient.tv.modules.SystemModuleAvailability.reportBundledProbe(engine, result.available)
            // Engine not on this installation (Modular build): nothing to report or log.
            if (!shown) return@also
            if (result.available) {
                timber.log.Timber.i("projectM native runtime %s (%s)",
                    result.version, com.ambient.tv.ui.player.backend.NativeArmRuntime.selectedAbi)
            } else {
                timber.log.Timber.w("projectM native runtime unavailable on %s: %s",
                    com.ambient.tv.ui.player.backend.NativeArmRuntime.selectedAbi ?: "unsupported ABI",
                    result.error ?: "unknown error")
            }
        }
    }

    val isAvailable: Boolean get() = status.available
    val version: String? get() = status.version
    val unavailableReason: String? get() = status.error
}
