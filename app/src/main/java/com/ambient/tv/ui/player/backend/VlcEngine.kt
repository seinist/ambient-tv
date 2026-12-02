package com.ambient.tv.ui.player.backend

import com.ambient.tv.BuildConfig
import com.ambient.tv.modules.SystemModule
import com.ambient.tv.modules.SystemModuleAvailability
import com.ambient.tv.modules.SystemModuleHost

/**
 * VLC as an engine (libvlc.so, libvlcjni.so).
 *
 * [present] is the question every screen and every renderer decision asks before it names or
 * starts VLC. Always true in the Full build. In a Modular build without the engine VLC is neither
 * offered nor started; requests for it resolve to the standard player.
 */
object VlcEngine {
    private val engine = SystemModule.VLC

    val present: Boolean
        get() = SystemModuleAvailability.present(engine)

    /**
     * Registers where libVLC loads its libraries from (native/vlc-aar/jni-patches): a verified,
     * downloaded engine package if one is selected, otherwise the libraries in the APK.
     *
     * Only for the self-built VLC that carries the loader hook, and only when a package can be
     * involved at all: a build that embeds VLC and has never downloaded anything registers
     * nothing, so libVLC's own loading code runs exactly as before.
     */
    fun install() {
        if (!BuildConfig.VLC_HOST_LOADER) return
        if (!SystemModuleAvailability.external(engine) && !SystemModuleHost.hasPackageStorage) return
        runCatching {
            Class.forName("org.videolan.libvlc.AmbientNativeLoader").getField("loader").set(null, Runnable(::load))
        }.onFailure { timber.log.Timber.w("VLC loader hook unavailable: %s", it.javaClass.simpleName) }
    }

    private fun load() {
        var external = false
        try {
            external = SystemModuleHost.loadSelected(engine) != null
            if (!external) {
                System.loadLibrary("c++_shared")
                System.loadLibrary("vlc")
                System.loadLibrary("vlcjni")
            }
        } catch (e: UnsatisfiedLinkError) {
            report(external, false)
            throw e
        } catch (e: Exception) {
            // A selected package that fails verification or activation is not replaced by the
            // embedded libraries in this process: part of its native code may already have run.
            report(true, false)
            throw UnsatisfiedLinkError("VLC engine package unavailable: ${e.javaClass.simpleName}")
        }
        report(external, true)
    }

    private fun report(external: Boolean, success: Boolean) {
        if (external) SystemModuleAvailability.reportProbe(engine, external = true, success = success)
        else SystemModuleAvailability.reportBundledProbe(engine, success)
    }
}
