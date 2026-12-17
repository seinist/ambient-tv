package com.ambient.tv.x

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The post text as x.com shows it, on the detail page and in the player's details. */
class XPostTextTest {
    private fun user(id: String, handle: String, name: String) = """
        {"__typename":"User","rest_id":"$id","core":{"screen_name":"$handle","name":"$name"}}
    """

    private fun video(id: String) = """
        "extended_entities":{"media":[{"type":"video","url":"https://t.co/media$id",
          "media_url_https":"https://pbs.twimg.com/ext_tw_video_thumb/$id.jpg",
          "original_info":{"width":1920,"height":1080},
          "video_info":{"duration_millis":30500,"variants":[
            {"content_type":"video/mp4","bitrate":832000,"url":"https://video.twimg.com/$id/a.mp4"}]}}]}
    """

    private fun parse(json: String) = XParser.posts(Json.parseToJsonElement(json)).items.single()

    @Test fun linksAreExpandedMediaLinksDroppedAndEntitiesDecoded() {
        val post = parse("""
            {"__typename":"Tweet","rest_id":"1","core":{"user_results":{"result":${user("10", "alice", "Alice")}}},
             "legacy":{"created_at":"Wed Oct 10 20:19:24 +0000 2018",
               "full_text":"Tom &amp; Jerry &lt;3\nWatch: https://t.co/yt1 https://t.co/media1",
               "entities":{"urls":[{"url":"https://t.co/yt1","expanded_url":"https://youtu.be/dQw4w9WgXcQ","display_url":"youtu.be/dQw4w9WgXcQ"}]},
               ${video("1")}}}
        """)
        assertEquals("Tom & Jerry <3\nWatch: https://youtu.be/dQw4w9WgXcQ", post.text)
    }

    @Test fun aLongPostUsesItsLongForm() {
        val post = parse("""
            {"__typename":"Tweet","rest_id":"2","core":{"user_results":{"result":${user("10", "alice", "Alice")}}},
             "note_tweet":{"note_tweet_results":{"result":{"text":"Long text with https://t.co/l1 inside",
               "entity_set":{"urls":[{"url":"https://t.co/l1","expanded_url":"https://example.org/a"}]}}}},
             "legacy":{"created_at":"Wed Oct 10 20:19:24 +0000 2018","full_text":"Long text with… https://t.co/media2",
               ${video("2")}}}
        """)
        assertEquals("Long text with https://example.org/a inside", post.text)
    }

    @Test fun aReplyLosesItsLeadingNames() {
        val post = parse("""
            {"__typename":"Tweet","rest_id":"3","core":{"user_results":{"result":${user("10", "alice", "Alice")}}},
             "legacy":{"created_at":"Wed Oct 10 20:19:24 +0000 2018","in_reply_to_status_id_str":"99",
               "full_text":"@bob @carol_x Here it is @dave https://t.co/media3",${video("3")}}}
        """)
        assertEquals("Here it is @dave", post.text)
    }

    @Test fun aQuoteKeepsTheQuotedPostAndDropsItsLink() {
        val post = parse("""
            {"__typename":"Tweet","rest_id":"4","core":{"user_results":{"result":${user("40", "fred", "Fred")}}},
             "quoted_status_result":{"result":{"__typename":"Tweet","rest_id":"5",
               "core":{"user_results":{"result":${user("50", "erin", "Erin")}}},
               "legacy":{"created_at":"Wed Oct 10 20:19:24 +0000 2018","full_text":"The clip https://t.co/media5",${video("5")}}}},
             "legacy":{"created_at":"Wed Oct 10 20:19:24 +0000 2018","full_text":"Look at this https://t.co/q5",
               "quoted_status_permalink":{"url":"https://t.co/q5","expanded":"https://x.com/erin/status/5"},
               "entities":{"urls":[{"url":"https://t.co/q5","expanded_url":"https://x.com/erin/status/5"}]}}}
        """)
        assertEquals("Look at this", post.text)
        assertEquals("The clip", post.quoted?.text)
        assertEquals("erin", post.quoted?.author?.screenName)
        assertNull(post.quoted?.quoted)
        assertEquals("Look at this\n\n❝ Erin · @erin\nThe clip", post.detailText())
        // The card and the player get the same text as the page.
        assertEquals(post.detailText(), listOf(post).clips().single().toMediaItem().summary)
    }

    @Test fun aPostWithoutTextHasNoDetailText() {
        val post = XPost("6", XUser("1", "a", "A"), "", 0L, emptyList())
        assertNull(post.detailText())
    }
}
