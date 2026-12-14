package com.ambient.tv.ui.settings

import com.ambient.tv.ui.display.SdrToHdrPath
import com.ambient.tv.ui.display.SdrToHdrPlayerKind
import com.ambient.tv.ui.display.SdrToHdrSwitchFacts
import com.ambient.tv.ui.display.SdrToHdrUnavailableReason
import com.ambient.tv.ui.player.HdrDiagnosticDemand
import com.ambient.tv.ui.player.PlaybackHandle
import com.ambient.tv.ui.player.PlaybackStatus
import org.junit.Assert.*
import org.junit.Test

class HdrControlSamplingTest {
    private val display = SdrToHdrSwitchFacts(35, true, true, "force", false, 2f, 600f)
    private val demand = HdrDiagnosticDemand("video", "mpv", 1L)

    private class Handle(var path: SdrToHdrPath?) : PlaybackHandle {
        var reads = 0
        override fun sdrToHdrPath(): SdrToHdrPath? { reads++; return path }
        override fun status() = PlaybackStatus()
        override fun play() = Unit
        override fun pause() = Unit
        override fun seekTo(positionMs: Long) = Unit
        override fun release() = Unit
    }

    @Test fun noDemandNeverLooksUpHandleAndClearsEveryStaleRendererFact() {
        val stale = display.copy(player = SdrToHdrPlayerKind.VLC_GL,
            frameWidth = 3840, frameHeight = 2160, frameRate = 60f, pathBlocked = true,
            pathReason = SdrToHdrUnavailableReason.FILTER_CONFLICT)
        assertEquals(display, hdrControlPlaybackFacts(stale, null) {
            error("Idle, audio-only and display-only controls must not inspect the renderer")
        })
    }

    @Test fun activeOwnerPreservesExactPathFactsAndRefreshesWhenThePathChanges() {
        val path = SdrToHdrPath(SdrToHdrPlayerKind.MPV_VULKAN, 1920, 1080, 24f,
            blocked = true, reason = SdrToHdrUnavailableReason.FILTER_CONFLICT)
        val handle = Handle(path)
        val first = hdrControlPlaybackFacts(display, demand) { handle }
        assertEquals(display.copy(player = path.kind, frameWidth = path.width, frameHeight = path.height,
            frameRate = path.fps, pathBlocked = true, pathReason = path.reason), first)
        assertEquals(1, handle.reads)
        assertEquals(first, hdrControlPlaybackFacts(first, demand) { handle })
        handle.path = path.copy(blocked = false, reason = null)
        assertEquals(first.copy(pathBlocked = false, pathReason = null),
            hdrControlPlaybackFacts(first, demand) { handle })
        assertEquals(3, handle.reads)
    }

    @Test fun independentDisplayUpdatesDoNotChangeRendererEligibilityFacts() {
        val path = SdrToHdrPath(SdrToHdrPlayerKind.VLC_GL, 3840, 2160, 60f,
            blocked = true, reason = SdrToHdrUnavailableReason.FRAME_BUDGET)
        val handle = Handle(path)
        val playback = hdrControlPlaybackFacts(display, demand) { handle }
        val freshDisplay = HdrControlDisplayFacts(true, true, 1.75f, 450f, true)
        val merged = playback.withHdrControlDisplay(freshDisplay, "auto", true)
        assertEquals(playback.copy(mode = "auto", reducedEffects = true, ratio = 1.75f,
            peakNits = 450f), merged)
        assertEquals(1, handle.reads)
        assertEquals(merged.copy(displayHdr = false, wideColor = false, ratio = null,
            peakNits = null, hdr10Supported = false),
            merged.withHdrControlDisplay(HdrControlDisplayFacts(), "auto", true))
        assertEquals(1, handle.reads)
    }

    @Test fun missingEngineIsNotConfusedWithAnExistingUnsupportedEngine() {
        val unsupported = Handle(null)
        assertEquals(display.copy(player = SdrToHdrPlayerKind.MPV_UNSUPPORTED, pathBlocked = true),
            hdrControlPlaybackFacts(display, demand) { unsupported })
        assertEquals(1, unsupported.reads)
        assertEquals(display, hdrControlPlaybackFacts(display, demand) { null })
    }
}
