package com.ambient.tv.ui.player

import android.content.Context
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.data.local.MpvImageOptions
import com.ambient.tv.data.local.TitleVideoSettings
import com.ambient.tv.data.local.memoryPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A heavy upscaler that killed or hung the player must not lock every later start. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE, application = android.app.Application::class)
class PlaybackProcessingGuardTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val guardPrefs get() = context.getSharedPreferences("playback_processing_guard", Context.MODE_PRIVATE)

    @Before fun clear() {
        guardPrefs.edit().clear().commit()
        PlaybackProcessingGuard.disarm(context)
    }

    @Test fun heavyScalersAreEwaAndShaderUpscalers() {
        assertTrue(PlaybackProcessingGuard.heavyMpvScaler("ewa_lanczos"))
        assertTrue(PlaybackProcessingGuard.heavyMpvScaler("ewa_lanczos4sharpest"))
        assertFalse(PlaybackProcessingGuard.heavyMpvScaler("lanczos"))
        assertFalse(PlaybackProcessingGuard.heavyMpvScaler("spline36"))
    }

    @Test fun aDiedProcessResetsTheUpscalerEverywhere() {
        val preferences = AppPreferences(memoryPreferences())
        preferences.mpvImageOptions = MpvImageOptions(scaler = "ewa_lanczos", sharpening = "low")
        preferences.titleVideoSettings = mapOf("plex:1" to TitleVideoSettings(mpv = MpvImageOptions(scaler = "ewa_lanczos")),
            "plex:2" to TitleVideoSettings(mpv = MpvImageOptions(scaler = "spline36")))
        // Marker left by another (dead) process.
        guardPrefs.edit().putString("backend", "mpv").putString("scaler", "ewa_lanczos").putInt("pid", -1).commit()

        assertEquals("ewa_lanczos", PlaybackProcessingGuard.recoverAfterCrash(context, preferences))
        assertEquals("lanczos", preferences.mpvImageOptions.scaler)
        // Only the upscaler changes; the other choices stay.
        assertEquals(MpvImageOptions(sharpening = "low").normalized().sharpening, preferences.mpvImageOptions.sharpening)
        assertEquals("lanczos", preferences.titleVideoSettings.getValue("plex:1").mpv?.scaler)
        assertEquals("spline36", preferences.titleVideoSettings.getValue("plex:2").mpv?.scaler)
        // The marker is consumed: the next start is normal.
        assertNull(PlaybackProcessingGuard.recoverAfterCrash(context, preferences))
    }

    @Test fun aCleanReleaseOrTheRunningProcessResetsNothing() {
        val preferences = AppPreferences(memoryPreferences())
        preferences.mpvImageOptions = MpvImageOptions(scaler = "ewa_lanczos")
        PlaybackProcessingGuard.arm(context, "mpv", "ewa_lanczos")
        // Same process (activity recreated): the player may simply still run.
        assertNull(PlaybackProcessingGuard.recoverAfterCrash(context, preferences))
        PlaybackProcessingGuard.disarm(context)
        assertEquals("ewa_lanczos", preferences.mpvImageOptions.scaler)
    }
}
