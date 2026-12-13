package com.ambient.tv.x

import com.ambient.tv.domain.model.MediaItem
import com.ambient.tv.domain.model.MediaVersion

/** An X account as shown on cards and the account list. */
data class XUser(
    val id: String,
    val screenName: String,
    val name: String,
    val avatarUrl: String? = null,
) {
    val handle: String get() = "@$screenName"
}

enum class XMediaKind { VIDEO, GIF, PHOTO }

data class XVariant(val url: String, val contentType: String, val bitrate: Int)

data class XMedia(
    val kind: XMediaKind,
    val thumbnailUrl: String?,
    val width: Int = 0,
    val height: Int = 0,
    val durationMs: Long = 0,
    val variants: List<XVariant> = emptyList(),
) {
    /** Progressive MP4 first (seekable, no playlist round trip), highest bitrate; HLS otherwise. */
    val streamUrl: String?
        get() = variants.filter { it.contentType == "video/mp4" }.maxByOrNull { it.bitrate }?.url
            ?: variants.firstOrNull { it.contentType.contains("mpegurl", ignoreCase = true) }?.url

    val playable: Boolean get() = kind != XMediaKind.PHOTO && streamUrl != null
}

data class XPost(
    val id: String,
    val author: XUser,
    val text: String,
    val createdAtMs: Long,
    val media: List<XMedia>,
    /** The account whose repost brought this post into the timeline. */
    val repostedBy: XUser? = null,
    val sensitive: Boolean = false,
)

data class XPage<T>(val items: List<T>, val cursor: String?)

/** One playable medium of a post: what a card and the player show. */
data class XClip(val post: XPost, val index: Int) {
    val media: XMedia get() = post.media[index]
    val key: String get() = xClipKey(post.id, index)
}

object XKeys {
    const val PREFIX = "x:"
    fun owns(key: String) = key.startsWith(PREFIX)
}

fun xClipKey(postId: String, index: Int) = "${XKeys.PREFIX}$postId:$index"

/** (post id, media index) of a clip key; null for anything else. */
fun parseXClipKey(key: String): Pair<String, Int>? {
    if (!XKeys.owns(key)) return null
    val parts = key.removePrefix(XKeys.PREFIX).split(':')
    val id = parts.getOrNull(0)?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) } ?: return null
    val index = parts.getOrNull(1)?.toIntOrNull()?.takeIf { it >= 0 } ?: return null
    return id to index
}

/** Every playable medium of the posts, in timeline order; a post with two videos gives two clips. */
fun List<XPost>.clips(): List<XClip> = flatMap { post ->
    post.media.indices.filter { post.media[it].playable }.map { XClip(post, it) }
}

/** The post text without links, collapsed to one line, as a card title. */
internal fun xCardTitle(post: XPost): String {
    val text = post.text.replace(Regex("""https?://\S+"""), "").replace(Regex("""\s+"""), " ").trim()
    return text.ifEmpty { post.author.name }.take(140)
}

fun XClip.toMediaItem(): MediaItem = MediaItem(
    ratingKey = key,
    title = xCardTitle(post),
    type = "movie",
    index = null,
    thumbUrl = media.thumbnailUrl,
    artUrl = media.thumbnailUrl,
    year = null,
    summary = post.text.takeIf { it.isNotBlank() },
    tagline = post.repostedBy?.let { "↻ ${it.name}" },
    durationMs = media.durationMs.takeIf { it > 0 },
    viewOffsetMs = null,
    parentTitle = "${post.author.name} · ${post.author.handle}",
    parentRatingKey = null,
    grandparentTitle = null,
    grandparentRatingKey = null,
    contentRating = null,
    rating = null,
    studio = null,
    addedAt = post.createdAtMs.takeIf { it > 0 },
    parentThumbUrl = post.author.avatarUrl,
    mediaVersions = listOfNotNull(media.streamUrl?.let { url ->
        MediaVersion(
            streamUrl = url,
            resolution = minOf(media.width, media.height).takeIf { it > 0 }?.toString(),
            videoCodec = null,
            audioCodec = null,
            container = if (url.substringBefore('?').endsWith(".m3u8")) "m3u8" else "mp4",
            width = media.width.takeIf { it > 0 },
            height = media.height.takeIf { it > 0 },
            sourceRatingKey = key,
        )
    }),
)

/** An account as a card: its avatar and name; opening it shows its media. */
fun XUser.toMediaItem(): MediaItem = MediaItem(
    ratingKey = "${XKeys.PREFIX}user:$screenName",
    title = name,
    type = "channel",
    index = null,
    thumbUrl = avatarUrl,
    artUrl = avatarUrl,
    year = null,
    summary = handle,
    tagline = null,
    durationMs = null,
    viewOffsetMs = null,
    parentTitle = handle,
    parentRatingKey = null,
    grandparentTitle = null,
    grandparentRatingKey = null,
    contentRating = null,
    rating = null,
    studio = null,
)
