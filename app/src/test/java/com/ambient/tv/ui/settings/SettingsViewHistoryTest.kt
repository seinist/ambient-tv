package com.ambient.tv.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsViewHistoryTest {
    private val overview = SettingsViewEntry(SettingsArea.OVERVIEW)
    private val sources = SettingsViewEntry(SettingsArea.SYSTEMS)
    private val plex = SettingsViewEntry(SettingsArea.SYSTEMS, SettingsCategory.PLEX)
    private val wake = SettingsViewEntry(SettingsArea.NETWORK, SettingsCategory.WAKE)

    /** Walks [views] as the user opens them, like SettingsHub's recordView. */
    private fun walk(vararg views: SettingsViewEntry): List<SettingsViewEntry> {
        var history = emptyList<SettingsViewEntry>()
        views.toList().zipWithNext().forEach { (current, next) -> history = settingsHistoryPush(history, current, next) }
        return history
    }

    @Test fun backWalksTheOpenedViewsInReverse() {
        // Overview -> sources -> Plex -> (link) Wake: Back shows Plex, then sources, then the overview.
        assertEquals(listOf(overview, sources, plex), walk(overview, sources, plex, wake))
    }

    @Test fun siblingPagesAreStepsOfTheirOwn() {
        val image = SettingsViewEntry(SettingsArea.AV, SettingsCategory.IMAGE)
        val audio = SettingsViewEntry(SettingsArea.AV, SettingsCategory.AUDIO)
        val subtitles = SettingsViewEntry(SettingsArea.AV, SettingsCategory.SUBTITLES)
        assertEquals(listOf(image, audio), walk(image, audio, subtitles))
    }

    @Test fun reopeningAViewCutsThePathBackInsteadOfLooping() {
        // Sources -> Plex -> Wake -> sources again (menu): nothing before the sources is left.
        assertEquals(emptyList<SettingsViewEntry>(), walk(sources, plex, wake, sources))
        // Overview -> sources -> Plex -> Wake -> Plex: back to the path that led to Plex.
        assertEquals(listOf(overview, sources), walk(overview, sources, plex, wake, plex))
    }

    @Test fun showingTheSameViewAgainAddsNoStep() {
        assertEquals(listOf(overview), walk(overview, sources, sources))
        // A page reached from another area or origin is still the same page.
        assertEquals(listOf(sources), walk(sources, plex, plex.copy(area = SettingsArea.OVERVIEW)))
        // The search stays one view while its query changes.
        val search = SettingsViewEntry(SettingsArea.OVERVIEW, search = true, query = "hdr")
        assertEquals(listOf(overview), walk(overview, search, search.copy(query = "hdr10")))
    }

    @Test fun searchCatalogAndAreaIndexAreDistinctViews() {
        val search = SettingsViewEntry(SettingsArea.SYSTEMS, search = true, query = "plex")
        val catalog = SettingsViewEntry(SettingsArea.SYSTEMS, addingSystems = true)
        assertFalse(sources.sameView(search))
        assertFalse(sources.sameView(catalog))
        assertFalse(search.sameView(catalog))
        assertFalse(sources.sameView(overview))
        // Phone: the list of areas and an area's pages are different views.
        assertFalse(overview.sameView(overview.copy(areaOpen = false)))
        assertEquals(listOf(sources, search), walk(sources, search, plex))
        assertEquals(listOf(sources, catalog), walk(sources, catalog, plex))
    }

    @Test fun historyIsBoundedToTheNewestSteps() {
        val pages = SettingsCategory.entries.take(SETTINGS_HISTORY_LIMIT + 5).map { SettingsViewEntry(it.area, it) }
        val history = walk(*pages.toTypedArray())
        assertEquals(SETTINGS_HISTORY_LIMIT, history.size)
        assertEquals(pages[pages.size - 2], history.last())
    }

    @Test fun historySurvivesItsSavedForm() {
        val history = listOf(
            overview,
            SettingsViewEntry(SettingsArea.SYSTEMS, search = true, query = "Plex | Emby\u001f\u001e!"),
            SettingsViewEntry(SettingsArea.SYSTEMS, addingSystems = true),
            plex.copy(directEntry = true),
            overview.copy(areaOpen = false),
        )
        val decoded = decodeSettingsHistory(encodeSettingsHistory(history))
        assertEquals(history.size, decoded.size)
        // Separator characters never reach a stored query.
        assertEquals("Plex | Emby!", decoded[1].query)
        assertEquals(history.mapIndexed { i, entry -> if (i == 1) entry.copy(query = "Plex | Emby!") else entry }, decoded)
        assertEquals(emptyList<SettingsViewEntry>(), decodeSettingsHistory(""))
        assertEquals(emptyList<SettingsViewEntry>(), decodeSettingsHistory(encodeSettingsHistory(emptyList())))
    }

    @Test fun unknownStoredViewsAreDropped() {
        val code = encodeSettingsHistory(listOf(overview, plex))
        val broken = code.replace("PLEX", "NO_SUCH_PAGE")
        assertEquals(listOf(overview), decodeSettingsHistory(broken))
        assertTrue(decodeSettingsHistory("garbage").isEmpty())
    }
    @Test fun historyKeepsTheSpecificCrossPageOpenerAndDecodesOldRecords() {
        val anchored = plex.copy(openerKey = "plex:wake:server-2", openerItem = "plex:server-2")
        assertEquals(listOf(anchored), decodeSettingsHistory(encodeSettingsHistory(listOf(anchored))))
        val legacy = listOf("SYSTEMS", "PLEX", "0", "0", "0", "1", "").joinToString("\u001f")
        assertEquals(listOf(plex), decodeSettingsHistory(legacy))
    }

    @Test fun disposingPreviousNestedOwnerKeepsNewBackHandler() {
        val state = SettingsNestedBackState()
        val old = Any()
        val new = Any()
        var calls = 0
        state.register(old, listOf("old")) { error("retired") }
        state.register(new, listOf("new")) { calls++ }
        state.unregister(old)
        state.onBack?.invoke()
        assertEquals(1, calls)
        assertEquals(listOf("new"), state.path)
        state.unregister(new)
        assertEquals(null, state.onBack)
    }
}
