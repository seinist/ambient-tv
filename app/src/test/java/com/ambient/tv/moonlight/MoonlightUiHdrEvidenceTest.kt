package com.ambient.tv.moonlight

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MoonlightUiHdrEvidenceTest {
    private val owner = Any()
    private val generation = 42L
    private val video = MoonlightVideoMetrics(
        hdr = true,
        hdrSignaled = true,
        hdrNegotiated = true,
        outputColorStandard = 6,
        outputColorTransfer = 6,
        presentationCallbacksInGeneration = 1,
    )
    private val status = MoonlightStreamStatus(
        phase = MoonlightStreamPhase.STREAMING,
        owner = owner,
        generation = generation,
        metrics = MoonlightStreamMetrics(video = video),
    )

    @Test
    fun requiresCurrentOwnerAndStreamingGeneration() {
        assertTrue(moonlightHasPresentedHdr10(status, owner, generation))
        assertFalse(moonlightHasPresentedHdr10(status, Any(), generation))
        assertFalse(moonlightHasPresentedHdr10(status, owner, generation + 1))
        assertFalse(moonlightHasPresentedHdr10(status.copy(phase = MoonlightStreamPhase.STOPPING), owner, generation))
    }

    @Test
    fun requiresMatchingHdr10OutputAndCurrentDecoderPresentation() {
        for (unconfirmed in listOf(
            video.copy(hdr = false),
            video.copy(hdrSignaled = null),
            video.copy(hdrSignaled = false),
            video.copy(hdrTransitionPending = true),
            video.copy(outputColorStandard = null),
            video.copy(outputColorStandard = 1),
            video.copy(outputColorTransfer = 7),
            video.copy(presentationCallbacksInGeneration = 0),
        )) {
            assertFalse(moonlightHasPresentedHdr10(
                status.copy(metrics = MoonlightStreamMetrics(video = unconfirmed)),
                owner,
                generation,
            ))
        }
    }
}
