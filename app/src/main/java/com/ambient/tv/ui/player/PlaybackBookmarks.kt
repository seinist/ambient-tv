package com.ambient.tv.ui.player

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

@Serializable
internal data class TitleBookmarks(val key: String, val positionsMs: List<Long>)

/**
 * Bookmarks (jump marks) inside a film or episode, kept per title on this device. The most
 * recently changed [MAX_TITLES] titles keep theirs; a title holds at most [MAX_PER_TITLE].
 */
internal object PlaybackBookmarks {
    private val json = Json { ignoreUnknownKeys = true }
    /** Bumped on every change so open panels re-read. */
    val revision = mutableIntStateOf(0)

    fun keyFor(metadata: PlaybackMetadata?): String? =
        metadata?.takeIf { !it.isLive }?.let(TitleVideoSettingsStore::key)

    fun list(context: Context, key: String): List<Long> = load(context).firstOrNull { it.key == key }?.positionsMs.orEmpty()

    fun add(context: Context, key: String, positionMs: Long) =
        save(context, addBookmark(load(context), key, positionMs))

    fun remove(context: Context, key: String, positionMs: Long) =
        save(context, removeBookmark(load(context), key, positionMs))

    fun clear(context: Context, key: String) = save(context, load(context).filterNot { it.key == key })

    /**
     * Settings backup: validated, bounded form of stored bookmark JSON, or null when empty.
     * Malformed input throws, so nothing is replaced.
     */
    fun backupJson(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val parsed = json.decodeFromString(ListSerializer(TitleBookmarks.serializer()), raw)
        require(parsed.size <= MAX_TITLES * 5 && parsed.all { it.key.length in 1..512 && it.positionsMs.size <= MAX_PER_TITLE })
        val kept = parsed.map { it.copy(positionsMs = it.positionsMs.filter { ms -> ms >= 0L }.distinct().sorted()) }
            .filter { it.positionsMs.isNotEmpty() }.takeLast(MAX_TITLES)
        return kept.takeIf { it.isNotEmpty() }?.let { json.encodeToString(ListSerializer(TitleBookmarks.serializer()), it) }
    }

    /** Stored bookmarks were replaced from outside (backup import): open panels re-read. */
    fun markChanged() { revision.intValue++ }

    private fun load(context: Context): List<TitleBookmarks> =
        videoImagePreferences(context).playbackBookmarksJson
            ?.let { raw -> runCatching { json.decodeFromString(ListSerializer(TitleBookmarks.serializer()), raw) }.getOrNull() }
            .orEmpty()

    private fun save(context: Context, all: List<TitleBookmarks>) {
        videoImagePreferences(context).playbackBookmarksJson =
            all.takeIf { it.isNotEmpty() }?.let { json.encodeToString(ListSerializer(TitleBookmarks.serializer()), it) }
        revision.intValue++
    }

    const val MAX_TITLES = 200
    const val MAX_PER_TITLE = 30
    /** A new mark this close to an existing one replaces nothing and is not added twice. */
    const val MIN_GAP_MS = 2_000L
}

/** Adds a mark, sorted, without near-duplicates; the title moves to the front of the list. */
internal fun addBookmark(all: List<TitleBookmarks>, key: String, positionMs: Long): List<TitleBookmarks> {
    val position = positionMs.coerceAtLeast(0L)
    val current = all.firstOrNull { it.key == key }?.positionsMs.orEmpty()
    if (current.any { kotlin.math.abs(it - position) < PlaybackBookmarks.MIN_GAP_MS }) return all
    val marks = (current + position).sorted().takeLast(PlaybackBookmarks.MAX_PER_TITLE)
    return (listOf(TitleBookmarks(key, marks)) + all.filterNot { it.key == key }).take(PlaybackBookmarks.MAX_TITLES)
}

internal fun removeBookmark(all: List<TitleBookmarks>, key: String, positionMs: Long): List<TitleBookmarks> =
    all.mapNotNull { entry ->
        if (entry.key != key) entry
        else entry.copy(positionsMs = entry.positionsMs - positionMs).takeIf { it.positionsMs.isNotEmpty() }
    }

/** Marks of the title now playing, for the seek bar; empty for live and titles without a key. */
@Composable
internal fun rememberPlayingBookmarks(): List<Long> {
    val context = LocalContext.current
    val metadataFlow = remember { BackgroundPlaybackSession.snapshot.map { it.metadata }.distinctUntilChanged() }
    val metadata by metadataFlow.collectAsState(BackgroundPlaybackSession.snapshot.value.metadata)
    val key = remember(metadata) { PlaybackBookmarks.keyFor(metadata) }
    val revision = PlaybackBookmarks.revision.intValue
    return remember(context, key, revision) { key?.let { PlaybackBookmarks.list(context, it) }.orEmpty() }
}

/** Only whole seconds are visible in the add-mark row; actions still read raw milliseconds. */
internal fun bookmarkClockSecond(positionMs: Long): Long = positionMs.coerceAtLeast(0L) / 1000L

/** Keep the same clamped positions, including marks at either endpoint. */
internal fun bookmarkTickFractions(marks: List<Long>, durationMs: Long): FloatArray {
    if (durationMs <= 0L || marks.isEmpty()) return FloatArray(0)
    val result = FloatArray(marks.size)
    var index = 0
    for (mark in marks) result[index++] = (mark.toDouble() / durationMs).toFloat().coerceIn(0f, 1f)
    return result
}

@Composable
internal fun rememberBookmarkTickFractions(marks: List<Long>, durationMs: Long): FloatArray =
    remember(marks, durationMs) { bookmarkTickFractions(marks, durationMs) }

/** Slim light ticks a little taller than the track, so they read apart from chapter gaps. */
internal fun DrawScope.drawBookmarkTicks(fractions: FloatArray, top: Float, bottom: Float) {
    if (fractions.isEmpty()) return
    val overhang = 3.dp.toPx()
    val strokeWidth = 2.dp.toPx()
    val color = Color.White.copy(alpha = 0.9f)
    val startY = top - overhang
    val endY = bottom + overhang
    for (fraction in fractions) {
        val x = fraction * size.width
        drawLine(color, Offset(x, startY), Offset(x, endY), strokeWidth, StrokeCap.Round)
    }
}
