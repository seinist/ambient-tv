package com.ambient.tv.ui.player

import com.ambient.tv.data.local.AudioOptions
import org.junit.Assert.assertEquals
import org.junit.Test

/** A TV whose ARC to a soundbar announces E-AC3 but never starts it, and takes AC3 and stereo PCM. */
class BitstreamFailureAc3Test {
    private val arc = AudioRouteCapabilities(setOf("ac3", "eac3"), 2, true, outputTypes = listOf(10))
    private val options = AudioOptions(output = "auto")

    private fun plan(
        rejected: Set<String>, backend: String = "mpv", channels: Int? = 6,
        opts: AudioOptions = options, route: AudioRouteCapabilities = arc, media3Local: Boolean = false,
    ) = planAudioOutput(opts, "eac3", route, backend, sourcePassthrough = true,
        rejectedCodecs = rejected, sourceChannels = channels, media3LocalAvailable = media3Local)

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

    @Test fun media3UsesItsOwnEncoderAfterARefusedPassthrough() {
        assertEquals(AudioOutputMode.PASSTHROUGH, plan(emptySet(), backend = "media3", media3Local = true).mode)
        val local = plan(setOf("eac3"), backend = "media3", media3Local = true)
        assertEquals(AudioOutputMode.LOCAL_AC3, local.mode)
        assertEquals(false, local.needsMpv)
        // Without the local FFmpeg encoder Media3 keeps PCM and is not handed to mpv for it.
        val pcm = plan(setOf("eac3"), backend = "media3")
        assertEquals(AudioOutputMode.PCM, pcm.mode)
        assertEquals(false, pcm.needsMpv)
    }

    @Test fun vlcHasNoEncoderAndKeepsPcm() {
        assertEquals(AudioOutputMode.PCM, plan(setOf("eac3"), backend = "vlc", route = arc.copy(mpvAvailable = false)).mode)
        assertEquals(AudioOutputMode.PCM, plan(setOf("eac3"), backend = "vlc").mode)
    }

    @Test fun nativeAndIecFailuresAreRememberedApart() {
        val failures = AudioOutputFailures(ttlMs = 1_000)
        val signature = audioOutputSignature(arc)
        failures.record(signature, "eac3" + AudioBitstreamTransport.NATIVE.suffix, 0)
        assertEquals(true, failures.failed(signature, "eac3@native", 10))
        assertEquals(false, failures.failed(signature, "eac3" + AudioBitstreamTransport.IEC61937.suffix, 10))
    }
}
