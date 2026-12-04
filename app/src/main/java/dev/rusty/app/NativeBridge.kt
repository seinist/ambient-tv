package dev.rusty.app

import android.content.Context
import android.util.Log
import com.ambient.tv.util.runBestEffort

/**
 * Binary-compatible Kotlin side for Rusty's MIT-licensed librespot Android core.
 * Keeping this package/class name is intentional: the prebuilt Rust JNI symbols target
 * Java_dev_rusty_app_NativeBridge_*.
 */
object NativeBridge {
    val available: Boolean
    init {
        // A verified, downloaded update of the receiver replaces the embedded library for this
        // process. Without one (the normal case) the embedded library loads exactly as before.
        var external = false
        available = try {
            external = com.ambient.tv.modules.SystemModuleHost.loadSelected(com.ambient.tv.modules.SystemModule.SPOTIFY) != null
            if (!external) {
                // Rusty >= 2.7 no longer links libc++_shared; other native components may still ship it.
                runBestEffort { System.loadLibrary("c++_shared") }
                System.loadLibrary("spotify_receiver_core")
            }
            true
        } catch (e: UnsatisfiedLinkError) {
            Log.w("SpotifyNative", "libspotify_receiver_core unavailable: ${e.message}")
            false
        } catch (e: Exception) {
            // A selected update that fails verification or activation is not replaced by the
            // embedded library in this process: part of its native code may already have run.
            Log.w("SpotifyNative", "Spotify receiver update unavailable: ${e.javaClass.simpleName}")
            false
        }
        if (external) com.ambient.tv.modules.SystemModuleAvailability.reportProbe(
            com.ambient.tv.modules.SystemModule.SPOTIFY, external = true, success = available)
        else com.ambient.tv.modules.SystemModuleAvailability.reportBundledProbe(
            com.ambient.tv.modules.SystemModule.SPOTIFY, available)
    }

    external fun initAndroidContext(context: Context, cacheDir: String)
    external fun initLogger()
    /** [startupVolumePercent] (0..100) is the volume a new Connect session starts at. */
    external fun startDevice(deviceName: String, deviceId: String, bitrateKbps: Int, startupVolumePercent: Int)
    external fun stopDevice()
    external fun play()
    external fun pause()
    external fun nextTrack()
    external fun previousTrack()
    external fun setSpotifyAttenuation(factor: Float, fadeMs: Int)
    external fun renameDevice(deviceName: String)
    external fun setStartupVolume(percent: Int)
    external fun requestAccessToken()
    /** Ambient TV patch (scripts/patches): signs the receiver in without a Connect handoff. */
    external fun loginWithAccessToken(token: String, clientId: String): Boolean
}
