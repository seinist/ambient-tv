package com.ambient.tv.tvheadend

import com.ambient.tv.tvheadend.data.loadTvhEpgPages
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class TvheadendEpgPagingTest {
    @Test fun guideLoadsBeyondThreeThousandAndBoundsTheServerQuery() = runBlocking {
        val offsets = mutableListOf<Int>()
        val result = loadTvhEpgPages(1000, 2000, "channel-id") { params ->
            assertEquals("channel-id", params["channel"])
            val filters = Json.parseToJsonElement(params.getValue("filter")).jsonArray
            assertEquals(setOf("start", "stop"), filters.map { it.jsonObject.getValue("field").jsonPrimitive.content }.toSet())
            val offset = params.getValue("start").toInt(); offsets.add(offset)
            buildJsonObject {
                put("totalCount", 6501)
                putJsonArray("entries") { (offset until minOf(offset + 3000, 6501)).forEach { id -> addJsonObject { put("eventId", id) } } }
            }
        }
        assertEquals(listOf(0, 3000, 6000), offsets)
        assertEquals(6501, result.size)
    }
    @Test fun firstPagePublishesBeforeLaterRequestsWithoutChangingPagination() = runBlocking {
        val seen = mutableListOf<Int>()
        var firstPage: List<JsonObject>? = null
        val result = loadTvhEpgPages(1000, 2000, null,
            onFirstPage = { page -> assertTrue(firstPage == null); firstPage = page }) { params ->
            val offset = params.getValue("start").toInt()
            seen += offset
            if (offset > 0) assertEquals(3000, firstPage?.size)
            buildJsonObject {
                put("totalCount", 6501)
                putJsonArray("entries") {
                    (offset until minOf(offset + 3000, 6501)).forEach { id -> addJsonObject { put("eventId", id) } }
                }
            }
        }
        assertEquals(listOf(0, 3000, 6000), seen)
        assertEquals(6501, result.size)
        assertEquals(result.take(3000), firstPage)
    }

    @Test fun malformedFirstPageIsNotPublished() = runBlocking {
        var previews = 0
        val result = runCatching {
            loadTvhEpgPages(0, 100, null, onFirstPage = { previews++ }) {
                buildJsonObject {
                    put("totalCount", 1)
                    putJsonArray("entries") { addJsonObject { put("eventId", 1) }; addJsonObject { put("eventId", 2) } }
                }
            }
        }
        assertTrue(result.isFailure)
        assertEquals(0, previews)
    }

    @Test fun repeatedPagesFailInsteadOfSilentlyReturningATruncatedGuide() = runBlocking {
        val result = runCatching {
            loadTvhEpgPages(0, 100, null) {
                buildJsonObject { put("totalCount", 6001); putJsonArray("entries") { addJsonObject { put("eventId", "same") } } }
            }
        }
        assertTrue(result.exceptionOrNull() is IllegalStateException)
    }

    @Test fun changingTotalCannotBecomeAnAuthoritativeWindow() = runBlocking {
        val result = runCatching {
            loadTvhEpgPages(0, 100, null) { params ->
                val offset = params.getValue("start").toInt()
                buildJsonObject {
                    put("totalCount", if (offset == 0) 2 else 1)
                    putJsonArray("entries") { addJsonObject { put("eventId", offset) } }
                }
            }
        }
        assertTrue(result.isFailure)
    }
}
