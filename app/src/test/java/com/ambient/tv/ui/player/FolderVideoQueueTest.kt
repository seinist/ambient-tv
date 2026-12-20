package com.ambient.tv.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FolderVideoQueueTest {
    @Test fun directEntryFollowsVisibleOrderInBothDirectionsAndStopsAtEdges() {
        val ids = mutableListOf("z", "a", "a", "m")
        val token = FolderVideoQueue.register("a", ids)
        ids.clear()
        val queue = checkNotNull(FolderVideoQueue.find(token))
        assertEquals("z", queue.neighbor("a", -1))
        assertEquals("m", queue.neighbor("a", 1))
        assertNull(queue.neighbor("z", -1))
        assertNull(queue.neighbor("m", 1))
        assertNull(queue.neighbor("missing", 1))
        assertNull(queue.neighbor("a", 2))
    }

    @Test fun restoredOrUnrelatedRoutesCannotBorrowAnotherFolder() {
        assertNull(FolderVideoQueue.register("a", listOf("a")))
        assertNull(FolderVideoQueue.register("a", listOf("b", "c")))
        val first = FolderVideoQueue.register("a", listOf("a", "b"))
        val second = FolderVideoQueue.register("a", listOf("c", "a"))
        assertNull(FolderVideoQueue.find("folder-video-expired"))
        assertEquals("b", FolderVideoQueue.find(first)?.neighbor("a", 1))
        assertEquals("c", FolderVideoQueue.find(second)?.neighbor("a", -1))
    }
}
