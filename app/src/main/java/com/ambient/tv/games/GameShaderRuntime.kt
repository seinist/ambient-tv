package com.ambient.tv.games

import com.ambient.tv.BuildConfig
import com.ambient.tv.modules.ModuleRuntimeState
import com.ambient.tv.modules.SystemModule
import com.ambient.tv.modules.SystemModuleAvailability
import com.ambient.tv.modules.SystemModuleHost

/**
 * The native Vulkan Slang runtime (liblibrashader_capi.so). The game renderer opens it by name
 * when a native preset is used; the Kotlin side only decides whether native presets are offered.
 *
 * Every screen asks [nativeAvailable] instead of the build flag. In the Full build it equals the
 * flag. In a Modular build without the engine it is false, and the player behaves exactly like a
 * build made without the runtime (LIBRASHADER_NATIVE=0).
 */
internal object GameShaderRuntime {
    private val engine = SystemModule.SHADERS

    val nativeAvailable: Boolean
        get() = BuildConfig.LIBRASHADER_NATIVE && SystemModuleAvailability.present(engine) &&
            // A selected package that failed to load is not replaced by the embedded library.
            SystemModuleAvailability.state(engine).runtime != ModuleRuntimeState.FAILED

    /**
     * Before a game view is created: when a verified package is selected, load its library so
     * that the renderer's later open-by-name finds that copy. Without a package this does nothing
     * and the renderer opens the library in the APK as before.
     */
    fun prepare() {
        if (!BuildConfig.LIBRASHADER_NATIVE) return
        try {
            if (SystemModuleHost.loadSelected(engine) != null)
                SystemModuleAvailability.reportProbe(engine, external = true, success = true)
        } catch (e: Exception) {
            timber.log.Timber.w("Slang runtime package unavailable: %s", e.javaClass.simpleName)
        } catch (e: UnsatisfiedLinkError) {
            timber.log.Timber.w("Slang runtime package unavailable: %s", e.message)
        }
    }
}
