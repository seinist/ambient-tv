package com.ambient.tv.ui.common

import com.ambient.tv.data.telegram.TelegramMedia
import com.ambient.tv.data.telegram.TelegramMediaKind
import com.ambient.tv.data.telegram.toMediaItem
import com.ambient.tv.data.telegram.youtubePosts
import com.ambient.tv.ui.telegram.toBrowseItem
import com.ambient.tv.data.telegram.TelegramChannel
import com.ambient.tv.x.toMediaItem as xCard
import org.junit.Assert.*
import org.junit.Test

class MonogramMediaCardTest {
    private val media = TelegramMedia(
        chatId = -1004567L,
        messageId = 37,
        channel = "Channel A",
        title = "Release",
        kind = TelegramMediaKind.VIDEO,
        publishedAtMs = 1_748_000_000_000,
        durationMs = 480_000L,
        fileSize = 5_000_000L,
    )

    @Test fun monogramOnlySkinDoesNotAffectOtherMediaSystems() {
        assertTrue(isMonogramMediaTile(media.toMediaItem()))
        assertTrue(isMonogramMediaTile(TelegramChannel(19L, "News").toBrowseItem()))
        val youtube = media.copy(summary = "https://youtu.be/dQw4w9WgXcQ").youtubePosts().first()
        assertTrue(isMonogramMediaTile(youtube.toMediaItem()))
        assertFalse(isMonogramMediaTile(media.toMediaItem().copy(ratingKey = "plex:movie:37")))
    }

    @Test fun cardMetaUsesPublishedDateChannelAndDurationWithoutInventingValues() {
        assertEquals(
            "Channel A  ·  Date  ·  8:00",
            monogramCardMeta(media.toMediaItem(), { "Date" }, { "8:00" }),
        )
        assertEquals(
            "Channel A",
            monogramCardMeta(media.copy(publishedAtMs = 0, durationMs = 0).toMediaItem(),
                { "Date" }, { "8:00" }),
        )
    }

    @Test fun channelAndYoutubeCardUseStableMetadataAndArt() {
        val channel = TelegramChannel(19L, "News").toBrowseItem()
        assertEquals("", monogramCardMeta(channel, { "Date" }, { "8:00" }))
        val youtube = media.copy(summary = "https://youtu.be/dQw4w9WgXcQ").youtubePosts().first()
        assertEquals("Channel A  ·  Date  ·  8:00",
            monogramCardMeta(youtube.toMediaItem(), { "Date" }, { "8:00" }))
        assertTrue(youtube.previewUrl?.contains("i.ytimg.com/vi/") == true)
    }

    @Test fun xCardsShowTheAuthorAndDateNeverThePostText() {
        val post = com.ambient.tv.x.XPost(
            id = "5", text = "A long post text shown as the title",
            author = com.ambient.tv.x.XUser(id = "1", screenName = "alice", name = "Alice", avatarUrl = null),
            createdAtMs = 1_748_000_000_000,
            media = listOf(com.ambient.tv.x.XMedia(com.ambient.tv.x.XMediaKind.VIDEO, "https://pbs.twimg.com/t.jpg",
                width = 1280, height = 720, durationMs = 45_000L,
                variants = listOf(com.ambient.tv.x.XVariant("https://video.twimg.com/v.mp4", "video/mp4", 832_000)))),
        )
        val card = com.ambient.tv.x.XClip(post, 0).xCard()
        assertTrue(isXMediaCard(card))
        assertFalse(isMonogramMediaTile(card))
        val (title, meta) = smartTubeCardLines(card, { "Date" }, { "0:45" })
        assertEquals("A long post text shown as the title", title)
        assertEquals("Alice  ·  Date  ·  0:45", meta)
        // A post without text is titled by its author, who then does not lead the meta line again.
        val untitled = com.ambient.tv.x.XClip(post.copy(text = "https://t.co/x"), 0).xCard()
        assertEquals("Alice" to "Date  ·  0:45", smartTubeCardLines(untitled, { "Date" }, { "0:45" }))
        // Other sources keep their own title and meta.
        assertEquals("Release" to "Channel A  ·  Date  ·  8:00", smartTubeCardLines(media.toMediaItem(), { "Date" }, { "8:00" }))
    }
}
