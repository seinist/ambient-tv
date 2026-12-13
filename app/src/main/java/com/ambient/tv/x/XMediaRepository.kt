package com.ambient.tv.x

import com.ambient.tv.domain.model.LibrarySection
import com.ambient.tv.domain.model.MediaItem
import com.ambient.tv.domain.model.PlexServerIdentity
import com.ambient.tv.domain.repository.MediaRepository
import javax.inject.Inject
import javax.inject.Singleton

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

    override suspend fun getMetadata(ratingKey: String): Result<MediaItem?> {
        cachedMediaItem(ratingKey)?.let { return Result.success(it) }
        val (id, index) = parseXClipKey(ratingKey) ?: return Result.success(null)
        return repository.post(id).map { post ->
            post.media.getOrNull(index)?.takeIf { it.playable }?.let { XClip(post, index).toMediaItem() }
        }
    }

    override suspend fun getMetadataFast(ratingKey: String) = getMetadata(ratingKey)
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
    /** The page a clip was started from, in its order: the player's next clip. */
    override suspend fun getItemsByCollection(collectionId: String) = Result.success(XPlaybackQueue.items(collectionId))
    override suspend fun reportProgress(ratingKey: String, positionMs: Long, state: String) = Result.success(Unit)
    override suspend fun markWatched(ratingKey: String) = Result.success(Unit)
    override suspend fun markUnwatched(ratingKey: String) = Result.success(Unit)
    override suspend fun removeFromContinueWatching(ratingKey: String) = Result.success(Unit)
    override suspend fun getAudioCompatibleStreamUrl(ratingKey: String, mediaIndex: Int, startPositionMs: Long, audioCodec: String,
        audioStreamId: Long?, audioChannels: Int) = noTranscoder()
    override suspend fun getVideoCompatibleStreamUrl(ratingKey: String, mediaIndex: Int, startPositionMs: Long, audioChannels: Int) = noTranscoder()
    private fun noTranscoder(): Result<String> = Result.failure(UnsupportedOperationException("X clips play directly"))
}
