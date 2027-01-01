package com.ambient.tv.ui.player.backend

import androidx.annotation.Keep
import android.content.Context
import android.system.Os
import java.io.File

/**
 * Native configuration ABI shared by libambientsvp, the mpv/VLC adapters and this JNI check
 * (include/ambientsvp.h, src/lib.rs). A mismatch means the native libraries were not rebuilt
 * together; SVP then stays unavailable instead of reading a foreign config struct.
 */
internal const val SVP_NATIVE_ABI = 2

/** A process-wide native gate also stops filters which are already running. Default is OFF. */
@Keep
internal object SvpNative {
    @Volatile private var loaded = false
    private var attempted = false
    private val gate = SvpGatePreparation()

    /** Probe the selected engine without enabling frame interpolation. */
    @Synchronized
    fun probe(): Boolean {
        if (!attempted) {
            var external = false
            attempted = true
            loaded = runCatching {
                val selected = com.ambient.tv.modules.SystemModuleHost.loadSelected(com.ambient.tv.modules.SystemModule.SVP)
                external = selected != null
                if (selected == null) {
                    if (!com.ambient.tv.modules.SystemModuleAvailability.bundled(com.ambient.tv.modules.SystemModule.SVP))
                        return@runCatching false
                    System.loadLibrary("ambientsvp")
                }
                val native = abi()
                if (native != SVP_NATIVE_ABI) {
                    timber.log.Timber.w("SVP disabled: libambientsvp ABI %d, app expects %d (rebuild native libs together)", native, SVP_NATIVE_ABI)
                }
                native == SVP_NATIVE_ABI
            }.onFailure { timber.log.Timber.w(it, "SVP runtime unavailable") }.getOrDefault(false)
            com.ambient.tv.modules.SystemModuleAvailability.reportProbe(
                com.ambient.tv.modules.SystemModule.SVP, external, loaded,
            )
        }
        return loaded
    }

    fun updateGate(allowed: Boolean, context: Context? = null): Boolean {
        // Profile reads happen in Compose, Coil and player polling. Never wait for
        // a module file check, dlopen or cache-directory IO on any of those callers.
        if (gate.request(allowed, ::setEnabled)) {
            val appContext = context?.applicationContext
            Thread({
                val available = runCatching { probe() }
                    .onFailure { timber.log.Timber.w(it, "SVP preparation failed") }.getOrDefault(false)
                if (available && appContext != null) {
                    // Never use external storage or accept an imported pipeline blob.
                    // Older ABI-compatible engines may lack the optional JNI method.
                    runCatching {
                        val dir = File(appContext.cacheDir.canonicalFile, "svp-pipelines-v1")
                        if (!dir.exists()) dir.mkdir()
                        if (dir.isDirectory && dir.canonicalFile == dir.absoluteFile) {
                            Os.chmod(dir.path, 448) // 0700
                            setCacheDirectory(dir.path.toByteArray(Charsets.UTF_8))
                        }
                    }.onFailure { timber.log.Timber.d(it, "SVP disk pipeline cache unavailable") }
                }
                gate.finished(available, ::setEnabled)
            }, "svp-prepare").apply { isDaemon = true }.start()
        }
        return allowed && gate.enabled
    }

    private external fun setCacheDirectory(path: ByteArray): Boolean
    private external fun abi(): Int
    fun isEnabledAndAvailable(): Boolean = gate.enabled

    private external fun setEnabled(enabled: Boolean)
    /** Process-wide diagnostics; called only after updateGate confirmed the library. */
    external fun enabled(): Boolean
    external fun interpolatedFrames(): Long
    private external fun settledCount(): Long
    private external fun hostTargetOutputs(): Long
    external fun gpuFrames(): Long
    private external fun residentOutputs(): Long
    private external fun hdrResidentOutputs(): Long
    private external fun dynamicSceneCapability(): Int
    fun dynamicSceneAvailable():Boolean = loaded&&runCatching { dynamicSceneCapability()==1 }.getOrDefault(false)

    /** Missing entry means an older engine; never enable its experimental transport. */
    fun residentOutputsOrNull(): Long? = if (loaded) runCatching { residentOutputs() }.getOrNull() else null
    fun hdrResidentOutputsOrNull(): Long? = if (loaded) runCatching { hdrResidentOutputs() }.getOrNull() else null

    /** Process-wide synthesized frames, or null while the library is not loaded. */
    fun interpolatedFramesOrNull(): Long? = if (loaded) runCatching { interpolatedFrames() }.getOrNull() else null

    /** Process-wide target-cadence outputs; static source copies count, bypass does not. */
    fun hostTargetOutputsOrNull(): Long? = if (loaded) runCatching { hostTargetOutputs() }.getOrNull() else null

    /** Process-wide count of SVP engines that settled; null without the library or on older builds. */
    fun settledCountOrNull(): Long? = if (loaded) runCatching { settledCount() }.getOrNull() else null
}
