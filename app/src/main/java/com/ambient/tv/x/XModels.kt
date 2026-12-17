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

    /** A photo with an image: shown in the photo viewer. */
    val viewable: Boolean get() = kind == XMediaKind.PHOTO && thumbnailUrl != null

    /** Playable or viewable: what becomes a card. */
    val shown: Boolean get() = playable || viewable
}

/**
 * The photo at a size x.com serves (`small` 680, `medium` 1200, `large` 2048, `orig`), so a
 * thumbnail grid never downloads originals. Other URLs are returned as they are.
 */
fun xPhotoUrl(url: String, maxWidth: Int): String {
    val base = url.substringBefore('?')
    if (!base.startsWith("https://pbs.twimg.com/media/")) return url
    val format = base.substringAfterLast('.', "").takeIf { it.length in 3..4 && it.all(Char::isLetter) }
    val name = when {
        maxWidth <= 680 -> "small"
        maxWidth <= 1200 -> "medium"
        maxWidth <= 2048 -> "large"
        else -> "orig"
    }
    return if (format != null) "${base.removeSuffix(".$format")}?format=$format&name=$name" else "$base?name=$name"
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
    /** When [repostedBy] reposted it: the post's place in a chronological timeline. */
    val repostedAtMs: Long? = null,
    /** The post this one quotes (its media may be what this post plays). */
    val quoted: XPost? = null,
) {
    /** When the post entered the timeline (the repost, else the post itself); chronological grids sort by it. */
    val timelineAtMs: Long get() = repostedAtMs?.takeIf { it > 0L } ?: createdAtMs
}

/** "Name · @handle", the account line of cards, the player and the quoted post. */
val XUser.label: String get() = "$name · $handle"

/**
 * The post as the detail page and the player's details show it: its text, then the quoted post
 * (account line, then its text). Paragraphs are separated by a blank line.
 */
fun XPost.detailText(): String? = listOfNotNull(
    text.trim().takeIf(String::isNotEmpty),
    quoted?.let { quote -> listOfNotNull("❝ ${quote.author.label}", quote.text.trim().takeIf(String::isNotEmpty)).joinToString("\n") },
).joinToString("\n\n").takeIf(String::isNotEmpty)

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

/** Every playable or viewable medium of the posts, in timeline order; a post with two videos gives two clips. */
fun List<XPost>.clips(): List<XClip> = flatMap { post ->
    post.media.indices.filter { post.media[it].shown }.map { XClip(post, it) }
}

/** A card of a photo (not a video): opens the photo viewer, never the player. */
fun MediaItem.isXPhoto(): Boolean = type == "photo" && parseXClipKey(ratingKey) != null

/** The post text without links, collapsed to one line, as a card title. */
internal fun xCardTitle(post: XPost): String {
    val text = post.text.replace(Regex("""https?://\S+"""), "").replace(Regex("""\s+"""), " ").trim()
    return text.ifEmpty { post.author.name }.take(140)
}

/** The post's author on a card ([XClip.toMediaItem] stores "Name · @handle" as parent title). */
fun xCardAuthor(item: MediaItem): String? =
    item.parentTitle?.substringBefore(" · ")?.takeIf { it.isNotBlank() && parseXClipKey(item.ratingKey) != null }

fun XClip.toMediaItem(): MediaItem = MediaItem(
    ratingKey = key,
    title = xCardTitle(post),
    type = if (media.kind == XMediaKind.PHOTO) "photo" else "movie",
    index = null,
    thumbUrl = media.thumbnailUrl?.let { xPhotoUrl(it, 680) },
    artUrl = media.thumbnailUrl?.let { xPhotoUrl(it, 1200) },
    year = null,
    summary = post.detailText(),
    // The player's header shows it under the title: the account, like SmartTube's channel line.
    tagline = listOfNotNull("${post.author.name} · ${post.author.handle}", post.repostedBy?.let { "↻ ${it.name}" })
        .joinToString("  ·  "),
    durationMs = media.durationMs.takeIf { it > 0 },
    viewOffsetMs = null,
    parentTitle = "${post.author.name} · ${post.author.handle}",
    parentRatingKey = null,
    grandparentTitle = null,
    grandparentRatingKey = null,
    contentRating = null,
    rating = null,
    studio = null,
    // The date the grid is ordered by: a repost shows when it was reposted (its "↻" line says by whom).
    addedAt = post.timelineAtMs.takeIf { it > 0 },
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
