package com.ambient.tv.notifications

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FallbackNoticeGateTest {
    @Test fun eachFallbackIsToldOncePerScope() {
        val gate = FallbackNoticeGate()
        assertTrue(gate.firstTime(PlaybackFallback.AUDIO_BITSTREAM, "title-a"))
        assertFalse(gate.firstTime(PlaybackFallback.AUDIO_BITSTREAM, "title-a"))
        // Another title, or another fallback for the same title, is new.
        assertTrue(gate.firstTime(PlaybackFallback.AUDIO_BITSTREAM, "title-b"))
        assertTrue(gate.firstTime(PlaybackFallback.AUDIO_STEREO, "title-a"))
        // Device-wide causes are told once.
        assertTrue(gate.firstTime(PlaybackFallback.VIDEO_VULKAN_DECODE, PlaybackFallbackNotices.DEVICE))
        assertFalse(gate.firstTime(PlaybackFallback.VIDEO_VULKAN_DECODE, PlaybackFallbackNotices.DEVICE))
        assertTrue(gate.firstTime(PlaybackFallback.GAME_VULKAN, null))
        assertFalse(gate.firstTime(PlaybackFallback.GAME_VULKAN, null))
    }

    @Test fun memoryStaysBoundedAndForgetsTheOldestFirst() {
        val gate = FallbackNoticeGate(capacity = 2)
        assertTrue(gate.firstTime(PlaybackFallback.VIDEO_ROUTE, "1"))
        assertTrue(gate.firstTime(PlaybackFallback.VIDEO_ROUTE, "2"))
        assertTrue(gate.firstTime(PlaybackFallback.VIDEO_ROUTE, "3"))
        assertFalse(gate.firstTime(PlaybackFallback.VIDEO_ROUTE, "3"))
        assertTrue(gate.firstTime(PlaybackFallback.VIDEO_ROUTE, "1"))
    }

    @Test fun everyFallbackHasItsOwnTitleAndText() {
        val titles = PlaybackFallback.entries.map { it.title }
        val texts = PlaybackFallback.entries.map { it.message }
        assertTrue(titles.distinct().size == titles.size)
        assertTrue(texts.distinct().size == texts.size)
    }
}
