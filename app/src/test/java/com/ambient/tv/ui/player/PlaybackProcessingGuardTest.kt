package com.ambient.tv.ui.player

import android.content.Context
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.data.local.Media3ImageOptions
import com.ambient.tv.data.local.MpvImageOptions
import com.ambient.tv.data.local.TitleVideoSettings
import com.ambient.tv.data.local.memoryPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Heavy GPU picture processing that killed or hung the player must not lock every later start. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE, application = android.app.Application::class)
class PlaybackProcessingGuardTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val guardPrefs get() = context.getSharedPreferences("playback_processing_guard", Context.MODE_PRIVATE)

    @Before fun clear() {
        PlaybackProcessingGuard.disarm(context)
        guardPrefs.edit().clear().commit()
    }

    private fun deadProcessMarker(backend: String, fields: String) {
        guardPrefs.edit().putString("backend", backend).putString("fields", fields).putInt("pid", -1).commit()
    }

    @Test fun heavyMpvChoicesAreEwaShaderUpscalersAndLoadedShaderHooks() {
        assertTrue(PlaybackProcessingGuard.heavyMpvScaler("ewa_lanczos"))
        assertFalse(PlaybackProcessingGuard.heavyMpvScaler("lanczos"))
        val o = MpvImageOptions(scaler = "ewa_lanczos", sharpening = "cas", downscaler = "ssim_down")
        assertEquals(mapOf("scaler" to "ewa_lanczos", "downscaler" to "ssim_down", "sharpening" to "cas"),
            PlaybackProcessingGuard.mpvHeavyFields(o, loadedShaders = listOf("cas", "ssim_down")))
        // Without a loaded shader a sharpening choice runs nowhere: nothing to guard for it.
        assertEquals(mapOf("scaler" to "ewa_lanczos", "downscaler" to "ssim_down"),
            PlaybackProcessingGuard.mpvHeavyFields(o, loadedShaders = emptyList()))
        assertTrue(PlaybackProcessingGuard.mpvHeavyFields(MpvImageOptions(), listOf("x")).isEmpty())
    }

    @Test fun aDiedProcessResetsExactlyTheRecordedMpvChoicesEverywhere() {
        val preferences = AppPreferences(memoryPreferences())
        preferences.mpvImageOptions = MpvImageOptions(scaler = "ewa_lanczos", sharpening = "cas", deband = "light")
        preferences.titleVideoSettings = mapOf(
            "plex:1" to TitleVideoSettings(mpv = MpvImageOptions(scaler = "ewa_lanczos")),
            "plex:2" to TitleVideoSettings(mpv = MpvImageOptions(scaler = "spline36", sharpening = "cas")),
        )
        deadProcessMarker("mpv", """{"scaler":"ewa_lanczos","sharpening":"cas"}""")

        val reset = PlaybackProcessingGuard.recoverAfterCrash(context, preferences)
        assertEquals(setOf("scaler", "sharpening"), reset.keys)
        val defaults = MpvImageOptions()
        assertEquals(defaults.scaler, preferences.mpvImageOptions.scaler)
        assertEquals(defaults.sharpening, preferences.mpvImageOptions.sharpening)
        // Unrecorded choices stay.
        assertEquals(MpvImageOptions(deband = "light").normalized().deband, preferences.mpvImageOptions.deband)
        assertEquals(defaults.scaler, preferences.titleVideoSettings.getValue("plex:1").mpv?.scaler)
        // Only stored values equal to the recorded ones are reset.
        assertEquals("spline36", preferences.titleVideoSettings.getValue("plex:2").mpv?.scaler)
        assertEquals(defaults.sharpening, preferences.titleVideoSettings.getValue("plex:2").mpv?.sharpening)
        // The marker is consumed.
        assertTrue(PlaybackProcessingGuard.recoverAfterCrash(context, preferences).isEmpty())
    }

    @Test fun media3EffectChainIsResetToo() {
        val preferences = AppPreferences(memoryPreferences())
        preferences.media3ImageOptions = Media3ImageOptions(enabled = true, scaler = "ewa_lanczos", brightness = 3)
        deadProcessMarker("media3", """{"scaler":"ewa_lanczos"}""")
        assertEquals(setOf("scaler"), PlaybackProcessingGuard.recoverAfterCrash(context, preferences).keys)
        assertEquals(Media3ImageOptions().scaler, preferences.media3ImageOptions.scaler)
        assertEquals(3, preferences.media3ImageOptions.brightness)
    }

    @Test fun theRunningProcessOrACleanReleaseResetsNothing() {
        val preferences = AppPreferences(memoryPreferences())
        preferences.mpvImageOptions = MpvImageOptions(scaler = "ewa_lanczos")
        PlaybackProcessingGuard.arm(context, "mpv", mapOf("scaler" to "ewa_lanczos"))
        // Same process (activity recreated): the player may simply still run.
        assertTrue(PlaybackProcessingGuard.recoverAfterCrash(context, preferences).isEmpty())
        PlaybackProcessingGuard.disarm(context, "mpv")
        assertEquals("ewa_lanczos", preferences.mpvImageOptions.scaler)
    }
}
