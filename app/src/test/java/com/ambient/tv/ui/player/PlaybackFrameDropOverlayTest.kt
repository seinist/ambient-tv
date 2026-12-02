@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.player

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.isDisplayed
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import com.ambient.tv.R
import com.ambient.tv.ui.common.LocalPlayerPanelNavigation
import com.ambient.tv.ui.common.PlayerPanelNavigation
import com.ambient.tv.ui.common.UnifiedPlayerPanel
import com.ambient.tv.ui.common.UnifiedPlayerSidePanel
import com.ambient.tv.ui.mobile.LocalHandheldUi
import java.lang.reflect.Proxy
import com.ambient.tv.util.createAndroidComposeRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PlaybackSeekStopTest.PreferencesApplication::class, qualifiers = "w960dp-h1200dp-port-mdpi")
class PlaybackFrameDropOverlayTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val navigation = PlayerPanelNavigation()
    private var panel by navigation
    private lateinit var session: AudioSession
    private var counterReads = 0
    private val metadata = PlaybackMetadata("frame-drops", "Frame-drop test", source = "audit", mediaId = "frame-drops")
    private val overlayText get() = rule.activity.getString(R.string.player_frame_drop_measured_fps, "—", "—")
    private val toggleTitle get() = rule.activity.getString(R.string.statistics_activation_title)
    private val dropTitle get() = rule.activity.getString(R.string.player_frame_drop_overlay)

    /** No decoder samples: a visible overlay must say unavailable instead of displaying zero. */
    private val analytics = linkedSetOf<AnalyticsListener>()

    private fun playerFixture(): ExoPlayer = Proxy.newProxyInstance(
        ExoPlayer::class.java.classLoader, arrayOf(ExoPlayer::class.java),
    ) { proxy, method, args ->
        when (method.name) {
            "hashCode" -> System.identityHashCode(proxy)
            "equals" -> proxy === args?.get(0)
            "toString" -> "Frame-drop overlay fixture"
            "addAnalyticsListener" -> { check(analytics.add(args!![0] as AnalyticsListener)); null }
            "removeAnalyticsListener" -> { check(analytics.remove(args!![0] as AnalyticsListener)); null }
            "getVideoDecoderCounters" -> { counterReads++; null }
            "getVideoFormat", "getAudioFormat", "getPlayerError", "getCurrentMediaItem" -> null
            "getCurrentTracks" -> Tracks.EMPTY
            "getCurrentTimeline" -> Timeline.EMPTY
            "getCurrentPosition" -> 1_000L
            "getDuration" -> 600_000L
            "getPlaybackState" -> Player.STATE_READY
            "isPlaying", "getPlayWhenReady" -> true
            "isCurrentMediaItemLive" -> false
            "getPlaybackParameters" -> PlaybackParameters.DEFAULT
            "getMediaItemCount" -> 0
            "getApplicationLooper" -> android.os.Looper.getMainLooper()
            "getTrackSelectionParameters" -> TrackSelectionParameters.DEFAULT
            "setVideoFrameMetadataListener", "clearVideoFrameMetadataListener",
            "addListener", "removeListener", "setTrackSelectionParameters", "clearVideoSurface",
            "clearMediaItems", "setPlayWhenReady", "release" -> null
            else -> error("Unexpected player call: ${method.name}")
        }
    } as ExoPlayer

    private fun mount() {
        rule.mainClock.autoAdvance = false
        rule.runOnUiThread {
            navigation.open(UnifiedPlayerPanel.OSD_INFO)
            session = AudioSession(videoImagePreferences(rule.activity), "media3", false)
            val player = playerFixture()
            Media3AudioProcessing.attach(player, session, rule.activity)
            BackgroundPlaybackSession.acquire(rule.activity, metadata, "media3", Any()) {
                Media3PlaybackHandle(player)
            }
        }
        rule.setContent {
            CompositionLocalProvider(LocalHandheldUi provides true, LocalPlayerPanelNavigation provides navigation) {
                // Keep one real panel host; the nested destination uses the production navigation stack.
                PlayerPanelVisibility(panel) { displayed ->
                    val level = if (panel != UnifiedPlayerPanel.NONE) panel else displayed
                    if (level == UnifiedPlayerPanel.OSD_INFO) UnifiedPlayerSidePanel(
                        title = stringResource(R.string.player_osd_info),
                        onBack = { panel = UnifiedPlayerPanel.NONE },
                    ) {
                        PlayerOsdInfoPanelControls(session, hasVideo = true, onOpenButtons = {},
                            onOpenStatistics = { navigation.openStatistics(StatisticsPanelDestination()) })
                    } else if (level == UnifiedPlayerPanel.PERFORMANCE) {
                        val page = navigation.externalPage as? StatisticsPanelDestination
                        if (page != null) androidx.compose.runtime.key(page) {
                            UnifiedPlayerSidePanel(title = statisticsPanelTitle(page), onBack = { navigation.backStatistics(page) }) {
                                StatisticsPanelControls(videoImagePreferences(rule.activity), page, session, hasVideo = true,
                                    onOpen = navigation::openStatistics)
                            }
                        }
                    }
                }
            }
        }
        settle()
    }

    private fun settle() {
        rule.waitForIdle()
        rule.mainClock.advanceTimeByFrame()
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(300)
        rule.waitForIdle()
    }

    private fun clickPanelRow(title: String) {
        settle()
        // The live overlay can expose the same caption as the settings row.
        val row = rule.onNode(hasText(title) and hasClickAction())
        if (!row.isDisplayed()) {
            // Keep the frame clock manual even while the live overlay is sampling.
            // performScrollTo can retry without a bound when focus restoration or a
            // popup layout changes the viewport during a scroll.
            // Fully clipped rows may be omitted from the semantics tree. Select
            // the fixture's single vertical scroll body independently of its children.
            val viewport = rule.onNode(
                hasScrollAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange),
                useUnmergedTree = true,
            )
            fun scrollBy(pixels: Float) {
                viewport.performSemanticsAction(SemanticsActions.ScrollBy) { action ->
                    val _ = action(0f, pixels)
                }
                settle()
            }
            val range = viewport.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
            val initial = range.value()
            if (initial > 0f) scrollBy(-initial)
            repeat(24) {
                if (row.isDisplayed()) {
                    row.performClick()
                    return
                }
                val height = viewport.fetchSemanticsNode().boundsInRoot.height
                check(height > 0f) { "Panel has no scroll viewport: $title" }
                scrollBy(height * 0.75f)
            }
        }
        row.assertIsDisplayed().performClick()
    }

    private fun openDropCard() {
        clickPanelRow(rule.activity.getString(R.string.statistics_overlays_title))
        settle()
        clickPanelRow(dropTitle)
        settle()
    }

    private fun openDropGraphs() {
        clickPanelRow(rule.activity.getString(R.string.statistics_graphs_title))
        settle()
    }

    private fun backFromGraphs() {
        rule.runOnIdle { navigation.back(UnifiedPlayerPanel.PERFORMANCE) }
        settle()
    }

    @After fun cleanup() {
        rule.runOnUiThread {
            BackgroundPlaybackSession.stop()
            BackgroundPlaybackSession.takeCompleted()
            assertTrue("HDR analytics listener must be removed on stop", analytics.isEmpty())
        }
    }

    @Test fun informationToggleKeepsOneOverlayAfterClosingPanelsAndRetainsAutomaticMode() {
        mount()
        openDropCard()
        rule.onNode(hasText(toggleTitle) and hasText(rule.activity.getString(R.string.player_frame_drop_overlay_auto))).assertExists()
        rule.onNodeWithText(overlayText).assertDoesNotExist()
        clickPanelRow(toggleTitle)
        settle()
        rule.runOnIdle { assertTrue(session.showFrameDropOverlay) }
        rule.onNode(hasText(toggleTitle) and hasText(rule.activity.getString(R.string.player_frame_drop_overlay_always))).assertExists()
        rule.onNodeWithText(overlayText).assertExists()

        rule.runOnIdle { panel = UnifiedPlayerPanel.NONE }
        settle()
        rule.onNodeWithText(overlayText).assertExists()

        rule.runOnIdle { panel = UnifiedPlayerPanel.VIDEO }
        settle()
        rule.onAllNodesWithText(overlayText).assertCountEquals(1)
        rule.runOnIdle { session.showFrameDropOverlay = false }
        settle()
        rule.onNodeWithText(overlayText).assertExists()
        rule.runOnIdle { panel = UnifiedPlayerPanel.NONE }
        settle()
        rule.onNodeWithText(overlayText).assertDoesNotExist()

        rule.runOnIdle { panel = UnifiedPlayerPanel.RENDERER }
        settle()
        rule.onNodeWithText(overlayText).assertExists()
    }

    @Test fun audioOnlyAndStopHideTheOverlayEvenWhenAlwaysShowIsSelected() {
        mount()
        openDropCard()
        clickPanelRow(toggleTitle)
        settle()
        rule.onNodeWithText(overlayText).assertExists()
        rule.runOnIdle { session.updateAudioOnly(true) }
        settle()
        rule.onNodeWithText(toggleTitle).assertDoesNotExist()
        rule.onNodeWithText(overlayText).assertDoesNotExist()
        rule.runOnIdle { assertFalse(session.showFrameDropOverlay) }

        rule.runOnIdle {
            session.updateAudioOnly(false)
            // Audio-only intentionally clears video-only overlay preferences; re-enable for video.
            session.showFrameDropOverlay = true
            panel = UnifiedPlayerPanel.NONE
        }
        settle()
        rule.onNodeWithText(overlayText).assertExists()
        rule.runOnIdle { BackgroundPlaybackSession.updateMetadata(metadata.copy(hasVideo = false)) }
        settle()
        rule.onNodeWithText(overlayText).assertDoesNotExist()
        rule.runOnIdle { BackgroundPlaybackSession.updateMetadata(metadata) }
        settle()
        rule.onNodeWithText(overlayText).assertExists()

        rule.runOnIdle { BackgroundPlaybackSession.stop() }
        settle()
        rule.onNodeWithText(overlayText).assertDoesNotExist()
        rule.runOnIdle {
            assertTrue(session.showFrameDropOverlay)
            assertFalse(BackgroundPlaybackSession.snapshot.value.active)
        }
    }

    @Test fun unsupportedPlaybackCannotReuseThePreviousVideosOverlay() {
        mount()
        openDropCard()
        clickPanelRow(toggleTitle)
        settle()
        rule.onNodeWithText(overlayText).assertExists()
        rule.runOnIdle {
            panel = UnifiedPlayerPanel.RENDERER
            BackgroundPlaybackSession.acquire(rule.activity, metadata.copy(route = "other", mediaId = "other"),
                "unsupported", Any()) {
                object : PlaybackHandle {
                    override fun status() = PlaybackStatus(playing = true)
                    override fun play() = Unit
                    override fun pause() = Unit
                    override fun seekTo(positionMs: Long) = Unit
                    override fun release() = Unit
                }
            }
        }
        settle()
        rule.onNodeWithText(overlayText).assertDoesNotExist()
        rule.runOnIdle { assertTrue(session.showFrameDropOverlay) }
    }

    // This test checks sampling/visibility, not scrolling the navigation tree.
    // Use a tall handheld viewport and the same production navigation destinations.
    @Test
    @Config(qualifiers = "w800dp-h1200dp-port-mdpi")
    fun displayChoiceIsIndependentOfVisibilityAndUsesNoReaderAfterTheOverlayCloses() {
        val card = StatisticsPanelDestination(StatisticsPanelSection.CARD, StatisticsCardKind.DROPS)
        val graphs = card.child(StatisticsPanelSection.GRAPHS)
        fun enterCard() {
            rule.runOnIdle {
                navigation.openStatistics(StatisticsPanelDestination())
                navigation.openStatistics(card)
            }
            settle()
            rule.runOnIdle { assertEquals(card, navigation.externalPage) }
        }
        fun enterGraphs() {
            rule.runOnIdle { navigation.openStatistics(graphs) }
            settle()
            rule.runOnIdle { assertEquals(graphs, navigation.externalPage) }
        }
        fun clickVisibleControl(title: String) {
            // Invoke the actual accessible row action, not an arbitrary screen
            // coordinate during the drawer's entrance or a scrolling animation.
            rule.onNode(hasText(title) and hasClickAction()).assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.OnClick) { click ->
                    assertTrue("Click rejected for $title", click())
                }
            settle()
        }
        mount()
        enterCard()
        val presentationTitle = rule.activity.getString(R.string.player_frame_drop_presentation)
        val compact = rule.activity.getString(R.string.player_frame_drop_compact)
        val withHistory = rule.activity.getString(R.string.player_frame_drop_with_history)
        val graphTitle = rule.activity.getString(R.string.player_frame_drop_history_title, 60)
        rule.runOnIdle {
            assertFalse(session.showFrameDropHistory)
            assertFalse(session.showFrameDropOverlay)
        }
        val hiddenReads = counterReads
        enterGraphs()
        clickVisibleControl(presentationTitle)
        settle()
        rule.onNodeWithText(withHistory).assertIsDisplayed().performClick()
        settle()
        rule.runOnIdle {
            assertTrue(session.showFrameDropHistory)
            assertFalse(session.showFrameDropOverlay)
            assertEquals("Choosing the graph alone must not start a hidden sampler", hiddenReads, counterReads)
        }
        rule.onNodeWithText(graphTitle).assertDoesNotExist()

        backFromGraphs()
        clickVisibleControl(toggleTitle)
        settle()
        rule.onNodeWithText(graphTitle).assertExists()
        rule.onNodeWithText(overlayText).assertExists()
        rule.runOnIdle {
            assertTrue(counterReads > hiddenReads)
            panel = UnifiedPlayerPanel.NONE
        }
        settle()
        rule.onNodeWithText(graphTitle).assertExists()

        rule.runOnIdle { panel = UnifiedPlayerPanel.OSD_INFO }
        settle()
        enterCard()
        enterGraphs()
        clickVisibleControl(presentationTitle)
        settle()
        rule.onNodeWithText(compact).assertIsDisplayed().performClick()
        settle()
        rule.onNodeWithText(graphTitle).assertDoesNotExist()
        rule.onNodeWithText(overlayText).assertExists()
        rule.runOnIdle {
            assertTrue(session.showFrameDropOverlay)
            assertFalse(session.showFrameDropHistory)
        }

        backFromGraphs()
        clickVisibleControl(toggleTitle)
        rule.runOnIdle { panel = UnifiedPlayerPanel.NONE }
        settle()
        val closedReads = counterReads
        rule.mainClock.advanceTimeBy(3_000)
        rule.waitForIdle()
        rule.onNodeWithText(overlayText).assertDoesNotExist()
        rule.runOnIdle { assertEquals("Hidden overlay must stop polling the renderer", closedReads, counterReads) }
    }
}
