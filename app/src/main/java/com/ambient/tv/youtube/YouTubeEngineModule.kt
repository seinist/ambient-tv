package com.ambient.tv.youtube

import com.ambient.tv.BuildConfig
import com.ambient.tv.modules.SystemModule
import com.ambient.tv.modules.SystemModuleAvailability
import com.ambient.tv.modules.SystemModuleHost

/**
 * The YouTube engine's JavaScript runtime (libj2v8.so, about 30 MB per ABI). SmartTube needs it
 * to open any stream, so YouTube and the trailers that play through it exist only with it.
 *
 * [present] is the one question every screen asks before it shows anything of YouTube or
 * trailers. It is false only where the build expects the engine as a download (Modular) and no
 * package is installed. Every other build answers true, as before this question existed:
 * YouTube's visibility never depended on whether the SmartTube sources were part of the build.
 */
object YouTubeEngineModule {
    private val engine = SystemModule.SMARTTUBE

    val present: Boolean
        get() = !SystemModuleAvailability.external(engine) ||
            SystemModuleAvailability.state(engine).installedVersion != null

    /**
     * Registers where J2V8 loads its library from (scripts/patch_smarttube_compat.py): a verified,
     * downloaded engine package if one is selected, otherwise the library in the APK. Only when
     * the sources carry the hook and a package can be involved; otherwise J2V8 loads as before.
     */
    fun install() {
        if (!BuildConfig.J2V8_HOST_LOADER) return
        if (!SystemModuleAvailability.external(engine) && !SystemModuleHost.hasPackageStorage) return
        runCatching {
            Class.forName("com.eclipsesource.v8.AmbientNativeLoader").getField("loader").set(null, Runnable(::load))
        }.onFailure { timber.log.Timber.w("J2V8 loader hook unavailable: %s", it.javaClass.simpleName) }
    }

    private fun load() {
        var external = false
        try {
            external = SystemModuleHost.loadSelected(engine) != null
            if (!external) System.loadLibrary("j2v8")
        } catch (e: UnsatisfiedLinkError) {
            report(external, false)
            throw e
        } catch (e: Exception) {
            // A selected package that fails verification or activation is not replaced by the
            // embedded library in this process: part of its native code may already have run.
            report(true, false)
            throw UnsatisfiedLinkError("YouTube engine package unavailable: ${e.javaClass.simpleName}")
        }
        report(external, true)
    }

    private fun report(external: Boolean, success: Boolean) {
        if (external) SystemModuleAvailability.reportProbe(engine, external = true, success = success)
        else SystemModuleAvailability.reportBundledProbe(engine, success)
    }
}
