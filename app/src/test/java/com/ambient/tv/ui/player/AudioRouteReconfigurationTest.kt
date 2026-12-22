package com.ambient.tv.ui.player

import android.media.AudioDeviceInfo
import android.media.AudioFormat
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.data.local.AudioOptions
import com.ambient.tv.data.local.memoryPreferences
import org.junit.Assert.*
import org.junit.Test

class AudioRouteReconfigurationTest {
    @Test fun ac3PreferenceSurvivesHotplugAndEncoderFailureWithoutForcingUnsupportedOutput() {

        val session = AudioSession(AppPreferences(memoryPreferences()), "mpv", false)
        session.sourceCodec = "eac3"
        session.sourceChannels = 6
        val arc = AudioRouteCapabilities(setOf("ac3"), 2, true)
        session.updateRoute(arc)
        session.update(AudioOptions(output = "auto", localAc3 = true, pcmChannelLimit = 2))
        assertEquals(AudioOutputMode.LOCAL_AC3, session.outputPlan().mode)
        session.updateRoute(arc.copy(passthrough = emptySet(), profile = "headphones"))
        assertEquals(AudioOutputMode.PCM, session.outputPlan().mode)
        session.updateRoute(arc)
        assertEquals(AudioOutputMode.LOCAL_AC3, session.outputPlan().mode)
        session.localEncoderFailed = true
        assertEquals(AudioOutputMode.PCM, session.outputPlan().mode)
        assertEquals("stereo", session.outputPlan().channels)
        assertTrue(session.options.localAc3)
    }

    private val hdmi = AudioRouteDevice(AudioDeviceInfo.TYPE_HDMI, setOf(AudioFormat.ENCODING_AC3), 8)
    private val headphones = AudioRouteDevice(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, emptySet(), 2)

    @Test fun legacyHeadphonesNeverInheritConnectedHdmiCapabilities() {
        val selected = selectAudioRouteDevices(listOf(hdmi, headphones), false)
        assertEquals(listOf(headphones), selected)
        assertFalse(routeAcceptsEncoding(selected, AudioFormat.ENCODING_AC3))
        assertEquals(listOf(hdmi), selectAudioRouteDevices(listOf(hdmi), true))
        assertFalse(routeAcceptsEncoding(listOf(hdmi, headphones), AudioFormat.ENCODING_AC3))
    }
    @Test fun opticalOutputParticipatesInAc3Negotiation() {
        val optical = hdmi.copy(type = AudioDeviceInfo.TYPE_LINE_DIGITAL, pcmChannels = 2)
        assertTrue(routeAcceptsEncoding(selectAudioRouteDevices(listOf(optical), false), AudioFormat.ENCODING_AC3))
    }
    @Test fun pcmWidthIsTheWidestRelevantDeviceNotTheMinimum() {
        val speaker = headphones.copy(type = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        val ambiguous = selectAudioRouteDevices(listOf(hdmi, speaker), false)
        assertEquals(8, routedPcmChannels(ambiguous))
        assertEquals(2, routedPcmChannels(selectAudioRouteDevices(listOf(hdmi, headphones), false)))
        assertEquals(8, routedPcmChannels(selectAudioRouteDevices(listOf(hdmi), true)))
        assertEquals(2, routedPcmChannels(emptyList()))
        assertEquals(2, routedPcmChannels(listOf(speaker.copy(pcmChannels = 0))))
    }
    @Test fun legacySpeakerAndHdmiAreAmbiguousUntilTheRouteIsKnown() {
        val speaker = headphones.copy(type = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        assertFalse(routeAcceptsEncoding(selectAudioRouteDevices(listOf(hdmi, speaker), false), AudioFormat.ENCODING_AC3))
        assertTrue(routeAcceptsEncoding(selectAudioRouteDevices(listOf(hdmi), true), AudioFormat.ENCODING_AC3))
    }
    @Test fun automaticProfileTracksOnlyConfirmedOutputAndKeepsManualSelection() {
        val speaker = headphones.copy(type = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        val settings = com.ambient.tv.data.local.AudioSettings()
            .updateForRoute(AudioOptions(night = true), "avr")
        assertEquals("avr", routedAudioProfile(selectAudioRouteDevices(listOf(hdmi), true)))
        assertEquals("headphones", routedAudioProfile(selectAudioRouteDevices(listOf(hdmi, headphones), false)))
        assertEquals("tv", routedAudioProfile(selectAudioRouteDevices(listOf(hdmi, speaker), false)))
        assertTrue(settings.currentForRoute("avr").night)
        assertFalse(settings.currentForRoute("headphones").night)
        assertTrue(settings.copy(selectedProfile = "avr").currentForRoute("headphones").night)
    }
    @Test fun routeProfileChangeAppliesSavedDspWithoutChangingOutputMode() {
        val preferences = AppPreferences(memoryPreferences())
        preferences.audioSettings = com.ambient.tv.data.local.AudioSettings()
            .updateForRoute(AudioOptions(night = true), "avr")
        val session = AudioSession(preferences, "media3", false)
        var applied = false
        session.apply = { before, after -> applied = !before.night && after.night }
        session.updateRoute(AudioRouteCapabilities(profile = "avr"))
        assertTrue(applied)
        assertTrue(session.options.night)
    }
    @Test fun savedDspDoesNotInterruptPassthroughButTransportChangesReconfigure() {
        val before = AudioOptions(output = "auto")
        for (after in listOf(before.copy(night = true), before.copy(eqEnabled = true), before.copy(dialogue = 2), before.copy(normalize = true))) {
            assertFalse(Media3AudioProcessing.requiresAudioReconfiguration(before, after, true))
            assertFalse(Media3AudioProcessing.requiresAudioReconfiguration(after, before, true))
        }
        assertFalse(Media3AudioProcessing.requiresAudioReconfiguration(before.copy(output = "pcm"), before.copy(output = "pcm", night = true), true))
        assertTrue(Media3AudioProcessing.requiresAudioReconfiguration(before.copy(channels = "5.1"), before.copy(channels = "5.1", upmix = true), true))
        assertTrue(Media3AudioProcessing.requiresAudioReconfiguration(before, before.copy(pcmChannelLimit = 2), true))
        assertTrue(Media3AudioProcessing.requiresAudioReconfiguration(before, before.copy(localAc3 = true), true))
    }
    @Test fun hotplugReconfiguresSessionWithoutAnAudioPanel() {
        val session = AudioSession(AppPreferences(memoryPreferences()), "mpv", true)
        session.sourceCodec = "ac3"; session.sourceChannels = 6
        session.route = AudioRouteCapabilities(setOf("ac3"), 8, true)
        var change: Pair<AudioOutputMode, AudioOutputMode>? = null
        session.routeChanged = { before, after -> change = before.mode to after.mode }
        session.updateRoute(AudioRouteCapabilities(pcmChannels = 2, mpvAvailable = true))
        assertEquals(AudioOutputMode.PASSTHROUGH to AudioOutputMode.PCM, change)
        session.update(AudioOptions(output = "pcm", channels = "7.1"))
        assertEquals("stereo", session.optionsForPcm().channels)
    }
    @Test fun ambiguousLegacyCandidatesAreNotPhysicalRouteEvidence() {
        val first = hdmi.copy(deviceId = 11)
        val second = hdmi.copy(deviceId = 12)
        assertEquals(emptySet<Int>(), audioRouteDeviceIds(listOf(first, second), false))
        assertEquals(setOf(11), audioRouteDeviceIds(listOf(first), false))
        assertEquals(setOf(11, 12), audioRouteDeviceIds(listOf(first, second), true))
        assertEquals(emptySet<Int>(), audioRouteDeviceIds(emptyList(), true))
    }

    @Test fun physicalDeviceReplacementReopensIdenticalPlanExactlyOnce() {
        val session = AudioSession(AppPreferences(memoryPreferences()), "mpv", false)
        val first = AudioRouteCapabilities(pcmChannels = 2, outputDeviceIds = setOf(11, 12))
        val second = first.copy(outputDeviceIds = setOf(21, 22))
        var changes = 0
        var normalChanges = 0
        session.routeDeviceChanged = { before, after ->
            assertEquals(before, after)
            changes++
        }
        session.routeChanged = { _, _ -> normalChanges++ }
        session.updateRoute(first)
        assertEquals(0, changes)
        session.updateRoute(first.copy(outputDeviceIds = setOf(12, 11)))
        assertEquals(0, changes)
        session.updateRoute(second)
        assertEquals(1, changes)
        session.updateRoute(second)
        assertEquals(1, changes)
        assertEquals(0, normalChanges)
        assertFalse(audioRouteDeviceChanged(second, second.copy(outputDeviceIds = emptySet())))
    }

    @Test fun replacementUsesOrdinaryReconfigurationWhenNoSpecialHandlerExists() {
        val session = AudioSession(AppPreferences(memoryPreferences()), "media3", false)
        val first = AudioRouteCapabilities(outputDeviceIds = setOf(1))
        session.updateRoute(first)
        var changes = 0
        session.routeChanged = { before, after ->
            assertEquals(before, after)
            changes++
        }
        session.updateRoute(first.copy(outputDeviceIds = setOf(2)))
        assertEquals(1, changes)
        session.release()
        session.updateRoute(first)
        assertEquals(1, changes)
    }

    @Test fun fallbackResetReportsPreviousEffectiveTransport() {

        val session = AudioSession(AppPreferences(memoryPreferences()), "vlc", true)
        val route = AudioRouteCapabilities(setOf("ac3"), 8, true, outputDeviceIds = setOf(1))
        session.updateRoute(route)
        session.sourceCodec = "ac3"
        session.encodedOutputRejected = true
        assertEquals(AudioOutputMode.PCM, session.outputPlan().mode)
        var change: Pair<AudioOutputMode, AudioOutputMode>? = null
        session.routeChanged = { before, after -> change = before.mode to after.mode }
        session.routeDevicesChanged(route)
        assertEquals(AudioOutputMode.PCM to AudioOutputMode.PASSTHROUGH, change)
    }

    @Test fun theInitialDeviceListKeepsTheFallbacksAndTheOutput() {
        val session = AudioSession(AppPreferences(memoryPreferences()), "mpv", true)
        val route = AudioRouteCapabilities(setOf("eac3"), 8, true, outputDeviceIds = setOf(1, 4))
        session.updateRoute(route)
        session.sourceCodec = "eac3"
        session.sourceChannels = 6
        session.codecRejects.reject("eac3")
        var changes = 0
        session.routeChanged = { _, _ -> changes++ }
        // Philips TA1: 1.5 s after every player start, in the middle of opening the audio.
        session.routeDevicesChanged(route, initial = true)
        assertEquals(0, changes)
        assertEquals(AudioOutputMode.PCM, session.outputPlan().mode)
        // The same devices really came back: try the bitstream again.
        session.routeDevicesChanged(route)
        assertEquals(1, changes)
        assertEquals(AudioOutputMode.PASSTHROUGH, session.outputPlan().mode)
        // Stereo inherited from a player that failed while HDMI was away is lifted either way.
        session.forceStereoPcm = true
        session.routeDevicesChanged(route, initial = true)
        assertFalse(session.forceStereoPcm)
    }

    @Test fun theInitialDeviceListLiftsOnlyCodecsRejectedByAPreviousPlayerOfTheRenderer() {
        val route = AudioRouteCapabilities(setOf("eac3"), 8, true, outputDeviceIds = setOf(1, 4))
        fun session(backend: String) = AudioSession(AppPreferences(memoryPreferences()), backend, true).apply {
            updateRoute(route)
            sourceCodec = "eac3"
            sourceChannels = 6
        }
        val failed = session("mpv").apply { codecRejects.reject("eac3") }
        val rebuilt = session("mpv").apply { restoreFromSession(failed) }
        assertEquals(AudioOutputMode.PCM, rebuilt.outputPlan().mode)
        rebuilt.routeDevicesChanged(route, initial = true)
        assertEquals(AudioOutputMode.PASSTHROUGH, rebuilt.outputPlan().mode)
        // Another renderer inherits nothing; what it rejects itself stays rejected.
        val switched = session("media3").apply {
            codecRejects.reject("eac3")
            restoreFromSession(failed)
        }
        switched.routeDevicesChanged(route, initial = true)
        assertEquals(AudioOutputMode.PCM, switched.outputPlan().mode)
    }

    @Test fun onlyTheFirstUndisturbedDeviceReportIsInitial() {
        val quiet = InitialRouteReport()
        quiet.devicesAdded()
        assertTrue(quiet.take())
        quiet.devicesAdded()
        assertFalse(quiet.take())

        val removedMeanwhile = InitialRouteReport()
        removedMeanwhile.devicesAdded()
        removedMeanwhile.changed()
        assertFalse(removedMeanwhile.take())

        val addedMeanwhile = InitialRouteReport()
        addedMeanwhile.devicesAdded()
        addedMeanwhile.devicesAdded()
        assertFalse(addedMeanwhile.take())
    }

    @Test fun codecRejectionAndStereoFallbackDoNotPoisonOtherTracksOrOwners() {
        val prefs = AppPreferences(memoryPreferences())
        val route = AudioRouteCapabilities(setOf("ac3", "dts"), 8, true, outputDeviceIds = setOf(1))
        val session = AudioSession(prefs, "media3", true)
        session.updateRoute(route)
        session.selectAudioStream("old")
        session.sourceCodec = "ac3"
        session.sourceChannels = 6
        session.codecRejects.reject("ac3")
        session.forceStereoPcm = true
        assertEquals(AudioOutputMode.PCM, session.outputPlan().mode)
        assertEquals(AudioOutputMode.PASSTHROUGH, session.outputPlanFor("ac3", 6, streamKey = "new").mode)
        val unrelated = AudioSession(prefs, "media3", true)
        unrelated.updateRoute(route)
        assertEquals(AudioOutputMode.PASSTHROUGH, unrelated.outputPlanFor("ac3", 6).mode)
        session.selectAudioStream("new")
        assertFalse(session.forceStereoPcm)
        assertTrue(session.codecRejects.snapshot().isEmpty())
        assertEquals(AudioOutputMode.PASSTHROUGH, session.outputPlan().mode)
    }

    @Test fun newPhysicalOutputRetriesTransportWithoutLosingDtsSourceFact() {
        val prefs = AppPreferences(memoryPreferences())
        val route = AudioRouteCapabilities(setOf("dts"), 2, true, outputDeviceIds = setOf(1))
        val session = AudioSession(prefs, "media3", true)
        session.updateRoute(route)
        session.selectAudioStream("lossless")
        session.sourceCodec = "dts-hd"
        val token = session.codecRejects.beginDecoder("lossless")
        session.codecRejects.markDtsCoreMissing("lossless", token)
        session.codecRejects.reject("dts")
        session.forceStereoPcm = true
        session.updateRoute(route.copy(outputDeviceIds = setOf(2)))
        assertFalse(session.forceStereoPcm)
        assertTrue(session.codecRejects.snapshot().isEmpty())
        assertTrue(session.codecRejects.dtsCoreMissing)
        assertEquals(AudioOutputMode.PCM, session.outputPlan().mode)
    }

    @Test fun aFreshPlaybackCanRedirectAgainButOnePlaybackCannotLoop() {
        val redirects = AudioEngineRedirectGuard()
        assertTrue(redirects.once("same-channel"))
        assertFalse(redirects.once("same-channel"))
        assertTrue(AudioEngineRedirectGuard().once("same-channel"))
        redirects.reset()
        assertTrue(redirects.once("same-channel"))
    }
}
