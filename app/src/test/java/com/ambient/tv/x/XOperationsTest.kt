package com.ambient.tv.x

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Where X's GraphQL ids come from: the web client's modules and the community mapping. */
class XOperationsTest {
    @Test fun `operation ids are read in every notation the web client uses`() {
        val found = HashMap<String, String>()
        collectOperations("""e.exports={queryId:"KmJCeZ__ef1fNos7tKN_fg",operationName:"HomeTimeline",operationType:"query"}""", found)
        collectOperations("""{"operationName":"HomeLatestTimeline","operationType":"query","queryId":"IVA5BUbeYPTrpYekQH7jiA"}""", found)
        collectOperations("""fetch("/i/api/graphql/eDqlbOS46zda8jDT8dEQ_Q/Following")""", found)
        assertEquals("KmJCeZ__ef1fNos7tKN_fg", found["HomeTimeline"])
        assertEquals("IVA5BUbeYPTrpYekQH7jiA", found["HomeLatestTimeline"])
        assertEquals("eDqlbOS46zda8jDT8dEQ_Q", found["Following"])
    }

    @Test fun `the first id found for an operation is kept`() {
        val found = HashMap<String, String>()
        collectOperations("""{queryId:"first_id_123",operationName:"UserMedia"} {queryId:"second_id_45",operationName:"UserMedia"}""", found)
        assertEquals("first_id_123", found["UserMedia"])
    }

    @Test fun `the community mapping gives id, method and flags and skips malformed entries`() {
        val parsed = parseCommunityOperations(Json.parseToJsonElement("""
            {
              "HomeLatestTimeline": {"queryId": "IVA5BUbeYPTrpYekQH7jiA", "@method": "POST",
                "features": {"rweb_video_screen_enabled": false, "articles_preview_enabled": true}},
              "HomeTimeline": {"queryId": "KmJCeZ__ef1fNos7tKN_fg", "@method": "GET"},
              "Broken": {"queryId": "has space"},
              "AlsoBroken": "text"
            }
        """))
        val latest = parsed.getValue("HomeLatestTimeline")
        assertTrue(latest.post)
        assertEquals(mapOf("rweb_video_screen_enabled" to false, "articles_preview_enabled" to true), latest.features)
        assertFalse(parsed.getValue("HomeTimeline").post)
        assertEquals(setOf("HomeLatestTimeline", "HomeTimeline"), parsed.keys)
    }

    @Test fun `bookmarks and likes are gone, videos and for you are sections`() {
        assertEquals(listOf("for_you", "following", "videos", "subscriptions", "accounts"), XSection.entries.map { it.key })
        assertEquals(XSection.VIDEOS, XSection.fromKey("videos"))
        assertEquals(null, XSection.fromKey("bookmarks"))
    }
}
