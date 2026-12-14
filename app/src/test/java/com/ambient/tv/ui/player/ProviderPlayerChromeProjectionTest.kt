package com.ambient.tv.ui.player

import com.ambient.tv.spotify.SpotifyPlaybackState
import com.ambient.tv.spotify.SpotifyTrack
import com.ambient.tv.ui.radio.radioPlayerChromeState
import com.ambient.tv.ui.radio.radioTimelinePosition
import com.ambient.tv.ui.spotify.spotifyPlayerChromeState
import org.junit.Assert.*
import org.junit.Test

class ProviderPlayerChromeProjectionTest {
    @Test fun spotifyPositionAndUnrelatedQueueContentsDoNotInvalidateChrome() {
        val track = SpotifyTrack("a", "Track A", durationMs = 60_000L)
        val next = SpotifyTrack("b", "Track B")
        val initial = SpotifyPlaybackState(
            connected = true, playing = true, current = track, durationMs = 60_000L,
            queueKnown = true, queue = listOf(next),
        )
        val chrome = spotifyPlayerChromeState(initial)
        for (i in 0..1000) {
            assertEquals(chrome, spotifyPlayerChromeState(initial.copy(positionMs = i * 50L)))
        }
        assertEquals(chrome, spotifyPlayerChromeState(initial.copy(queue = listOf(next.copy(name = "New title")))))
        assertNotEquals(chrome, spotifyPlayerChromeState(initial.copy(queue = emptyList())))
        assertNotEquals(chrome, spotifyPlayerChromeState(initial.copy(playing = false)))
        assertNotEquals(chrome, spotifyPlayerChromeState(initial.copy(current = track.copy(name = "Renamed"))))
        assertNotEquals(chrome, spotifyPlayerChromeState(initial.copy(durationMs = 59_999L)))
        assertNotEquals(chrome, spotifyPlayerChromeState(initial.copy(shuffle = true)))
        assertNotEquals(chrome, spotifyPlayerChromeState(initial.copy(repeatMode = 1)))
        assertNotEquals(chrome, spotifyPlayerChromeState(initial.copy(volume = 99)))
        assertNotEquals(chrome, spotifyPlayerChromeState(initial.copy(error = "Error")))
        assertNotEquals(chrome, spotifyPlayerChromeState(initial.copy(connected = false)))
        assertNotEquals(chrome, spotifyPlayerChromeState(initial.copy(deviceName = "Other")))
    }

    @Test fun radioKeepsIcyMetadataAndSeekabilityWhileIgnoringTransportTicks() {
        val metadata = PlaybackMetadata(route = "radio", title = "Station", source = "radio", mediaId = "a", hasVideo = false)
        val initial = BackgroundPlaybackSession.Snapshot(
            metadata = metadata, generation = 7L, wantsToPlay = true,
            status = PlaybackStatus(playing = true, durationMs = 0L),
        )
        fun chrome(s: BackgroundPlaybackSession.Snapshot, seekable: Boolean = false) =
            radioPlayerChromeState(s, null, null, seekable)
        val original = chrome(initial)
        for (i in 0..1000) {
            assertEquals(original, chrome(initial.copy(status = initial.status.copy(positionMs = i * 50L))))
        }
        assertNotEquals(original, chrome(initial.copy(metadata = metadata.copy(title = "ICY update"))))
        assertNotEquals(original, chrome(initial.copy(generation = 8L)))
        assertNotEquals(original, chrome(initial.copy(wantsToPlay = false)))
        assertNotEquals(original, chrome(initial.copy(status = initial.status.copy(ended = true))))
        assertNotEquals(original, chrome(initial.copy(status = initial.status.copy(playing = false))))
        assertNotEquals(original, chrome(initial.copy(status = initial.status.copy(durationMs = 120_000L))))
        assertNotEquals(original, chrome(initial, seekable = true))
    }

    @Test fun retainedRadioTimelineCannotReadIncomingStreamPosition() {
        val metadata = PlaybackMetadata(route = "radio", title = "Station", source = "radio", mediaId = "a", hasVideo = false)
        val old = BackgroundPlaybackSession.Snapshot(
            metadata = metadata, generation = 7L,
            status = PlaybackStatus(positionMs = 5000L, durationMs = 60_000L),
        )
        fun position(s: BackgroundPlaybackSession.Snapshot, switching: Boolean = false) =
            radioTimelinePosition(s, 7L, "radio", "a", switching)
        assertEquals(5000L, position(old))
        assertEquals(6000L, position(old.copy(status = old.status.copy(positionMs = 6000L))))
        assertEquals(0L, position(old, switching = true))
        assertEquals(0L, position(old.copy(generation = 8L)))
        assertEquals(0L, position(old.copy(metadata = metadata.copy(mediaId = "b"))))
        assertEquals(0L, position(old.copy(metadata = metadata.copy(source = "plex"))))
        assertEquals(0L, position(old.copy(metadata = null)))
    }
}
