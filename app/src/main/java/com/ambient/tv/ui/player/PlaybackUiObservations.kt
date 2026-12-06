package com.ambient.tv.ui.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember

@Composable
internal fun rememberPlaybackToolMetadata(): PlaybackMetadata? {
    val source = BackgroundPlaybackSession.snapshot
    val metadata = remember(source) { source.playbackToolMetadata() }
    return metadata.collectAsState(initial = source.value.metadata).value
}

@Composable
internal fun rememberPlaybackUiGeneration(): Long {
    val source = BackgroundPlaybackSession.snapshot
    val generations = remember(source) { source.playbackUiGenerations() }
    return generations.collectAsState(initial = source.value.generation).value
}

@Composable
internal fun rememberPlaybackToolOwner(): PlaybackToolOwner {
    val source = BackgroundPlaybackSession.snapshot
    val owners = remember(source) { source.playbackToolOwners() }
    return owners.collectAsState(initial = source.value.playbackToolOwner()).value
}
