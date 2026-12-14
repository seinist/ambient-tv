package com.ambient.tv.x

import com.ambient.tv.domain.model.LibrarySection
import com.ambient.tv.domain.model.MediaItem
import com.ambient.tv.domain.model.PlexServerIdentity
import com.ambient.tv.domain.repository.MediaRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.sync.withLock

/**
 * X clips (`x:<post>:<index>`) for the shared player: direct play of the clip's MP4/HLS stream,
 * no server, no transcoder, no progress reporting to X.
 */
@Singleton
class XMediaRepository @Inject constructor(
    private val repository: XRepository,
) : MediaRepository {
    override fun cachedMediaItem(ratingKey: String): MediaItem? {
        val (id, index) = parseXClipKey(ratingKey) ?: return null
        val post = repository.cachedPost(id) ?: return null
        return post.media.getOrNull(index)?.takeIf { it.playable }?.let { XClip(post, index).toMediaItem() }
    }

    /** The player opening [ratingKey]: its queue learns the current clip (see [getItemsByCollection]). */
    override suspend fun getMetadata(ratingKey: String): Result<MediaItem?> {
        XPlaybackQueue.opened(ratingKey)
        return metadata(ratingKey)
    }

    /** Prefetch on focus: no queue bookkeeping. */
    override suspend fun getMetadataFast(ratingKey: String) = metadata(ratingKey)

    private suspend fun metadata(ratingKey: String): Result<MediaItem?> {
        cachedMediaItem(ratingKey)?.let { return Result.success(it) }
        val (id, index) = parseXClipKey(ratingKey) ?: return Result.success(null)
        return repository.post(id).map { post ->
            post.media.getOrNull(index)?.takeIf { it.playable }?.let { XClip(post, index).toMediaItem() }
        }
    }

    override fun cachedLibrarySections(): List<LibrarySection>? = null
    override fun cachedOnDeck(): List<MediaItem>? = null
    override fun cachedSectionItems(sectionKey: String): List<MediaItem>? = null
    override fun invalidateCaches() = Unit
    override fun invalidateSectionCache(sectionKey: String) = Unit
    override suspend fun getIdentity(): Result<PlexServerIdentity> = Result.failure(UnsupportedOperationException("No media server"))
    override suspend fun getLibrarySections() = Result.success(emptyList<LibrarySection>())
    override suspend fun getOnDeck() = Result.success(emptyList<MediaItem>())
    override suspend fun getSectionItems(sectionKey: String, onPage: suspend (List<MediaItem>) -> Unit) = Result.success(emptyList<MediaItem>())
    override suspend fun getSectionPreview(sectionKey: String, sort: String, limit: Int) = Result.success(emptyList<MediaItem>())
    override suspend fun getChildren(ratingKey: String) = Result.success(emptyList<MediaItem>())
    override suspend fun getSimilar(ratingKey: String) = Result.success(emptyList<MediaItem>())
    override suspend fun getNextEpisode(ratingKey: String) = Result.success<MediaItem?>(null)
    override suspend fun getNextTrack(ratingKey: String) = Result.success<MediaItem?>(null)
    override suspend fun getNextUnwatchedEpisode(ratingKey: String) = Result.success<MediaItem?>(null)
    override suspend fun search(sectionKeys: List<String>, query: String) = Result.success(emptyList<MediaItem>())
    override suspend fun getItemsByActor(actorId: String) = Result.success(emptyList<MediaItem>())
    /**
     * The page a clip was started from, in its order: the player's next clip. Near the end of the
     * loaded cards the page's next part is read first, so playback carries on like on x.com.
     */
    override suspend fun getItemsByCollection(collectionId: String): Result<List<MediaItem>> {
        val queue = XPlaybackQueue.queue(collectionId) ?: return Result.success(emptyList())
        if (queue.nearEnd()) queue.loading.withLock {
            val section = queue.sectionKey
            val cursor = queue.cursor
            if (section != null && cursor != null && queue.nearEnd()) {
                // A failed page keeps the queue as it is; the next clip asks again.
                repository.mediaPage(section, cursor).onSuccess { page -> queue.append(page.items, page.cursor) }
            }
        }
        return Result.success(queue.items)
    }
    override suspend fun reportProgress(ratingKey: String, positionMs: Long, state: String) = Result.success(Unit)
    override suspend fun markWatched(ratingKey: String) = Result.success(Unit)
    override suspend fun markUnwatched(ratingKey: String) = Result.success(Unit)
    override suspend fun removeFromContinueWatching(ratingKey: String) = Result.success(Unit)
    override suspend fun getAudioCompatibleStreamUrl(ratingKey: String, mediaIndex: Int, startPositionMs: Long, audioCodec: String,
        audioStreamId: Long?, audioChannels: Int) = noTranscoder()
    override suspend fun getVideoCompatibleStreamUrl(ratingKey: String, mediaIndex: Int, startPositionMs: Long, audioChannels: Int) = noTranscoder()
    private fun noTranscoder(): Result<String> = Result.failure(UnsupportedOperationException("X clips play directly"))
}
