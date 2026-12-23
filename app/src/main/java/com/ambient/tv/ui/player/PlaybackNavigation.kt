package com.ambient.tv.ui.player

import coil3.request.allowHardware
import com.ambient.tv.ui.common.dialogFooterStart
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import com.ambient.tv.R
import com.ambient.tv.domain.model.*
import com.ambient.tv.ui.common.AppDialog
import com.ambient.tv.ui.common.PlayerIconButton
import com.ambient.tv.ui.common.TvActionButton
import com.ambient.tv.ui.common.activateOnTvKey
import com.ambient.tv.ui.mobile.LocalHandheldUi
import com.ambient.tv.util.runBestEffort
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

class PlaybackNavigationState {
    var timeline by mutableStateOf(PlaybackTimeline())
    var durationMs by mutableLongStateOf(0L)
    var chromeVisible by mutableStateOf(false)
    var skipOverlayBlocked by mutableStateOf(false)
    /** One transient skip action, even while it moves from the video to the OSD. */
    var skipActionVisible by mutableStateOf(false)
    /** Measured button group, used to reserve the correct OSD row height. */
    var skipActionSize by mutableStateOf(IntSize.Zero)
    /** Content slot measured by the shared ReferencePlayerHeader (root coordinates). */
    var skipContextBoundsInRoot by mutableStateOf<Rect?>(null)
    var focusReturnVersion by mutableIntStateOf(0)
    fun returnToControls() { focusReturnVersion++; revealControls() }
    var revealControls: () -> Unit = {}
    var chaptersOpen by mutableStateOf(false)
    /** Bumped when Down on the action bar should (re)enter an already open chapter row. */
    var chapterFocusRequests by mutableIntStateOf(0)
    /** Opens the chapter row, or moves focus back into it when it is already open. */
    fun enterChapters() {
        if (chaptersOpen) chapterFocusRequests++ else chaptersOpen = true
    }
    /** Seeks to an absolute timeline position; installed by [PlaybackNavigationProvider]. */
    var onChapterSeek: (Long) -> Unit = {}
    var interactionVersion by mutableIntStateOf(0)
    fun interact() { interactionVersion++; BackgroundPlaybackSession.registerUserInteraction() }
    /** Chapter the last chapter key jumped to; shown briefly even while the OSD is hidden. */
    var chapterNotice by mutableStateOf<VideoChapter?>(null)
    fun chapterStep(positionMs: Long, direction: Int, navigationPositionMs: Long = positionMs): Long? =
        timeline.chapterStepDelta(positionMs, direction, durationMs, navigationPositionMs)?.also { delta ->
            if (delta != 0L) {
                val target = positionMs + delta
                chapterNotice = timeline.chapterAt(target).takeUnless { durationMs > 0L && target >= durationMs }
            }
        }
}
val LocalPlaybackNavigation = staticCompositionLocalOf<PlaybackNavigationState?> { null }

/** Only ownership/generation and the timeline length drive chapter-provider composition. */
internal data class PlaybackNavigationSnapshot(val generation: Long, val durationMs: Long)

internal fun playbackNavigationSnapshot(
    snapshot: BackgroundPlaybackSession.Snapshot,
    route: String,
): PlaybackNavigationSnapshot = PlaybackNavigationSnapshot(
    generation = snapshot.generation,
    durationMs = if (snapshot.metadata?.route == route) snapshot.status.durationMs else 0L,
)

@Composable
internal fun rememberPlaybackNavigationSnapshot(
    transport: State<BackgroundPlaybackSession.Snapshot>,
    route: String,
): State<PlaybackNavigationSnapshot> = remember(transport, route) {
    derivedStateOf(structuralEqualityPolicy()) { playbackNavigationSnapshot(transport.value, route) }
}

@Composable
fun PlaybackNavigationProvider(
    metadata: PlaybackMetadata,
    key: String,
    supplied: PlaybackTimeline,
    loader: (suspend () -> PlaybackTimeline)?,
    onSeek: ((Long) -> Unit)?,
    nextUpVisible: Boolean = false,
    onPlayNext: ((Boolean) -> Unit)? = null,
    canAutoAdvance: Boolean = true,
    navigationState: PlaybackNavigationState? = null,
    creditsHandledByNextUp: Boolean = false,
    content: @Composable () -> Unit,
) {
    val state = navigationState ?: remember(key) { PlaybackNavigationState() }
    val transport = BackgroundPlaybackSession.snapshot.collectAsState()
    val snapshot by rememberPlaybackNavigationSnapshot(transport, metadata.route)
    val rendererDurationMs = snapshot.durationMs.takeIf { it > 0L }?.plus(metadata.timelineOffsetMs)
    // YouTube's initial metadata is rounded to whole seconds; use the same precise duration as
    // its seek handlers once the renderer knows it. Library metadata owns transcode timelines.
    state.durationMs = if (metadata.source == "youtube") rendererDurationMs ?: metadata.durationMs
        else metadata.durationMs.takeIf { it > 0L } ?: rendererDurationMs ?: 0L
    val enabled = metadata.hasVideo && !metadata.isLive
    val currentLoader by rememberUpdatedState(loader)
    val handheld = LocalHandheldUi.current
    var wasOpen by remember(key) { mutableStateOf(false) }
    LaunchedEffect(key, supplied) { state.timeline = supplied.normalized(metadata.durationMs) }
    LaunchedEffect(key, enabled) {
        if (!enabled) return@LaunchedEffect
        // Metadata enrichment never delays acquisition of the video decoder.
        delay(800)
        val loaded = withTimeoutOrNull(10_000) { com.ambient.tv.util.suspendResult { currentLoader?.invoke() }.getOrNull() }
        if (loaded != null) state.timeline = loaded.copy(chapters = loaded.chapters.ifEmpty { state.timeline.chapters }).normalized(metadata.durationMs)
    }
    LaunchedEffect(key, snapshot.generation, enabled) {
        if (!enabled) return@LaunchedEffect
        repeat(20) {
            delay(750)
            if (state.timeline.chapters.isNotEmpty()) return@LaunchedEffect
            if (BackgroundPlaybackSession.snapshot.value.metadata?.route != metadata.route) return@LaunchedEffect
            val chapters = BackgroundPlaybackSession.activeHandle()?.chapters().orEmpty()
            if (chapters.isNotEmpty()) {
                state.timeline = state.timeline.copy(chapters = chapters).normalized(metadata.durationMs)
                return@LaunchedEffect
            }
        }
    }
    LaunchedEffect(state.chaptersOpen) {
        if (state.chaptersOpen) {
            wasOpen = true
            while (true) { state.interact(); delay(1_000) }
        } else if (wasOpen) {
            // Television's chapter strip places focus itself when it closes.
            state.interact()
        }
    }
    state.onChapterSeek = { target ->
        BackgroundPlaybackSession.userSeek()
        if (onSeek != null) onSeek(target)
        else BackgroundPlaybackSession.seekTo((target - metadata.timelineOffsetMs).coerceAtLeast(0))
    }
    CompositionLocalProvider(LocalPlaybackNavigation provides state.takeIf { enabled }) {
        SegmentSkipOverlay(metadata, key, state, onSeek, nextUpVisible, onPlayNext, canAutoAdvance, creditsHandledByNextUp, content)
        state.chapterNotice?.takeIf { enabled }?.let { ChapterNotice(state.timeline, it) { state.chapterNotice = null } }
        if (state.chaptersOpen && enabled && handheld) {
            // The dialog also highlights the currently playing chapter. Observe only
            // chapter-index changes inside it, not every transport-position update.
            ChapterDialog(state.timeline, transport, metadata.timelineOffsetMs,
                onDismiss = { state.chaptersOpen = false },
                onChoose = { target ->
                    state.interact()
                    state.onChapterSeek(target)
                    state.chaptersOpen = false
                })
        }
    }
}

@Composable
private fun ChapterNotice(timeline: PlaybackTimeline, chapter: VideoChapter, onDone: () -> Unit) {
    val index = timeline.chapters.indexOf(chapter)
    LaunchedEffect(chapter) { delay(2_200); onDone() }
    if (index < 0) return
    val position = stringResource(R.string.player_chapter_position, index + 1, timeline.chapters.size)
    com.ambient.tv.ui.display.UiResolutionPopup(alignment = Alignment.TopCenter, offset = IntOffset(0, with(LocalDensity.current) { 32.dp.roundToPx() }),
        properties = androidx.compose.ui.window.PopupProperties(focusable = false)) {
        Text(chapter.meaningfulTitle?.let { "$position · $it" } ?: position, color = Color.White, maxLines = 1,
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.widthIn(max = 640.dp).clip(RoundedCornerShape(50)).background(Color.Black.copy(alpha = 0.72f))
                .padding(horizontal = 18.dp, vertical = 8.dp))
    }
}

/**
 * Current chapter above the timeline; pointer taps open the chapter list. The line is reserved whenever any
 * chapter has a title, so the timeline does not jump between titled and untitled chapters. Never a D-pad
 * focus target: the seek bar owns OK and vertical focus.
 *
 * With the OSD header switched off, the title leads the line ("Title · Chapter", or the title alone), so
 * the OSD still names what is playing. The line then stays reserved for as long as the title is known.
 */
@Composable
internal fun CurrentChapterLabel(positionMs: Long, modifier: Modifier = Modifier) {
    val navigation = LocalPlaybackNavigation.current
    val chrome = LocalPlayerChromeState.current
    val lead = chrome?.hiddenHeader?.value
    val titledChapters = navigation != null && navigation.timeline.chapters.any { it.meaningfulTitle != null }
    if (!titledChapters && lead == null) return
    val osd = chrome?.osd
    val handheld = LocalHandheldUi.current
    val chapter = navigation?.takeIf { titledChapters }?.timeline?.chapterAt(positionMs)?.meaningfulTitle
    val style = MaterialTheme.typography.bodyMedium
    val chapterModifier = Modifier.clip(RoundedCornerShape(6.dp))
        .focusProperties { canFocus = false }
        .then(if (chapter != null && navigation != null) Modifier.clickable(role = Role.Button) {
            navigation.interact()
            // The chapter strip lives below the action bar and must be visible before focus enters it.
            if (!handheld) osd?.expand()
            navigation.enterChapters()
        } else Modifier)
        .padding(horizontal = 2.dp, vertical = 1.dp)
    if (lead == null) {
        Text(chapter?.let { "● $it" }.orEmpty(), color = Color.White.copy(alpha = 0.9f), maxLines = 1, style = style,
            modifier = modifier.then(chapterModifier))
        return
    }
    BoxWithConstraints(modifier.fillMaxWidth()) {
        // A long title ellipsizes at half the width once a chapter follows, so the chapter stays readable.
        val titleMax = if (chapter != null) maxWidth * 0.5f else maxWidth
        Row(verticalAlignment = Alignment.CenterVertically) {
            PlayerPausedIndicator(lead.paused, trailingSpacing = 6.dp)
            Text(lead.title, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = style.copy(fontWeight = FontWeight.SemiBold),
                modifier = Modifier.widthIn(max = titleMax).padding(vertical = 1.dp))
            chapter?.let {
                Text("· $it", color = Color.White.copy(alpha = 0.78f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = style, modifier = Modifier.padding(start = 4.dp).weight(1f, fill = false).then(chapterModifier))
            }
        }
    }
}

@Composable
fun ChapterButton() {
    val navigation = LocalPlaybackNavigation.current ?: return
    if (navigation.timeline.chapters.isEmpty()) return
    PlayerIconButton(Icons.AutoMirrored.Filled.ViewList, stringResource(R.string.player_chapters),
        onClick = { navigation.interact(); navigation.enterChapters() },
        osd = OsdButton.CHAPTERS)
}

/**
 * Television: the chapter row below the OSD action bar, opened by Down on the bar or the chapter
 * button. Up/Back return to the last action (or Play/Pause); OK seeks and returns to the seek bar.
 */
@Composable
internal fun ChapterStrip() {
    val navigation = LocalPlaybackNavigation.current ?: return
    val osd = LocalPlayerChromeState.current?.osd
    val acceptsInput = osd?.let { it.expanded && it.show } ?: true
    val open = navigation.chaptersOpen && navigation.timeline.chapters.isNotEmpty()
    val returnToButtons = rememberExpandPlayerControls()
    val returnToTimeline = rememberCollapsePlayerControls()
    LaunchedEffect(acceptsInput) {
        if (!acceptsInput) navigation.chaptersOpen = false
    }
    // Retained through the fold-up so the row does not empty mid-animation.
    var shownChapters by remember { mutableStateOf(navigation.timeline.chapters) }
    if (open) shownChapters = navigation.timeline.chapters
    DisposableEffect(Unit) { onDispose { navigation.chaptersOpen = false } }
    AnimatedVisibility(
        visible = open,
        enter = androidx.compose.animation.expandVertically(tween(300, easing = androidx.compose.animation.core.FastOutSlowInEasing)) + fadeIn(tween(220)),
        exit = androidx.compose.animation.shrinkVertically(tween(350, easing = androidx.compose.animation.core.FastOutSlowInEasing)) + fadeOut(tween(200)),
    ) {
        val timeline = navigation.timeline
        val offset = LocalPlaybackMetadata.current?.timelineOffsetMs ?: 0L
        val positionMs = remember { BackgroundPlaybackSession.snapshot.value.status.positionMs + offset }
        val selected = shownChapters.indexOfLast { it.startMs <= positionMs }.coerceAtLeast(0)
        val listState = rememberLazyListState(initialFirstVisibleItemIndex = (selected - 1).coerceAtLeast(0))
        val initialFocus = remember { FocusRequester() }
        var focusedIndex by remember { mutableIntStateOf(-1) }
        fun fold() {
            navigation.chaptersOpen = false
            navigation.interact()
            // The chapter button can be hidden. Use the registered last action with the
            // normal Play/Pause fallback, after the closing strip has relinquished focus.
            returnToButtons()
        }
        LazyRow(
            state = listState,
            // A few chapters sit centered instead of hugging the left edge.
            horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally),
            contentPadding = PaddingValues(vertical = 12.dp, horizontal = 4.dp),
            modifier = Modifier.fillMaxWidth().onPreviewKeyEvent { event ->
                if (!open || !acceptsInput) return@onPreviewKeyEvent false
                when (event.key) {
                    // The row ends at its first and last chapter: Left/Right never leave it for
                    // the action bar above (from where Down could not come back).
                    androidx.compose.ui.input.key.Key.DirectionLeft ->
                        focusedIndex == 0 || focusedIndex < 0
                    androidx.compose.ui.input.key.Key.DirectionRight ->
                        focusedIndex >= shownChapters.lastIndex || focusedIndex < 0
                    // Both halves of Back are taken so the back dispatcher does not also close the OSD.
                    androidx.compose.ui.input.key.Key.Back, androidx.compose.ui.input.key.Key.Escape -> {
                        if (event.type == androidx.compose.ui.input.key.KeyEventType.KeyUp) fold(); true
                    }
                    androidx.compose.ui.input.key.Key.DirectionUp -> {
                        if (event.type == androidx.compose.ui.input.key.KeyEventType.KeyDown) fold(); true
                    }
                    androidx.compose.ui.input.key.Key.DirectionDown -> true
                    else -> { navigation.interact(); false }
                }
            },
        ) {
            itemsIndexed(shownChapters, key = { _, chapter -> chapter.startMs }) { index, chapter ->
                var focused by remember { mutableStateOf(false) }
                val scale by androidx.compose.animation.core.animateFloatAsState(if (focused) 1.05f else 1f, tween(150), label = "chapterScale")
                val shape = RoundedCornerShape(10.dp)
                val title = chapter.meaningfulTitle ?: stringResource(R.string.player_chapter_number, index + 1)
                val frame = timeline.chapterFrame(chapter)
                val choose = {
                    if (open && acceptsInput) {
                        navigation.interact()
                        navigation.onChapterSeek(chapter.startMs)
                        navigation.chaptersOpen = false
                        returnToTimeline()
                    }
                }
                Column(
                    Modifier.width(200.dp)
                        .then(if (index == selected) Modifier.focusRequester(initialFocus) else Modifier)
                        .focusProperties { canFocus = open && acceptsInput }
                        .graphicsLayer { scaleX = scale; scaleY = scale }
                        .onFocusChanged {
                            focused = it.isFocused
                            if (it.isFocused) focusedIndex = index
                            else if (focusedIndex == index) focusedIndex = -1
                        }
                        .clip(shape).background(Color.Black.copy(alpha = if (focused) 0.72f else 0.5f))
                        .border(if (focused) 2.dp else 1.dp, when {
                            focused -> Color.White
                            index == selected -> com.ambient.tv.ui.theme.LocalPlaybackAccent.current.indicator
                            else -> Color.White.copy(alpha = 0.12f)
                        }, shape)
                        .activateOnTvKey { choose() }.clickable(enabled = open && acceptsInput, role = Role.Button) { choose() },
                ) {
                    if (frame != null) TimelineImage(frame, Modifier.fillMaxWidth().aspectRatio(16f / 9f))
                    Column(Modifier.padding(horizontal = 10.dp, vertical = 7.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            title,
                            color = Color.White,
                            maxLines = 1,
                            overflow = if (focused) androidx.compose.ui.text.style.TextOverflow.Clip
                                else androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = if (focused) Modifier.basicMarquee(
                                iterations = Int.MAX_VALUE,
                                initialDelayMillis = 1_500,
                            ) else Modifier,
                        )
                        Text(timelineTime(chapter.startMs), color = Color.White.copy(alpha = if (focused) 0.85f else 0.6f),
                            style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
        // A quick reopen reuses AnimatedVisibility's outgoing content. Run again for
        // every opening, and wait for the lazy row's focus target to attach.
        LaunchedEffect(open, acceptsInput, navigation.chapterFocusRequests) {
            if (!open || !acceptsInput) return@LaunchedEffect
            // A quick reopen can retain a scroll position far beyond the current chapter;
            // compose its card again before requesting focus on it.
            listState.scrollToItem((selected - 1).coerceAtLeast(0))
            repeat(12) {
                withFrameNanos { }
                if (!navigation.chaptersOpen || osd?.let { !it.show || !it.expanded } == true) return@LaunchedEffect
                if (runCatching { initialFocus.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
            }
        }
    }
}

@Composable
internal fun rememberPlayingChapterIndex(
    transport: State<BackgroundPlaybackSession.Snapshot>,
    chapters: List<VideoChapter>,
    timelineOffsetMs: Long,
): State<Int> = remember(transport, chapters, timelineOffsetMs) {
    derivedStateOf(structuralEqualityPolicy()) {
        val position = transport.value.status.positionMs + timelineOffsetMs
        chapters.indexOfLast { it.startMs <= position }.coerceAtLeast(0)
    }
}

@Composable
private fun ChapterDialog(
    timeline: PlaybackTimeline,
    transport: State<BackgroundPlaybackSession.Snapshot>,
    timelineOffsetMs: Long,
    onDismiss: () -> Unit,
    onChoose: (Long) -> Unit,
) {
    val chapters = timeline.chapters
    val selected by rememberPlayingChapterIndex(transport, chapters, timelineOffsetMs)
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = selected)
    val initialFocus = remember { FocusRequester() }
    val closeFocus = remember { FocusRequester() }
    val handheld = LocalHandheldUi.current
    val initialIndex = remember { selected }
    AppDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.player_chapters),
        captureInitialFocus = false,
        scrollable = false,
        widthFraction = if (handheld) 0.96f else 0.88f,
        maxWidth = 1100.dp,
        footer = {
            TvActionButton(stringResource(R.string.back), onClick = onDismiss, modifier = (Modifier.focusRequester(closeFocus)).dialogFooterStart())
        },
    ) {
        LazyRow(state = listState, horizontalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(6.dp)) {
            itemsIndexed(chapters, key = { _, chapter -> chapter.startMs }) { index, chapter ->
                var focused by remember { mutableStateOf(false) }
                val shape = RoundedCornerShape(12.dp)
                val title = chapter.meaningfulTitle ?: stringResource(R.string.player_chapter_number, index + 1)
                Column(Modifier.width(if (handheld) 176.dp else 224.dp)
                    .then(if (index == initialIndex) Modifier.focusRequester(initialFocus) else Modifier)
                    .onFocusChanged { focused = it.isFocused }
                    .clip(shape).background(MaterialTheme.colorScheme.onSurface.copy(alpha = if (focused) 0.12f else 0.04f))
                    .border(if (focused) 2.dp else 1.dp, if (focused || index == selected) MaterialTheme.colorScheme.primary else Color.Transparent, shape)
                    .activateOnTvKey { onChoose(chapter.startMs) }.clickable(role = Role.Button) { onChoose(chapter.startMs) }
                    .padding(8.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    val frame = timeline.chapterFrame(chapter)
                    if (frame != null) TimelineImage(frame, Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)))
                    Text(title, maxLines = 2, style = MaterialTheme.typography.bodyMedium)
                    Text(timelineTime(chapter.startMs), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        LaunchedEffect(Unit) {
            if (!handheld) {
                delay(120)
                if (runCatching { initialFocus.requestFocus() }.isFailure) runBestEffort { closeFocus.requestFocus() }
            }
        }
    }
}

/** No video decoder or frame extraction: bounded Coil cache, cancelable requests and sprite cropping at draw time. */
@Composable
private fun TimelineImage(frame: PreviewFrame, modifier: Modifier) {
    val context = LocalContext.current
    // A whole sprite is cached once; moving within it does not fetch/decode another bitmap.
    val bitmap by produceState<android.graphics.Bitmap?>(null, frame.url) {
        value = null
        delay(90)
        val request = ImageRequest.Builder(context).data(frame.url).allowHardware(false)
            .size(if (frame.sheetWidth > 0) frame.sheetWidth else 320, if (frame.sheetHeight > 0) frame.sheetHeight else 180).build()
        // Sprite sheets are large and many per seek; they must not evict the browse cards.
        val result = com.ambient.tv.backdropImageLoader(context).execute(request)
        value = ((result as? SuccessResult)?.image as? coil3.BitmapImage)?.bitmap
    }
    Box(modifier.background(Color.Black.copy(alpha = 0.3f))) {
        Canvas(Modifier.fillMaxSize()) {
            val image = bitmap ?: return@Canvas
            val cropped = frame.width > 0 && frame.height > 0
            // Scale crop coordinates if the image loader/server returned a smaller sheet.
            val sx = if (cropped) image.width.toFloat() / frame.sheetWidth.coerceAtLeast(1) else 1f
            val sy = if (cropped) image.height.toFloat() / frame.sheetHeight.coerceAtLeast(1) else 1f
            val x = if (cropped) (frame.x * sx).toInt().coerceIn(0, image.width - 1) else 0
            val y = if (cropped) (frame.y * sy).toInt().coerceIn(0, image.height - 1) else 0
            val w = if (cropped) (frame.width * sx).toInt().coerceIn(1, image.width - x) else image.width
            val h = if (cropped) (frame.height * sy).toInt().coerceIn(1, image.height - y) else image.height
            drawImage(image.asImageBitmap(), srcOffset = IntOffset(x, y), srcSize = IntSize(w, h), dstSize = IntSize(size.width.toInt(), size.height.toInt()))
        }
    }
}

/**
 * Drawing only: the preview is hosted above the OSD by SeekPreviewOverlay rather than inserted
 * into the seekbar's Column. No zero-height layout or negative placement into the title row.
 */
@Composable
internal fun SeekPreviewCard(positionMs: Long, modifier: Modifier = Modifier) {
    val navigation = LocalPlaybackNavigation.current ?: return
    val timeline = navigation.timeline
    val chapter = timeline.chapterAt(positionMs)
    val frame = timeline.previewFrameAt(positionMs)
    if (frame == null && chapter == null) return
    val chapterTitle = chapter?.let {
        it.meaningfulTitle ?: stringResource(R.string.player_chapter_number, timeline.chapters.indexOf(it) + 1)
    }
    Box(
        modifier.clip(RoundedCornerShape(12.dp)).background(Color.Black.copy(alpha = 0.86f)),
    ) {
        if (frame != null) {
            TimelineImage(frame, Modifier.fillMaxWidth().aspectRatio(16f / 9f))
        }
        Column(
            Modifier.align(Alignment.BottomStart).fillMaxWidth()
                .then(if (frame != null) Modifier.background(Color.Black.copy(alpha = 0.62f)) else Modifier)
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(timelineTime(positionMs), color = Color.White, style = MaterialTheme.typography.labelLarge)
            chapterTitle?.let {
                Text(it, color = Color.White.copy(alpha = 0.75f), maxLines = 1, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

/** Center on the playhead as soon as that fits; pin to the track ends instead of overflowing them. */
internal fun seekPreviewOffset(trackWidth: Float, previewWidth: Float, progress: Float): Float {
    if (!trackWidth.isFinite() || !previewWidth.isFinite() || trackWidth <= 0f || previewWidth <= 0f) return 0f
    val t = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
    val maxOffset = (trackWidth - previewWidth).coerceAtLeast(0f)
    return (trackWidth * t - previewWidth / 2f).coerceIn(0f, maxOffset)
}

internal fun timelineTime(ms: Long): String = com.ambient.tv.ui.common.formatPlaybackClock(ms)
