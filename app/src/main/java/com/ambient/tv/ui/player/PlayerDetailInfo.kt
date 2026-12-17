package com.ambient.tv.ui.player

import androidx.annotation.StringRes
import com.ambient.tv.R
import com.ambient.tv.domain.model.MediaItem
import com.ambient.tv.livetv.LiveTvChannel
import com.ambient.tv.livetv.LiveTvProgramme
import com.ambient.tv.livetv.LiveTvRecording
import com.ambient.tv.ui.common.MediaSystem
import com.ambient.tv.ui.common.formatDuration
import com.ambient.tv.x.detailText
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** How the dialog draws the artwork column, matching the detail page of each kind. */
internal enum class PlayerDetailArtShape {
    /** 2:3 film / series poster. */
    POSTER,
    /** Album cover or station logo. */
    SQUARE,
    /** 16:9 YouTube thumbnail or EPG still. */
    WIDE,
    /** Channel logo: fitted, never cropped. */
    LOGO,
}

/** One labelled text line below the description (e.g. "Als Nächstes"). */
internal data class PlayerDetailLine(@StringRes val label: Int, val value: String)

internal enum class PlayerDetailYouTubeLinkKind { VIDEO, CHANNEL_ID, CHANNEL_QUERY }
internal data class PlayerDetailYouTubeLink(
    val label: String,
    val value: String,
    val kind: PlayerDetailYouTubeLinkKind,
)

/**
 * Everything the details dialog over the player shows. Built from data the player already has;
 * nothing here triggers a request. [item] carries the full metadata of films, episodes and music
 * so the dialog can reuse the detail page's badges, stream chips, credits and cast.
 */
internal data class PlayerDetailInfo(
    val osdPlayer: OsdPlayer,
    val title: String,
    val logoUrl: String? = null,
    val artworkUrl: String? = null,
    val artworkFallbackUrls: List<String> = emptyList(),
    val artworkHeaders: Map<String, String> = emptyMap(),
    val artShape: PlayerDetailArtShape = PlayerDetailArtShape.POSTER,
    /** Line above the title; null lets an [item] use the detail page's own line. */
    val eyebrow: String? = null,
    val meta: List<String> = emptyList(),
    val live: Boolean = false,
    val tagline: String? = null,
    val overview: String? = null,
    val genres: List<String> = emptyList(),
    val lines: List<PlayerDetailLine> = emptyList(),
    val youtubeLinks: List<PlayerDetailYouTubeLink> = emptyList(),
    /** Simple technical chips for sources without an [item] (radio codec and bitrate). */
    val chips: List<String> = emptyList(),
    val item: MediaItem? = null,
    val system: MediaSystem? = null,
    /** Stable playing-content identity; metadata enrichment must not reset the reading position. */
    val contentKey: String? = null,
)

/** The OSD has a bounded scroll viewport, so preserve every source paragraph and URL. */
internal fun normalizePlayerDetailText(text: String?): String? = text?.trim()?.takeIf { it.isNotEmpty() }

private val MUSIC_TYPES = setOf("track", "album", "artist", "audio")

internal fun isMusicDetailType(type: String?): Boolean = type?.lowercase() in MUSIC_TYPES

/** The cover the detail page shows for this item: series poster for episodes, else the item's own. */
internal fun detailCoverUrl(item: MediaItem): String? =
    (if (item.type == "episode") item.posterArtUrl else item.thumbUrl ?: item.parentThumbUrl)
        ?.takeIf { it.isNotBlank() }

/** Films, episodes, files, DLNA and music from the media player state. */
internal fun playerDetailForMedia(state: PlayerUiState.Ready): PlayerDetailInfo = playerDetailForMedia(
    item = state.item,
    fallback = PlayerDetailMediaFallback(
        title = state.title,
        mediaType = state.mediaType,
        posterArtUrl = state.posterArtUrl,
        artworkUrl = state.artworkUrl,
        panelArtworkUrl = state.panelArtworkUrl,
        parentTitle = state.parentTitle,
        grandparentTitle = state.grandparentTitle,
        seasonIndex = state.seasonIndex,
        episodeIndex = state.episodeIndex,
        year = state.year,
        summary = state.summary,
        tagline = state.tagline,
        durationMs = state.durationMs,
        streamHeaders = state.streamHeaders,
    ),
    selectedVersionIndex = state.selectedVersionIndex,
    sourceRatingKey = state.sourceRatingKey,
)

/** What the player state knows when there is no full [MediaItem] (files, DLNA, a resumed session). */
internal data class PlayerDetailMediaFallback(
    val title: String,
    val mediaType: String,
    val posterArtUrl: String? = null,
    val artworkUrl: String? = null,
    val panelArtworkUrl: String? = null,
    val parentTitle: String? = null,
    val grandparentTitle: String? = null,
    val seasonIndex: Int? = null,
    val episodeIndex: Int? = null,
    val year: Int? = null,
    val summary: String? = null,
    val tagline: String? = null,
    val durationMs: Long? = null,
    val streamHeaders: Map<String, String> = emptyMap(),
)

internal fun playerDetailForMedia(
    item: MediaItem?,
    fallback: PlayerDetailMediaFallback,
    selectedVersionIndex: Int = 0,
    sourceRatingKey: String = item?.ratingKey.orEmpty(),
): PlayerDetailInfo {
    val type = item?.type ?: fallback.mediaType
    val music = isMusicDetailType(type)
    // Stream chips and the file name describe the version that is actually playing.
    val playing = item?.let {
        val version = it.mediaVersions.getOrNull(selectedVersionIndex) ?: it.mediaVersions.firstOrNull()
        it.copy(mediaVersions = listOfNotNull(version))
    }
    val cover = item?.let(::detailCoverUrl) ?: fallback.posterArtUrl?.takeIf { it.isNotBlank() }
        ?: fallback.artworkUrl?.takeIf { it.isNotBlank() }
    val eyebrow = when {
        music -> listOfNotNull(
            (item?.grandparentTitle ?: fallback.grandparentTitle)?.takeIf { it.isNotBlank() },
            (item?.parentTitle ?: fallback.parentTitle)?.takeIf { it.isNotBlank() },
        ).joinToString(" · ").takeIf { it.isNotBlank() }
        item == null && type == "episode" -> listOfNotNull(
            fallback.grandparentTitle?.takeIf { it.isNotBlank() },
            episodeCode(fallback.seasonIndex, fallback.episodeIndex),
        ).joinToString(" · ").takeIf { it.isNotBlank() }
        else -> null
    }
    return PlayerDetailInfo(
        osdPlayer = OsdPlayer.MEDIA,
        title = item?.title ?: fallback.title,
        logoUrl = item?.logoUrl,
        artworkUrl = cover,
        artworkFallbackUrls = listOfNotNull(fallback.artworkUrl, fallback.panelArtworkUrl)
            .filter { it.isNotBlank() && it != cover }.distinct(),
        artworkHeaders = fallback.streamHeaders.takeIf { item == null }.orEmpty(),
        artShape = if (music) PlayerDetailArtShape.SQUARE else PlayerDetailArtShape.POSTER,
        eyebrow = eyebrow,
        meta = listOfNotNull(
            (item?.year ?: fallback.year)?.toString(),
            formatDuration(item?.durationMs ?: fallback.durationMs),
        ),
        tagline = (item?.tagline ?: fallback.tagline)?.takeIf { it.isNotBlank() },
        overview = normalizePlayerDetailText(item?.summary) ?: normalizePlayerDetailText(fallback.summary),
        genres = item?.genres.orEmpty().take(5),
        item = playing,
        system = mediaSystemForDetail(sourceRatingKey),
        contentKey = (normalizePlayerDetailText(sourceRatingKey) ?: normalizePlayerDetailText(item?.ratingKey))
            ?.let { "media:$it" },
    )
}

/**
 * An X clip, like its post page: the account as title (posts have none), the handle above it,
 * date (and who reposted it) and duration, the post text with the quoted post, links to YouTube.
 */
internal fun playerDetailForX(
    post: com.ambient.tv.x.XPost,
    mediaIndex: Int,
    item: MediaItem?,
    selectedVersionIndex: Int = 0,
    formatDate: (Long) -> String = { com.ambient.tv.ui.common.relativePublishedLabel(it, withTime = true) },
): PlayerDetailInfo {
    val media = post.media.getOrNull(mediaIndex)
    val cover = media?.thumbnailUrl?.let { com.ambient.tv.x.xPhotoUrl(it, 1200) }
    val text = normalizePlayerDetailText(post.detailText())
    val playing = item?.let {
        val version = it.mediaVersions.getOrNull(selectedVersionIndex) ?: it.mediaVersions.firstOrNull()
        it.copy(mediaVersions = listOfNotNull(version))
    }
    return PlayerDetailInfo(
        osdPlayer = OsdPlayer.MEDIA,
        title = post.author.name,
        artworkUrl = cover ?: post.author.avatarUrl,
        artShape = when {
            cover == null -> PlayerDetailArtShape.SQUARE
            media != null && media.height > media.width -> PlayerDetailArtShape.POSTER
            else -> PlayerDetailArtShape.WIDE
        },
        eyebrow = post.author.handle,
        meta = listOfNotNull(
            post.repostedBy?.let { "↻ ${it.name}" },
            post.createdAtMs.takeIf { it > 0L }?.let(formatDate),
            formatDuration(media?.durationMs?.takeIf { it > 0L } ?: item?.durationMs),
        ),
        overview = text,
        youtubeLinks = playerDetailYouTubeLinks(text),
        item = playing,
        system = MediaSystem.X,
        contentKey = "media:" + com.ambient.tv.x.xClipKey(post.id, mediaIndex),
    )
}

private fun episodeCode(season: Int?, episode: Int?): String? = when {
    season != null && episode != null -> "S$season E$episode"
    episode != null -> "E$episode"
    else -> null
}

private fun mediaSystemForDetail(ratingKey: String): MediaSystem? =
    if (com.ambient.tv.x.XKeys.owns(ratingKey)) MediaSystem.X else
    if (com.ambient.tv.data.mymedia.MyMediaKeys.owns(ratingKey)) MediaSystem.MY_MEDIA else
    com.ambient.tv.connectivity.PlaybackServerUnreachable.mediaSystemForRatingKey(ratingKey)
        ?.takeIf { it == MediaSystem.PLEX || it == MediaSystem.JELLYFIN || it == MediaSystem.EMBY }

/** YouTube: channel, description and thumbnail of the playing video. */
internal fun playerDetailForYouTube(
    title: String,
    author: String?,
    channelTitle: String?,
    description: String?,
    imageUrl: String?,
    fallbackImageUrls: List<String>,
    isLive: Boolean,
    durationMs: Long,
    publishedDate: String? = null,
    publishedAtMs: Long? = null,
    formatDate: (Long) -> String = { com.ambient.tv.ui.common.relativePublishedLabel(it) },
    videoId: String? = null,
    channelId: String? = null,
): PlayerDetailInfo {
    val fallbackCovers = fallbackImageUrls.mapNotNull(::normalizePlayerDetailText).distinct()
    val cover = normalizePlayerDetailText(imageUrl) ?: fallbackCovers.firstOrNull()
    // A genuine source timestamp can be localized; a relative provider label stays relative.
    // Never turn a raw epoch string or an unknown date into a visible publication label.
    val publication = if (isLive) null else
        com.ambient.tv.youtube.youtubePublicationEpochMs(publishedAtMs)?.let(formatDate)
            ?: com.ambient.tv.youtube.youtubePublicationText(publishedDate)
    return PlayerDetailInfo(
        osdPlayer = OsdPlayer.YOUTUBE,
        title = title,
        artworkUrl = cover,
        artworkFallbackUrls = fallbackCovers.filter { it != cover },
        artShape = PlayerDetailArtShape.WIDE,
        eyebrow = normalizePlayerDetailText(channelTitle) ?: normalizePlayerDetailText(author),
        meta = if (isLive) emptyList() else listOfNotNull(publication, formatDuration(durationMs)),
        live = isLive,
        overview = normalizePlayerDetailText(description),
        youtubeLinks = buildList {
            channelId?.takeIf(String::isNotBlank)?.let {
                add(PlayerDetailYouTubeLink(
                    normalizePlayerDetailText(channelTitle) ?: normalizePlayerDetailText(author) ?: it,
                    it, PlayerDetailYouTubeLinkKind.CHANNEL_ID))
            }
            addAll(playerDetailYouTubeLinks(description).filterNot { link ->
                link.kind == PlayerDetailYouTubeLinkKind.VIDEO && link.value == videoId ||
                    link.kind == PlayerDetailYouTubeLinkKind.CHANNEL_ID && link.value == channelId
            })
        }.distinctBy { it.kind to it.value },
        system = MediaSystem.YOUTUBE,
        contentKey = normalizePlayerDetailText(videoId)?.takeIf { YOUTUBE_DETAIL_VIDEO_ID.matches(it) }
            ?.let { "youtube:$it" },
    )
}

private val YOUTUBE_DETAIL_VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")

private fun timeRange(start: Long, stop: Long, zone: ZoneId): String {
    val format = DateTimeFormatter.ofPattern("HH:mm")
    val from = Instant.ofEpochSecond(start).atZone(zone).format(format)
    val to = Instant.ofEpochSecond(stop).atZone(zone).format(format)
    return "$from–$to"
}

/** Live TV: the running programme from the EPG, with the next one below; or a recording. */
internal fun playerDetailForLiveTv(
    channel: LiveTvChannel?,
    now: LiveTvProgramme?,
    next: LiveTvProgramme?,
    recording: LiveTvRecording?,
    zone: ZoneId = ZoneId.systemDefault(),
): PlayerDetailInfo? {
    val channelLine = channel?.let { listOfNotNull(it.numberLabel, it.name).joinToString("  ") }
        ?.takeIf { it.isNotBlank() }
    if (recording != null) {
        val image = normalizePlayerDetailText(recording.imageUrl) ?: normalizePlayerDetailText(recording.fanartUrl)
        return PlayerDetailInfo(
            osdPlayer = OsdPlayer.LIVE_TV,
            title = recording.title,
            artworkUrl = image ?: channel?.iconUrl,
            artShape = if (image != null) PlayerDetailArtShape.WIDE else PlayerDetailArtShape.LOGO,
            eyebrow = channelLine ?: recording.channelName.takeIf { it.isNotBlank() },
            meta = listOfNotNull(
                timeRange(recording.startEpochSeconds, recording.stopEpochSeconds, zone),
                formatDuration((recording.stopEpochSeconds - recording.startEpochSeconds) * 1000L),
            ),
            tagline = recording.subtitle?.takeIf { it.isNotBlank() },
            overview = normalizePlayerDetailText(recording.description),
            system = MediaSystem.TVHEADEND,
            contentKey = normalizePlayerDetailText(recording.uuid)?.let { "recording:$it" },
        )
    }
    if (channel == null && now == null) return null
    val image = now?.imageUrl?.takeIf { it.isNotBlank() }
    return PlayerDetailInfo(
        osdPlayer = OsdPlayer.LIVE_TV,
        title = now?.title ?: channel?.name.orEmpty(),
        artworkUrl = image ?: channel?.iconUrl,
        artworkFallbackUrls = listOfNotNull(channel?.iconUrl).filter { image != null },
        artShape = if (image != null) PlayerDetailArtShape.WIDE else PlayerDetailArtShape.LOGO,
        eyebrow = channelLine,
        meta = now?.let {
            listOfNotNull(
                timeRange(it.startEpochSeconds, it.stopEpochSeconds, zone),
                formatDuration(it.durationSeconds * 1000L),
            )
        }.orEmpty(),
        live = true,
        tagline = now?.subtitle?.takeIf { it.isNotBlank() },
        overview = normalizePlayerDetailText(now?.description) ?: normalizePlayerDetailText(now?.summary),
        lines = listOfNotNull(next?.let {
            PlayerDetailLine(R.string.player_detail_next,
                "${timeRange(it.startEpochSeconds, it.stopEpochSeconds, zone)}  ${it.title}")
        }),
        system = MediaSystem.TVHEADEND,
        contentKey = liveTvDetailContentKey(channel, now),
    )
}

private fun liveTvDetailContentKey(channel: LiveTvChannel?, programme: LiveTvProgramme?): String? {
    val channelId = normalizePlayerDetailText(channel?.uuid) ?: normalizePlayerDetailText(programme?.channelUuid)
    val eventId = normalizePlayerDetailText(programme?.eventId)
    return when {
        channelId != null && eventId != null -> "live:$channelId:event:$eventId"
        channelId != null -> "live:$channelId"
        eventId != null -> "live:event:$eventId"
        else -> null
    }
}

/**
 * Live TV while a channel change is tuning: the new channel without any programme, never the old
 * channel's. The details stay published, so the Details button does not vanish while zapping.
 */
internal fun playerDetailForLiveTune(
    tuning: Boolean,
    target: LiveTvChannel?,
    channel: LiveTvChannel?,
    now: LiveTvProgramme?,
    next: LiveTvProgramme?,
    recording: LiveTvRecording?,
): PlayerDetailInfo? =
    if (tuning) playerDetailForLiveTv(target, null, null, null)
    else playerDetailForLiveTv(channel, now, next, recording)

/** Radio: station, current song and stream facts. */
internal fun playerDetailForRadio(
    stationName: String,
    nowPlaying: String?,
    artworkUrl: String?,
    artworkFallbackUrls: List<String>,
    artworkHeaders: Map<String, String>,
    stationInfo: String?,
    tags: List<String>,
    codec: String?,
    bitrateKbps: Int?,
    stationId: String? = null,
): PlayerDetailInfo = PlayerDetailInfo(
    osdPlayer = OsdPlayer.RADIO,
    title = stationName,
    artworkUrl = artworkUrl,
    artworkFallbackUrls = artworkFallbackUrls.filter { it != artworkUrl },
    artworkHeaders = artworkHeaders,
    artShape = PlayerDetailArtShape.SQUARE,
    eyebrow = stationInfo?.takeIf { it.isNotBlank() },
    live = true,
    lines = listOfNotNull(nowPlaying?.trim()?.takeIf { it.isNotEmpty() }?.let {
        PlayerDetailLine(R.string.player_detail_now_playing, it)
    }),
    genres = tags.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(5),
    chips = listOfNotNull(
        codec?.trim()?.takeIf { it.isNotEmpty() }?.uppercase(),
        bitrateKbps?.takeIf { it > 0 }?.let { "$it kbps" },
    ),
    system = MediaSystem.RADIO,
    contentKey = normalizePlayerDetailText(stationId)?.let { "radio:$it" },
)

/** Short post texts that fit the title line are not repeated as a description. */
internal const val TELEGRAM_DETAIL_REPEAT_MAX_CHARS = 60

private val TELEGRAM_FORMAT_EXTENSIONS = setOf("mp4", "mkv", "webm", "mov", "avi", "mp3", "flac", "ogg", "opus", "m4a", "wav")

/**
 * Telegram (Monogram): only what the post itself carries — channel, date, runtime, picture size,
 * file and the full post text. Telegram has no year, genres, cast or ratings, so those stay empty
 * and the dialog hides their sections.
 */
internal fun playerDetailForTelegram(
    media: com.ambient.tv.data.telegram.TelegramMedia,
    channel: com.ambient.tv.data.telegram.TelegramChannel?,
    formatDate: (Long) -> String,
    formatSize: (Long) -> String,
    playerDurationMs: Long = 0L,
): PlayerDetailInfo {
    val kind = media.kind
    // A post with a preview shows its real thumbnail; without one the channel picture is the logo.
    val cover = media.previewUrl?.takeIf { it.isNotBlank() }?.let { media.cardImageUrl }
    val channelImage = channel?.takeIf { it.chatId == media.chatId }?.avatarUrl
    val visual = kind == com.ambient.tv.data.telegram.TelegramMediaKind.VIDEO ||
        kind == com.ambient.tv.data.telegram.TelegramMediaKind.PHOTO
    val width = media.width.takeIf { visual && it > 0 }
    val height = media.height.takeIf { visual && it > 0 }
    val shape = when {
        cover == null -> PlayerDetailArtShape.LOGO
        kind == com.ambient.tv.data.telegram.TelegramMediaKind.AUDIO -> PlayerDetailArtShape.SQUARE
        width != null && height != null && height > width -> PlayerDetailArtShape.POSTER
        else -> PlayerDetailArtShape.WIDE
    }
    val title = media.title.trim().ifEmpty { media.channel }
    val text = media.summary?.trim()?.takeIf { it.isNotEmpty() }
    // The title is the beginning of the post text; a short post would only repeat it.
    val overview = text?.takeUnless { it == title && it.length <= TELEGRAM_DETAIL_REPEAT_MAX_CHARS && '\n' !in it }
    val duration = media.durationMs.takeIf { it > 0 }
        ?: playerDurationMs.takeIf { it > 0 && kind != com.ambient.tv.data.telegram.TelegramMediaKind.PHOTO }
    val fileName = media.fileName?.trim()?.takeIf { it.isNotEmpty() && it != title }
    val resolution = playerResolutionLabel(width, height)
    val exactSize = if (width != null && height != null) "${width}×${height}" else null
    val format = media.fileName?.substringAfterLast('.', "")?.lowercase()
        ?.takeIf { it in TELEGRAM_FORMAT_EXTENSIONS }?.uppercase()
    return PlayerDetailInfo(
        osdPlayer = OsdPlayer.MEDIA,
        title = title,
        artworkUrl = cover ?: channelImage,
        artworkFallbackUrls = listOfNotNull(channelImage).filter { cover != null && it != cover },
        artShape = shape,
        eyebrow = normalizePlayerDetailText(channel?.takeIf { it.chatId == media.chatId }?.title)
            ?: normalizePlayerDetailText(media.channel),
        meta = listOfNotNull(
            media.publishedAtMs.takeIf { it > 0 }?.let(formatDate),
            formatDuration(duration),
        ),
        overview = normalizePlayerDetailText(overview),
        youtubeLinks = playerDetailYouTubeLinks(overview),
        lines = listOfNotNull(fileName?.let { PlayerDetailLine(R.string.photos_info_file, it) }),
        chips = listOfNotNull(
            resolution,
            exactSize?.takeIf { it != resolution },
            format,
            media.fileSize.takeIf { it > 0 }?.let(formatSize),
        ),
        system = MediaSystem.TELEGRAM,
        contentKey = media.mediaKey,
    )
}


private val PLAYER_DETAIL_YOUTUBE_URL = Regex("""(?i)(?<![a-z0-9_.-])(?:https?://)?(?:www\.|m\.)?(?:youtube\.com|youtu\.be)/[^\s<>"']+""")
private val PLAYER_DETAIL_YOUTUBE_VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")
private val PLAYER_DETAIL_YOUTUBE_CHANNEL_ID = Regex("UC[A-Za-z0-9_-]{20,}")

/** A Telegram link: by chat id ([chatId]) or by public name ([username], resolved when opened). */
internal data class PlayerDetailTelegramLink(
    val label: String,
    val chatId: Long?,
    val messageId: Int?,
    val username: String? = null,
)

private val PLAYER_DETAIL_TELEGRAM_URL =
    Regex("""(?i)(?<![a-z0-9_.-])(?:https?://)?(?:t\.me|telegram\.me)/c/(\d{5,15})(?:/(\d{1,10}))?(?![\w-])""")
// t.me/<name>[/<post>] and the web preview t.me/s/<name>; invite, sticker and share paths are no channels.
private val PLAYER_DETAIL_TELEGRAM_NAME_URL =
    Regex("""(?i)(?<![a-z0-9_.-])(?:https?://)?(?:t\.me|telegram\.me)/(?:s/)?([a-z][a-z0-9_]{3,31})(?:/(\d{1,10}))?(?![\w/+-])""")
private val TELEGRAM_RESERVED_PATHS = setOf("joinchat", "addstickers", "addemoji", "share", "proxy", "socks",
    "iv", "login", "setlanguage", "addtheme", "confirmphone", "contact", "invoice", "boost", "addlist")

/**
 * Telegram links in a description: by chat id (t.me/c/<id>[/<post>]), opened directly, and
 * public channels (t.me/<name>[/<post>]), whose name Monogram resolves when the link is opened.
 */
internal fun playerDetailTelegramLinks(text: String?): List<PlayerDetailTelegramLink> =
    PLAYER_DETAIL_TELEGRAM_URL.findAll(text.orEmpty()).mapNotNull { match ->
        // Channel ids in links lack the -100 prefix TDLib uses for supergroups and channels.
        val chatId = "-100${match.groupValues[1]}".toLongOrNull() ?: return@mapNotNull null
        PlayerDetailTelegramLink(match.value, chatId, match.groupValues[2].toIntOrNull())
    }.plus(PLAYER_DETAIL_TELEGRAM_NAME_URL.findAll(text.orEmpty()).mapNotNull { match ->
        val name = match.groupValues[1]
        if (name.lowercase() in TELEGRAM_RESERVED_PATHS) return@mapNotNull null
        PlayerDetailTelegramLink(match.value, null, match.groupValues[2].toIntOrNull(), username = name)
    }).distinctBy { Triple(it.chatId, it.username?.lowercase(), it.messageId) }.toList()

/** YouTube URLs in SmartTube descriptions and Monogram post text, safe against lookalike hosts. */
internal fun playerDetailYouTubeLinks(text: String?): List<PlayerDetailYouTubeLink> =
    PLAYER_DETAIL_YOUTUBE_URL.findAll(text.orEmpty()).mapNotNull { match ->
        val raw = match.value.trimEnd('.', ',', ';', ':', ')', ']', '}')
        val value = if (raw.startsWith("http", ignoreCase = true)) raw else "https://$raw"
        val uri = runCatching { java.net.URI(value) }.getOrNull() ?: return@mapNotNull null
        val host = uri.host?.lowercase() ?: return@mapNotNull null
        if (host !in setOf("youtube.com", "www.youtube.com", "m.youtube.com", "youtu.be", "www.youtu.be")) return@mapNotNull null
        val path = uri.path.orEmpty().trim('/')
        val videoId = when {
            host.endsWith("youtu.be") -> path.substringBefore('/')
            path == "watch" -> uri.rawQuery.orEmpty().split('&')
                .firstOrNull { it.startsWith("v=") }?.substringAfter('=')
            path.startsWith("shorts/") || path.startsWith("live/") || path.startsWith("embed/") ->
                path.substringAfter('/').substringBefore('/')
            else -> null
        }?.takeIf(PLAYER_DETAIL_YOUTUBE_VIDEO_ID::matches)
        if (videoId != null) {
            PlayerDetailYouTubeLink(raw, videoId, PlayerDetailYouTubeLinkKind.VIDEO)
        } else {
            val channelId = path.takeIf { it.startsWith("channel/") }?.substringAfter("channel/")
                ?.substringBefore('/')?.takeIf(PLAYER_DETAIL_YOUTUBE_CHANNEL_ID::matches)
            if (channelId != null) PlayerDetailYouTubeLink(raw, channelId, PlayerDetailYouTubeLinkKind.CHANNEL_ID)
            else {
                val query = when {
                    path.startsWith("@") -> path.substringBefore('/').removePrefix("@")
                    path.startsWith("c/") || path.startsWith("user/") ->
                        path.substringAfter('/').substringBefore('/')
                    else -> null
                }?.takeIf(String::isNotBlank)
                query?.let { PlayerDetailYouTubeLink(raw, it, PlayerDetailYouTubeLinkKind.CHANNEL_QUERY) }
            }
        }
    }.distinctBy { it.kind to it.value }.toList()
