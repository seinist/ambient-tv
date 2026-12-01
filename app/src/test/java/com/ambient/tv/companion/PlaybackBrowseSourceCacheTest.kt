package com.ambient.tv.companion

import com.ambient.tv.data.dlna.DlnaServer
import com.ambient.tv.data.dlna.DlnaStore
import com.ambient.tv.data.files.FileSource
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.data.local.memoryPreferences
import com.ambient.tv.data.shared.SharedMediaRepository
import com.ambient.tv.domain.model.ServerProfile
import com.ambient.tv.domain.model.JellyfinServerProfile
import com.ambient.tv.domain.model.EmbyServerProfile
import org.junit.Assert.*
import org.junit.Test

class PlaybackBrowseSourceCacheTest {
    private fun scope(vararg parts: Any?) = fingerprint(parts.joinToString("\u0000").toByteArray())

    @Test fun demandedSourceFamiliesReuseSnapshotsAndReadCurrentConfiguration() {
        val raw = memoryPreferences()
        val preferences = AppPreferences(raw)
        val dlna = DlnaStore(memoryPreferences())
        val mapper = CompanionMediaMapper(preferences, dlna, SharedMediaRepository())
        val cache = PlaybackBrowseSourceCache()
        val plex = ServerProfile("p1", "Plex", "nas.local", machineIdentifier = "machine-one")
        val second = plex.copy(id = "p2", machineIdentifier = "machine-two")
        preferences.replaceServerProfiles(listOf(plex, second), plex.id)
        preferences.replaceJellyfinServerProfiles(listOf(JellyfinServerProfile("j1", "JF", "jf.local", basePath = "/media", serverId = "jf-one", userId = "user")), "j1")
        preferences.replaceEmbyServerProfiles(listOf(EmbyServerProfile("e1", "Emby", "emby.local", basePath = "/media", serverId = "emby-one", userId = "user")), "e1")

        val nas = FileSource(id = "nas", name = "NAS", kind = "smb", host = "nas.local", share = "media")
        preferences.fileSources = listOf(nas, FileSource(id = "local", name = "Local", kind = "local", treeUri = "content://example/tree/root"))
        val device = DlnaServer(id = "dlna", udn = "uuid:one", name = "DLNA",
            descriptionUrl = "http://nas.local/desc.xml", contentDirectoryUrl = "http://nas.local/ctl")
        dlna.save(device)
        preferences.tvheadendHost = "tvh.local"
        preferences.tvheadendEnabled = true

        val demand = BROWSE_LIBRARY or BROWSE_FILES or BROWSE_DLNA or BROWSE_LIVE
        val first = mapper.browseSources(cache, demand)
        assertEquals(mapOf("" to scope("plex", "machine-one"), "j:" to scope("jellyfin", "jf-one"),
            "e:" to scope("emby", "emby-one")), first.library)
        assertEquals(mapOf("nas" to scope("smb", "nas.local", 445, "media", "")), first.files)
        assertEquals(mapOf("dlna" to scope("uuid:one")), first.dlna)
        assertEquals(mapper.liveSources(), first.live)
        assertSame(first, mapper.browseSources(cache, demand))

        preferences.activeServerId = second.id
        val switched = mapper.browseSources(cache, demand)
        assertEquals(scope("plex", "machine-two"), switched.library[""])
        assertEquals(scope("plex", "machine-one"), first.library[""])
        assertSame(first.files, switched.files)
        assertSame(first.dlna, switched.dlna)
        assertSame(first.live, switched.live)

        // Direct preference edits (including backup restore) must not wait for a listener.
        raw.edit().putString("file_sources", """[{"id":"nas","name":"NAS","kind":"smb","host":"new.local","share":"media","rootPath":"films"}]""").commit()
        dlna.replace(listOf(device.copy(udn = "uuid:two")))
        val changed = mapper.browseSources(cache, demand)
        assertEquals(scope("smb", "new.local", 445, "media", "films"), changed.files["nas"])
        assertEquals(scope("uuid:two"), changed.dlna["dlna"])
        assertSame(switched.library, changed.library)
        preferences.tvheadendEnabled = false
        val noTvh = mapper.browseSources(cache, demand)
        assertTrue(noTvh.live.keys.none { it.startsWith("tvheadend:") })
        assertEquals(mapper.liveSources(), noTvh.live)

        val filesOnly = mapper.browseSources(cache, BROWSE_FILES)
        assertSame(noTvh.files, filesOnly.files)
        assertTrue(filesOnly.library.isEmpty() && filesOnly.dlna.isEmpty() && filesOnly.live.isEmpty())
        val idle = mapper.browseSources(cache, 0)
        assertEquals(PlaybackBrowseSources(), idle)
        assertSame(idle, mapper.browseSources(cache, 0))
        assertEquals(noTvh, mapper.browseSources(cache, demand))
    }

    @Test fun endpointChangesAndAccountUpdatesCannotKeepObsoleteBadges() {
        val raw = memoryPreferences()
        val preferences = AppPreferences(raw)
        val mapper = CompanionMediaMapper(preferences, DlnaStore(memoryPreferences()), SharedMediaRepository())
        val cache = PlaybackBrowseSourceCache()
        val jf = JellyfinServerProfile("j", "JF", "jf.local", serverId = "jf-one", userId = "first")
        val emby = EmbyServerProfile("e", "Emby", "emby.local", basePath = "/media", serverId = "emby-one", userId = "first")
        preferences.replaceJellyfinServerProfiles(listOf(jf), jf.id)
        preferences.replaceEmbyServerProfiles(listOf(emby), emby.id)
        val demand = BROWSE_LIBRARY or BROWSE_LIVE
        val before = mapper.browseSources(cache, demand)
        assertEquals(scope("jellyfin", "jf-one"), before.library["j:"])
        assertEquals(scope("emby", "emby-one"), before.library["e:"])
        assertTrue("jellyfin:j:first" in before.live)
        preferences.jellyfinHost = "different.local"
        preferences.embyBasePath = "/new"
        val mismatched = mapper.browseSources(cache, demand)
        assertFalse("j:" in mismatched.library)
        assertFalse("e:" in mismatched.library)

        preferences.replaceJellyfinServerProfiles(listOf(jf.copy(serverId = "jf-two", userId = "second")), jf.id)
        preferences.replaceEmbyServerProfiles(listOf(emby.copy(serverId = "emby-two", userId = "second")), emby.id)
        val updated = mapper.browseSources(cache, demand)
        assertEquals(scope("jellyfin", "jf-two"), updated.library["j:"])
        assertEquals(scope("emby", "emby-two"), updated.library["e:"])
        assertFalse("jellyfin:j:first" in updated.live)
        assertFalse("emby:e:first" in updated.live)
        assertEquals(scope("jellyfin", "jf-two"), updated.live["jellyfin:j:second"])
        assertEquals(scope("emby", "emby-two"), updated.live["emby:e:second"])
        assertEquals(mapper.liveSources(), updated.live)
    }

    @Test fun demandIsTheUnionOfLocalAndRemoteBadgeSourceFamilies() {
        fun indicator(kind: String) = PlaybackIndicator(CompanionMedia(kind, "id"), emptyList(), "playing", "TV", true)
        assertEquals(0, playbackBrowseDemand(emptyList()))
        assertEquals(0, playbackBrowseDemand(listOf(indicator("youtube"), indicator("device-local"), indicator("spotify:track"), indicator("telegram"))))
        assertEquals(BROWSE_LIBRARY or BROWSE_DLNA, playbackBrowseDemand(listOf(indicator("library"), indicator("dlna"))))
        assertEquals(BROWSE_FILES or BROWSE_LIVE, playbackBrowseDemand(listOf(indicator("file"), indicator("live:recording"), indicator("live:channel"))))
    }

    @Test fun memoRetainsPrivateInputSnapshotAndRebuildsAfterClear() {
        val memo = BrowseSourceMemo<List<String>>()
        val input = mutableListOf("old")
        var builds = 0
        fun resolve() = memo.resolve(input, retain = { it.toList() }) {
            builds++
            mapOf("id" to it.single())
        }
        val old = resolve()
        assertSame(old, resolve())
        input[0] = "new"
        val updated = resolve()
        assertEquals("old", old["id"])
        assertEquals("new", updated["id"])
        assertSame(updated, resolve())
        memo.clear()
        assertEquals(updated, resolve())
        assertEquals(3, builds)
    }
}
