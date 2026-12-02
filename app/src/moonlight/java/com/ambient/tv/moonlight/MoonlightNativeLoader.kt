package com.ambient.tv.moonlight

import com.ambient.tv.modules.SystemModule
import com.ambient.tv.modules.SystemModuleAvailability
import com.ambient.tv.modules.SystemModuleHost
import com.limelight.nvstream.jni.AmbientNativeLoader

/**
 * Decides where libmoonlight-core.so is loaded from when Moonlight's JNI bridge initializes
 * (scripts/patches/moonlight/0023): a verified, downloaded engine package if one is selected,
 * otherwise the library in the APK exactly as before.
 */
object MoonlightNativeLoader {
    /** Registers the loader only; loads nothing and does not initialize the bridge. */
    fun install() {
        AmbientNativeLoader.loader = Runnable {
            var external = false
            try {
                external = SystemModuleHost.loadSelected(SystemModule.MOONLIGHT) != null
                if (!external) System.loadLibrary("moonlight-core")
            } catch (e: UnsatisfiedLinkError) {
                report(external, false)
                throw e
            } catch (e: Exception) {
                // A selected package that fails verification or activation is not replaced by the
                // embedded library in this process: part of its native code may already have run.
                report(true, false)
                throw UnsatisfiedLinkError("Moonlight engine package unavailable: ${e.javaClass.simpleName}")
            }
            report(external, true)
        }
    }

    private fun report(external: Boolean, success: Boolean) {
        if (external) SystemModuleAvailability.reportProbe(SystemModule.MOONLIGHT, external = true, success = success)
        else SystemModuleAvailability.reportBundledProbe(SystemModule.MOONLIGHT, success)
    }
}
