package com.ambient.tv.ui.player

import com.ambient.tv.data.local.AudioOptions
import org.junit.Assert.assertEquals
import org.junit.Test

/** A TV whose ARC to a soundbar announces E-AC3 but never starts it, and takes AC3 and stereo PCM. */
class MpvBitstreamFailureAc3Test {
    private val arc = AudioRouteCapabilities(setOf("ac3", "eac3"), 2, true, outputTypes = listOf(10))
    private val options = AudioOptions(output = "auto")

    private fun plan(
        rejected: Set<String>, backend: String = "mpv", channels: Int? = 6,
        opts: AudioOptions = options, route: AudioRouteCapabilities = arc,
    ) = planAudioOutput(opts, "eac3", route, backend, sourcePassthrough = true,
        rejectedCodecs = rejected, sourceChannels = channels)

    @Test fun passthroughIsUntouchedWithoutAFailure() {
        assertEquals(AudioOutputMode.PASSTHROUGH, plan(emptySet()).mode)
    }

    @Test fun failedEac3KeepsSurroundAsAc3OnMpv() {
        val failed = plan(setOf("eac3"))
        assertEquals(AudioOutputMode.LOCAL_AC3, failed.mode)
        assertEquals("5.1", failed.channels)
    }

    @Test fun failedAc3EncodeFallsBackToPcm() {
        assertEquals(AudioOutputMode.PCM, plan(setOf("eac3", "ac3")).mode)
    }

    @Test fun stereoSourcesAndStereoChoicesStayPcm() {
        assertEquals(AudioOutputMode.PCM, plan(setOf("eac3"), channels = 2).mode)
        assertEquals(AudioOutputMode.PCM, plan(setOf("eac3"), opts = options.copy(channels = "stereo")).mode)
        assertEquals(AudioOutputMode.PCM, plan(setOf("eac3"), opts = options.copy(output = "pcm")).mode)
        assertEquals(AudioOutputMode.PCM, plan(setOf("eac3"), opts = options.copy(localFallback = "pcm")).mode)
    }

    @Test fun multichannelPcmRoutesAndRoutesWithoutAc3StayPcm() {
        assertEquals(AudioOutputMode.PCM, plan(setOf("eac3"), route = arc.copy(pcmChannels = 6)).mode)
        assertEquals(AudioOutputMode.PCM, plan(setOf("eac3"), route = arc.copy(passthrough = setOf("eac3"))).mode)
    }

    @Test fun otherBackendsKeepTheirPlan() {
        assertEquals(AudioOutputMode.PCM, plan(setOf("eac3"), backend = "vlc", route = arc.copy(mpvAvailable = false)).mode)
    }
}
