package com.ambient.tv.x

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class XParserTest {
    private fun user(id: String, handle: String, name: String) = """
        {"__typename":"User","rest_id":"$id","core":{"screen_name":"$handle","name":"$name"},
         "avatar":{"image_url":"https://pbs.twimg.com/profile_images/$id/a_normal.jpg"}}
    """

    private fun videoTweet(id: String, author: String, text: String) = """
        {"__typename":"Tweet","rest_id":"$id",
         "core":{"user_results":{"result":$author}},
         "legacy":{"created_at":"Wed Oct 10 20:19:24 +0000 2018","full_text":"$text https://t.co/media$id",
           "possibly_sensitive":false,
           "extended_entities":{"media":[{"type":"video","url":"https://t.co/media$id",
             "media_url_https":"https://pbs.twimg.com/ext_tw_video_thumb/$id.jpg",
             "original_info":{"width":1920,"height":1080},
             "video_info":{"duration_millis":30500,"variants":[
               {"content_type":"application/x-mpegURL","url":"https://video.twimg.com/$id/pl/list.m3u8"},
               {"content_type":"video/mp4","bitrate":832000,"url":"https://video.twimg.com/$id/vid/640x360/a.mp4"},
               {"content_type":"video/mp4","bitrate":2176000,"url":"https://video.twimg.com/$id/vid/1280x720/b.mp4"}]}}]}}}
    """

    private val timeline = """
        {"data":{"home":{"home_timeline_urt":{"instructions":[{"type":"TimelineAddEntries","entries":[
          {"entryId":"tweet-1","sortIndex":"9","content":{"itemContent":{"tweet_results":{"result":
            ${videoTweet("1", user("10", "alice", "Alice"), "First clip")}}}}},
          {"entryId":"promoted-tweet-2","content":{"itemContent":{"tweet_results":{"result":
            ${videoTweet("2", user("20", "brand", "Brand"), "Ad")}}}}},
          {"entryId":"tweet-3","content":{"itemContent":{"tweet_results":{"result":
            {"__typename":"Tweet","rest_id":"3","core":{"user_results":{"result":${user("30", "bob", "Bob")}}},
             "legacy":{"created_at":"Wed Oct 10 20:19:24 +0000 2018","full_text":"RT","retweeted_status_result":{"result":
               {"__typename":"TweetWithVisibilityResults","tweet":${videoTweet("4", user("40", "carol", "Carol"), "Original")}}}}}}}}},
          {"entryId":"tweet-5","content":{"itemContent":{"tweet_results":{"result":
            {"__typename":"Tweet","rest_id":"5","core":{"user_results":{"result":${user("50", "dave", "Dave")}}},
             "legacy":{"created_at":"Wed Oct 10 20:19:24 +0000 2018","full_text":"Only text"}}}}}},
          {"entryId":"cursor-top-1","content":{"cursorType":"Top","value":"TOP"}},
          {"entryId":"cursor-bottom-1","content":{"cursorType":"Bottom","value":"NEXT"}}
        ]}]}}}}
    """

    @Test fun readsPostsRepostsAndTheBottomCursor() {
        val page = XParser.posts(Json.parseToJsonElement(timeline))
        assertEquals(listOf("1", "4", "5"), page.items.map { it.id })
        assertEquals("NEXT", page.cursor)
        val first = page.items[0]
        assertEquals("alice", first.author.screenName)
        assertEquals("First clip", first.text)
        assertEquals(1_539_202_764_000L, first.createdAtMs)
        assertEquals("https://pbs.twimg.com/profile_images/10/a_400x400.jpg", first.author.avatarUrl)
        val repost = page.items[1]
        assertEquals("carol", repost.author.screenName)
        assertEquals("bob", repost.repostedBy?.screenName)
    }

    @Test fun clipsKeepOnlyPlayableMediaAndPreferTheBestMp4() {
        val clips = XParser.posts(Json.parseToJsonElement(timeline)).items.clips()
        assertEquals(listOf("x:1:0", "x:4:0"), clips.map { it.key })
        val media = clips[0].media
        assertEquals("https://video.twimg.com/1/vid/1280x720/b.mp4", media.streamUrl)
        assertEquals(30_500L, media.durationMs)
        val item = clips[0].toMediaItem()
        assertEquals("First clip", item.title)
        assertEquals("1080", item.mediaVersions.single().resolution)
        assertEquals("mp4", item.mediaVersions.single().container)
    }

    @Test fun hlsIsTheFallbackStream() {
        val media = XMedia(XMediaKind.VIDEO, null, variants = listOf(XVariant("https://video.twimg.com/a.m3u8", "application/x-mpegURL", 0)))
        assertEquals("https://video.twimg.com/a.m3u8", media.streamUrl)
        assertFalse(XMedia(XMediaKind.PHOTO, "https://pbs.twimg.com/p.jpg").playable)
    }

    @Test fun readsUsersAndClipKeys() {
        val json = """{"data":{"user":{"result":{"timeline":{"timeline":{"instructions":[{"entries":[
            {"entryId":"user-1","content":{"itemContent":{"user_results":{"result":${user("10", "alice", "Alice")}}}}},
            {"entryId":"cursor-bottom-x","content":{"cursorType":"Bottom","value":"MORE"}}]}]}}}}}}"""
        val page = XParser.users(Json.parseToJsonElement(json))
        assertEquals(listOf("alice"), page.items.map { it.screenName })
        assertEquals("MORE", page.cursor)
        assertEquals("1" to 2, parseXClipKey("x:1:2"))
        assertNull(parseXClipKey("x:user:alice"))
        assertNull(parseXClipKey("shared:abc"))
        assertTrue(XKeys.owns(xClipKey("9", 0)))
    }

    @Test fun missingFeatureFlagsAreNamed() {
        assertEquals(listOf("a_b", "c"), XParser.missingFeatures("The following features cannot be null: a_b, c"))
        assertEquals(emptyList<String>(), XParser.missingFeatures("Something else"))
    }

    @Test fun aQuoteWithoutOwnVideoTakesTheQuotedVideoAndItsSensitivity() {
        val quoted = videoTweet("7", user("70", "erin", "Erin"), "Quoted").replace("\"possibly_sensitive\":false", "\"possibly_sensitive\":true")
        val quote = """
            {"__typename":"Tweet","rest_id":"6","core":{"user_results":{"result":${user("60", "fred", "Fred")}}},
             "quoted_status_result":{"result":$quoted},
             "legacy":{"created_at":"Wed Oct 10 20:19:24 +0000 2018","full_text":"Look","possibly_sensitive":false}}
        """
        val post = XParser.posts(Json.parseToJsonElement(quote)).items.single()
        assertEquals("6", post.id)
        assertTrue(post.media.single().playable)
        assertTrue(post.sensitive)
    }

    @Test fun readsErrorCodes() {
        val answer = Json.parseToJsonElement("""{"errors":[{"code":353,"message":"This request requires a matching csrf cookie and header."},{"message":"x"}]}""")
        assertEquals(listOf(353), XParser.errorCodes(answer))
        assertEquals(emptyList<Int>(), XParser.errorCodes(Json.parseToJsonElement("""{"data":{}}""")))
    }

    @Test fun photosBecomeViewerCardsNotPlayerClips() {
        val photoPost = """
            {"__typename":"Tweet","rest_id":"8","core":{"user_results":{"result":${user("80", "gina", "Gina")}}},
             "legacy":{"created_at":"Wed Oct 10 20:19:24 +0000 2018","full_text":"Sunset",
               "extended_entities":{"media":[{"type":"photo","media_url_https":"https://pbs.twimg.com/media/AbC.jpg"}]}}}
        """
        val post = XParser.posts(Json.parseToJsonElement(photoPost)).items.single()
        val clip = listOf(post).clips().single()
        assertFalse(clip.media.playable)
        assertTrue(clip.media.viewable)
        val card = clip.toMediaItem()
        assertEquals("photo", card.type)
        assertTrue(card.isXPhoto())
        assertEquals("https://pbs.twimg.com/media/AbC?format=jpg&name=small", card.thumbUrl)
        assertTrue(card.mediaVersions.isEmpty())
    }

    @Test fun photoSizesFollowTheRequestedWidth() {
        val url = "https://pbs.twimg.com/media/AbC.png"
        assertEquals("https://pbs.twimg.com/media/AbC?format=png&name=small", xPhotoUrl(url, 480))
        assertEquals("https://pbs.twimg.com/media/AbC?format=png&name=medium", xPhotoUrl(url, 1200))
        assertEquals("https://pbs.twimg.com/media/AbC?format=png&name=large", xPhotoUrl(url, 1920))
        assertEquals("https://pbs.twimg.com/media/AbC?format=png&name=orig", xPhotoUrl(url, 3840))
        assertEquals("https://pbs.twimg.com/ext_tw_video_thumb/1.jpg", xPhotoUrl("https://pbs.twimg.com/ext_tw_video_thumb/1.jpg", 480))
    }

    @Test fun readsWhetherTheAccountIsFollowed() {
        val followed = Json.parseToJsonElement("""
            {"__typename":"User","rest_id":"1","core":{"screen_name":"a","name":"A"},"relationship_perspectives":{"following":true}}
        """) as kotlinx.serialization.json.JsonObject
        val legacy = Json.parseToJsonElement("""
            {"__typename":"User","rest_id":"2","legacy":{"screen_name":"b","name":"B","following":false}}
        """) as kotlinx.serialization.json.JsonObject
        val unknown = Json.parseToJsonElement("""{"__typename":"User","rest_id":"3","core":{"screen_name":"c","name":"C"}}""")
            as kotlinx.serialization.json.JsonObject
        assertEquals(true, XParser.user(followed)?.following)
        assertEquals(false, XParser.user(legacy)?.following)
        assertNull(XParser.user(unknown)?.following)
    }
}
