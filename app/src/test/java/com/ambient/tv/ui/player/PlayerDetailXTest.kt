package com.ambient.tv.ui.player

import com.ambient.tv.ui.common.MediaSystem
import com.ambient.tv.x.XMedia
import com.ambient.tv.x.XMediaKind
import com.ambient.tv.x.XPost
import com.ambient.tv.x.XUser
import com.ambient.tv.x.XVariant
import org.junit.Assert.assertEquals
import org.junit.Test

/** The player's details of an X clip mirror the post page. */
class PlayerDetailXTest {
    private val video = XMedia(XMediaKind.VIDEO, "https://pbs.twimg.com/media/v.jpg", 1920, 1080, 61_000L,
        listOf(XVariant("https://video.twimg.com/v.mp4", "video/mp4", 1)))
    private val post = XPost(
        id = "1", author = XUser("10", "alice", "Alice"), text = "Watch https://youtu.be/dQw4w9WgXcQ",
        createdAtMs = 1_700_000_000_000L, media = listOf(video),
        repostedBy = XUser("20", "bob", "Bob"),
        quoted = XPost("2", XUser("30", "erin", "Erin"), "Original", 0L, emptyList()),
    )

    @Test fun accountDateTextAndQuoteLikeThePostPage() {
        val detail = playerDetailForX(post, 0, item = null, formatDate = { "D$it" })
        assertEquals("Alice", detail.title)
        assertEquals("@alice", detail.eyebrow)
        assertEquals(listOf("↻ Bob", "D1700000000000", com.ambient.tv.ui.common.formatDuration(61_000L)), detail.meta)
        assertEquals("Watch https://youtu.be/dQw4w9WgXcQ\n\n❝ Erin · @erin\nOriginal", detail.overview)
        assertEquals(listOf("dQw4w9WgXcQ"), detail.youtubeLinks.map { it.value })
        assertEquals(PlayerDetailArtShape.WIDE, detail.artShape)
        assertEquals(MediaSystem.X, detail.system)
        assertEquals("media:x:1:0", detail.contentKey)
    }

    @Test fun anUprightVideoKeepsItsShape() {
        val upright = post.copy(media = listOf(video.copy(width = 1080, height = 1920)))
        assertEquals(PlayerDetailArtShape.POSTER, playerDetailForX(upright, 0, item = null).artShape)
    }
}
