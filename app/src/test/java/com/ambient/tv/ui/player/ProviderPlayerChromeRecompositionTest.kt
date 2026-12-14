package com.ambient.tv.ui.player

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import com.ambient.tv.spotify.SpotifyPlaybackState
import com.ambient.tv.spotify.SpotifyTrack
import com.ambient.tv.ui.radio.rememberRadioPlayerChrome
import com.ambient.tv.ui.spotify.rememberSpotifyPlayerChrome
import com.ambient.tv.util.createAndroidComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ProviderPlayerChromeRecompositionTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun spotifyClockOnlyRecomposesTheTimelineConsumer() {
        val playback = mutableStateOf(SpotifyPlaybackState(
            connected = true, playing = true,
            current = SpotifyTrack("track", "Title"), durationMs = 60_000L,
        ))
        var chromePasses = 0
        var position = -1L
        var playing = false
        rule.setContent {
            val chrome = rememberSpotifyPlayerChrome(playback).value
            SideEffect { chromePasses++; playing = chrome.playing }
            SpotifyTimelineProbe(playback) { position = it }
        }
        var initial = 0
        rule.runOnIdle { initial = chromePasses; assertTrue(playing); assertEquals(0L, position) }
        for (tick in 1..5) {
            rule.runOnIdle { playback.value = playback.value.copy(positionMs = tick * 250L) }
            rule.runOnIdle { assertEquals(initial, chromePasses); assertEquals(tick * 250L, position) }
        }
        rule.runOnIdle { playback.value = playback.value.copy(playing = false) }
        rule.runOnIdle { assertFalse(playing); assertTrue(chromePasses > initial) }
    }

    @Test fun radioClockOnlyRecomposesTheTimelineConsumer() {
        val transport = mutableStateOf(BackgroundPlaybackSession.Snapshot(
            metadata = PlaybackMetadata(route = "radio", title = "Station", source = "radio", mediaId = "a"),
            status = PlaybackStatus(playing = true, durationMs = 60_000L),
            wantsToPlay = true, generation = 1L,
        ))
        var chromePasses = 0
        var position = -1L
        var title: String? = null
        rule.setContent {
            val chrome = rememberRadioPlayerChrome(transport).value
            SideEffect { chromePasses++; title = chrome.metadata?.title }
            RadioTimelineProbe(transport) { position = it }
        }
        var initial = 0
        rule.runOnIdle { initial = chromePasses; assertEquals("Station", title); assertEquals(0L, position) }
        for (tick in 1..5) {
            rule.runOnIdle { transport.value = transport.value.copy(
                status = transport.value.status.copy(positionMs = tick * 500L),
            ) }
            rule.runOnIdle { assertEquals(initial, chromePasses); assertEquals(tick * 500L, position) }
        }
        rule.runOnIdle { transport.value = transport.value.copy(
            metadata = transport.value.metadata?.copy(title = "New ICY title"),
        ) }
        rule.runOnIdle { assertEquals("New ICY title", title); assertTrue(chromePasses > initial) }
    }

    @Composable
    private fun SpotifyTimelineProbe(state: State<SpotifyPlaybackState>, publish: (Long) -> Unit) {
        val position = state.value.positionMs
        SideEffect { publish(position) }
    }

    @Composable
    private fun RadioTimelineProbe(state: State<BackgroundPlaybackSession.Snapshot>, publish: (Long) -> Unit) {
        val position = state.value.status.positionMs
        SideEffect { publish(position) }
    }
}
