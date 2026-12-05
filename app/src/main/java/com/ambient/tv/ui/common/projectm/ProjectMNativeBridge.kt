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
    @Volatile private var selectedPath: String? = null
    internal fun sharedNativePath(): String? = if (isAvailable) selectedPath else null
    /** Only expose ProjectM-specific controls after the actual runtime probe. */
    val canConfigure: Boolean
        get() = isAvailable

    @Volatile private var status: ProjectMRuntimeStatus? = null

    /** Blocking cold-start probe: call from an IO worker, never from a UI getter. */
    @Synchronized
    internal fun probe(): Boolean {
        status?.let { return it.available }
        var external = false
        val result = runCatching {
            val loaded = com.ambient.tv.modules.SystemModuleHost.loadSelected(com.ambient.tv.modules.SystemModule.PROJECTM)
            external = loaded != null
            if (loaded == null && !com.ambient.tv.modules.SystemModuleAvailability.bundled(com.ambient.tv.modules.SystemModule.PROJECTM))
                return@runCatching ProjectMRuntimeStatus(false, error = "module not installed")
            selectedPath = loaded?.nativeDirectory?.resolve("libambientprojectm.so")?.absolutePath ?: "libambientprojectm.so"
            if (loaded == null) probeProjectMRuntime(
                abiSupported = com.ambient.tv.ui.player.backend.NativeArmRuntime.isSupportedDevice,
                loadLibrary = System::loadLibrary,
                readVersion = ProjectMNativeBridge::nativeVersion,
            ) else probeProjectMRuntime(
                abiSupported = com.ambient.tv.ui.player.backend.NativeArmRuntime.isSupportedDevice,
                loadLibrary = {}, // Runtime already loaded the complete native dependency graph.
                readVersion = ProjectMNativeBridge::nativeVersion,
            )
        }.getOrElse { ProjectMRuntimeStatus(false, error = it.javaClass.simpleName) }
        status = result
        com.ambient.tv.modules.SystemModuleAvailability.reportProbe(com.ambient.tv.modules.SystemModule.PROJECTM, external, result.available)
        result.also { result ->
            if (result.available) {
                timber.log.Timber.i("projectM native runtime %s (%s)",
                    result.version, com.ambient.tv.ui.player.backend.NativeArmRuntime.selectedAbi)
            } else {
                timber.log.Timber.w("projectM native runtime unavailable on %s: %s",
                    com.ambient.tv.ui.player.backend.NativeArmRuntime.selectedAbi ?: "unsupported ABI",
                    result.error ?: "unknown error")
            }
        }
        return result.available
    }

    val isAvailable: Boolean get() = status?.available == true
    val version: String? get() = status?.version
    val unavailableReason: String? get() = status?.error
}
