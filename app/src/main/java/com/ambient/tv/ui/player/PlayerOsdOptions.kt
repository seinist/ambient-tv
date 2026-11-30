package com.ambient.tv.ui.player

import androidx.compose.animation.core.tween
import androidx.compose.foundation.MarqueeSpacing
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.rememberScrollState
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.ambient.tv.R
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.ui.mobile.LocalHandheldUi
import kotlinx.coroutines.delay

private val techBadgesVisibleState = mutableStateOf<Boolean?>(null)
private val osdHiddenState = mutableStateOf<Set<String>?>(null)

/** Player whose action bar is on screen; each keeps its own hidden OSD buttons. */
enum class OsdPlayer(playerButtons: List<OsdButton>) {
    MEDIA(listOf(OsdButton.PLAY_FROM_START, OsdButton.SEEK, OsdButton.STOP, OsdButton.NEXT, OsdButton.EXIT, OsdButton.CHAPTERS, OsdButton.AUDIO,
        OsdButton.SUBTITLES, OsdButton.VIDEO, OsdButton.VISUALIZER, OsdButton.SLEEP, OsdButton.DETAILS, OsdButton.STATS, OsdButton.FPS) + toolButtons),
    YOUTUBE(listOf(OsdButton.PLAY_FROM_START, OsdButton.SEEK, OsdButton.STOP, OsdButton.NEXT, OsdButton.GO_LIVE, OsdButton.EXIT, OsdButton.CHAPTERS, OsdButton.CHANNEL,
        OsdButton.SUBSCRIBE, OsdButton.AUDIO, OsdButton.SUBTITLES, OsdButton.VIDEO, OsdButton.SLEEP, OsdButton.DETAILS, OsdButton.STATS,
        OsdButton.FPS) + toolButtons),
    LIVE_TV(listOf(OsdButton.PLAY_FROM_START, OsdButton.ZAP, OsdButton.SEEK, OsdButton.STOP, OsdButton.RECORD, OsdButton.GO_LIVE, OsdButton.EXIT,
        OsdButton.CHAPTERS, OsdButton.AUDIO, OsdButton.SUBTITLES, OsdButton.VIDEO, OsdButton.VISUALIZER, OsdButton.SLEEP,
        OsdButton.DETAILS, OsdButton.STATS, OsdButton.FPS, OsdButton.TELETEXT, OsdButton.TELETEXT_SUBTITLES, OsdButton.HBBTV) + toolButtons),
    SPOTIFY(listOf(OsdButton.NEXT, OsdButton.STOP, OsdButton.EXIT, OsdButton.SLEEP, OsdButton.SHUFFLE,
        OsdButton.REPEAT, OsdButton.VOLUME, OsdButton.VISUALIZER)),
    RADIO(listOf(OsdButton.NEXT, OsdButton.STOP, OsdButton.EXIT, OsdButton.FAVORITE, OsdButton.AUDIO,
        OsdButton.VISUALIZER, OsdButton.SLEEP, OsdButton.DETAILS, OsdButton.TOOLS)),
    GAMES(listOf(OsdButton.GAME_REWIND, OsdButton.GAME_RESET, OsdButton.EXIT, OsdButton.GAME_FAST_FORWARD, OsdButton.GAME_ACCELERATE,
        OsdButton.GAME_SAVE, OsdButton.GAME_LOAD, OsdButton.GAME_STATES, OsdButton.GAME_PICTURE, OsdButton.GAME_CORE,
        OsdButton.GAME_CONTROLS, OsdButton.GAME_ACHIEVEMENTS, OsdButton.GAME_CHEATS,
        OsdButton.GAME_NETPLAY, OsdButton.GAME_DISC, OsdButton.GAME_INFO)),
    MOONLIGHT(emptyList());

    val buttons: List<OsdButton> = playerButtons + OsdButton.PERFORMANCE
}

/**
 * Action-bar buttons that can be hidden. Play/pause and the settings gear always stay.
 * [optIn] buttons start hidden; the viewer switches them on under OSD buttons.
 */
enum class OsdButton(@StringRes val label: Int, val optIn: Boolean = false) {
    PLAY_FROM_START(R.string.player_play_from_start, optIn = true),
    SEEK(R.string.osd_button_seek), STOP(R.string.player_stop), NEXT(R.string.osd_button_next),
    ZAP(R.string.osd_button_zap), RECORD(R.string.tvh_record), GO_LIVE(R.string.timeshift_go_live),
    EXIT(R.string.osd_button_exit), CHAPTERS(R.string.player_chapters), CHANNEL(R.string.youtube_channel_open),
    SUBSCRIBE(R.string.youtube_subscribe), FAVORITE(R.string.radio_favorite), AUDIO(R.string.player_audio), SUBTITLES(R.string.player_subtitles),
    VIDEO(R.string.player_video), VISUALIZER(R.string.player_visualizer), SLEEP(R.string.player_sleep_timer),
    SHUFFLE(R.string.spotify_shuffle), REPEAT(R.string.osd_button_repeat), VOLUME(R.string.osd_button_volume),
    // Details dialog over the picture: off until switched on.
    DETAILS(R.string.player_details, optIn = true),
    STATS(R.string.player_stats_for_nerds, optIn = true), FPS(R.string.player_fps_overlay, optIn = true),
    PERFORMANCE(R.string.performance_osd_title, optIn = true),
    // Werkzeuge: off until switched on, like the diagnostics toggles.
    SCREENSHOT(R.string.player_tools_screenshot, optIn = true), BOOKMARK(R.string.player_tools_bookmarks, optIn = true),
    AB_REPEAT(R.string.player_tools_ab, optIn = true), FRAME_STEP(R.string.player_tools_frame, optIn = true),
    LYRICS(R.string.player_tools_lyrics, optIn = true), TOOLS(R.string.player_tools, optIn = true),
    // Live TV teletext, decoded in the app for every engine.
    TELETEXT(R.string.player_teletext, optIn = true), TELETEXT_SUBTITLES(R.string.player_teletext_subtitles, optIn = true),
    HBBTV(R.string.player_hbbtv, optIn = true),
    GAME_SAVE(R.string.game_save_state), GAME_LOAD(R.string.game_quick_load), GAME_STATES(R.string.game_states),
    GAME_RESET(R.string.game_reset), GAME_FAST_FORWARD(R.string.game_fast_forward), GAME_REWIND(R.string.game_rewind),
    GAME_ACCELERATE(R.string.game_accelerate, optIn = true),
    GAME_PICTURE(R.string.game_panel_picture), GAME_CORE(R.string.game_panel_core),
    GAME_CONTROLS(R.string.game_panel_controls), GAME_ACHIEVEMENTS(R.string.game_panel_achievements),
    GAME_CHEATS(R.string.game_panel_cheats), GAME_NETPLAY(R.string.game_panel_netplay),
    GAME_DISC(R.string.game_panel_disc), GAME_INFO(R.string.game_panel_info),
}

private val toolButtons = listOf(OsdButton.SCREENSHOT, OsdButton.BOOKMARK, OsdButton.AB_REPEAT, OsdButton.FRAME_STEP,
    OsdButton.LYRICS, OsdButton.TOOLS)

/** Diagnostics of the playback whose panels are composed; the STATS/FPS buttons toggle it. */
var activeDiagnosticsSession by mutableStateOf<AudioSession?>(null)

/** Set by the action bar for its buttons; null (mini player, panels) shows every button. */
val LocalOsdPlayer = staticCompositionLocalOf<OsdPlayer?> { null }

/** Player of the action bar shown last: the playback settings list its buttons. */
var activeOsdPlayer by mutableStateOf<OsdPlayer?>(null)

/** Buttons the current bar offers for what is playing, hidden ones included. */
class OsdPresence {
    internal val counts = mutableStateMapOf<OsdButton, Int>()
    fun add(button: OsdButton) { counts[button] = (counts[button] ?: 0) + 1 }
    fun remove(button: OsdButton) {
        val left = (counts[button] ?: 0) - 1
        if (left > 0) counts[button] = left else counts.remove(button)
    }
}

val LocalOsdPresence = staticCompositionLocalOf<OsdPresence?> { null }

/** What the last shown bar offered; kept after the OSD hides so the settings can list it. */
var activeOsdButtons by mutableStateOf<Set<OsdButton>>(emptySet())

/** Buttons to offer in the settings: what the bar really shows, else the player's full list. */
fun OsdPlayer.offeredButtons(): List<OsdButton> =
    activeOsdButtons.takeIf { it.isNotEmpty() }?.let { present -> buttons.filter { it in present } } ?: buttons

/** Audio-only has no video-only actions, including when an earlier video OSD enabled them. */
internal fun filterVideoOnlyOsdButtons(buttons: List<OsdButton>, hasVideo: Boolean): List<OsdButton> =
    if (hasVideo) buttons else buttons.filterNot {
        it == OsdButton.PLAY_FROM_START || it == OsdButton.STATS || it == OsdButton.FPS
    }

@Composable
fun osdHiddenButtons(): Set<String> {
    val context = LocalContext.current
    val preferences = remember(context) { videoImagePreferences(context) }
    // Re-read on every bar or panel: a restored settings backup takes effect without restart.
    val state = remember(preferences) {
        osdHiddenState.value = preferences.osdHiddenButtons
        osdHiddenState
    }
    return state.value.orEmpty()
}

/** Stored entry that flips the default: hides a normal button, shows an opt-in one ("+" prefix). */
private fun osdKey(player: OsdPlayer, button: OsdButton) =
    (if (button.optIn) "+" else "") + "${player.name}/${button.name}"

fun osdButtonVisible(button: OsdButton, player: OsdPlayer, hidden: Set<String>): Boolean =
    if (button.sharedAcrossPlayers) sharedOsdButtonVisible(button, hidden)
    else (osdKey(player, button) in hidden) == button.optIn

/**
 * Details is one switch for every player: switched on in one player's OSD buttons, it shows in
 * every OSD that has a details dialog (Medien, YouTube, Live-TV, Radio, Telegram). Older
 * per-player entries still count, so a button switched on anywhere stays on.
 */
internal val OsdButton.sharedAcrossPlayers: Boolean get() = this == OsdButton.DETAILS || this == OsdButton.PERFORMANCE

private fun sharedOsdButtonVisible(button: OsdButton, hidden: Set<String>): Boolean {
    val players = OsdPlayer.entries.filter { button in it.buttons }
    return if (button.optIn) players.any { osdKey(it, button) in hidden }
    else players.none { osdKey(it, button) in hidden }
}

/** Stored entries after switching [button] for [player]; a shared button switches for all players. */
internal fun osdHiddenAfterToggle(hidden: Set<String>, player: OsdPlayer, button: OsdButton, visible: Boolean): Set<String> {
    val stored = visible == button.optIn
    val keys = if (button.sharedAcrossPlayers) OsdPlayer.entries.filter { button in it.buttons }.map { osdKey(it, button) }
    else listOf(osdKey(player, button))
    return if (stored) hidden + keys else hidden - keys.toSet()
}

@Composable
fun osdButtonVisible(button: OsdButton, player: OsdPlayer? = LocalOsdPlayer.current): Boolean =
    player == null && !button.optIn || player != null && osdButtonVisible(button, player, osdHiddenButtons())

fun setOsdButtonVisible(preferences: AppPreferences, player: OsdPlayer, button: OsdButton, visible: Boolean) {
    val hidden = osdHiddenAfterToggle(osdHiddenState.value ?: preferences.osdHiddenButtons, player, button, visible)
    osdHiddenState.value = hidden
    preferences.osdHiddenButtons = hidden
}

@Composable
fun playerTechBadgesVisible(): Boolean {
    val context = LocalContext.current
    val preferences = remember(context) { videoImagePreferences(context) }
    val state = remember(preferences) {
        if (techBadgesVisibleState.value == null) {
            techBadgesVisibleState.value = preferences.playerTechBadgesVisible
        }
        techBadgesVisibleState
    }
    return state.value != false
}

fun setPlayerTechBadgesVisible(preferences: AppPreferences, visible: Boolean) {
    techBadgesVisibleState.value = visible
    preferences.playerTechBadgesVisible = visible
}

private val BadgeRowFade = 24.dp

/**
 * Which edges of the badge line fade out: only an edge where badges are actually cut off.
 * [scrollPx]/[maxScrollPx] describe a scrollable line; a marquee ([marquee]) moves its content
 * past both edges, so both fade while it overflows.
 */
internal fun playerBadgeRowFades(overflowing: Boolean, marquee: Boolean, scrollPx: Int, maxScrollPx: Int): Pair<Boolean, Boolean> = when {
    !overflowing -> false to false
    marquee -> true to true
    else -> (scrollPx > 0) to (scrollPx < maxScrollPx)
}

private fun Modifier.badgeEdgeFade(start: Boolean, end: Boolean, width: Dp): Modifier =
    if (!start && !end) this else this
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            val fade = width.toPx().coerceAtMost(size.width / 2f)
            if (start) drawRect(
                Brush.horizontalGradient(listOf(Color.Transparent, Color.Black), startX = 0f, endX = fade),
                blendMode = BlendMode.DstIn,
            )
            if (end) drawRect(
                Brush.horizontalGradient(listOf(Color.Black, Color.Transparent), startX = size.width - fade, endX = size.width),
                blendMode = BlendMode.DstIn,
            )
        }

@Composable
fun PlayerTechBadgeRow(
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    if (!playerTechBadgesVisible()) return
    if (LocalHandheldUi.current) HandheldBadgeRow(modifier, content) else TvBadgeRow(modifier, content)
}

/**
 * TV: the badges are not focusable (D-pad stays on seek bar and controls), so a line that is
 * wider than the OSD runs as a slow marquee. basicMarquee only moves when the content overflows.
 */
@Composable
private fun TvBadgeRow(modifier: Modifier, content: @Composable RowScope.() -> Unit) {
    var visibleWidth by remember { mutableIntStateOf(0) }
    var contentWidth by remember { mutableIntStateOf(0) }
    val overflowing = visibleWidth > 0 && contentWidth > visibleWidth
    val (fadeStart, fadeEnd) = playerBadgeRowFades(overflowing, marquee = true, scrollPx = 0, maxScrollPx = 0)
    Row(
        modifier = modifier
            .onSizeChanged { visibleWidth = it.width }
            .badgeEdgeFade(fadeStart, fadeEnd, BadgeRowFade)
            .basicMarquee(
                iterations = Int.MAX_VALUE,
                initialDelayMillis = 1_500,
                repeatDelayMillis = 2_000,
                spacing = MarqueeSpacing(48.dp),
                velocity = 30.dp,
            )
            // After the marquee: the content measured at its full, unclipped width.
            .onSizeChanged { contentWidth = it.width },
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

/** Phone: swipe the line; once per player it scrolls to the end and back as a hint. */
@Composable
private fun HandheldBadgeRow(modifier: Modifier, content: @Composable RowScope.() -> Unit) {
    val scroll = rememberScrollState()
    val dragging by scroll.interactionSource.collectIsDraggedAsState()
    val overflowing = scroll.maxValue > 0
    var hinted by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(overflowing, dragging) {
        if (!overflowing || hinted) return@LaunchedEffect
        // The one-time discovery animation must never fight a person's touch swipe.
        if (dragging) {
            hinted = true
            return@LaunchedEffect
        }
        delay(1_200)
        if (scroll.value != 0 || dragging) {
            hinted = true
            return@LaunchedEffect
        }
        hinted = true
        val millis = (scroll.maxValue * 4).coerceIn(600, 3_000)
        scroll.animateScrollTo(scroll.maxValue, tween(millis))
        delay(900)
        scroll.animateScrollTo(0, tween(millis))
    }
    val (fadeStart, fadeEnd) = playerBadgeRowFades(overflowing, marquee = false, scroll.value, scroll.maxValue)
    Row(
        modifier = modifier
            // A finite viewport is essential: otherwise the row measures to its entire
            // badge content and a touch drag has no scrollable overflow.
            .fillMaxWidth()
            .badgeEdgeFade(fadeStart, fadeEnd, BadgeRowFade)
            .horizontalScroll(scroll),
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}
