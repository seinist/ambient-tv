package com.ambient.tv.ui.player

import android.content.Context
import com.ambient.tv.data.local.AppPreferences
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
        guardPrefs.edit().clear().commit()
        PlaybackProcessingGuard.recoverAfterCrash(context)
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

    @Test fun legacyMarkerDoesNotTouchAnySavedOptions() {
        val preferences = AppPreferences(memoryPreferences())
        val global = MpvImageOptions(scaler = "ewa_lanczos", sharpening = "cas").normalized()
        preferences.mpvImageOptions = global
        preferences.titleVideoSettings = mapOf("plex:1" to TitleVideoSettings(mpv = global))
        val before = preferences.titleVideoSettings
        deadProcessMarker("mpv", """{"scaler":"ewa_lanczos","sharpening":"cas"}""")
        PlaybackProcessingGuard.recoverAfterCrash(context)
        assertEquals(global, preferences.mpvImageOptions)
        assertEquals(before, preferences.titleVideoSettings)
        assertFalse(guardPrefs.contains("fields"))
    }

    @Test fun stalledOwnerOnlyBypassesMatchingNextPlaybackAndCanRetry() {
        val original = MpvImageOptions(scaler = "ewa_lanczos")
        val fields = PlaybackProcessingGuard.mpvHeavyFields(original, listOf("configured"))
        val first = PlaybackProcessingGuard.Session(context, "mpv")
        first.arm("video:one", fields)
        first.stalled()
        val unrelated = PlaybackProcessingGuard.Session(context, "mpv")
        assertEquals(original, unrelated.mpvOptions("video:two", original))
        val next = PlaybackProcessingGuard.Session(context, "mpv")
        assertEquals(MpvImageOptions().scaler, next.mpvOptions("video:one", original).scaler)
        assertTrue(next.status.value != null)
        assertEquals("ewa_lanczos", original.scaler)
        next.retry()
        assertEquals(original, next.mpvOptions("video:one", original))
        assertEquals(null, next.status.value)
        assertEquals(original, unrelated.mpvOptions("video:one", original))
    }

    @Test fun oldOwnerCannotClearNewMarker() {
        val old = PlaybackProcessingGuard.Session(context, "mpv")
        val newer = PlaybackProcessingGuard.Session(context, "mpv")
        old.arm("video:one", mapOf("scaler" to "ewa_lanczos"))
        newer.arm("video:two", mapOf("scaler" to "ewa_lanczos"))
        old.disarm()
        assertTrue(guardPrefs.contains("fields"))
        newer.disarm()
        assertFalse(guardPrefs.contains("fields"))
    }
}
