package com.ambient.tv.ui.sound

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class NavSoundDesignTest {
    @Test fun exportedSetPreservesAllEventsAndContainsNoSettings() {
        var bank = NavSoundBank()
        UiSound.entries.forEach { bank = bank.with(it, NavSoundDesign.preset("deep", it).copy(echo = 35)) }
        val file = bank.encode()
        val restored = NavSoundBank.import(file)
        UiSound.entries.forEach { assertEquals(bank.design(it), restored.design(it)) }
        assertTrue(file.contains("ambient-navigation-sounds"))
        assertFalse(file.contains("navSoundsEnabled"))
        assertFalse(file.contains("servers"))
    }

    @Test fun invalidOrFutureImportsAreRejectedInsteadOfOverwritingDraftWithDefaults() {
        val valid = NavSoundBank().encode()
        for (file in listOf("{}", "[]", "not json", "x".repeat(32769),
            valid.replace("\"version\":1", "\"version\":99"),
            valid.replace("\"lengthMs\":60", "\"lengthMs\":999999"),
            valid.replace("ambient-navigation-sounds", "other-app"),
            valid.replace("\"FOCUS\"", "\"UNKNOWN\""))) {
            assertTrue(file.take(80), runCatching { NavSoundBank.import(file) }.isFailure)
        }
    }

    @Test fun presetsProduceDeterministicBoundedClickFreeSamples() {
        for (preset in NavSoundDesign.presetNames) for (kind in UiSound.entries) {
            val design = NavSoundDesign.preset(preset, kind)
            assertEquals(design, design.normalized())
            val pcm = NavSoundRenderer.pcm(design, kind)
            assertArrayEquals(pcm, NavSoundRenderer.pcm(design, kind))
            assertEquals(0, pcm.first().toInt())
            assertEquals(0, pcm.last().toInt())
            assertTrue(pcm.any { abs(it.toInt()) > 100 })
            assertTrue(pcm.all { abs(it.toInt()) < 32767 })
            assertTrue(NavSoundRenderer.wav(design, kind).size < 1_000_000)
        }
    }

    @Test fun templatesRemainDistinctAndExportableForEveryEvent() {
        for (kind in UiSound.entries) {
            val designs = NavSoundDesign.presetNames.map { NavSoundDesign.preset(it, kind) }
            assertEquals(kind.name, designs.size, designs.toSet().size)
        }
        for (preset in NavSoundDesign.presetNames) {
            val bank = NavSoundBank(sounds = UiSound.entries.associate {
                it.name to NavSoundDesign.preset(preset, it)
            })
            val restored = NavSoundBank.import(bank.encode())
            UiSound.entries.forEach { assertEquals(bank.design(it), restored.design(it)) }
        }
    }

    @Test fun echoProducesTailAndMaximumParametersStayWithinSampleBudget() {
        val dry = NavSoundDesign(lengthMs = 30, releaseMs = 10, reverb = 0, echo = 0)
        val dryPcm = NavSoundRenderer.pcm(dry, UiSound.SELECT)
        val echo = NavSoundRenderer.pcm(dry.copy(echo = 60, echoMs = 100), UiSound.SELECT)
        assertTrue(echo.size > dryPcm.size)
        assertTrue(echo.drop(2400).any { abs(it.toInt()) > 100 })
        val maximum = dry.copy(lengthMs = 1500, releaseMs = 1000, reverb = 70, tailMs = 4000,
            echo = 60, echoMs = 600, feedback = 60, volume = 100)
        assertTrue(NavSoundRenderer.wav(maximum, UiSound.SELECT).size < 1_000_000)
    }


    @Test fun audibleLengthIgnoresInaudibleEchoRepeats() {
        val dry = NavSoundDesign(lengthMs = 100, releaseMs = 100, reverb = 0, echo = 0)
        assertEquals(200, dry.audibleMs())
        // 20 % echo with 25 % feedback: 20 %, 5 %, 1.25 % ... only two repeats stay above 2 %.
        assertEquals(200 + 2 * 180, dry.copy(echo = 20, echoMs = 180, feedback = 25).audibleMs())
        // The reverb tail wins when it is the longer effect.
        assertEquals(200 + 800, dry.copy(reverb = 20, tailMs = 800, echo = 20, echoMs = 180, feedback = 25).audibleMs())
    }

    @Test fun designsWithoutExtendedParametersStillRenderLikeTheOriginalEngineOnBothChannels() {
        val designs = listOf(
            NavSoundDesign(),
            NavSoundDesign(voice = "bell", warmth = 45, reverb = 30, tailMs = 1200),
            NavSoundDesign(voice = "pad", pitchHz = 220, lengthMs = 300, attackMs = 60, releaseMs = 250,
                warmth = 85, reverb = 40, tailMs = 2000, echo = 15),
            NavSoundDesign(pitchHz = 580, lengthMs = 100, releaseMs = 180, detune = 0, reverb = 12, tailMs = 600,
                echo = 35, echoMs = 240, feedback = 35),
            NavSoundDesign(voice = "pad", pitchHz = 280, detune = 16, reverb = 15, room = 35, echo = 40,
                echoMs = 160, feedback = 45, volume = 100),
            NavSoundDesign(lengthMs = 30, releaseMs = 10, reverb = 0, echo = 0),
        )
        for (design in designs) for (kind in UiSound.entries) {
            val legacy = LegacyNavSoundRenderer.pcm(design, kind)
            val stereo = NavSoundRenderer.pcm(design, kind)
            assertEquals("$kind frames", legacy.size * 2, stereo.size)
            for (i in legacy.indices) {
                assertEquals("$kind left at $i", legacy[i], stereo[2 * i])
                assertEquals("$kind right at $i", legacy[i], stereo[2 * i + 1])
            }
        }
    }

    @Test fun storedSetsFromBeforeTheExtendedEngineImportWithNeutralDefaults() {
        val old = """{"version":1,"format":"ambient-navigation-sounds","sounds":{"FOCUS":{"enabled":true,"voice":"bell",""" +
            """"pitchHz":440,"lengthMs":60,"attackMs":8,"releaseMs":60,"warmth":65,"detune":8,"reverb":20,"room":50,""" +
            """"tailMs":800,"echo":0,"echoMs":180,"feedback":25,"volume":45}}}"""
        val bank = NavSoundBank.import(old)
        val focus = bank.design(UiSound.FOCUS)
        assertEquals("bell", focus.voice)
        assertEquals(NavSoundDesign.GLIDE_EVENT, focus.glide)
        assertEquals(NavSoundDesign.INTERVAL_EVENT, focus.interval)
        assertEquals(NavSoundDesign.DAMPING_WARMTH, focus.damping)
        assertEquals(0, focus.width)
        assertFalse(focus.pingPong)
        assertEquals(focus, NavSoundBank.decode(old).design(UiSound.FOCUS))
    }

    @Test fun everyVoiceIsDeterministicBoundedAndStartsAndEndsSilently() {
        for (voice in NavSoundDesign.VOICES) for (kind in listOf(UiSound.FOCUS, UiSound.SUCCESS, UiSound.ERROR)) {
            val design = NavSoundDesign(voice = voice, noise = 20, filter = 60, resonance = 70, filterEnv = 60,
                decayMs = 200, sustain = 40, vibrato = 20, width = 80, drive = 60, highpass = 30)
            val pcm = NavSoundRenderer.pcm(design, kind)
            assertArrayEquals(voice, pcm, NavSoundRenderer.pcm(design, kind))
            assertEquals(voice, 0, pcm[0].toInt()); assertEquals(voice, 0, pcm[1].toInt())
            assertEquals(voice, 0, pcm[pcm.size - 1].toInt()); assertEquals(voice, 0, pcm[pcm.size - 2].toInt())
            assertTrue(voice, pcm.any { abs(it.toInt()) > 100 })
            assertTrue(voice, pcm.all { abs(it.toInt()) < 32767 })
        }
    }

    @Test fun widthAndPingPongMakeTheChannelsDiffer() {
        fun channelsDiffer(design: NavSoundDesign): Boolean {
            val pcm = NavSoundRenderer.pcm(design, UiSound.SELECT)
            return (0 until pcm.size / 2).any { pcm[2 * it] != pcm[2 * it + 1] }
        }
        assertFalse(channelsDiffer(NavSoundDesign(voice = "pad", reverb = 40, echo = 30)))
        assertTrue(channelsDiffer(NavSoundDesign(voice = "pad", reverb = 40, width = 60)))
        assertTrue(channelsDiffer(NavSoundDesign(echo = 40, echoMs = 120, pingPong = true, reverb = 0)))
    }

    @Test fun aSecondNoteSoundsAfterItsDelayAndExtendsTheSound() {
        val single = NavSoundDesign(lengthMs = 80, releaseMs = 40, reverb = 0, interval = 0)
        val pair = single.copy(interval = 7, intervalDelayMs = 200, intervalLevel = 100)
        val one = NavSoundRenderer.pcm(single, UiSound.SUCCESS)
        val two = NavSoundRenderer.pcm(pair, UiSound.SUCCESS)
        assertEquals(one.size + 200 * NavSoundRenderer.RATE / 1000 * NavSoundRenderer.CHANNELS, two.size)
        val afterFirst = (130 * NavSoundRenderer.RATE / 1000) * 2
        assertTrue(one.drop(afterFirst).all { abs(it.toInt()) < 50 })
        assertTrue(two.drop(afterFirst + 100 * NavSoundRenderer.RATE / 1000 * 2).any { abs(it.toInt()) > 500 })
        assertEquals(120 + 200, pair.audibleMs())
        assertEquals(120 + 30 + 800, single.copy(reverb = 20, tailMs = 800, predelayMs = 30).audibleMs())
    }

    @Test fun presetsGiveEveryPresetItsOwnSuccessIntervalAndFallingErrorSecond() {
        for (name in NavSoundDesign.presetNames) {
            val success = NavSoundDesign.preset(name, UiSound.SUCCESS)
            val error = NavSoundDesign.preset(name, UiSound.ERROR)
            assertTrue(name, success.interval > 0 && success.intervalDelayMs > 0)
            assertEquals(name, -2, error.interval)
            assertTrue(name, error.pitchHz < NavSoundDesign.preset(name, UiSound.SELECT).pitchHz)
            assertEquals(name, 0, NavSoundDesign.preset(name, UiSound.FOCUS).interval)
        }
        assertEquals(15, NavSoundDesign.presetNames.size)
    }

    @Test fun stereoWavHeaderAndExtremeParametersStayWithinBudget() {
        val extreme = NavSoundDesign(lengthMs = 1500, releaseMs = 1000, reverb = 70, tailMs = 4000, predelayMs = 120,
            echo = 60, echoMs = 600, feedback = 60, volume = 100, interval = 24, intervalDelayMs = 300, width = 100,
            pingPong = true, voice = "felt", filter = 100, resonance = 100, drive = 100)
        val wav = NavSoundRenderer.wav(extreme, UiSound.SUCCESS)
        assertTrue(wav.size < 1_000_000)
        val header = java.nio.ByteBuffer.wrap(wav).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        assertEquals(2, header.getShort(22).toInt())
        assertEquals(NavSoundRenderer.RATE, header.getInt(24))
        assertEquals(NavSoundRenderer.RATE * 4, header.getInt(28))
        assertEquals(4, header.getShort(32).toInt())
        // A full exported set stays well inside the import limit.
        var bank = NavSoundBank()
        UiSound.entries.forEach { bank = bank.with(it, extreme) }
        assertTrue(bank.encode().length < 32768)
        assertEquals(bank.design(UiSound.BACK), NavSoundBank.import(bank.encode()).design(UiSound.BACK))
    }

    @Test fun outOfRangeExtendedValuesAreRejectedOnImport() {
        val valid = NavSoundBank().encode()
        for (file in listOf(valid.replace("\"width\":30", "\"width\":300"),
            valid.replace("\"voice\":\"sine\"", "\"voice\":\"theremin\""),
            valid.replace("\"glide\":-10000", "\"glide\":5000"))) {
            assertNotEquals(valid, file)
            assertTrue(file.take(80), runCatching { NavSoundBank.import(file) }.isFailure)
        }
    }
}
