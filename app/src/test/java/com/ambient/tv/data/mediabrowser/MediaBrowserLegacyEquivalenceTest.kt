package com.ambient.tv.data.mediabrowser

import android.app.Application
import com.ambient.tv.data.emby.EmbyAuthRequest
import com.ambient.tv.data.emby.EmbyAuthResponse
import com.ambient.tv.data.emby.EmbyBackend
import com.ambient.tv.data.emby.EmbyChapter
import com.ambient.tv.data.emby.EmbyItem
import com.ambient.tv.data.emby.EmbyItemsResponse
import com.ambient.tv.data.emby.EmbyMediaSource
import com.ambient.tv.data.emby.EmbyMediaStream
import com.ambient.tv.data.emby.EmbyNameId
import com.ambient.tv.data.emby.EmbyPerson
import com.ambient.tv.data.emby.EmbyPlaybackInfoRequest
import com.ambient.tv.data.emby.EmbyPlaybackInfoResponse
import com.ambient.tv.data.emby.EmbyPlaybackProgress
import com.ambient.tv.data.emby.EmbyRemoteImage
import com.ambient.tv.data.emby.EmbyRemoteImages
import com.ambient.tv.data.emby.EmbyTrickplay
import com.ambient.tv.data.emby.EmbyUrlBuilder
import com.ambient.tv.data.emby.EmbyUser
import com.ambient.tv.data.emby.EmbyUserData
import com.ambient.tv.data.emby.EmbyUserDataUpdate
import com.ambient.tv.data.jellyfin.JellyfinAuthRequest
import com.ambient.tv.data.jellyfin.JellyfinAuthResponse
import com.ambient.tv.data.jellyfin.JellyfinBackend
import com.ambient.tv.data.jellyfin.JellyfinChapter
import com.ambient.tv.data.jellyfin.JellyfinItem
import com.ambient.tv.data.jellyfin.JellyfinItemsResponse
import com.ambient.tv.data.jellyfin.JellyfinMediaSource
import com.ambient.tv.data.jellyfin.JellyfinMediaStream
import com.ambient.tv.data.jellyfin.JellyfinNameId
import com.ambient.tv.data.jellyfin.JellyfinPerson
import com.ambient.tv.data.jellyfin.JellyfinPlaybackInfoRequest
import com.ambient.tv.data.jellyfin.JellyfinPlaybackInfoResponse
import com.ambient.tv.data.jellyfin.JellyfinPlaybackProgress
import com.ambient.tv.data.jellyfin.JellyfinRemoteImage
import com.ambient.tv.data.jellyfin.JellyfinRemoteImages
import com.ambient.tv.data.jellyfin.JellyfinTrickplay
import com.ambient.tv.data.jellyfin.JellyfinUrlBuilder
import com.ambient.tv.data.jellyfin.JellyfinUser
import com.ambient.tv.data.jellyfin.JellyfinUserData
import com.ambient.tv.data.jellyfin.JellyfinUserDataUpdate
import com.ambient.tv.data.legacy.emby.EmbyAuthRequest as OldEmbyAuthRequest
import com.ambient.tv.data.legacy.emby.EmbyAuthResponse as OldEmbyAuthResponse
import com.ambient.tv.data.legacy.emby.EmbyBackend as OldEmbyBackend
import com.ambient.tv.data.legacy.emby.EmbyChapter as OldEmbyChapter
import com.ambient.tv.data.legacy.emby.EmbyItem as OldEmbyItem
import com.ambient.tv.data.legacy.emby.EmbyItemsResponse as OldEmbyItemsResponse
import com.ambient.tv.data.legacy.emby.EmbyMediaSource as OldEmbyMediaSource
import com.ambient.tv.data.legacy.emby.EmbyMediaStream as OldEmbyMediaStream
import com.ambient.tv.data.legacy.emby.EmbyNameId as OldEmbyNameId
import com.ambient.tv.data.legacy.emby.EmbyPerson as OldEmbyPerson
import com.ambient.tv.data.legacy.emby.EmbyPlaybackInfoRequest as OldEmbyPlaybackInfoRequest
import com.ambient.tv.data.legacy.emby.EmbyPlaybackInfoResponse as OldEmbyPlaybackInfoResponse
import com.ambient.tv.data.legacy.emby.EmbyPlaybackProgress as OldEmbyPlaybackProgress
import com.ambient.tv.data.legacy.emby.EmbyRemoteImage as OldEmbyRemoteImage
import com.ambient.tv.data.legacy.emby.EmbyRemoteImages as OldEmbyRemoteImages
import com.ambient.tv.data.legacy.emby.EmbyTrickplay as OldEmbyTrickplay
import com.ambient.tv.data.legacy.emby.EmbyUrlBuilder as OldEmbyUrlBuilder
import com.ambient.tv.data.legacy.emby.EmbyUser as OldEmbyUser
import com.ambient.tv.data.legacy.emby.EmbyUserData as OldEmbyUserData
import com.ambient.tv.data.legacy.emby.EmbyUserDataUpdate as OldEmbyUserDataUpdate
import com.ambient.tv.data.legacy.emby.inferredVideoDynamicRange as oldEmbyDynamicRange
import com.ambient.tv.data.legacy.emby.logoSource as oldEmbyLogoSource
import com.ambient.tv.data.legacy.emby.toDomain as oldEmbyToDomain
import com.ambient.tv.data.legacy.emby.toLibrarySection as oldEmbyToLibrarySection
import com.ambient.tv.data.legacy.emby.watchedLeafCount as oldEmbyWatchedLeafCount
import com.ambient.tv.data.legacy.jellyfin.JellyfinAuthRequest as OldJellyfinAuthRequest
import com.ambient.tv.data.legacy.jellyfin.JellyfinAuthResponse as OldJellyfinAuthResponse
import com.ambient.tv.data.legacy.jellyfin.JellyfinBackend as OldJellyfinBackend
import com.ambient.tv.data.legacy.jellyfin.JellyfinChapter as OldJellyfinChapter
import com.ambient.tv.data.legacy.jellyfin.JellyfinItem as OldJellyfinItem
import com.ambient.tv.data.legacy.jellyfin.JellyfinItemsResponse as OldJellyfinItemsResponse
import com.ambient.tv.data.legacy.jellyfin.JellyfinMediaSource as OldJellyfinMediaSource
import com.ambient.tv.data.legacy.jellyfin.JellyfinMediaStream as OldJellyfinMediaStream
import com.ambient.tv.data.legacy.jellyfin.JellyfinNameId as OldJellyfinNameId
import com.ambient.tv.data.legacy.jellyfin.JellyfinPerson as OldJellyfinPerson
import com.ambient.tv.data.legacy.jellyfin.JellyfinPlaybackInfoRequest as OldJellyfinPlaybackInfoRequest
import com.ambient.tv.data.legacy.jellyfin.JellyfinPlaybackInfoResponse as OldJellyfinPlaybackInfoResponse
import com.ambient.tv.data.legacy.jellyfin.JellyfinPlaybackProgress as OldJellyfinPlaybackProgress
import com.ambient.tv.data.legacy.jellyfin.JellyfinRemoteImage as OldJellyfinRemoteImage
import com.ambient.tv.data.legacy.jellyfin.JellyfinRemoteImages as OldJellyfinRemoteImages
import com.ambient.tv.data.legacy.jellyfin.JellyfinTrickplay as OldJellyfinTrickplay
import com.ambient.tv.data.legacy.jellyfin.JellyfinUrlBuilder as OldJellyfinUrlBuilder
import com.ambient.tv.data.legacy.jellyfin.JellyfinUser as OldJellyfinUser
import com.ambient.tv.data.legacy.jellyfin.JellyfinUserData as OldJellyfinUserData
import com.ambient.tv.data.legacy.jellyfin.JellyfinUserDataUpdate as OldJellyfinUserDataUpdate
import com.ambient.tv.data.legacy.jellyfin.inferredVideoDynamicRange as oldJellyfinDynamicRange
import com.ambient.tv.data.legacy.jellyfin.logoSource as oldJellyfinLogoSource
import com.ambient.tv.data.legacy.jellyfin.toDomain as oldJellyfinToDomain
import com.ambient.tv.data.legacy.jellyfin.toLibrarySection as oldJellyfinToLibrarySection
import com.ambient.tv.data.legacy.jellyfin.watchedLeafCount as oldJellyfinWatchedLeafCount
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.data.local.TokenStore
import com.ambient.tv.data.local.memoryPreferences
import com.ambient.tv.domain.model.EmbyServerProfile
import com.ambient.tv.domain.model.JellyfinServerProfile
import com.ambient.tv.ui.performance.PerformanceProfileResolver
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Temporary proof for the shared Emby/Jellyfin code: the classes it replaced are kept verbatim
 * under data.legacy and must give the same result for every sample, setting and call.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE, application = Application::class)
class MediaBrowserLegacyEquivalenceTest {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true; coerceInputValues = true }
    private val withDefaults = Json { ignoreUnknownKeys = true; isLenient = true; coerceInputValues = true; encodeDefaults = true }
    private val fixtures by lazy {
        val text = javaClass.classLoader!!.getResourceAsStream("mediabrowser-equivalence-fixtures.json")!!.bufferedReader().use { it.readText() }
        Json.parseToJsonElement(text).jsonObject
    }

    private fun samples(system: String, type: String): List<String> =
        fixtures.getValue(system).jsonObject.getValue(type).jsonArray.map { it.toString() }.also { assertTrue("$system $type has samples", it.size >= 20) }

    /** Same value or the same kind of failure; returns whether both sides produced a value. */
    private fun <T> same(what: String, old: () -> T, new: () -> T): Boolean {
        val a = runCatching(old)
        val b = runCatching(new)
        assertEquals("$what (failure)", a.exceptionOrNull()?.javaClass, b.exceptionOrNull()?.javaClass)
        assertEquals(what, a.getOrNull(), b.getOrNull())
        return a.isSuccess
    }

    /** Decoding and encoding again shows every field, default and name of both classes. */
    private fun <A, B> sameWire(system: String, type: String, old: KSerializer<A>, new: KSerializer<B>, mustDecode: Boolean = true) {
        // The shared chapter knows Emby's optional marker; Jellyfin never sends or stores one.
        fun clean(text: String) = if (system == "jellyfin") text.replace("\"MarkerType\":null,", "") else text
        var decoded = 0
        for (text in samples(system, type)) {
            for (format in listOf(json, withDefaults)) {
                if (same("$system $type wire: $text",
                        { format.encodeToString(old, format.decodeFromString(old, text)) },
                        { clean(format.encodeToString(new, format.decodeFromString(new, text))) })) decoded++
            }
        }
        if (mustDecode) assertTrue("$system $type: samples decode", decoded >= 30)
    }

    private val ids = listOf("1", "42", "e:7", "j:7", "id with space/ü", "")
    private val paths = listOf(null, "", " ", "http://cdn.test/a.vtt", "https://cdn.test/a.vtt?x=1", "/Videos/1/stream?api_key=abc",
        "/Videos/1/stream?ApiKey=abc", "Videos/1/x y.vtt", "/media/Videos/2/a.vtt", "/media", "//other.test/x", "?only=query", "a?api_key=", "::::")

    private class Endpoint(val name: String, val configured: Boolean, val host: String, val port: Int, val https: Boolean, val basePath: String, val token: String?, val userId: String?, val highQuality: Boolean)
    private val endpoints = listOf(
        Endpoint("unconfigured", false, "", 8096, false, "", null, null, false),
        Endpoint("plain", true, "media.test", 8096, false, "", "secret token/+=&", "user-1", false),
        Endpoint("proxy", true, "proxy.test", 443, true, "/media", "tok", "u 2", false),
        Endpoint("no token", true, "192.168.1.20", 8920, false, "", null, null, false),
        Endpoint("ipv6 high quality", true, "2001:db8::1", 8096, true, "/media", "tok6", "user-6", true),
    )

    // ---------------------------------------------------------------- Emby

    private class EmbySide(endpoint: Endpoint) {
        val preferences = AppPreferences(memoryPreferences())
        val tokens = TokenStore(memoryPreferences(), preferences)
        val resolver = PerformanceProfileResolver(RuntimeEnvironment.getApplication(), preferences)
        init {
            if (endpoint.configured) {
                preferences.upsertEmbyServerProfile(EmbyServerProfile("s", "Server", endpoint.host, endpoint.port, endpoint.https, endpoint.basePath, userId = endpoint.userId, authenticated = true))
                preferences.embyEnabled = true
                endpoint.token?.let { tokens.setEmbyTokenForServer("s", it) }
            }
            preferences.highQualityAssetsEnabled = endpoint.highQuality
        }
        val old = OldEmbyUrlBuilder(preferences, tokens, resolver)
        val new = EmbyUrlBuilder(preferences, tokens, resolver)
    }

    @Test
    fun `emby ids are prefixed the same way`() {
        for (id in ids + listOf("e:", "e:e:9", "xe:9")) {
            same("emby id $id", { OldEmbyBackend.id(id) }, { EmbyBackend.id(id) })
            same("emby raw $id", { OldEmbyBackend.raw(id) }, { EmbyBackend.raw(id) })
            same("emby owns $id", { OldEmbyBackend.owns(id) }, { EmbyBackend.owns(id) })
        }
        assertEquals(OldEmbyBackend.PREFIX, EmbyBackend.PREFIX)
    }

    @Test
    fun `emby data keeps every field, default and name`() {
        sameWire("emby", "AuthRequest", OldEmbyAuthRequest.serializer(), EmbyAuthRequest.serializer())
        sameWire("emby", "AuthResponse", OldEmbyAuthResponse.serializer(), EmbyAuthResponse.serializer())
        sameWire("emby", "User", OldEmbyUser.serializer(), EmbyUser.serializer())
        sameWire("emby", "ItemsResponse", OldEmbyItemsResponse.serializer(), EmbyItemsResponse.serializer())
        sameWire("emby", "Item", OldEmbyItem.serializer(), EmbyItem.serializer())
        sameWire("emby", "NameId", OldEmbyNameId.serializer(), EmbyNameId.serializer())
        sameWire("emby", "Person", OldEmbyPerson.serializer(), EmbyPerson.serializer())
        sameWire("emby", "UserData", OldEmbyUserData.serializer(), EmbyUserData.serializer())
        sameWire("emby", "MediaSource", OldEmbyMediaSource.serializer(), EmbyMediaSource.serializer())
        sameWire("emby", "MediaStream", OldEmbyMediaStream.serializer(), EmbyMediaStream.serializer())
        sameWire("emby", "PlaybackInfoRequest", OldEmbyPlaybackInfoRequest.serializer(), EmbyPlaybackInfoRequest.serializer())
        sameWire("emby", "PlaybackInfoResponse", OldEmbyPlaybackInfoResponse.serializer(), EmbyPlaybackInfoResponse.serializer())
        sameWire("emby", "PlaybackProgress", OldEmbyPlaybackProgress.serializer(), EmbyPlaybackProgress.serializer())
        sameWire("emby", "UserDataUpdate", OldEmbyUserDataUpdate.serializer(), EmbyUserDataUpdate.serializer())
        sameWire("emby", "Trickplay", OldEmbyTrickplay.serializer(), EmbyTrickplay.serializer())
        sameWire("emby", "RemoteImages", OldEmbyRemoteImages.serializer(), EmbyRemoteImages.serializer())
        sameWire("emby", "RemoteImage", OldEmbyRemoteImage.serializer(), EmbyRemoteImage.serializer())
        sameWire("emby", "Chapter", OldEmbyChapter.serializer(), EmbyChapter.serializer())
    }

    @Test
    fun `emby addresses are the same for every endpoint and call`() {
        var built = 0
        for (endpoint in endpoints) {
            val side = EmbySide(endpoint)
            val at = "emby ${endpoint.name}"
            if (endpoint.name == "plain") assertEquals("$at: the test endpoint is the active one", endpoint.token, side.tokens.embyToken)
            for (id in ids) {
                for (type in listOf("Primary", "Backdrop", "Logo", "logo", "Thumb")) for (index in listOf(null, 0, 3)) for (tag in listOf(null, "", "t a/g"))
                    for (width in listOf(null, 320)) for (format in listOf(null, "webp")) {
                        if (same("$at imageUrl $id $type $index $tag $width $format",
                                { side.old.imageUrl(id, type, index, tag, width, format) }, { side.new.imageUrl(id, type, index, tag, width, format) })) built++
                    }
                for (tag in listOf(null, "", " ", "tag")) {
                    same("$at logoUrl $id $tag", { side.old.logoUrl(id, tag) }, { side.new.logoUrl(id, tag) })
                    same("$at personImageUrl $id $tag", { side.old.personImageUrl(id, tag) }, { side.new.personImageUrl(id, tag) })
                    same("$at personImageUrl null $tag", { side.old.personImageUrl(null, tag) }, { side.new.personImageUrl(null, tag) })
                }
                for (source in listOf("", "src 1")) {
                    same("$at trickplayUrl $id $source", { side.old.trickplayUrl(id, source, 320) }, { side.new.trickplayUrl(id, source, 320) })
                    same("$at externalSubtitleUrl $id $source", { side.old.externalSubtitleUrl(id, source, 2) }, { side.new.externalSubtitleUrl(id, source, 2) })
                    for (video in listOf(true, false)) for (audio in listOf(null, 1)) for (codec in listOf("aac", "ac3")) {
                        same("$at compatibilityUrl $id $source $video $audio $codec (defaults)",
                            { side.old.compatibilityUrl(id, source.ifEmpty { null }, 61_000L, video, audio, audioCodec = codec) },
                            { side.new.compatibilityUrl(id, source.ifEmpty { null }, 61_000L, video, audio, audioCodec = codec) })
                        same("$at compatibilityUrl $id $source $video $audio $codec",
                            { side.old.compatibilityUrl(id, source.ifEmpty { null }, -5L, video, audio, 3, codec, "session 1", 8) },
                            { side.new.compatibilityUrl(id, source.ifEmpty { null }, -5L, video, audio, 3, codec, "session 1", 8) })
                    }
                }
                same("$at themeSongUrl $id", { side.old.themeSongUrl(id) }, { side.new.themeSongUrl(id) })
            }
            for (path in paths) same("$at absolute $path", { side.old.absolute(path) }, { side.new.absolute(path) })
        }
        assertTrue("emby: addresses were really built", built > 1000)
    }

    @Test
    fun `emby items map to the same media for every endpoint`() {
        var mapped = 0
        var withArtwork = 0
        var withVersions = 0
        for (endpoint in endpoints) {
            val side = EmbySide(endpoint)
            for (text in samples("emby", "Item")) {
                val old = json.decodeFromString(OldEmbyItem.serializer(), text)
                val new = json.decodeFromString(EmbyItem.serializer(), text)
                val at = "emby ${endpoint.name}: $text"
                if (same("toDomain $at", { old.oldEmbyToDomain(side.old) }, { new.toDomain(side.new) })) {
                    mapped++
                    val media = new.toDomain(side.new)
                    if (media.thumbUrl != null || media.artUrl != null) withArtwork++
                    if (media.mediaVersions.isNotEmpty()) withVersions++
                }
                same("toLibrarySection $at", { old.oldEmbyToLibrarySection(side.old) }, { new.toLibrarySection(side.new) })
                same("watchedLeafCount $at", { old.oldEmbyWatchedLeafCount() }, { new.watchedLeafCount() })
                same("logoSource $at", { old.oldEmbyLogoSource() }, { new.logoSource() })
                same("dynamic range $at",
                    { old.mediaSources.flatMap { it.mediaStreams }.map { it.oldEmbyDynamicRange() } },
                    { new.mediaSources.flatMap { it.mediaStreams }.map { it.inferredVideoDynamicRange() } })
            }
        }
        assertTrue("emby: items were really mapped ($mapped)", mapped >= 400)
        assertTrue("emby: some items carry artwork ($withArtwork)", withArtwork >= 50)
        assertTrue("emby: some items carry media versions ($withVersions)", withVersions >= 100)
    }

    // ---------------------------------------------------------------- Jellyfin

    private class JellyfinSide(endpoint: Endpoint) {
        val preferences = AppPreferences(memoryPreferences())
        val tokens = TokenStore(memoryPreferences(), preferences)
        val resolver = PerformanceProfileResolver(RuntimeEnvironment.getApplication(), preferences)
        init {
            if (endpoint.configured) {
                preferences.upsertJellyfinServerProfile(JellyfinServerProfile("s", "Server", endpoint.host, endpoint.port, endpoint.https, endpoint.basePath, userId = endpoint.userId, authenticated = true))
                preferences.jellyfinEnabled = true
                endpoint.token?.let { tokens.setJellyfinTokenForServer("s", it) }
            }
            preferences.highQualityAssetsEnabled = endpoint.highQuality
        }
        val old = OldJellyfinUrlBuilder(preferences, tokens, resolver)
        val new = JellyfinUrlBuilder(preferences, tokens, resolver)
    }

    @Test
    fun `jellyfin ids are prefixed the same way`() {
        for (id in ids + listOf("j:", "j:j:9", "xj:9")) {
            same("jellyfin id $id", { OldJellyfinBackend.id(id) }, { JellyfinBackend.id(id) })
            same("jellyfin raw $id", { OldJellyfinBackend.raw(id) }, { JellyfinBackend.raw(id) })
            same("jellyfin owns $id", { OldJellyfinBackend.owns(id) }, { JellyfinBackend.owns(id) })
        }
        assertEquals(OldJellyfinBackend.PREFIX, JellyfinBackend.PREFIX)
    }

    @Test
    fun `jellyfin data keeps every field, default and name`() {
        sameWire("jellyfin", "AuthRequest", OldJellyfinAuthRequest.serializer(), JellyfinAuthRequest.serializer())
        sameWire("jellyfin", "AuthResponse", OldJellyfinAuthResponse.serializer(), JellyfinAuthResponse.serializer())
        sameWire("jellyfin", "User", OldJellyfinUser.serializer(), JellyfinUser.serializer())
        sameWire("jellyfin", "ItemsResponse", OldJellyfinItemsResponse.serializer(), JellyfinItemsResponse.serializer())
        sameWire("jellyfin", "Item", OldJellyfinItem.serializer(), JellyfinItem.serializer())
        sameWire("jellyfin", "NameId", OldJellyfinNameId.serializer(), JellyfinNameId.serializer())
        sameWire("jellyfin", "Person", OldJellyfinPerson.serializer(), JellyfinPerson.serializer())
        sameWire("jellyfin", "UserData", OldJellyfinUserData.serializer(), JellyfinUserData.serializer())
        sameWire("jellyfin", "MediaSource", OldJellyfinMediaSource.serializer(), JellyfinMediaSource.serializer())
        sameWire("jellyfin", "MediaStream", OldJellyfinMediaStream.serializer(), JellyfinMediaStream.serializer())
        sameWire("jellyfin", "PlaybackInfoRequest", OldJellyfinPlaybackInfoRequest.serializer(), JellyfinPlaybackInfoRequest.serializer())
        sameWire("jellyfin", "PlaybackInfoResponse", OldJellyfinPlaybackInfoResponse.serializer(), JellyfinPlaybackInfoResponse.serializer())
        sameWire("jellyfin", "PlaybackProgress", OldJellyfinPlaybackProgress.serializer(), JellyfinPlaybackProgress.serializer())
        sameWire("jellyfin", "UserDataUpdate", OldJellyfinUserDataUpdate.serializer(), JellyfinUserDataUpdate.serializer())
        sameWire("jellyfin", "Trickplay", OldJellyfinTrickplay.serializer(), JellyfinTrickplay.serializer())
        sameWire("jellyfin", "RemoteImages", OldJellyfinRemoteImages.serializer(), JellyfinRemoteImages.serializer())
        sameWire("jellyfin", "RemoteImage", OldJellyfinRemoteImage.serializer(), JellyfinRemoteImage.serializer())
        sameWire("jellyfin", "Chapter", OldJellyfinChapter.serializer(), JellyfinChapter.serializer())
    }

    @Test
    fun `jellyfin addresses are the same for every endpoint and call`() {
        var built = 0
        for (endpoint in endpoints) {
            val side = JellyfinSide(endpoint)
            val at = "jellyfin ${endpoint.name}"
            if (endpoint.name == "plain") assertEquals("$at: the test endpoint is the active one", endpoint.token, side.tokens.jellyfinToken)
            for (id in ids) {
                for (type in listOf("Primary", "Backdrop", "Logo", "logo", "Thumb")) for (index in listOf(null, 0, 3)) for (tag in listOf(null, "", "t a/g"))
                    for (width in listOf(null, 320)) for (format in listOf(null, "webp")) {
                        if (same("$at imageUrl $id $type $index $tag $width $format",
                                { side.old.imageUrl(id, type, index, tag, width, format) }, { side.new.imageUrl(id, type, index, tag, width, format) })) built++
                    }
                for (tag in listOf(null, "", " ", "tag")) {
                    same("$at logoUrl $id $tag", { side.old.logoUrl(id, tag) }, { side.new.logoUrl(id, tag) })
                    same("$at personImageUrl $id $tag", { side.old.personImageUrl(id, tag) }, { side.new.personImageUrl(id, tag) })
                    same("$at personImageUrl null $tag", { side.old.personImageUrl(null, tag) }, { side.new.personImageUrl(null, tag) })
                }
                for (source in listOf("", "src 1")) {
                    same("$at trickplayUrl $id $source", { side.old.trickplayUrl(id, source, 320) }, { side.new.trickplayUrl(id, source, 320) })
                    same("$at externalSubtitleUrl $id $source", { side.old.externalSubtitleUrl(id, source, 2) }, { side.new.externalSubtitleUrl(id, source, 2) })
                    for (video in listOf(true, false)) for (audio in listOf(null, 1)) for (codec in listOf("aac", "ac3")) {
                        same("$at compatibilityUrl $id $source $video $audio $codec (defaults)",
                            { side.old.compatibilityUrl(id, source.ifEmpty { null }, 61_000L, video, audio, audioCodec = codec) },
                            { side.new.compatibilityUrl(id, source.ifEmpty { null }, 61_000L, video, audio, audioCodec = codec) })
                        same("$at compatibilityUrl $id $source $video $audio $codec",
                            { side.old.compatibilityUrl(id, source.ifEmpty { null }, -5L, video, audio, 3, codec, "session 1", 8) },
                            { side.new.compatibilityUrl(id, source.ifEmpty { null }, -5L, video, audio, 3, codec, "session 1", 8) })
                    }
                }
                same("$at themeSongUrl $id", { side.old.themeSongUrl(id) }, { side.new.themeSongUrl(id) })
            }
            for (path in paths) same("$at absolute $path", { side.old.absolute(path) }, { side.new.absolute(path) })
        }
        assertTrue("jellyfin: addresses were really built", built > 1000)
    }

    @Test
    fun `jellyfin items map to the same media for every endpoint`() {
        var mapped = 0
        var withArtwork = 0
        var withVersions = 0
        for (endpoint in endpoints) {
            val side = JellyfinSide(endpoint)
            for (text in samples("jellyfin", "Item")) {
                val old = json.decodeFromString(OldJellyfinItem.serializer(), text)
                val new = json.decodeFromString(JellyfinItem.serializer(), text)
                val at = "jellyfin ${endpoint.name}: $text"
                if (same("toDomain $at", { old.oldJellyfinToDomain(side.old) }, { new.toDomain(side.new) })) {
                    mapped++
                    val media = new.toDomain(side.new)
                    if (media.thumbUrl != null || media.artUrl != null) withArtwork++
                    if (media.mediaVersions.isNotEmpty()) withVersions++
                }
                same("toLibrarySection $at", { old.oldJellyfinToLibrarySection(side.old) }, { new.toLibrarySection(side.new) })
                same("watchedLeafCount $at", { old.oldJellyfinWatchedLeafCount() }, { new.watchedLeafCount() })
                same("logoSource $at", { old.oldJellyfinLogoSource() }, { new.logoSource() })
                same("dynamic range $at",
                    { old.mediaSources.flatMap { it.mediaStreams }.map { it.oldJellyfinDynamicRange() } },
                    { new.mediaSources.flatMap { it.mediaStreams }.map { it.inferredVideoDynamicRange() } })
            }
        }
        assertTrue("jellyfin: items were really mapped ($mapped)", mapped >= 400)
        assertTrue("jellyfin: some items carry artwork ($withArtwork)", withArtwork >= 50)
        assertTrue("jellyfin: some items carry media versions ($withVersions)", withVersions >= 100)
    }
}
