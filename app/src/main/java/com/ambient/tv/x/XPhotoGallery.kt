package com.ambient.tv.x

import com.ambient.tv.data.photos.PhotoEntry
import com.ambient.tv.data.photos.PhotoKind
import com.ambient.tv.domain.model.MediaItem

/**
 * X photos open in the app's photo viewer like Monogram's, Files and server photos, never in the
 * video player. The page a photo was chosen on hands its cards over, so the viewer steps through
 * that page's photos; a photo opened elsewhere (post page, Home) shows its post's photos.
 */
object XPhotoGallery {
    @Volatile private var page: List<MediaItem> = emptyList()

    fun offer(items: List<MediaItem>) {
        page = items.filter { it.isXPhoto() }
    }

    /** Viewer list and start index for the photo card [key]; the post's own photos when the page does not hold it. */
    fun open(key: String, post: XPost?): Pair<List<PhotoEntry>, Int> {
        val fromPage = page.takeIf { cards -> cards.any { it.ratingKey == key } }?.map(::entry)
        val entries = fromPage ?: post?.media?.indices?.filter { post.media[it].viewable }
            ?.map { entry(XClip(post, it).toMediaItem()) }.orEmpty()
        return entries to entries.indexOfFirst { it.id == key }.coerceAtLeast(0)
    }

    private fun entry(card: MediaItem): PhotoEntry {
        val source = card.artUrl ?: card.thumbUrl
        return PhotoEntry(
            id = card.ratingKey,
            title = card.title,
            kind = PhotoKind.PHOTO,
            addedAt = card.addedAt,
            width = card.mediaVersions.firstOrNull()?.width,
            height = card.mediaVersions.firstOrNull()?.height,
            image = { maxWidth, _ -> originalUrl(source)?.let { xPhotoUrl(it, maxWidth) } },
        )
    }

    /** The image's base URL (the card holds a sized one). */
    private fun originalUrl(url: String?): String? = url?.let { sized ->
        val base = sized.substringBefore('?')
        val format = Regex("""[?&]format=(\w+)""").find(sized)?.groupValues?.get(1)
        if (format != null && !base.substringAfterLast('/').contains('.')) "$base.$format" else base
    }
}
