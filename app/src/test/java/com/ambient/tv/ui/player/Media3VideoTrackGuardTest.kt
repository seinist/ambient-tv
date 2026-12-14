package com.ambient.tv.ui.player

import org.junit.Assert.*
import org.junit.Test

class Media3VideoTrackGuardTest {
    @Test fun unsupportedVideoIsDetected() {
        assertTrue(media3HasUnsupportedVideo(listOf(false), false))
        assertTrue(media3HasUnsupportedVideo(listOf(false, false), false))
    }
    @Test fun intentionalAudioOnlyAndEmptyTracksDoNotTriggerFallback() {
        assertFalse(media3HasUnsupportedVideo(emptyList(), false))
        assertFalse(media3HasUnsupportedVideo(listOf(false), true))
    }
    @Test fun knownVideoMissingAllVideoTracksDoesNotContinueAsAudio() {
        assertTrue(media3HasUnsupportedVideo(emptyList(), false, expectVideo = true, hasAudio = true))
        assertFalse(media3HasUnsupportedVideo(emptyList(), true, expectVideo = true, hasAudio = true))
        assertFalse(media3HasUnsupportedVideo(emptyList(), false, expectVideo = false, hasAudio = true))
        assertFalse(media3HasUnsupportedVideo(emptyList(), false, expectVideo = true, hasAudio = false))
    }
    @Test fun missingPictureRequiresContinuousAdvancingPlayback() {
        val watch = MissingVideoProgress()
        assertFalse(watch.observe(0, 0, 1, true))
        for (i in 1..7) assertFalse(watch.observe(i * 1000L, i * 1000L, 1, true))
        assertTrue(watch.observe(8000, 8000, 1, true))
        assertFalse(watch.observe(9000, 9000, 1, null))
        assertFalse(watch.observe(10000, 10000, 1, true))
        assertFalse(watch.observe(11000, 1000, 2, true))
        assertFalse(watch.observe(20000, 1000, 2, true))
        assertFalse(watch.observe(21000, 1000, 2, false))
    }

    @Test fun playableVideoAlternativePreventsFallback() {
        assertFalse(media3HasUnsupportedVideo(listOf(false, true), false))
    }
}
