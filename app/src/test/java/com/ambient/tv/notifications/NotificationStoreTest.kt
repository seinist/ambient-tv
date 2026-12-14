package com.ambient.tv.notifications

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class NotificationStoreTest {
    private var now = 0L
    private val store = NotificationStore({ now }, { 1234L + now })
    private fun notice(key: String = "server", phase: NoticePhase = NoticePhase.WORKING, quiet: Boolean = false) =
        AppNotice(key, 1, listOf("plex"), "Media server", phase, kind = NoticeKind.SETTINGS, quietSuccess = quiet)

    @Test fun wakeHidesConcurrentConnectionUntilWakeFinishes() {
        store.post(notice("resume:tvheadend").copy(kind = NoticeKind.CONNECTION, systems = listOf("tvheadend")))
        store.post(notice("wake:server").copy(kind = NoticeKind.WAKE, systems = listOf("tvheadend", "plex")))
        now = 700
        store.tick()
        assertEquals(listOf("wake:server"), store.state.value.visible.map { it.notice.key })
        store.post(notice("wake:server", NoticePhase.SUCCESS).copy(kind = NoticeKind.WAKE))
        store.tick()
        assertTrue(store.state.value.visible.any { it.notice.key == "resume:tvheadend" })
    }

    @Test fun allConcurrentConnectionsShareOnePresentationSlot() {
        repeat(4) { store.post(notice("connection:$it").copy(kind = NoticeKind.CONNECTION)) }
        store.post(notice("unrelated", NoticePhase.ERROR))
        now = 700
        store.tick()
        assertEquals(5, store.state.value.visible.size)
        assertTrue(store.state.value.visible.any { it.notice.key == "unrelated" })
    }

    @Test fun fastHealthyChecksStaySilentAndDoNotFillHistory() {
        store.post(notice(quiet = true))
        now = 600
        store.tick()
        assertTrue(store.state.value.visible.isEmpty())
        store.post(notice(phase = NoticePhase.SUCCESS, quiet = true))
        store.tick()
        assertTrue(store.state.value.pending.isEmpty())
        assertTrue(store.state.value.history.isEmpty())
    }

    @Test fun wakeConnectionAndCompletionKeepOneCardAndGiveSuccessFullReadingTime() {
        store.post(notice().copy(kind = NoticeKind.WAKE))
        now = 700; store.tick()
        val id = store.state.value.visible.single().id
        now = 40_000
        store.post(notice().copy(message = 2))
        store.tick()
        assertEquals(id, store.state.value.visible.single().id)
        store.post(notice(phase = NoticePhase.SUCCESS, quiet = true))
        store.tick()
        assertEquals(id, store.state.value.visible.single().id)
        now += 2_999; store.tick()
        assertEquals(1, store.state.value.visible.size)
        now++; store.tick()
        assertTrue(store.state.value.visible.isEmpty())
        assertEquals(1, store.state.value.history.size)
    }

    @Test fun errorPreemptsProgressAndQueuedCardsGetTheirOwnReadingTime() {
        store.post(notice("a")); store.post(notice("b"))
        now = 700; store.tick()
        store.post(notice("c", NoticePhase.ERROR)); store.tick()
        assertEquals(2, store.state.value.visible.size)
        assertTrue(store.state.value.visible.any { it.notice.key == "c" })
        store.post(notice("d")); store.tick()
        assertFalse(store.state.value.visible.any { it.notice.key == "d" })
        store.dismiss("a"); store.dismiss("b")
        now += 5_000
        store.post(notice("d", NoticePhase.SUCCESS)); store.tick()
        assertTrue(store.state.value.visible.any { it.notice.key == "d" })
        now += 2_999; store.tick()
        assertTrue(store.state.value.visible.any { it.notice.key == "d" })
    }

    @Test fun playbackSuppressesRoutineProgressButKeepsErrorsAndUserActions() {
        store.post(notice("check").copy(interruptPlayback = false))
        store.post(notice("error", NoticePhase.ERROR).copy(interruptPlayback = false))
        now = 700; store.tick(playback = true)
        assertEquals("error", store.state.value.visible.single().notice.key)
        store.post(notice("action", NoticePhase.SUCCESS)); store.tick(playback = true)
        assertEquals(setOf("error", "action"), store.state.value.visible.map { it.notice.key }.toSet())
    }

    @Test fun playbackShowsOnlyConnectionIssuesOfThePlayingServer() {
        val previous = PlaybackNoticeScope.playingSystems
        try {
            PlaybackNoticeScope.playingSystems = { setOf("plex", "tvheadend") }
            store.post(notice("jellyfin", NoticePhase.ERROR).copy(kind = NoticeKind.CONNECTION, systems = listOf("jellyfin")))
            store.post(notice("nas", NoticePhase.ERROR).copy(kind = NoticeKind.CONNECTION, systems = listOf("tvheadend")))
            now = 700; store.tick(playback = true)
            assertEquals(setOf("nas"), store.state.value.visible.map { it.notice.key }.toSet())
            assertFalse(AppNotice("x", 1, listOf("plex"), phase = NoticePhase.SUCCESS, kind = NoticeKind.CONNECTION,
                interruptPlayback = false).concernsPlayback(setOf("plex")))
            assertTrue(AppNotice("net", 1, phase = NoticePhase.ERROR, kind = NoticeKind.CONNECTION)
                .concernsPlayback(setOf("youtube")))
        } finally { PlaybackNoticeScope.playingSystems = previous }
    }

    @Test fun hiddenCardsDoNotConsumeReadingTimeButStaleResultsAreDiscarded() {
        store.post(notice(phase = NoticePhase.SUCCESS))
        store.tick(presenting = false)
        now = 10_000; store.tick()
        assertEquals(now, store.state.value.visible.single().shownAt)
        store.post(notice("old", NoticePhase.SUCCESS))
        now = 41_000; store.tick()
        assertTrue(store.state.value.pending.isEmpty())
    }

    @Test fun repeatedProgressDoesNotRestartDelayOrCreateHistoryAndHistoryIsBounded() {
        store.post(notice())
        now = 600; store.post(notice())
        now = 700; store.tick()
        assertEquals(1, store.state.value.visible.size)
        repeat(30) { store.post(notice("result:$it", NoticePhase.SUCCESS)) }
        assertEquals(20, store.state.value.history.size)
        store.clearHistory()
        assertTrue(store.state.value.history.isEmpty())
        assertFalse(store.state.value.pending.isEmpty())
    }

    @Test fun accessibilityExtendsReadingTime() {
        store.post(notice(phase = NoticePhase.ERROR)); store.tick(timeoutScale = 2f)
        now = 13_999; store.tick(timeoutScale = 2f)
        assertEquals(1, store.state.value.visible.size)
        now++; store.tick(timeoutScale = 2f)
        assertTrue(store.state.value.visible.isEmpty())
    }

    @Test fun shortDurationReducesTerminalReadingTimeAndInvalidChoiceFallsBackToNormal() {
        store.post(notice(phase = NoticePhase.SUCCESS)); store.tick(timeoutScale = NotificationDisplayDuration.SHORT.timeoutScale)
        now = 1_999; store.tick(timeoutScale = NotificationDisplayDuration.SHORT.timeoutScale)
        assertEquals(1, store.state.value.visible.size)
        now++; store.tick(timeoutScale = NotificationDisplayDuration.SHORT.timeoutScale)
        assertTrue(store.state.value.visible.isEmpty())
        assertEquals(NotificationDisplayDuration.NORMAL, NotificationDisplayDuration.fromKey("unexpected"))
    }

    @Test fun concurrentProviderResultsAreNotLost() {
        val threads = (0..15).map { n -> Thread { store.post(notice("provider:$n", NoticePhase.SUCCESS)) }.apply { start() } }
        threads.forEach { it.join() }
        assertEquals(16, store.state.value.pending.size)
        assertEquals(16, store.state.value.history.size)
        assertEquals(16, store.state.value.pending.map { it.id }.distinct().size)
    }

    @Test fun boundedSelectionMatchesOriginalPipelineAcrossQueueTransitions() {
        val random = Random(642)
        val systems = listOf("plex", "plex:remote", "tvheadend", "jellyfin", "youtube")
        repeat(2_000) {
            var pending = List(random.nextInt(33)) { index ->
                val time = random.nextLong(-1_000, 1_000_000)
                NoticeEntry(index.toLong(), AppNotice(
                    key = "notice:$index", message = 1,
                    systems = List(random.nextInt(4)) { systems.random(random) },
                    kind = NoticeKind.entries.random(random),
                    phase = NoticePhase.entries.random(random),
                    interruptPlayback = random.nextBoolean(),
                ), time, time + random.nextLong(1000), time,
                    if (random.nextBoolean()) null else time + random.nextLong(1000))
            }.shuffled(random)
            var visible = emptyList<NoticeEntry>()
            var now = random.nextLong(-1_000, 1_000_000)
            repeat(5) {
                val scale = listOf(0f, 2f / 3f, 1f, 5f / 3f, 2f).random(random)
                val presenting = random.nextBoolean()
                val playback = random.nextBoolean()
                val playing = systems.filter { random.nextBoolean() }.toSet()
                val slots = random.nextInt(1, 3)
                val retained = pending.filter { entry ->
                    val duration = if (entry.notice.phase == NoticePhase.ERROR) 7_000 else 3_000
                    when {
                        entry.notice.phase == NoticePhase.WORKING -> now - entry.changedAt <
                            (if (entry.notice.kind == NoticeKind.LOGIN) 16 * 60_000 else 4 * 60_000)
                        entry.shownAt != null -> now - entry.shownAt < (duration * scale).toLong()
                        else -> now - entry.changedAt < 30_000
                    }
                }
                val wakes = retained.filter { it.notice.kind == NoticeKind.WAKE && it.notice.phase == NoticePhase.WORKING }
                    .flatMap { it.notice.systems }.toSet()
                var independent = 0
                val ids = if (!presenting) emptySet() else retained
                    .filter { it.notice.phase != NoticePhase.WORKING || now - it.createdAt >= 700 }
                    .filterNot {
                        it.notice.kind == NoticeKind.CONNECTION && it.notice.phase == NoticePhase.WORKING &&
                            it.notice.systems.isNotEmpty() && it.notice.systems.all(wakes::contains)
                    }.filter { !playback || it.notice.concernsPlayback(playing) }
                    .sortedWith(compareBy<NoticeEntry> {
                        when (it.notice.phase) { NoticePhase.ERROR -> 0; NoticePhase.WORKING -> 2; else -> 1 }
                    }.thenByDescending { it.changedAt }.thenBy { it.id })
                    .groupBy {
                        if (it.notice.kind in setOf(NoticeKind.CONNECTION, NoticeKind.WAKE, NoticeKind.VPN))
                            "connectivity" else "notice:${it.id}"
                    }.filter { (group, _) -> group == "connectivity" || independent++ < slots }
                    .values.flatten().map { it.id }.toSet()
                val expectedPending = retained.map { if (it.id in ids && it.shownAt == null) it.copy(shownAt = now) else it }
                val expectedVisible = expectedPending.filter { it.id in ids }
                val current = retainPendingNotices(pending, now, scale)
                val mask = if (presenting) visibleNoticeMask(current, now, playback, playing, slots) else 0L
                val result = projectNoticeTick(current, visible, mask, now)
                assertEquals(expectedPending, result.pending)
                assertEquals(expectedVisible, result.visible)
                pending = result.pending
                visible = result.visible
                now += random.nextLong(20_000)
            }
        }
    }

    @Test fun steadyQueueRetainsPublishedListsAndHighestQueueBit() {
        val entries = List(32) { index ->
            NoticeEntry(index.toLong(), notice("item:$index").copy(
                kind = if (index == 31) NoticeKind.CONNECTION else NoticeKind.SETTINGS,
            ), 0, 0, 0, 700)
        }
        val mask = visibleNoticeMask(entries, 1000, false, emptySet(), 1)
        assertEquals((1L shl 31) or 1L, mask)
        val first = projectNoticeTick(entries, emptyList(), mask, 1000)
        val retained = retainPendingNotices(first.pending, 1100, 1f)
        val second = projectNoticeTick(retained, first.visible, mask, 1100)
        assertSame(first.pending, second.pending)
        assertSame(first.visible, second.visible)
        assertEquals(listOf(0L, 31L), second.visible.map { it.id })
        val hidden = projectNoticeTick(retained, first.visible, 0L, 1100)
        assertSame(retained, hidden.pending)
        assertTrue(hidden.visible.isEmpty())
    }
}
