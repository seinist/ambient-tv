package com.ambient.tv.ui.navigation

import android.net.Uri

object Destinations {
    const val SETUP_COMPLETE = "setup_complete/{destination}"
    fun setupComplete(destination: String) = "setup_complete/${Uri.encode(destination)}"
    const val INITIAL_SETUP = "initial_setup"
    const val SETUP_SETTINGS = "setup_settings/{category}"
    const val SERVER_SELECT = "server_select"
    const val FILES = "files_browse"
    const val FILE_SOURCE = "files_source/{sourceId}"
    const val PHOTO_VIEWER = "photo_viewer"
    const val GAME_DETAIL = "game_detail/{fileId}"
    fun gameDetail(fileId: String) = "game_detail/${Uri.encode(fileId)}"
    const val GAME_PLAYER = "game_player/{fileId}?system={system}&fresh={fresh}&experiment={experiment}"
    fun gamePlayer(fileId: String, systemId: String? = null, fresh: Boolean = false, experiment: String? = null): String {
        val query = listOfNotNull(systemId?.let { "system=${Uri.encode(it)}" }, "fresh=true".takeIf { fresh },
            experiment?.let { "experiment=${Uri.encode(it)}" })
        return "game_player/${Uri.encode(fileId)}" + query.joinToString("&").takeIf { it.isNotEmpty() }?.let { "?$it" }.orEmpty()
    }
    const val FILE_FAVORITES = "files_favorites"
    const val FILE_RECENT = "files_recent"
    const val FILE_CONTINUE = "files_continue"
    const val DLNA = "dlna"
    const val DLNA_SERVER = "dlna/{serverId}"
    const val HOME = "home"
    const val WEATHER = "weather"
    const val WEATHER_PLAYER = "weather_player/{kind}/{providerId}?zoom={zoom}&frame={frame}"
    fun weatherPlayer(kind: String, providerId: String, zoom: Int, frameEpochMillis: Long): String =
        "weather_player/${Uri.encode(kind)}/${Uri.encode(providerId)}?zoom=$zoom&frame=$frameEpochMillis"
    const val PLEX = "plex"
    const val JELLYFIN = "jellyfin"
    const val EMBY = "emby"
    /** My Media overview; its libraries open as [SECTION] like the servers' libraries. */
    const val MY_MEDIA = "my_media"
    const val SEARCH = "search"
    const val SETTINGS = "settings"
    const val LIVE_TV = "live_tv"
    const val LIVE_TV_SECTION = "live_tv/{tab}?sourceId={sourceId}"
    const val YOUTUBE = "youtube"
    const val TELEGRAM = "telegram"
    const val TELEGRAM_SECTION = "telegram_section/{sectionKey}"
    /** X: "following" is the system's start page; other sections and accounts are "x_section/<key>". */
    const val X = "x"
    const val X_SECTION = "x_section/{sectionKey}"
    fun xSection(key: String) = if (key == "following") X else "x_section/${Uri.encode(key)}"
    const val X_DETAIL = "x_detail/{postId}?index={index}&queue={queue}"
    fun xDetail(postId: String, index: Int, queue: String?) =
        "x_detail/${Uri.encode(postId)}?index=$index" + queue?.let { "&queue=${Uri.encode(it)}" }.orEmpty()
    const val TELEGRAM_PLAYER = "telegram_player/{chatId}/{messageId}?queue={queue}"
    const val TELEGRAM_DETAIL = "telegram_detail/{chatId}/{messageId}?queue={queue}"
    const val TRAILERS = "trailers"
    const val TRAILER_FEED = "trailers/feed/{feedKey}"
    const val ITEM_TRAILERS = "trailers/item/{ratingKey}"
    fun itemTrailers(ratingKey: String) = "trailers/item/${Uri.encode(ratingKey)}"
    const val TMDB_TRAILERS = "trailers/tmdb/{mediaType}/{tmdbId}"
    fun tmdbTrailers(mediaType: String, tmdbId: Int) = "trailers/tmdb/${Uri.encode(mediaType)}/$tmdbId"
    const val YOUTUBE_FEED = "youtube_feed/{feedKey}"
    const val SPOTIFY = "spotify"
    const val MOONLIGHT = "moonlight"
    const val MOONLIGHT_SECTION = "moonlight/{sectionKey}"
    fun moonlightSection(section: String) = if (section == "all") MOONLIGHT
        else "moonlight/" + Uri.encode(section)
    const val MOONLIGHT_DETAIL = "moonlight_detail/{hostId}/{appId}"
    fun moonlightDetail(hostId: String, appId: Int) =
        "moonlight_detail/" + Uri.encode(hostId) + "/" + appId
    const val ROMM = "romm"
    const val ROMM_SECTION = "romm/{sectionKey}"
    fun rommSection(key: String) = if (key == "all") ROMM else "romm/${Uri.encode(key)}"
    const val ROMM_DETAIL = "romm_detail/{fileId}"
    fun rommDetail(fileId: String) = "romm_detail/${Uri.encode(fileId)}"
    const val GAME_LIBRARY = "game_library"
    const val GAME_LIBRARY_SECTION = "game_library/{sectionKey}"
    fun gameLibrarySection(key: String) = if (key == "all") GAME_LIBRARY else "game_library/${Uri.encode(key)}"
    const val RADIO = "radio"
    const val RADIO_SECTION = "radio_section/{sectionKey}"
    const val RADIO_PLAYER = "radio_player"
    const val RADIO_DETAIL = "radio_detail/{stationId}"
    const val SPOTIFY_SECTION = "spotify_section/{sectionKey}"
    const val SPOTIFY_DETAIL = "spotify_detail/{type}/{id}"
    const val SPOTIFY_PLAYER = "spotify_player?uri={uri}"
    const val YOUTUBE_DETAIL = "youtube_detail/{videoId}?browseSession={browseSession}"
    const val YOUTUBE_CHANNEL = "youtube_channel/{channelId}?title={title}&avatar={avatar}"
    const val YOUTUBE_PLAYER = "youtube_player/{videoId}?trailer={trailer}&browseSession={browseSession}"
    const val TVH_PLAYER = "tvh_player/{kind}/{id}?sourceId={sourceId}"
    const val DETAIL = "detail/{ratingKey}?collectionId={collectionId}&collectionSort={collectionSort}"
    const val PLAYER = "player/{ratingKey}?mediaIndex={mediaIndex}&restart={restart}&collectionId={collectionId}&collectionSort={collectionSort}&detailOrigin={detailOrigin}&explicitVersion={explicitVersion}&versionSourceKey={versionSourceKey}&versionSourceIndex={versionSourceIndex}&versionSourceId={versionSourceId}"
    const val SECTION = "section/{sectionKey}"
    const val FILTERED_BROWSE = "browse/{kind}/{filterId}/{title}"
    const val DETAIL_FILTERED_BROWSE = "detail_browse/{kind}/{filterId}/{title}"

    /** NavDestination route patterns, not the concrete URLs passed to navigate(). */
    fun isDetailRoute(route: String?): Boolean =
        route == GAME_DETAIL || route == ROMM_DETAIL || route == DETAIL || route == YOUTUBE_DETAIL || route == SPOTIFY_DETAIL || route == TELEGRAM_DETAIL || route == X_DETAIL || route == RADIO_DETAIL

    fun setupSettings(category: String) = "setup_settings/${Uri.encode(category)}"
    fun detail(ratingKey: String, collectionId: String? = null, collectionSort: String? = null) = buildString {
        append("detail/").append(Uri.encode(ratingKey))
        collectionId?.let {
            append("?collectionId=").append(it)
            append("&collectionSort=").append(Uri.encode(collectionSort.orEmpty()))
        }
    }
    fun fileSource(sourceId: String) = "files_source/${Uri.encode(sourceId)}"
    fun dlnaServer(serverId: String) = "dlna/${Uri.encode(serverId)}"
    fun youtubeFeed(feedKey: String) = "youtube_feed/${Uri.encode(feedKey)}"
    fun telegramSection(key: String) = if (key == "recent") TELEGRAM else "telegram_section/${Uri.encode(key)}"
    /** [queue]: token of the page's player queue (TelegramPlaybackContext); null plays one post. */
    fun telegramPlayer(chatId: Long, messageId: Int, queue: Long? = null) =
        "telegram_player/$chatId/$messageId" + queue?.let { "?queue=$it" }.orEmpty()
    fun telegramDetail(chatId: Long, messageId: Int, queue: Long? = null) =
        "telegram_detail/$chatId/$messageId" + queue?.let { "?queue=$it" }.orEmpty()
    /** SmartTube's root route shows the chosen start section; every other section has its feed route. */
    fun youtubeSection(feedKey: String, startFeedKey: String) = if (feedKey == startFeedKey) YOUTUBE else youtubeFeed(feedKey)
    fun trailerFeed(feedKey: String) = "trailers/feed/${Uri.encode(feedKey)}"
    fun spotifySection(sectionKey: String) = "spotify_section/${Uri.encode(sectionKey)}"
    fun radioSection(sectionKey: String) =
        if (sectionKey == "popular") RADIO else "radio_section/${Uri.encode(sectionKey)}"
    fun radioDetail(stationId: String) = "radio_detail/${Uri.encode(stationId)}"
    fun youtubeDetail(videoId: String, browseSession: Long? = null) =
        "youtube_detail/${Uri.encode(videoId)}" + browseSession?.let { "?browseSession=$it" }.orEmpty()
    fun youtubeChannel(channelId: String, title: String? = null, avatarUrl: String? = null) =
        "youtube_channel/${Uri.encode(channelId)}?title=${Uri.encode(title.orEmpty())}&avatar=${Uri.encode(avatarUrl.orEmpty())}"
    fun spotifyDetail(type: String, id: String) = "spotify_detail/${Uri.encode(type)}/${Uri.encode(id)}"
    fun spotifyPlayer(uri: String? = null) = if (uri.isNullOrBlank()) "spotify_player" else "spotify_player?uri=${Uri.encode(uri)}"
    fun youtubePlayer(videoId: String, browseSession: Long? = null) =
        "youtube_player/${Uri.encode(videoId)}" + browseSession?.let { "?browseSession=$it" }.orEmpty()
    fun trailerPlayer(videoId: String) = trailerPlayer(videoId, null)
    fun trailerPlayer(videoId: String, browseSession: Long?) =
        "${youtubePlayer(videoId)}?trailer=true" + browseSession?.let { "&browseSession=$it" }.orEmpty()
    fun liveTvSection(tab: String, sourceId: String? = null) = "live_tv/${Uri.encode(tab)}" + sourceQuery(sourceId)
    fun tvhPlayer(kind: String, id: String, sourceId: String? = null) = "tvh_player/$kind/${Uri.encode(id)}" + sourceQuery(sourceId)
    private fun sourceQuery(id: String?) = id?.takeIf { it.isNotBlank() }?.let { "?sourceId=${Uri.encode(it)}" }.orEmpty()
    fun player(
        ratingKey: String,
        mediaIndex: Int = 0,
        restart: Boolean = false,
        collectionId: String? = null,
        collectionSort: String? = null,
        /** Set when an episode was started from a detail page, so leaving the player can open that episode. */
        detailOrigin: Boolean = false,
        /** A click on a physical version in Detail must not be replaced by display Auto selection. */
        explicitVersion: Boolean = false,
        versionSourceKey: String? = null,
        versionSourceIndex: Int? = null,
        versionSourceId: String? = null,
    ) = buildString {
        append("player/").append(Uri.encode(ratingKey))
        append("?mediaIndex=").append(mediaIndex)
        append("&restart=").append(restart)
        collectionId?.let {
            append("&collectionId=").append(it)
            append("&collectionSort=").append(Uri.encode(collectionSort.orEmpty()))
        }
        if (detailOrigin) append("&detailOrigin=true")
        if (explicitVersion) {
            append("&explicitVersion=true")
            versionSourceKey?.let { append("&versionSourceKey=").append(Uri.encode(it)) }
            versionSourceIndex?.let { append("&versionSourceIndex=").append(it) }
            versionSourceId?.let { append("&versionSourceId=").append(Uri.encode(it)) }
        }
    }
    fun section(sectionKey: String) = "section/${Uri.encode(sectionKey)}"
    fun filteredBrowse(kind: String, filterId: String, title: String) = "browse/$kind/${Uri.encode(filterId)}/${Uri.encode(title)}"
    fun detailFilteredBrowse(kind: String, filterId: String, title: String) =
        "detail_browse/$kind/${Uri.encode(filterId)}/${Uri.encode(title)}"
}
