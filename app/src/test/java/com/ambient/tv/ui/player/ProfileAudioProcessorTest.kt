package com.ambient.tv.ui.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.data.local.AudioOptions
import com.ambient.tv.data.local.memoryPreferences
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class ProfileAudioProcessorTest {
    // Exercise the legacy API explicitly.
    @Suppress("DEPRECATION")
    private fun process(samples: ShortArray, channels: Int, options: AudioOptions, routeChannels: Int = 8, channelMask: Int = -1): Pair<Int, ShortArray> {
        val session = AudioSession(AppPreferences(memoryPreferences()), "media3", false)
        session.route = AudioRouteCapabilities(pcmChannels = routeChannels)
        session.update(options)
        val processor = ProfileAudioProcessor(session)
        processor.setInputLayout(androidx.media3.common.Format.Builder().setSampleMimeType("audio/raw")
            .setChannelCount(channels).setChannelMask(channelMask).build(), null)
        val output = processor.configure(AudioProcessor.AudioFormat(48000, channels, C.ENCODING_PCM_16BIT))
        processor.flush()
        val input = ByteBuffer.allocateDirect(samples.size * 2).order(ByteOrder.nativeOrder())
        samples.forEach(input::putShort)
        input.flip()
        processor.queueInput(input)
        assertFalse(input.hasRemaining())
        val buffer = processor.output.order(ByteOrder.nativeOrder())
        return output.channelCount to ShortArray(buffer.remaining() / 2) { buffer.short }
    }

    @Test fun threePointOneMaskKeepsCenterAndDoesNotMixLfeAsSurround() {
        val options = AudioOptions(output = "pcm", channels = "stereo")
        val (_, center) = process(shortArrayOf(0, 0, 10000, 0), 4, options, channelMask = 0x3c)
        assertTrue(center[0] > 0)
        assertEquals(center[0], center[1])
        val (_, lfe) = process(shortArrayOf(0, 0, 0, 10000), 4, options, channelMask = 0x3c)
        assertArrayEquals(shortArrayOf(0, 0), lfe)
        val (_, mono) = process(shortArrayOf(10000), 1, options, channelMask = 0x4)
        assertArrayEquals(shortArrayOf(10000, 10000), mono)
    }

    @Test fun automaticStereoRouteKeepsEveryFullRangeChannel() {
        for (count in listOf(6, 8)) for (channel in 0 until count) {
            val input = ShortArray(count * 2)
            input[channel] = 10000
            input[count + channel] = -10000
            val (outputChannels, output) = process(input, count, AudioOptions(output = "pcm"), 2)
            assertEquals(2, outputChannels)
            assertEquals(4, output.size)
            if (channel == 3) assertTrue(output.all { it == 0.toShort() })
            else assertTrue(output.take(2).any { it > 0 })
            if (channel == 2) assertEquals(output[0], output[1])
            assertEquals(-output[0].toInt(), output[2].toInt())
            assertEquals(-output[1].toInt(), output[3].toInt())
        }
    }

    @Test fun automaticSixChannelRouteFoldsEightChannelInputWithoutChangingProfile() {
        val frame = shortArrayOf(100, 200, 300, 400, 500, 600, 700, 800)
        val (channels, output) = process(frame + frame, 8, AudioOptions(output = "pcm"), routeChannels = 6)
        assertEquals(6, channels)
        assertArrayEquals(shortArrayOf(100, 200, 300, 400, 849, 990, 100, 200, 300, 400, 849, 990), output)
        val (wideChannels, wideOutput) = process(frame, 8, AudioOptions(output = "pcm"), routeChannels = 8)
        assertEquals(8, wideChannels)
        assertArrayEquals(frame, wideOutput)
    }

    @Test(expected = IllegalArgumentException::class)
    fun invalidChannelMappingIsAConfigurationError() {
        val session = AudioSession(AppPreferences(memoryPreferences()), "media3", false)
        val processor = ProfileAudioProcessor(session)
        processor.setInputLayout(androidx.media3.common.Format.Builder().setSampleMimeType("audio/raw")
            .setChannelCount(2).build(), intArrayOf(0, 2))
    }

    @Test fun keptDownmixLimitsAfterSummingAllChannels() {
        val (channels, output) = process(ShortArray(6 * 4) { 32767 }, 6,
            AudioOptions(output = "pcm", channels = "stereo", maintainDownmixVolume = true))
        assertEquals(2, channels)
        assertTrue(output.all { it in 1..31130 })
    }

    @Test fun sevenPointOneDownmixKeepsBothSurroundPairsAndFrameBoundaries() {
        val frame = shortArrayOf(100, 200, 300, 400, 500, 600, 700, 800)
        val (channels, output) = process(frame + frame, 8, AudioOptions(output = "pcm", channels = "5.1"))
        assertEquals(6, channels)
        assertArrayEquals(shortArrayOf(100, 200, 300, 400, 849, 990, 100, 200, 300, 400, 849, 990), output)
    }

    @Test fun sixPointOneFoldUsesNamedBackCenterAndSurroundPositions() {
        val options = AudioOptions(output = "pcm", channels = "5.1")
        // FL FR FC LFE BL BR BC (rather than the count-only BC SL SR order).
        val (_, output) = process(shortArrayOf(100, 200, 300, 400, 500, 600, 700), 7,
            options, channelMask = 0x4fc)
        assertArrayEquals(shortArrayOf(100, 200, 300, 400, 704, 774), output)
    }

    @Test fun correlatedSevenPointOnePeaksAreLimitedAcrossAllOutputChannels() {
        val (_, output) = process(shortArrayOf(16384, -16384, 8192, 0, 32767, 16384, 32767, 16384),
            8, AudioOptions(output = "pcm", channels = "5.1"))
        assertEquals(6, output.size)
        assertTrue(output.all { kotlin.math.abs(it.toInt()) <= 31130 })
        assertEquals(31130, output[4].toInt())
        assertEquals(output[4] / 2f, output[5].toFloat(), 2f)
        assertEquals(-output[0].toInt(), output[1].toInt())
        assertEquals(output[0] / 2f, output[2].toFloat(), 1f)
        assertTrue(output[0] in 1..16383)
    }

    @Test fun sixPointOnePlacementWithDiscreteBackSpeakersLimitsCoherentPeaks() {
        val options = AudioOptions(output = "pcm", channels = "7.1")
        // FL FR FC LFE BL BR BC: the back centre is added to both occupied rear channels.
        val (channels, output) = process(shortArrayOf(16384, -16384, 8192, 0, 32767, 32767, 32767),
            7, options, channelMask = 0x4fc)
        assertEquals(8, channels)
        assertEquals(8, output.size)
        assertTrue(output.all { kotlin.math.abs(it.toInt()) <= 31130 })
        assertEquals(31130, output[4].toInt())
        assertEquals(output[4], output[5])
        assertEquals(-output[0].toInt(), output[1].toInt())
        assertEquals(output[0] / 2f, output[2].toFloat(), 1f)
        assertTrue(output[0] in 1..16383)
        assertEquals(0, output[6].toInt())
        assertEquals(0, output[7].toInt())
    }

    @Test fun nonOverlappingSurroundPlacementPreservesFullScale() {
        val (channels, output) = process(shortArrayOf(32767, -32768, 0, 0, 0),
            5, AudioOptions(output = "pcm", channels = "5.1"))
        assertEquals(6, channels)
        assertArrayEquals(shortArrayOf(32767, -32768, 0, 0, 0, 0), output)
    }

    @Test fun fivePointOneRemainsCompleteWithSevenPointOneAndUpmixEnabled() {
        val input = shortArrayOf(100, 200, 300, 400, 500, 600, 10, 20, 30, 40, 50, 60)
        for (upmix in listOf(false, true)) {
            val (channels, output) = process(input, 6, AudioOptions(output = "pcm", channels = "7.1", upmix = upmix))
            assertEquals(6, channels)
            assertArrayEquals(input, output)
        }
    }

    @Test fun downmixDoesNotApplyDialogueCenterBoostAgain() {
        val frame = shortArrayOf(0, 0, 10000, 0, 0, 0)
        val (_, plain) = process(frame, 6, AudioOptions(output = "pcm", channels = "stereo", dialogue = 0))
        val (channels, boosted) = process(frame, 6, AudioOptions(output = "pcm", channels = "stereo", dialogue = 6))
        assertEquals(2, channels)
        val linear = (plain[0] * Math.pow(10.0, 6.0 / 20.0)).toInt()
        assertTrue(kotlin.math.abs(boosted[0].toInt()) < linear)
        assertTrue(kotlin.math.abs(boosted[0].toInt() - plain[0].toInt()) < kotlin.math.abs(plain[0].toInt()))
    }

    @Test fun quadUpmixWritesAllDeclaredChannels() {
        val (channels, output) = process(shortArrayOf(100, 200, 300, 400), 4, AudioOptions(output = "pcm", channels = "5.1", upmix = true))
        assertEquals(6, channels)
        assertEquals(6, output.size)
        assertTrue(output[0] > 0 && output[1] > 0)
    }

    @Test fun autoUpmixExpandsStereoToFakeFivePointOne() {
        val (channels, output) = process(shortArrayOf(1000, 2000), 2, AudioOptions(output = "pcm", channels = "auto", upmix = true))
        assertEquals(6, channels)
        assertEquals(6, output.size)
        assertEquals(1000, output[0].toInt())
        assertEquals(2000, output[1].toInt())
        assertEquals(1500, output[2].toInt())
        assertEquals(0, output[3].toInt())
        assertEquals(700, output[4].toInt())
        assertEquals(1400, output[5].toInt())
    }

    @Suppress("DEPRECATION")
    @Test fun disablingUpmixBeforeSinkReconfigurationKeepsNegotiatedSixChannelFrames() {
        val session = AudioSession(AppPreferences(memoryPreferences()), "media3", false)
        session.route = AudioRouteCapabilities(pcmChannels = 8)
        val options = AudioOptions(output = "pcm", channels = "auto", upmix = true)
        session.update(options)
        val processor = ProfileAudioProcessor(session)
        val format = AudioProcessor.AudioFormat(48000, 2, C.ENCODING_PCM_16BIT)
        assertEquals(6, processor.configure(format).channelCount)
        processor.flush()
        session.update(options.copy(upmix = false))
        val input = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder())
        input.putShort(1000).putShort(2000).flip()
        processor.queueInput(input)
        val output = processor.output.order(ByteOrder.nativeOrder())
        assertEquals(12, output.remaining())
        assertArrayEquals(shortArrayOf(1000, 2000, 1500, 0, 700, 1400),
            ShortArray(6) { output.short })
        assertEquals(2, processor.configure(format).channelCount)
        processor.flush()
        input.rewind()
        processor.queueInput(input)
        assertEquals(4, processor.output.remaining())
    }

    @Suppress("DEPRECATION")
    @Test fun splitPcmFramesAreReassembledWithoutLosingBytesAndFlushDiscardsTail() {
        for (upmix in listOf(false, true)) {
            val session = AudioSession(AppPreferences(memoryPreferences()), "media3", false)
            session.route = AudioRouteCapabilities(pcmChannels = 8)
            val options = AudioOptions(output = "pcm", channels = "auto", upmix = upmix)
            session.update(options)
            val processor = ProfileAudioProcessor(session)
            processor.configure(AudioProcessor.AudioFormat(48000, 2, C.ENCODING_PCM_16BIT))
            processor.flush()
            val samples = shortArrayOf(1234, -2345, -32768, 32767)
            val bytes = ByteBuffer.allocate(8).order(ByteOrder.nativeOrder())
            samples.forEach(bytes::putShort)
            val actual = mutableListOf<Short>()
            fun queue(from: Int, to: Int) {
                val input = ByteBuffer.wrap(bytes.array().copyOfRange(from, to)).order(ByteOrder.nativeOrder())
                processor.queueInput(input)
                assertFalse(input.hasRemaining())
                val output = processor.output.order(ByteOrder.nativeOrder())
                while (output.hasRemaining()) actual.add(output.short)
            }
            queue(0, 1)
            assertTrue(actual.isEmpty())
            queue(1, 5)
            queue(5, 8)
            assertArrayEquals(process(samples, 2, options).second, actual.toShortArray())
            actual.clear()
            queue(0, 3)
            processor.flush()
            queue(4, 8)
            assertArrayEquals(process(samples.copyOfRange(2, 4), 2, options).second, actual.toShortArray())
        }
    }

    @Suppress("DEPRECATION")
    @Test fun identityPcmRetainsEveryByteAcrossAllSplitOffsets() {
        for ((channels, mode) in listOf(1 to "auto", 2 to "auto", 6 to "5.1", 6 to "7.1", 8 to "7.1")) {
            val session = AudioSession(AppPreferences(memoryPreferences()), "media3", false)
            session.route = AudioRouteCapabilities(pcmChannels = 8)
            session.update(AudioOptions(output = "pcm", channels = mode))
            val processor = ProfileAudioProcessor(session)
            assertEquals(channels, processor.configure(AudioProcessor.AudioFormat(48000, channels, C.ENCODING_PCM_16BIT)).channelCount)
            val bytes = ByteArray(channels * 2 * 11) { (it * 127 + 193).toByte() }
            for (split in 1 until channels * 2 * 3) {
                processor.flush()
                val actual = mutableListOf<Byte>()
                var offset = 0
                while (offset < bytes.size) {
                    val count = minOf(split, bytes.size - offset)
                    val input = ByteBuffer.allocateDirect(count + 3).order(ByteOrder.nativeOrder())
                    input.position(3)
                    input.put(bytes, offset, count).flip()
                    input.position(3)
                    val limit = input.limit()
                    processor.queueInput(input)
                    assertEquals(limit, input.limit())
                    assertEquals(limit, input.position())
                    val output = processor.output
                    while (output.hasRemaining()) actual.add(output.get())
                    offset += count
                }
                assertArrayEquals("channels=$channels mode=$mode split=$split", bytes, actual.toByteArray())
            }
        }
    }

    @Test fun stereoChannelModeKeepsStereoEvenWithUpmix() {
        val (channels, output) = process(shortArrayOf(1000, 0), 2, AudioOptions(output = "pcm", channels = "stereo", upmix = true))
        assertEquals(2, channels)
        assertEquals(2, output.size)
    }

    @Test fun forcedStereoFallbackDoesNotUpmix() {
        val session = AudioSession(AppPreferences(memoryPreferences()), "media3", false)
        session.route = AudioRouteCapabilities(pcmChannels = 8)
        session.update(AudioOptions(output = "pcm", channels = "auto", upmix = true))
        session.forceStereoPcm = true
        val output = ProfileAudioProcessor(session).configure(AudioProcessor.AudioFormat(48000, 2, C.ENCODING_PCM_16BIT))
        assertEquals(2, output.channelCount)
    }

    @Test fun surroundPlacementKeepsSpeakersAndSplitsBackCentre() {
        val five = surroundPlacement(pcmSpeakerLayout(5), pcmSpeakerLayout(6))
        assertEquals(1f, five[2][2]) // centre stays centre
        assertEquals(0f, five[3].sum()) // no LFE invented
        assertEquals(1f, five[4][3])
        val sixOne = surroundPlacement(pcmSpeakerLayout(7), pcmSpeakerLayout(8))
        assertEquals(0.70710677f, sixOne[4][4])
        assertEquals(0.70710677f, sixOne[5][4])
        assertEquals(1f, sixOne[6][5])
    }
}
