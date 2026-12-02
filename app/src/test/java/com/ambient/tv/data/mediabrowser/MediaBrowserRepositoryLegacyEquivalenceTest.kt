package com.ambient.tv.data.mediabrowser

import android.app.Application
import com.ambient.tv.connectivity.HostConnectivity
import com.ambient.tv.data.browse.BrowseDiskStore
import com.ambient.tv.data.browse.BrowseReconnects
import com.ambient.tv.data.browse.BrowseScopes
import com.ambient.tv.data.dlna.DlnaStore
import com.ambient.tv.data.emby.EmbyApiService
import com.ambient.tv.data.emby.EmbyMediaCache
import com.ambient.tv.data.emby.EmbyRepository
import com.ambient.tv.data.emby.EmbyUrlBuilder
import com.ambient.tv.data.jellyfin.JellyfinApiService
import com.ambient.tv.data.jellyfin.JellyfinMediaCache
import com.ambient.tv.data.jellyfin.JellyfinRepository
import com.ambient.tv.data.jellyfin.JellyfinUrlBuilder
import com.ambient.tv.data.legacyrepo.emby.EmbyRepository as OldEmbyRepository
import com.ambient.tv.data.legacyrepo.jellyfin.JellyfinRepository as OldJellyfinRepository
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.data.local.TokenStore
import com.ambient.tv.data.local.memoryPreferences
import com.ambient.tv.domain.model.ArtworkKind
import com.ambient.tv.domain.model.EmbyServerProfile
import com.ambient.tv.domain.model.JellyfinServerProfile
import com.ambient.tv.domain.model.LibraryRecommendation
import com.ambient.tv.domain.repository.MediaRepository
import com.ambient.tv.ui.performance.PerformanceProfileResolver
import com.ambient.tv.wol.WakeMachines
import javax.inject.Provider
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import okhttp3.Dispatcher
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

/**
 * Temporary proof for the shared Emby/Jellyfin repository: the two repositories it replaced are
 * kept verbatim under data.legacyrepo. Old and new talk to the same pretend server through the
 * real Retrofit interfaces and must send the same requests and return the same results.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE, application = Application::class)
class MediaBrowserRepositoryLegacyEquivalenceTest {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true; coerceInputValues = true }

    /** Answers from the request alone, so the same request always gets the same reply. */
    private class FakeServer(private val mode: String) : Interceptor {
        val requests: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf<String>())

        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            val sent = request.body?.let { body -> okio.Buffer().also { body.writeTo(it) }.readUtf8() }.orEmpty()
            val headers = request.headers.joinToString(",") { "${it.first}=${it.second}" }
            requests += "${request.method} ${request.url.encodedPath}?${request.url.encodedQuery.orEmpty()} [$headers] $sent"
            val (code, text) = reply(request.method, request.url.encodedPath, request.url)
            return Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message(if (code == 200) "OK" else "Refused")
                .body(text.toResponseBody("application/json".toMediaType())).build()
        }

        private fun String.q() = replace('\'', '"')

        private fun reply(method: String, path: String, url: HttpUrl): Pair<Int, String> {
            if (mode == "failing") return 500 to "{}"
            // Endpoints that exist only on current servers; older ones answer 404 or 405.
            val current = Regex("^/(UserPlayedItems|UserItems)/.*|^/Items/[^/]+/LocalTrailers$|^/MediaSegments/.*|^/Audio/[^/]+/Lyrics$")
            if (current.matches(path)) when (mode) {
                "old server" -> return 404 to "{}"
                "refusing" -> return 405 to "{}"
                "broken current" -> return 500 to "{}"
            }
            return 200 to when {
                path.endsWith("/System/Info/Public") -> "{'Id':'server-1','Version':'4.8.0.1','ServerName':'Den'}".q()
                path.endsWith("/Views") || path == "/UserViews" -> ("{'Items':[{'Id':'lib-movies','Name':'Movies','CollectionType':'movies','ImageTags':{'Primary':'v1'}}," +
                    "{'Id':'lib-shows','Name':'Shows','CollectionType':'tvshows'},{'Id':'lib-mixed','Name':'Mixed','CollectionType':'mixed'}," +
                    "{'Id':'lib-music','Name':'Music','CollectionType':'music'},{'Id':'lib-photos','Name':'Photos','CollectionType':'photos'},{'Id':'lib-none','Name':'Plain'}],'TotalRecordCount':6}").q()
                path.endsWith("/LocalTrailers") -> "[${item("trailer-1")},${item("trailer-2")}]"
                path.endsWith("/PlaybackInfo") -> ("{'MediaSources':[{'Id':'src-1','TranscodingUrl':'/videos/movie-1/master.m3u8?DeviceId=x&MediaSourceId=src-1'}," +
                    "{'Id':'src-2'}],'PlaySessionId':'play-1'}").q()
                path.endsWith("/RemoteImages") -> "{'Images':[{'Url':''},{'Url':'http://img.test/backdrop.jpg','ProviderName':'Provider'}],'TotalRecordCount':2,'Providers':['Provider']}".q()
                path.endsWith("/Images") -> "[]"
                path.contains("/RemoteSearch/") -> "[]"
                path.startsWith("/MediaSegments/") -> ("{'Items':[{'Type':'Intro','StartTicks':100000000,'EndTicks':900000000}," +
                    "{'Type':'Outro','StartTicks':60000000000,'EndTicks':70000000000},{'Type':'Recap','StartTicks':-1,'EndTicks':5}]}").q()
                path.endsWith("/Lyrics") -> "{'Lyrics':[{'Text':'first line','Start':10000000},{'Text':'second line'}]}".q()
                Regex("^/Users/[^/]+$").matches(path) -> "{'Id':'user-1','Name':'Ada','Policy':{'IsAdministrator':true}}".q()
                method != "GET" -> "{}"
                path.endsWith("/Genres") -> "{'Items':[{'Id':'g1','Name':'Drama'},{'Id':'g2','Name':''},{'Id':'g3','Name':'Comedy'}]}".q()
                Regex("^(/Users/[^/]+)?/Items/[^/]+$").matches(path) && !path.endsWith("/Resume") -> item(path.substringAfterLast('/'))
                else -> list(path, url)
            }
        }

        private fun list(path: String, url: HttpUrl): String {
            if ((url.queryParameter("startIndex")?.toIntOrNull() ?: 0) > 0) return "{'Items':[],'TotalRecordCount':3}".q()
            val types = url.queryParameter("includeItemTypes").orEmpty()
            val parent = url.queryParameter("parentId").orEmpty()
            val ids = when {
                path.endsWith("/ThemeSongs") -> listOf("theme-1")
                path.endsWith("/NextUp") -> listOf("ep-4")
                path.endsWith("/Resume") -> listOf("movie-2", "ep-2")
                path.endsWith("/Similar") -> listOf("movie-1", "movie-3")
                types == "BoxSet" -> listOf("box-1", "box-2")
                parent.startsWith("box-") -> listOf("movie-1", "show-1")
                parent.startsWith("album-") -> listOf("track-1", "track-2", "track-3")
                parent.startsWith("season-") || parent.startsWith("show-") || "Episode" in types -> listOf("ep-3", "ep-1", "ep-2")
                else -> listOf("movie-1", "movie-2", "show-1")
            }
            return "{'Items':[${ids.joinToString(",") { item(it) }}],'TotalRecordCount':${ids.size}}".q()
        }

        private fun item(id: String): String {
            val number = id.substringAfterLast('-').toIntOrNull() ?: 0
            return when {
                id.startsWith("movie") -> ("{'Id':'$id','Name':'Movie $id','Type':'Movie','RunTimeTicks':72000000000,'ProductionYear':1999,'OfficialRating':'PG','CommunityRating':7.5," +
                    "'ImageTags':{'Primary':'p1','Logo':'l1'},'BackdropImageTags':['b1'],'Genres':['Drama'],'ProviderIds':{'Tmdb':'603','Imdb':'tt0133093'}," +
                    "'People':[{'Id':'person-1','Name':'Ada','Role':'Lead','Type':'Actor','PrimaryImageTag':'pt'},{'Name':'Dir','Type':'Director'}]," +
                    "'UserData':{'PlaybackPositionTicks':600000000,'PlayCount':${if (number == 2) 2 else 0},'Played':${number == 2},'LastPlayedDate':'2024-03-05T12:34:56.0000000Z'}," +
                    "'MediaSources':[{'Id':'src-1','Path':'/media/$id.mkv','Container':'mkv','Bitrate':8000000,'Width':3840,'Height':2160,'MediaStreams':[" +
                    "{'Index':0,'Type':'Video','Codec':'hevc','VideoRangeType':'HDR10','BitDepth':10},{'Index':1,'Type':'Audio','Codec':'eac3','Language':'eng','Channels':6,'IsDefault':true}," +
                    "{'Index':2,'Type':'Audio','Codec':'aac','Language':'ger','Channels':2},{'Index':3,'Type':'Subtitle','Codec':'srt','Language':'ger','IsExternal':true}," +
                    "{'Index':4,'Type':'Subtitle','Codec':'ass','Language':'eng','IsForced':true,'DeliveryUrl':'/Videos/$id/src-1/Subtitles/4/Stream.ass'}]},{'Id':'src-2','Container':'mp4'}]," +
                    "'Chapters':[{'StartPositionTicks':0,'Name':'Start','ImageTag':'c0'},{'MarkerType':'IntroStart','StartPositionTicks':600000000},{'MarkerType':'IntroEnd','StartPositionTicks':1200000000}," +
                    "{'MarkerType':'Chapter','StartPositionTicks':3000000000,'Name':'Two'},{'MarkerType':'CreditsStart','StartPositionTicks':70000000000},{'StartPositionTicks':-1,'Name':'Unknown'}]," +
                    "'Trickplay':{'src-1':{'320':{'Width':320,'Height':180,'TileWidth':10,'TileHeight':10,'ThumbnailCount':100,'Interval':10000}," +
                    "'640':{'Width':640,'Height':360,'TileWidth':5,'TileHeight':5,'ThumbnailCount':50,'Interval':10000},'160':null},'src-2':null}}").q()
                id.startsWith("ep") -> ("{'Id':'$id','Name':'Episode $number','Type':'Episode','IndexNumber':$number,'ParentIndexNumber':1,'SeriesId':'show-1','SeasonId':'season-1'," +
                    "'ParentId':'season-1','SeriesName':'Show','SeasonName':'Season 1','RunTimeTicks':18000000000,'SeriesPrimaryImageTag':'sp'," +
                    "'UserData':{'PlaybackPositionTicks':${if (number == 2) 300000000 else 0},'Played':${number == 1},'PlayCount':${if (number == 1) 1 else 0}}," +
                    "'MediaSources':[{'Id':'src-$id','Container':'mkv','MediaStreams':[{'Index':0,'Type':'Video','Codec':'h264'},{'Index':1,'Type':'Audio','Codec':'ac3','Language':'eng'}]}]}").q()
                id.startsWith("show") -> "{'Id':'$id','Name':'Show','Type':'Series','RecursiveItemCount':10,'ChildCount':2,'UserData':{'UnplayedItemCount':4,'Played':false},'ImageTags':{'Primary':'s1'}}".q()
                id.startsWith("season") -> "{'Id':'$id','Name':'Season 1','Type':'Season','IndexNumber':1,'SeriesId':'show-1','ParentId':'show-1','SeriesName':'Show'}".q()
                id.startsWith("box") -> "{'Id':'$id','Name':'Collection $number','Type':'BoxSet'}".q()
                id.startsWith("track") -> "{'Id':'$id','Name':'Track $number','Type':'Audio','IndexNumber':$number,'ParentId':'album-1','RunTimeTicks':1800000000}".q()
                id.startsWith("theme") -> "{'Id':'$id','Name':'Theme','Type':'Audio'}".q()
                else -> "{'Id':'$id','Name':'Other $id','Type':'Movie','Width':1920,'Height':1080}".q()
            }
        }
    }

    private class Side(val repository: MediaRepository, val server: FakeServer)

    /**
     * Runs each request where it is started. Parallel requests on real threads would be recorded
     * in a different order, and a failing one would cancel a different set of siblings, on every run.
     */
    private class InlineExecutor : java.util.concurrent.AbstractExecutorService() {
        @Volatile private var stopped = false
        override fun execute(command: Runnable) = command.run()
        override fun shutdown() { stopped = true }
        override fun shutdownNow(): MutableList<Runnable> { stopped = true; return mutableListOf() }
        override fun isShutdown(): Boolean = stopped
        override fun isTerminated(): Boolean = stopped
        override fun awaitTermination(timeout: Long, unit: java.util.concurrent.TimeUnit): Boolean = true
    }

    private fun preferences(): AppPreferences {
        val storage = memoryPreferences()
        // The device id is random per installation and is part of some addresses.
        storage.edit().putString("client_identifier", "device-1").commit()
        return AppPreferences(storage)
    }

    private fun reconnects(preferences: AppPreferences): BrowseReconnects {
        val dlna = DlnaStore(memoryPreferences())
        return BrowseReconnects(
            RuntimeEnvironment.getApplication(), preferences, HostConnectivity(preferences, dlna, WakeMachines(preferences, dlna)),
            Provider { error("unused") }, Provider { error("unused") }, Provider { error("unused") }, Provider { error("unused") }, Provider { error("unused") },
            Provider { error("unused") }, Provider { error("unused") }, Provider { error("unused") }, Provider { error("unused") },
        )
    }

    private fun op(name: String, block: suspend (MediaRepository) -> Any?): Pair<String, suspend (MediaRepository) -> Any?> = name to block

    /** Every public call of the repository, in an order a session could produce. [p] is the id prefix. */
    private fun script(p: String): List<Pair<String, suspend (MediaRepository) -> Any?>> {
        val libraries = listOf("${p}lib-movies", "${p}lib-shows", "${p}lib-mixed", "${p}lib-music")
        val movie = "${p}movie-1"
        val steps = mutableListOf(
            op("identity") { it.getIdentity() },
            op("cached sections before") { it.cachedLibrarySections() },
            op("sections") { it.getLibrarySections() },
            op("sections again") { it.getLibrarySections() },
            op("cached section") { it.cachedLibrarySection(libraries[1]) },
            op("on deck") { it.getOnDeck() },
            op("cached on deck") { it.cachedOnDeck() },
            op("section items") { repository ->
                val pages = mutableListOf<Int>()
                val all = repository.getSectionItems(libraries[0]) { page -> pages += page.size }
                "$pages $all"
            },
            op("cached section items") { it.cachedSectionItems(libraries[0]) },
            op("enrich collections") { it.enrichCollections(it.cachedSectionItems(libraries[0]).orEmpty()) },
            op("enrich collections again") { it.enrichCollections(it.cachedSectionItems(libraries[0]).orEmpty()) },
            op("enrich nothing") { it.enrichCollections(emptyList()) },
        )
        for (sort in listOf("addedAt:desc", "titleSort:asc", "originallyAvailableAt:desc", "odd")) for (limit in listOf(0, 20, 500)) {
            steps += op("preview $sort $limit") { it.getSectionPreview(libraries[0], sort, limit) }
            steps += op("cached preview $sort $limit") { it.cachedSectionPreview(libraries[0], sort, limit) }
        }
        steps += op("recent episodes") { it.getRecentEpisodes(libraries[1], 10) }
        steps += op("recent episodes clamped") { it.getRecentEpisodes(libraries[1], 1000) }
        steps += op("cached recent episodes") { it.cachedRecentEpisodes(libraries[1], 10) }
        for (library in libraries) for (recommendation in listOf(LibraryRecommendation.RecentlyWatched, LibraryRecommendation.TopUnwatched, LibraryRecommendation.TopGenre("Drama"))) {
            steps += op("recommendation $library $recommendation") { it.getRecommendation(library, recommendation, 12) }
            steps += op("cached recommendation $library $recommendation") { it.cachedRecommendation(library, recommendation, 12) }
        }
        steps += listOf(
            op("genres") { it.getGenres(libraries[0]) },
            op("genres again") { it.getGenres(libraries[0]) },
            op("children") { it.getChildren("${p}show-1") },
            op("cached children") { it.cachedChildren("${p}show-1") },
            op("album children") { it.getChildren("${p}album-1") },
            op("similar") { it.getSimilar(movie) },
            op("cached similar") { it.cachedSimilar(movie) },
            op("trailers") { it.getServerTrailers(movie) },
            op("alternative backdrop") { it.getAlternativeBackdrop(movie) },
            op("theme music") { it.getThemeMusic("${p}show-1") },
            op("metadata") { it.getMetadata(movie) },
            op("metadata fast") { it.getMetadataFast("${p}ep-2") },
            op("cached item") { it.cachedMediaItem(movie) },
            op("timeline") { it.getPlaybackTimeline(movie, 0) },
            op("timeline other version") { it.getPlaybackTimeline(movie, 5) },
            op("timeline episode") { it.getPlaybackTimeline("${p}ep-2", 0) },
            op("next episode") { it.getNextEpisode("${p}ep-2") },
            op("next episode last") { it.getNextEpisode("${p}ep-3") },
            op("next track") { it.getNextTrack("${p}track-1") },
            op("next unwatched of show") { it.getNextUnwatchedEpisode("${p}show-1") },
            op("next unwatched of movie") { it.getNextUnwatchedEpisode(movie) },
            op("search") { it.search(libraries, " Matrix ") },
            op("search again") { it.search(libraries.reversed(), "matrix") },
            op("search blank") { it.search(libraries, "  ") },
            op("search nowhere") { it.search(emptyList(), "matrix") },
            op("by actor") { it.getItemsByActor("${p}person-1") },
            op("by collection") { it.getItemsByCollection("${p}box-1") },
            op("lyrics") { it.getLyrics("${p}track-1") },
            op("prepare playback") { it.preparePlayback(movie, 0) },
            op("progress playing") { it.reportProgress(movie, 5_000L, "playing") },
            op("progress playing again") { it.reportProgress(movie, 15_000L, "playing") },
            op("progress paused") { it.reportProgress(movie, 20_000L, "paused") },
            op("progress stopped") { it.reportProgress(movie, 25_000L, "stopped") },
            op("progress stopped without session") { it.reportProgress("${p}ep-2", -5L, "stopped") },
            op("on deck after progress") { it.getOnDeck() },
            op("mark watched") { it.markWatched(movie) },
            op("mark unwatched") { it.markUnwatched(movie) },
            op("remove from continue watching") { it.removeFromContinueWatching(movie) },
            op("remove unknown from continue watching") { it.removeFromContinueWatching("${p}other-9") },
            op("audio compatible") { it.getAudioCompatibleStreamUrl(movie, 0, 61_000L) },
            op("audio compatible ac3") { it.getAudioCompatibleStreamUrl(movie, 0, 0L, "ac3", 2L, 6) },
            op("video compatible") { it.getVideoCompatibleStreamUrl(movie, 0, 0L) },
            op("video compatible other version") { it.getVideoCompatibleStreamUrl(movie, 9, 1_000L, 6) },
            op("progress after transcode") { it.reportProgress(movie, 30_000L, "playing") },
            op("edit support") { repository -> repository.cachedMediaItem(movie)?.let { repository.metadataEditSupport(it) } },
            op("edit rights") { it.refreshMetadataEditRights(movie) },
            op("edit support with rights") { repository -> repository.cachedMediaItem(movie)?.let { repository.metadataEditSupport(it) } },
            op("search matches") { it.searchMatches(movie, "Title", 1999) },
            op("poster choices") { it.artworkChoices(movie, ArtworkKind.POSTER) },
            op("backdrop choices") { it.artworkChoices(movie, ArtworkKind.BACKDROP) },
            op("metadata fields") { it.metadataFields(movie) },
            op("forget merged") { it.forgetMerged(setOf(movie)) },
            op("invalidate section") { it.invalidateSectionCache(libraries[0]) },
            op("section items after invalidation") { it.getSectionItems(libraries[0]) { } },
            op("refresh caches") { it.refreshCaches() },
            op("sections after refresh") { it.getLibrarySections() },
            op("invalidate all") { it.invalidateCaches() },
            op("cached item after invalidation") { it.cachedMediaItem(movie) },
            op("on deck after invalidation") { it.getOnDeck() },
            op("progress after invalidation") { it.reportProgress(movie, 1_000L, "paused") },
        )
        return steps
    }

    private fun step(side: Side, block: suspend (MediaRepository) -> Any?): Pair<String, List<String>> {
        side.server.requests.clear()
        // A call that never returns must fail the comparison instead of hanging the run.
        val result = runCatching { runBlocking { withTimeout(30_000L) { block(side.repository) } } }
        val text = if (result.isSuccess) result.getOrNull().toString() else "threw ${result.exceptionOrNull()}"
        return text.replace(Regex("@[0-9a-f]{5,}"), "@") to side.server.requests.toList().sorted()
    }

    /** Runs the whole script on both sides; returns every request and every result of the new side. */
    private fun compare(label: String, prefix: String, old: Side, new: Side): Pair<List<String>, Map<String, String>> {
        val requests = mutableListOf<String>()
        val results = linkedMapOf<String, String>()
        for ((name, block) in script(prefix)) {
            val before = step(old, block)
            val after = step(new, block)
            assertEquals("$label, $name: requests", before.second.joinToString("\n"), after.second.joinToString("\n"))
            assertEquals("$label, $name: result", before.first, after.first)
            requests += after.second
            results[name] = after.first
        }
        return requests to results
    }

    private val modes = listOf("current", "old server", "refusing", "broken current", "failing", "no user")

    // ---------------------------------------------------------------- Emby

    private fun embySide(mode: String, legacy: Boolean, disk: BrowseDiskStore): Side {
        val preferences = preferences()
        val tokens = TokenStore(memoryPreferences(), preferences)
        preferences.upsertEmbyServerProfile(EmbyServerProfile("s", "Server", "media.test", 8096, false, "",
            userId = if (mode == "no user") null else "user-1", authenticated = true))
        preferences.embyEnabled = true
        tokens.setEmbyTokenForServer("s", "token-1")
        val server = FakeServer(mode)
        val api = Retrofit.Builder().baseUrl("http://emby.local.invalid/")
            .client(OkHttpClient.Builder().dispatcher(Dispatcher(InlineExecutor())).addInterceptor(server).build())
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build().create(EmbyApiService::class.java)
        val urls = EmbyUrlBuilder(preferences, tokens, PerformanceProfileResolver(RuntimeEnvironment.getApplication(), preferences))
        val scopes = BrowseScopes(preferences, tokens)
        val reconnects = reconnects(preferences)
        val repository: MediaRepository =
            if (legacy) OldEmbyRepository(api, urls, EmbyMediaCache(), preferences, json, disk, scopes, Provider { reconnects })
            else EmbyRepository(api, urls, EmbyMediaCache(), preferences, json, disk, scopes, Provider { reconnects })
        return Side(repository, server)
    }

    @Test
    fun `emby sends the same requests and returns the same results`() {
        val disk = BrowseDiskStore(RuntimeEnvironment.getApplication())
        for (mode in modes) {
            val (requests, results) = compare("emby, $mode", "e:", embySide(mode, legacy = true, disk), embySide(mode, legacy = false, disk))
            when (mode) {
                "current" -> {
                    assertTrue("emby: the script reaches the server (${requests.size})", requests.size >= 60)
                    assertTrue("emby: libraries load: ${results["sections"]}", results.getValue("sections").startsWith("Success([LibrarySection("))
                    assertTrue("emby: library items load", "MediaItem(" in results.getValue("section items"))
                    assertTrue("emby: continue watching loads", results.getValue("on deck").startsWith("Success([MediaItem("))
                    assertEquals("emby: marking works", "Success(kotlin.Unit)", results.getValue("mark watched"))
                    assertEquals("emby: progress is reported", "Success(kotlin.Unit)", results.getValue("progress stopped"))
                    assertTrue("emby: played state is written", requests.any { "PlayedItems/" in it && it.startsWith("POST") } && requests.any { "PlayedItems/" in it && it.startsWith("DELETE") })
                    assertTrue("emby: playback is reported", requests.any { it.startsWith("POST /Sessions/Playing/Stopped") })
                }
                "old server", "refusing" -> {
                    assertEquals("emby, $mode: marking still works", "Success(kotlin.Unit)", results.getValue("mark watched"))
                    assertEquals("emby, $mode: unmarking still works", "Success(kotlin.Unit)", results.getValue("mark unwatched"))
                    assertTrue("emby, $mode: the user-scoped path is used", requests.any { it.startsWith("POST /Users/user-1/PlayedItems/") })
                }
                "failing" -> assertTrue("emby: a failing server fails every load", results.getValue("sections").startsWith("Failure("))
                "no user" -> assertTrue("emby: no user is reported: ${results["sections"]}", "user is not configured" in results.getValue("sections"))
            }
        }
    }

    // ---------------------------------------------------------------- Jellyfin

    private fun jellyfinSide(mode: String, legacy: Boolean, disk: BrowseDiskStore): Side {
        val preferences = preferences()
        val tokens = TokenStore(memoryPreferences(), preferences)
        preferences.upsertJellyfinServerProfile(JellyfinServerProfile("s", "Server", "media.test", 8096, false, "",
            userId = if (mode == "no user") null else "user-1", authenticated = true))
        preferences.jellyfinEnabled = true
        tokens.setJellyfinTokenForServer("s", "token-1")
        val server = FakeServer(mode)
        val api = Retrofit.Builder().baseUrl("http://jellyfin.local.invalid/")
            .client(OkHttpClient.Builder().dispatcher(Dispatcher(InlineExecutor())).addInterceptor(server).build())
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build().create(JellyfinApiService::class.java)
        val urls = JellyfinUrlBuilder(preferences, tokens, PerformanceProfileResolver(RuntimeEnvironment.getApplication(), preferences))
        val scopes = BrowseScopes(preferences, tokens)
        val reconnects = reconnects(preferences)
        val repository: MediaRepository =
            if (legacy) OldJellyfinRepository(api, urls, JellyfinMediaCache(), preferences, json, disk, scopes, Provider { reconnects })
            else JellyfinRepository(api, urls, JellyfinMediaCache(), preferences, json, disk, scopes, Provider { reconnects })
        return Side(repository, server)
    }

    @Test
    fun `jellyfin sends the same requests and returns the same results`() {
        val disk = BrowseDiskStore(RuntimeEnvironment.getApplication())
        for (mode in modes) {
            val (requests, results) = compare("jellyfin, $mode", "j:", jellyfinSide(mode, legacy = true, disk), jellyfinSide(mode, legacy = false, disk))
            when (mode) {
                "current" -> {
                    assertTrue("jellyfin: the script reaches the server (${requests.size})", requests.size >= 60)
                    assertTrue("jellyfin: libraries load: ${results["sections"]}", results.getValue("sections").startsWith("Success([LibrarySection("))
                    assertTrue("jellyfin: library items load", "MediaItem(" in results.getValue("section items"))
                    assertTrue("jellyfin: continue watching loads", results.getValue("on deck").startsWith("Success([MediaItem("))
                    assertEquals("jellyfin: marking works", "Success(kotlin.Unit)", results.getValue("mark watched"))
                    assertEquals("jellyfin: progress is reported", "Success(kotlin.Unit)", results.getValue("progress stopped"))
                    assertTrue("jellyfin: played state is written", requests.any { "PlayedItems/" in it && it.startsWith("POST") } && requests.any { "PlayedItems/" in it && it.startsWith("DELETE") })
                    assertTrue("jellyfin: playback is reported", requests.any { it.startsWith("POST /Sessions/Playing/Stopped") })
                }
                "old server", "refusing" -> {
                    assertEquals("jellyfin, $mode: marking still works", "Success(kotlin.Unit)", results.getValue("mark watched"))
                    assertEquals("jellyfin, $mode: unmarking still works", "Success(kotlin.Unit)", results.getValue("mark unwatched"))
                    assertTrue("jellyfin, $mode: the user-scoped path is used", requests.any { it.startsWith("POST /Users/user-1/PlayedItems/") })
                }
                "failing" -> assertTrue("jellyfin: a failing server fails every load", results.getValue("sections").startsWith("Failure("))
                "no user" -> assertTrue("jellyfin: no user is reported: ${results["sections"]}", "user is not configured" in results.getValue("sections"))
            }
        }
    }
}
