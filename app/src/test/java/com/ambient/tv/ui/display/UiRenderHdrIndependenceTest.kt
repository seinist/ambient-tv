package com.ambient.tv.ui.display

import android.app.Activity
import android.app.Application
import android.content.pm.ActivityInfo
import com.ambient.tv.ui.player.PlaybackHandle
import com.ambient.tv.ui.player.PlaybackStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

/** Checks real Window requests and renderer boundaries, not a physical TV's HDR output. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class UiRenderHdrIndependenceTest {
    private val eligible = UiHdrEligibility(35, true, true, true, true, true, 2f)
    private val request = SdrToHdrRequest(400, displayId = 0, displayModeId = 1, referenceWhiteNits = 203)

    @Test fun sdrEmbeddedCanvasStillForwardsVideoConversionWithoutStoppingPlayback() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val window = activity.get().window
            val state = UiHdrState(window, canvasHdrSupported = false)
            val player = RecordingPlayer()
            try {
                state.update(eligible, "video")
                ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
                state.update(eligible, "video")
                // The outer HDR request has actually settled; headroom=1 is not just startup.
                assertEquals(ActivityInfo.COLOR_MODE_HDR, window.colorMode)
                assertEquals(1f, state.headroom, 0f)
                assertFalse(state.failed)

                state.updateVideoConversion(player, request, enabled = true)
                assertEquals(listOf(request), player.requests)
                assertEquals(SdrToHdrStatus.ACTIVE, state.sdrToHdrStatus)
                assertEquals(1f, state.headroom, 0f)

                state.reset()
                assertEquals(listOf(request, null), player.requests)
                assertEquals(ActivityInfo.COLOR_MODE_DEFAULT, window.colorMode)
            } finally {
                state.reset()
            }
        }
    }

    @Test fun disabledConversionDoesNotPollRendererAndRevokesPreviousOwnerOnce() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val state = UiHdrState(activity.get().window)
            val player = RecordingPlayer()
            val next = RecordingPlayer()
            try {
                repeat(100) { state.updateVideoConversion(player, request, enabled = false) }
                assertEquals(emptyList<SdrToHdrRequest?>(), player.requests)
                state.updateVideoConversion(player, request, enabled = true)
                assertEquals(listOf(request), player.requests)
                repeat(100) { state.updateVideoConversion(next, request, enabled = false) }
                assertEquals(listOf(request, null), player.requests)
                assertEquals(emptyList<SdrToHdrRequest?>(), next.requests)
                assertEquals(SdrToHdrStatus.OFF, state.sdrToHdrStatus)
                state.updateVideoConversion(next, request, enabled = true)
                state.reset()
                assertEquals(listOf(request, null), next.requests)
            } finally { state.reset() }
        }
    }

    @Test fun failedConversionCleanupRevokesWindowAndBlocksReplacementOwner() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val window = activity.get().window
            val state = UiHdrState(window)
            val previous = RecordingPlayer(failOnRevoke = true)
            val next = RecordingPlayer()
            try {
                state.update(eligible, "video")
                ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
                state.update(eligible, "video")
                state.updateVideoConversion(previous, request, enabled = true)
                assertEquals(ActivityInfo.COLOR_MODE_HDR, window.colorMode)

                state.updateVideoConversion(next, request, enabled = true)
                assertEquals(listOf(request, null), previous.requests)
                assertEquals(emptyList<SdrToHdrRequest?>(), next.requests)
                assertEquals(SdrToHdrStatus.FAILED, state.sdrToHdrStatus)
                assertEquals(ActivityInfo.COLOR_MODE_DEFAULT, window.colorMode)
                assertEquals(1f, state.requestedWindowHeadroom, 0f)
                assertEquals(1f, state.headroom, 0f)
                org.junit.Assert.assertTrue(state.failed)

                state.update(eligible, "next")
                ShadowSystemClock.advanceBy(Duration.ofSeconds(2))
                state.update(eligible, "next")
                state.updateVideoConversion(next, request, enabled = true)
                assertEquals(emptyList<SdrToHdrRequest?>(), next.requests)
                assertEquals(ActivityInfo.COLOR_MODE_DEFAULT, window.colorMode)
                state.reset()
                assertEquals(SdrToHdrStatus.FAILED, state.sdrToHdrStatus)
            } finally { state.reset() }
        }
    }

    @Test fun reportedConversionCleanupFailureAlsoBlocksReplacement() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val state = UiHdrState(activity.get().window)
            val previous = RecordingPlayer(reportFailedRevoke = true)
            val next = RecordingPlayer()
            try {
                state.updateVideoConversion(previous, request, enabled = true)
                state.updateVideoConversion(next, request, enabled = true)
                assertEquals(listOf(request, null), previous.requests)
                assertEquals(emptyList<SdrToHdrRequest?>(), next.requests)
                assertEquals(SdrToHdrStatus.FAILED, state.sdrToHdrStatus)
                org.junit.Assert.assertTrue(state.failed)
            } finally { state.reset() }
        }
    }

    @Test fun nestedUnknownPopupsSuspendOnceAndOnlyResumeAfterLastClose() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val window = activity.get().window
            val state = UiHdrState(window)
            val requests = mutableListOf<SdrToHdrRequest?>()
            val lease = recordingLease(false, requests)
            try {
                state.attachAmbient(lease)
                state.updateAmbient(eligible, request, "ambient")
                ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
                state.updateAmbient(eligible, request, "ambient")
                assertEquals(ActivityInfo.COLOR_MODE_HDR, window.colorMode)
                val before = requests.size
                state.openPopup()
                state.openPopup()
                assertEquals(before + 1, requests.size)
                assertEquals(null, requests.last())
                assertEquals(ActivityInfo.COLOR_MODE_DEFAULT, window.colorMode)
                state.closePopup()
                org.junit.Assert.assertTrue(state.suspended)
                state.update(eligible, "ambient")
                ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
                state.update(eligible, "ambient")
                assertEquals(ActivityInfo.COLOR_MODE_DEFAULT, window.colorMode)
                state.closePopup()
                assertFalse(state.suspended)
                state.update(eligible, "ambient")
                ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
                state.update(eligible, "ambient")
                assertEquals(ActivityInfo.COLOR_MODE_HDR, window.colorMode)
            } finally {
                state.detachAmbient(lease)
                state.reset()
            }
        }
    }

    @Test fun nativeOutputOwnsUiWithoutStartingVideoConversion() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val window = activity.get().window
            val state = UiHdrState(window)
            val player = RecordingPlayer()
            val lease = NativeUiHdrLease { NativeUiHdrTransfer.PQ }
            try {
                state.updateVideoConversion(player, request, enabled = true)
                state.attachNative(lease)
                assertEquals(listOf(request, null), player.requests)
                assertEquals(lease, state.nativeOwner)
                state.updateVideoConversion(player, request, enabled = true)
                assertEquals(listOf(request, null), player.requests)
                state.updateNative(eligible, lease)
                ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
                state.updateNative(eligible, lease)
                assertEquals(ActivityInfo.COLOR_MODE_HDR, window.colorMode)
                assertEquals(2f, state.headroom, 0f)
                state.detachNative(lease)
                assertEquals(null, state.nativeOwner)
                assertEquals(ActivityInfo.COLOR_MODE_DEFAULT, window.colorMode)
                assertEquals(listOf(request, null), player.requests)
            } finally { state.reset() }
        }
    }

    @Test fun forcedHdrIsNotResetByAmbientLeaseChanges() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val window = activity.get().window
            val state = UiHdrState(window)
            val requests = mutableListOf<SdrToHdrRequest?>()
            val lease = recordingLease(false, requests)
            try {
                state.configureMode("force")
                val force = eligible.copy(forced = true)
                state.update(force, "force")
                ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
                state.update(force, "force")
                assertEquals(ActivityInfo.COLOR_MODE_HDR, window.colorMode)
                state.attachAmbient(lease)
                assertEquals(ActivityInfo.COLOR_MODE_HDR, window.colorMode)
                assertEquals(2f, state.headroom, 0f)
                state.detachAmbient(lease)
                assertEquals(ActivityInfo.COLOR_MODE_HDR, window.colorMode)
                assertEquals(listOf<SdrToHdrRequest?>(null), requests)
            } finally { state.reset() }
        }
    }

    @Test fun nativeCanvasUsesMeasuredGainButKeepsStableWindowRequest() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val window = activity.get().window
            val state = UiHdrState(window)
            try {
                state.update(eligible.copy(headroom = 1.25f), "video")
                ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
                state.update(eligible.copy(headroom = 1.25f), "video")
                assertEquals(ActivityInfo.COLOR_MODE_HDR, window.colorMode)
                assertEquals(2f, state.requestedWindowHeadroom, 0f)
                assertEquals(1.25f, state.headroom, 0f)
                state.update(eligible.copy(headroom = 1.5f), "video")
                assertEquals(2f, state.requestedWindowHeadroom, 0f)
                assertEquals(1.5f, state.headroom, 0f)
                state.reset()
                assertEquals(1f, state.headroom, 0f)
                assertEquals(1f, state.requestedWindowHeadroom, 0f)
                assertEquals(ActivityInfo.COLOR_MODE_DEFAULT, window.colorMode)
            } finally { state.reset() }
        }
    }

    @Test fun onlyCanvasAmbientOutputIsBlockedWhileNativeAmbientSurfaceRemainsEligible() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val window = activity.get().window
            val state = UiHdrState(window, canvasHdrSupported = false)
            val canvasRequests = mutableListOf<SdrToHdrRequest?>()
            val nativeRequests = mutableListOf<SdrToHdrRequest?>()
            val canvas = recordingLease(windowOutput = true, canvasRequests)
            val native = recordingLease(windowOutput = false, nativeRequests)
            try {
                state.attachAmbient(canvas)
                state.updateAmbient(eligible, request, "canvas")
                assertEquals(listOf<SdrToHdrRequest?>(null), canvasRequests)
                assertEquals(1f, state.headroom, 0f)
                assertEquals(ActivityInfo.COLOR_MODE_DEFAULT, window.colorMode)
                assertFalse(state.failed)

                state.detachAmbient(canvas)
                state.attachAmbient(native)
                state.updateAmbient(eligible, request, "native")
                ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
                state.updateAmbient(eligible, request, "native")
                assertEquals(listOf(request, request), nativeRequests)
                assertEquals(ActivityInfo.COLOR_MODE_HDR, window.colorMode)
                assertEquals(1f, state.headroom, 0f)
                assertFalse(state.failed)
            } finally {
                state.detachAmbient(canvas)
                state.detachAmbient(native)
                state.reset()
            }
        }
    }

    private fun recordingLease(windowOutput: Boolean, requests: MutableList<SdrToHdrRequest?>) =
        AmbientHdrLease(windowOutput = windowOutput, priority = 1) { request ->
            requests += request
            if (request == null) SdrToHdrStatus.OFF else SdrToHdrStatus.ACTIVE
        }

    private class RecordingPlayer(
        private val failOnRevoke: Boolean = false,
        private val reportFailedRevoke: Boolean = false,
    ) : PlaybackHandle {
        val requests = mutableListOf<SdrToHdrRequest?>()
        override fun updateSdrToHdr(request: SdrToHdrRequest?): SdrToHdrStatus {
            requests += request
            if (request == null && failOnRevoke) error("Conversion cleanup failed")
            if (request == null && reportFailedRevoke) return SdrToHdrStatus.FAILED
            return if (request == null) SdrToHdrStatus.OFF else SdrToHdrStatus.ACTIVE
        }
        override fun status() = PlaybackStatus(playing = true, positionMs = 30_000L, durationMs = 300_000L)
        override fun play(): Unit = error("UI HDR must not restart playback")
        override fun pause(): Unit = error("UI HDR must not pause playback")
        override fun seekTo(positionMs: Long): Unit = error("UI HDR must not seek playback")
        override fun detachVideoOutput(): Unit = error("UI HDR must not detach the video output")
        override fun release(): Unit = error("UI HDR must not release playback")
    }
}
