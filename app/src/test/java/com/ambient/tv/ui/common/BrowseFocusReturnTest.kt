package com.ambient.tv.ui.common

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import com.ambient.tv.ui.common.TvLazyVerticalGrid as LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import com.ambient.tv.ui.mobile.LocalHandheldUi
import com.ambient.tv.ui.navigation.Destinations
import com.ambient.tv.ui.navigation.SidebarActions
import com.ambient.tv.ui.navigation.SidebarContent
import com.ambient.tv.ui.navigation.SidebarContentEntry
import com.ambient.tv.ui.navigation.SidebarUiState
import com.ambient.tv.ui.theme.AmbientTvTheme
import com.ambient.tv.util.createAndroidComposeRule
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The real Sidebar entry protocol must reach a leaf through page/chip/grid focus groups. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w960dp-h720dp-land-mdpi")
class BrowseFocusReturnTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private class Fixture(
        val refreshNeighbours: Boolean = false,
        val startup: Boolean = false,
    ) {
        val startupGate = BrowseStartupFocusGate()
        var destination by mutableStateOf(Destinations.HOME)
        var itemIds by mutableStateOf((0 until 90).map { "item-$it" })
        var focusSnapshot by mutableStateOf<List<String>?>(null)
        val activations = mutableListOf<String>()
        var contentReady by mutableStateOf(true)
        var hold by mutableStateOf(false)
        var playbackReturn by mutableStateOf<Pair<Long, BrowseFocusKey>?>(null)
        var playbackController: BrowsePlaybackReturn? = null
        val sidebar = FocusRequester()
        val firstChip = FocusRequester()
        val owners = mutableMapOf<String, BrowseFocusReturnState>()
        val grids = mutableMapOf<String, LazyGridState>()
        var sidebarOwnsFocus = false
        var contentFocusPermit = false
        val entryResults = mutableListOf<Boolean?>()

        fun tileTag(id: String) = "$destination:tile:$id"
        fun chipTag(id: String) = "$destination:chip:$id"
        val grid: LazyGridState get() = checkNotNull(grids[destination])
    }

    private val sidebarActions = object : SidebarActions {
        override fun prefetch(route: String) = Unit
        override fun refresh(delayMs: Long) = Unit
        override fun applySystemOrder(order: List<String>) = Unit
        override fun renameSystems(names: Map<String, String>, edited: Set<String>) = Unit
        override fun toggleDivider(id: String) = Unit
        override fun applyEntryOrder(systemId: String, order: List<String>) = Unit
        override fun toggleEntryDivider(systemId: String, id: String) = Unit
    }

    private var currentFixture: Fixture? = null

    @Before fun clearPendingPageReselect() {
        NavReselect.restoreTop.value = false
    }

    private fun mount(
        initialTarget: String = "item-0",
        enterContent: Boolean = true,
        hold: Boolean = false,
        refreshNeighbours: Boolean = false,
        startup: Boolean = false,
    ): Fixture {
        val fixture = Fixture(refreshNeighbours, startup).also { it.hold = hold }
        currentFixture = fixture
        rule.setContent {
            CompositionLocalProvider(
                LocalHandheldUi provides false,
                LocalPlaybackFocusRequest provides { request ->
                    fixture.contentFocusPermit = true
                    try { request() } finally { fixture.contentFocusPermit = false }
                },
            ) {
                AmbientTvTheme {
                    Row(Modifier.fillMaxSize()) {
                        SidebarContent(
                            sidebarState = SidebarUiState(
                                trailersEnabled = true,
                                trailersConfigured = true,
                                filesEnabled = true,
                            ),
                            viewModel = sidebarActions,
                            currentRoute = fixture.destination,
                            currentSectionKey = null,
                            onNavigate = { fixture.destination = it },
                            contentReady = fixture.contentReady,
                            requestContentFocus = request@{
                                if (!fixture.contentReady) {
                                    fixture.entryResults += false
                                    return@request false
                                }
                                fixture.contentFocusPermit = true
                                try {
                                    SidebarContentEntry.requestFocus().also { fixture.entryResults += it } == true
                                } finally {
                                    fixture.contentFocusPermit = false
                                }
                            },
                            onFocusOwnershipChanged = { fixture.sidebarOwnsFocus = it },
                            modifier = Modifier.focusRequester(fixture.sidebar),
                        )
                        // These nested groups match the page/provider/grid ownership boundaries.
                        Box(Modifier.weight(1f).fillMaxSize().focusProperties {
                            // The real activity blocks incidental entry while the Sidebar closes;
                            // only its explicit handoff may enter through the nested page groups.
                            onEnter = {
                                if (!fixture.contentReady || (fixture.sidebarOwnsFocus && !fixture.contentFocusPermit)) cancelFocusChange()
                            }
                        }.focusGroup()) {
                            key(fixture.destination) {
                                BrowseFocusReturnScope {
                                    BrowsePage(fixture, initialTarget)
                                }
                            }
                        }
                    }
                }
            }
        }
        rule.waitForIdle()
        rule.runOnIdle {
            if (enterContent) assertTrue(SidebarContentEntry.requestFocus() == true)
            else assertTrue(fixture.sidebar.requestFocus())
        }
        rule.waitForIdle()
        return fixture
    }

    @Composable
    private fun BrowsePage(fixture: Fixture, initialTarget: String) {
        val destination = fixture.destination
        val owner = checkNotNull(LocalBrowseFocusReturnState.current)
        val ids = fixture.itemIds
        val grid = rememberBrowseGridState(itemKeys = ids)
        val chain = rememberPageFocusChain()
        // Reordering the same content must not be mistaken for selecting a new filter/view.
        BrowseFocusContentIdentity("posters")
        BrowseFocusInitialTarget(when {
            fixture.hold -> null
            fixture.startup && fixture.startupGate.followsFirst() -> ids.firstOrNull()
            destination == Destinations.HOME -> initialTarget
            else -> ids.firstOrNull()
        })
        if (fixture.startup) BrowseStartupFollowFirst(
            fixture.startupGate,
            ids.firstOrNull()?.let { BrowseFocusKey(null, it, true) },
            explicitReturn = fixture.playbackReturn != null,
        )
        if (fixture.refreshNeighbours) BrowseFocusRefreshRecovery(listOf(null to (fixture.focusSnapshot ?: ids)))
        BrowseFocusHoldEntry(fixture.hold)
        val playback = rememberBrowsePlaybackReturn(fixture.playbackReturn?.first, fixture.playbackReturn?.second)
        SideEffect {
            fixture.owners[destination] = owner
            fixture.grids[destination] = grid
            fixture.playbackController = playback
        }
        Box(Modifier.fillMaxSize().then(playback.modifier).cancelBrowseRefreshRecoveryOnInput()
            .then(if (fixture.startup) Modifier.claimBrowseStartupFocusOnInput(fixture.startupGate) else Modifier)
            .focusRestorer().focusGroup()) {
            Column(
                Modifier.fillMaxSize().padding(24.dp).focusGroup(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                PageHeader(
                    focusChain = chain,
                    showClock = false,
                    title = { Text("Library") },
                    actions = {
                        TvChip("Sort", modifier = Modifier.testTag("$destination:sort"), onClick = {})
                    },
                )
                PageChipRow(chain, modifier = Modifier.fillMaxWidth()) {
                    itemsIndexed(listOf("All", "Unwatched"), key = { _, label -> label }) { index, label ->
                        TvChip(
                            text = label,
                            selected = index == 0,
                            modifier = Modifier.testTag("$destination:chip:$label")
                                .then(if (index == 0) Modifier.focusRequester(fixture.firstChip) else Modifier)
                                .then(if (index == 0) Modifier.focusRequester(chain.selectedChip) else Modifier),
                            onClick = {},
                        )
                    }
                }
                Box(Modifier.weight(1f).focusGroup()) {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(3),
                        state = grid,
                        modifier = Modifier.fillMaxSize().pageContentUp(chain).focusGroup(),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(ids, key = { it }) { id ->
                            // Exercise the production target modifier without a provider/Hilt fixture.
                            Box(
                                Modifier.fillMaxWidth().height(88.dp)
                                    .testTag("$destination:tile:$id")
                                    .browseFocusTarget(id)
                                    .onKeyEvent { event ->
                                        if (event.key == Key.Enter && event.type == KeyEventType.KeyUp) {
                                            fixture.activations += id
                                            true
                                        } else false
                                    }
                                    .focusable(),
                            ) { Text(id) }
                        }
                    }
                }
            }
        }
    }

    private fun press(key: Key) {
        rule.onRoot().performKeyInput { pressKey(key) }
        rule.waitForIdle()
    }

    private fun focusDiagnostics(): String =
        "Sidebar entry results: ${currentFixture?.entryResults}; focused nodes: " +
            rule.onAllNodes(isFocused(), useUnmergedTree = true).fetchSemanticsNodes()
                .joinToString { it.config.toString() }

    private fun focused(tag: String) {
        try {
            rule.onNodeWithTag(tag, useUnmergedTree = true).assertIsFocused()
        } catch (failure: AssertionError) {
            throw AssertionError("${failure.message}\n${focusDiagnostics()}", failure)
        }
    }

    private fun returnFromSidebar(fixture: Fixture) {
        val previousAttempts = fixture.entryResults.size
        press(Key.DirectionRight)
        // waitForIdle does not itself promise that the delayed Sidebar handoff has completed.
        // Wait for that production callback, including its asynchronous lazy-layout retries.
        try {
            rule.waitUntil(timeoutMillis = 2_000) {
                fixture.entryResults.drop(previousAttempts).any { it == true }
            }
        } catch (failure: Throwable) {
            throw AssertionError("Sidebar handoff did not complete. ${focusDiagnostics()}", failure)
        }
        rule.waitForIdle()
    }

    private fun enterSidebarFromThirdRow(fixture: Fixture) {
        focused(fixture.tileTag("item-0"))
        repeat(2) { press(Key.DirectionDown) }
        focused(fixture.tileTag("item-6"))
        press(Key.DirectionLeft)
        focused("sidebar:home")
    }

    @Test fun rightReturnsToTheExactTileAcrossNestedFocusGroups() {
        val fixture = mount()
        enterSidebarFromThirdRow(fixture)
        returnFromSidebar(fixture)
        focused(fixture.tileTag("item-6"))
    }

    @Test fun ordinaryGridNavigationKeepsItsDestinationAfterTheRecoveryFrame() {
        val fixture = mount()
        press(Key.DirectionRight)
        focused(fixture.tileTag("item-1"))
        press(Key.DirectionDown)
        focused(fixture.tileTag("item-4"))
        press(Key.DirectionRight)
        focused(fixture.tileTag("item-5"))
        press(Key.DirectionLeft)
        focused(fixture.tileTag("item-4"))
        press(Key.DirectionDown)
        rule.mainClock.advanceTimeBy(250)
        rule.waitForIdle()
        focused(fixture.tileTag("item-7"))
    }

    @Test fun aChipOriginStaysAChipEvenAfterContentHadFocus() {
        val fixture = mount()
        press(Key.DirectionDown)
        focused(fixture.tileTag("item-3"))
        press(Key.DirectionUp)
        focused(fixture.tileTag("item-0"))
        press(Key.DirectionUp)
        focused(fixture.chipTag("All"))
        press(Key.DirectionLeft)
        focused("sidebar:home")
        returnFromSidebar(fixture)
        focused(fixture.chipTag("All"))
    }

    @Test fun reorderingKeepsTheStableIdAndRestoresItsOffscreenLazyPosition() {
        val fixture = mount()
        enterSidebarFromThirdRow(fixture)
        rule.runOnIdle {
            fixture.itemIds = fixture.itemIds.filterNot { it == "item-6" } + "item-6"
        }
        rule.waitForIdle()
        rule.runOnIdle {
            assertFalse(fixture.grid.layoutInfo.visibleItemsInfo.any { it.key == "item-6" })
            assertTrue(fixture.sidebarOwnsFocus)
        }
        returnFromSidebar(fixture)
        focused(fixture.tileTag("item-6"))
        rule.onNodeWithTag(fixture.tileTag("item-6"), useUnmergedTree = true).assertIsDisplayed()
    }

    @Test fun removingThePinnedIdReturnsToTheCurrentFirstContentItem() {
        val fixture = mount()
        enterSidebarFromThirdRow(fixture)
        rule.runOnIdle { fixture.itemIds = fixture.itemIds.filterNot { it == "item-6" } }
        rule.waitForIdle()
        returnFromSidebar(fixture)
        focused(fixture.tileTag("item-0"))
        rule.onNodeWithTag(fixture.tileTag("item-6"), useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun replacingThePageCancelsItsPendingLazyReturnWithoutTakingFocus() {
        val fixture = mount(initialTarget = "item-84", enterContent = false)
        focused("sidebar:home")
        val oldOwner = checkNotNull(fixture.owners[Destinations.HOME])
        rule.runOnIdle {
            // This item has never been composed. Preparing it must not transfer focus by itself.
            assertNull(oldOwner.requestFocus())
            fixture.destination = Destinations.SEARCH
        }
        rule.waitForIdle()
        rule.runOnIdle {
            assertTrue(fixture.sidebarOwnsFocus)
            assertFalse(oldOwner.requestFocus() == true)
        }
        returnFromSidebar(fixture)
        focused(fixture.tileTag("item-0"))
        rule.mainClock.advanceTimeBy(250)
        rule.waitForIdle()
        focused(fixture.tileTag("item-0"))
    }

    @Test fun aHeldEntryWaitsForTheItemToReturnToInsteadOfTakingTheFirstTile() {
        // Back from a player that went on to a post the page has not loaded yet.
        val fixture = mount(initialTarget = "item-later", enterContent = false, hold = true)
        focused("sidebar:home")
        rule.runOnIdle { assertNull(SidebarContentEntry.requestFocus()) }
        rule.runOnIdle {
            fixture.itemIds = fixture.itemIds + "item-later"
            fixture.hold = false
        }
        returnFromSidebar(fixture)
        focused(fixture.tileTag("item-later"))
        rule.onNodeWithTag(fixture.tileTag("item-later"), useUnmergedTree = true).assertIsDisplayed()
    }

    @Test fun stuckEntryRecoversToTheRememberedOrTopVisibleTile() {
        // Home's network icon: Down must always reach the rows, even when a prepared entry
        // never becomes focusable. Recovery takes the remembered tile if it is on screen…
        val fixture = mount()
        focused(fixture.tileTag("item-0"))
        val owner = checkNotNull(fixture.owners[Destinations.HOME])
        rule.onNodeWithTag("${Destinations.HOME}:sort", useUnmergedTree = true).requestFocus()
        rule.runOnIdle { assertTrue(owner.recoverContentEntry()) }
        rule.waitForIdle()
        focused(fixture.tileTag("item-0"))
        // …otherwise the top-most visible tile.
        rule.onNodeWithTag("${Destinations.HOME}:sort", useUnmergedTree = true).requestFocus()
        rule.runOnIdle { fixture.itemIds = fixture.itemIds - "item-0" }
        rule.waitForIdle()
        rule.runOnIdle { assertTrue(owner.recoverContentEntry()) }
        rule.waitForIdle()
        focused(fixture.tileTag("item-1"))
    }

    @Test fun coldEntryFocusesTheFirstTileDespiteEarlierHeaderAndChipTargets() {
        val fixture = mount()
        focused(fixture.tileTag("item-0"))
        rule.runOnIdle { assertFalse(fixture.sidebarOwnsFocus) }
    }

    @Test fun startupIgnoresPersistedPositionAndFollowsNewFirstItemFromLiveData() {
        val fixture = mount(initialTarget = "item-44", startup = true)
        awaitFocus(fixture.tileTag("item-0"))
        rule.runOnIdle { assertTrue(fixture.startupGate.followsFirst()) }
        rule.runOnIdle { fixture.itemIds = listOf("fresh-first") + fixture.itemIds }
        awaitFocus(fixture.tileTag("fresh-first"))
        rule.runOnIdle { assertTrue(fixture.startupGate.followsFirst()) }
    }

    @Test fun startupStopsFollowingNewFirstItemAfterActualDpadNavigation() {
        val fixture = mount(startup = true)
        awaitFocus(fixture.tileTag("item-0"))
        press(Key.DirectionRight)
        awaitFocus(fixture.tileTag("item-1"))
        rule.runOnIdle {
            assertFalse(fixture.startupGate.followsFirst())
            fixture.itemIds = listOf("new-a", "new-b") + fixture.itemIds
        }
        rule.waitForIdle()
        focused(fixture.tileTag("item-1"))
    }

    @Test fun startupDoesNotReplaceAnExplicitPlaybackReturn() {
        val fixture = mount(startup = true)
        rule.runOnIdle {
            fixture.playbackReturn = 45L to BrowseFocusKey(null, "item-6", true)
        }
        awaitFocus(fixture.tileTag("item-6"))
        rule.runOnIdle { fixture.itemIds = listOf("new-first") + fixture.itemIds }
        rule.waitForIdle()
        focused(fixture.tileTag("item-6"))
    }

    @Test fun leftCancelsAPendingHandoffAndLaterReadinessCannotTakeFocus() {
        val fixture = mount()
        enterSidebarFromThirdRow(fixture)
        rule.runOnIdle { fixture.contentReady = false }
        press(Key.DirectionRight)
        rule.waitUntil(timeoutMillis = 2_000) { fixture.entryResults.isNotEmpty() }
        focused("sidebar:pill")
        rule.runOnIdle {
            assertTrue(fixture.sidebarOwnsFocus)
            assertTrue(fixture.entryResults.all { it == false })
        }
        press(Key.DirectionLeft)
        focused("sidebar:home")
        val attemptsAfterCancel = fixture.entryResults.size
        rule.runOnIdle { fixture.contentReady = true }
        rule.mainClock.advanceTimeBy(500)
        rule.waitForIdle()
        focused("sidebar:home")
        rule.runOnIdle {
            assertTrue(fixture.sidebarOwnsFocus)
            assertEquals(attemptsAfterCancel, fixture.entryResults.size)
        }
        // A later, explicit Right is still allowed to return to the original tile.
        returnFromSidebar(fixture)
        focused(fixture.tileTag("item-6"))
    }
    @Test fun refreshRemovingFocusedTileMovesFocusToFirstRemainingCard() {
        val fixture = mount()
        press(Key.DirectionDown)
        focused(fixture.tileTag("item-3"))
        rule.runOnIdle { fixture.itemIds = fixture.itemIds.filterNot { it == "item-3" } }
        rule.waitForIdle()
        // The missing-tile fallback crosses a lazy layout frame; wait for its actual focus.
        rule.waitUntil(timeoutMillis = 2_000) {
            runCatching {
                rule.onNodeWithTag(fixture.tileTag("item-0"), useUnmergedTree = true).assertIsFocused()
            }.isSuccess
        }
        focused(fixture.tileTag("item-0"))
    }

    @Test fun refreshDoesNotStealFocusFromASelectedCategoryChip() {
        val fixture = mount()
        press(Key.DirectionUp)
        focused(fixture.chipTag("All"))
        rule.runOnIdle { fixture.itemIds = fixture.itemIds.filterNot { it == "item-0" } }
        rule.waitForIdle()
        focused(fixture.chipTag("All"))
    }

    private fun awaitFocus(tag: String) {
        rule.waitUntil(timeoutMillis = 2_000) {
            runCatching { rule.onNodeWithTag(tag, useUnmergedTree = true).assertIsFocused() }.isSuccess
        }
        focused(tag)
    }

    @Test fun optedInRefreshKeepsFocusedIdentityAcrossLeadingInsertions() {
        val fixture = mount(initialTarget = "item-3", refreshNeighbours = true)
        rule.runOnIdle { fixture.itemIds = listOf("new-0", "new-1") + fixture.itemIds }
        rule.waitForIdle()
        focused(fixture.tileTag("item-3"))
    }

    @Test fun optedInRefreshChoosesOldImmediateNext() {
        val fixture = mount(initialTarget = "item-3", refreshNeighbours = true)
        rule.runOnIdle { fixture.itemIds = fixture.itemIds.filterNot { it == "item-3" } }
        awaitFocus(fixture.tileTag("item-4"))
    }

    @Test fun optedInRefreshChoosesOldImmediatePreviousWhenNextIsGone() {
        val fixture = mount(initialTarget = "item-3", refreshNeighbours = true)
        rule.runOnIdle { fixture.itemIds = fixture.itemIds.filterNot { it in setOf("item-3", "item-4") } }
        awaitFocus(fixture.tileTag("item-2"))
    }

    @Test fun optedInRefreshResetsToZeroWhenBothImmediateNeighboursAreGone() {
        val fixture = mount(initialTarget = "item-3", refreshNeighbours = true)
        rule.runOnIdle { fixture.itemIds = fixture.itemIds.filterNot { it in setOf("item-2", "item-3", "item-4") } }
        awaitFocus(fixture.tileTag("item-0"))
    }

    @Test fun optedInRefreshKeepsTheChipAndUsesNeighbourOnlyOnContentReentry() {
        val fixture = mount(refreshNeighbours = true)
        press(Key.DirectionUp)
        focused(fixture.chipTag("All"))
        rule.runOnIdle { fixture.itemIds = fixture.itemIds.filterNot { it == "item-0" } }
        rule.waitForIdle()
        focused(fixture.chipTag("All"))
        press(Key.DirectionDown)
        awaitFocus(fixture.tileTag("item-1"))
    }

    @Test fun optedInSidebarReturnUsesTheOldImmediateNeighbour() {
        val fixture = mount(refreshNeighbours = true)
        enterSidebarFromThirdRow(fixture)
        rule.runOnIdle { fixture.itemIds = fixture.itemIds.filterNot { it == "item-6" } }
        rule.waitForIdle()
        returnFromSidebar(fixture)
        awaitFocus(fixture.tileTag("item-7"))
    }

    @Test fun realNavigationCancelsRefreshRecoveryWaitingForLayout() {
        val fixture = mount(initialTarget = "item-3", refreshNeighbours = true)
        rule.mainClock.autoAdvance = false
        try {
            rule.runOnIdle { fixture.itemIds = fixture.itemIds.filterNot { it == "item-3" } }
            rule.mainClock.advanceTimeByFrame()
            // The removed tile may temporarily hand focus to a header while the new lazy
            // tree is measured. A real Right press there owns the resulting selection.
            rule.runOnIdle { assertTrue(fixture.firstChip.requestFocus()) }
            rule.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
            rule.mainClock.advanceTimeBy(300)
            rule.waitForIdle()
            focused(fixture.chipTag("Unwatched"))
        } finally {
            rule.mainClock.autoAdvance = true
        }
    }

    @Test fun explicitPlaybackReturnOverridesRememberedHeaderBeforeSidebarEntry() {
        val fixture = mount()
        press(Key.DirectionUp)
        focused(fixture.chipTag("All"))
        rule.runOnIdle {
            val owner = fixture.owners.getValue(fixture.destination)
            owner.preparePlaybackReturn(1L, BrowseFocusKey(null, "item-3", true))
            assertTrue(SidebarContentEntry.requestFocus() == true)
        }
        focused(fixture.tileTag("item-3"))
    }

    @Test fun playbackReturnRequestsExactTileThroughTheShellPermit() {
        val fixture = mount(enterContent = false)
        rule.runOnIdle {
            fixture.playbackReturn = 1L to BrowseFocusKey(null, "item-6", true)
        }
        awaitFocus(fixture.tileTag("item-6"))
        rule.runOnIdle {
            assertFalse(checkNotNull(fixture.playbackController).pending)
            assertFalse(fixture.contentFocusPermit)
        }
    }

    @Test fun actualFocusedContentIsNullWhileHeaderOwnsFocus() {
        val fixture = mount(initialTarget = "item-3")
        rule.runOnIdle {
            assertEquals(BrowseFocusKey(null, "item-3", true), fixture.owners.getValue(fixture.destination).focusedContentKey)
            fixture.firstChip.requestFocus()
        }
        focused(fixture.chipTag("All"))
        rule.runOnIdle { assertNull(fixture.owners.getValue(fixture.destination).focusedContentKey) }
    }

    @Test fun completedPlaybackRevisionDoesNotRearmWhenItsResolvedTargetChanges() {
        val fixture = mount()
        rule.runOnIdle { fixture.playbackReturn = 1L to BrowseFocusKey(null, "item-3", true) }
        awaitFocus(fixture.tileTag("item-3"))
        rule.runOnIdle { fixture.firstChip.requestFocus() }
        focused(fixture.chipTag("All"))
        rule.runOnIdle { fixture.playbackReturn = 1L to BrowseFocusKey(null, "item-6", true) }
        rule.waitForIdle()
        focused(fixture.chipTag("All"))
        rule.runOnIdle { assertFalse(checkNotNull(fixture.playbackController).pending) }
    }

    @Test fun exitingFocusedNodeRecoversBeforeDisposalAndCannotActivateItsRemovedItem() {
        val fixture = mount(initialTarget = "item-3", refreshNeighbours = true)
        rule.mainClock.autoAdvance = false
        try {
            rule.runOnIdle {
                // Match animateItem's exit interval: the new displayed order has removed the
                // item, while its old focused node and collection registration still exist.
                val displayed = fixture.itemIds.filterNot { it == "item-3" }
                fixture.focusSnapshot = displayed
                // Publish the data transaction while the frame clock is paused. Advancing one
                // test frame is not a barrier for the recomposition's SideEffect; otherwise
                // Confirm can arrive while the owner still correctly considers item-3 valid.
                fixture.owners.getValue(fixture.destination).refreshContent(
                    fixture, BrowseRefreshFocusSnapshot(listOf(null to displayed)),
                )
            }
            focused(fixture.tileTag("item-3"))
            rule.onRoot().performKeyInput { pressKey(Key.Enter) }
            rule.runOnIdle { assertTrue(fixture.activations.isEmpty()) }
            rule.mainClock.autoAdvance = true
            awaitFocus(fixture.tileTag("item-4"))
            rule.onNodeWithTag(fixture.tileTag("item-3"), useUnmergedTree = true).assertExists()
            rule.runOnIdle { assertTrue(fixture.activations.isEmpty()) }
        } finally {
            rule.mainClock.autoAdvance = true
        }
        // Confirm remains a normal activation once the selected item belongs to the snapshot.
        press(Key.Enter)
        rule.runOnIdle { assertEquals(listOf("item-4"), fixture.activations) }
    }

}
