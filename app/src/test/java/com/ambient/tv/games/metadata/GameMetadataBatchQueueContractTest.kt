package com.ambient.tv.games.metadata

import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class GameMetadataBatchQueueContractTest {
    @Test fun invalidPagesAreRejectedBeforeConsumingAnyRows() {
        for (invalid in listOf(listOf("b", "b"), listOf("c", "b"),
            listOf("b", " "), listOf("b", "c", "d"))) {
            var rows = invalid
            val queue = GameMetadataBatchQueue(
                fileId = { id: String -> id },
                prioritizedFileIds = { emptyList() },
                page = { after, _ -> if (after == null) rows else emptyList() },
                find = { _, _ -> null },
                pageSize = 2,
            )
            assertThrows(IOException::class.java) { queue.next() }
            rows = listOf("a", "b")
            assertEquals("a", queue.next())
            assertEquals("b", queue.next())
            assertNull(queue.next())
        }
    }

    @Test fun repeatedOrRegressingCursorDoesNotAdvance() {
        var rows = listOf("a", "b")
        val cursors = mutableListOf<String?>()
        val queue = GameMetadataBatchQueue(
            fileId = { id: String -> id },
            prioritizedFileIds = { emptyList() },
            page = { after, _ -> cursors.add(after); rows },
            find = { _, _ -> null },
            pageSize = 2,
        )
        assertEquals("a", queue.next())
        assertEquals("b", queue.next())
        for (bad in listOf(listOf("b"), listOf("a"), listOf("c", "b"))) {
            rows = bad
            assertThrows(IOException::class.java) { queue.next() }
        }
        rows = listOf("c")
        assertEquals("c", queue.next())
        rows = emptyList()
        assertNull(queue.next())
        assertEquals(listOf(null, "b", "b", "b", "b", "c"), cursors)
    }

    @Test fun wrongPriorityIdentityDoesNotConsumeRequestedOrReturnedId() {
        var wrong = true
        val queue = GameMetadataBatchQueue(
            fileId = { id: String -> id },
            prioritizedFileIds = { listOf("b") },
            page = { after, _ -> listOf("a", "b", "c").filter { after == null || it > after } },
            find = { id, _ -> if (wrong) "a" else id },
        )
        assertThrows(IOException::class.java) { queue.next() }
        wrong = false
        assertEquals("b", queue.next())
        assertEquals("a", queue.next())
        assertEquals("c", queue.next())
        assertNull(queue.next())
    }
}
