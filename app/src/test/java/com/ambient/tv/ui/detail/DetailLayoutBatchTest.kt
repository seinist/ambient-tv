package com.ambient.tv.ui.detail

import org.junit.Assert.*
import org.junit.Test

class DetailLayoutBatchTest {
    private data class Page(val children: List<String> = emptyList(), val related: List<String> = emptyList(), val busy: Boolean = false)

    @Test fun stageRowsWithoutPublishingAndPreserveConcurrentAction() {
        val original = Page()
        val batch = DetailLayoutBatch<Page>()
        batch.stage { it.copy(related = listOf("movie")) }
        batch.stage { it.copy(children = listOf("episode")) }
        assertEquals(Page(), original)
        assertEquals(Page(listOf("episode"), listOf("movie"), true), batch.applyTo(original.copy(busy = true)))
    }

    @Test fun onlinePageWaitsForLayoutEvenWhenMetadataIsVerified() {
        assertTrue(detailLayoutWaiting(true, false, false, false, false, false))
        assertTrue(detailLayoutWaiting(true, false, false, false, false, true))
        assertFalse(detailLayoutWaiting(true, false, false, false, true, false))
        // Playback is independent of the structural layout batch.
        assertEquals(DetailPlayWhenReadyDecision.PLAY, detailPlayWhenReadyDecision(true, false, true, false, false))
    }

    @Test fun offlineRemovedAndWakePreviewRemainUsable() {
        assertFalse(detailLayoutWaiting(false, true, false, false, false, false))
        assertFalse(detailLayoutWaiting(false, false, true, true, false, false))
        assertFalse(detailLayoutWaiting(false, false, false, true, false, true))
        assertTrue(detailLayoutWaiting(false, false, false, true, false, false))
    }
}
