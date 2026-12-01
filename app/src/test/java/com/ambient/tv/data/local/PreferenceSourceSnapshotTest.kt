package com.ambient.tv.data.local

import org.junit.Assert.*
import org.junit.Test

class PreferenceSourceSnapshotTest {
    @Test fun normalizedProfilesAreReusedAndDirectWritesInvalidateImmediately() {
        val raw = memoryPreferences()
        val preferences = AppPreferences(raw)
        raw.edit().putString("server_profiles_v1",
            """[{"id":"p","name":"Plex","host":"https://nas.local:32400/path","port":0}]""")
            .putString("jellyfin_server_profiles_v1",
            """[{"id":"j","name":"JF","host":"http://jf.local/path","port":0,"userId":"legacy"}]""")
            .putString("emby_server_profiles_v1",
            """[{"id":"e","name":"Emby","host":"http://emby.local/path","port":0,"userId":"legacy"}]""").commit()

        val plex = preferences.serverProfiles
        val jellyfin = preferences.jellyfinServerProfiles
        val emby = preferences.embyServerProfiles
        assertEquals("nas.local", plex.single().host)
        assertEquals(32400, plex.single().port)
        assertEquals("jf.local", jellyfin.single().host)
        assertEquals(8096, jellyfin.single().port)
        assertTrue(jellyfin.single().authenticated)
        assertEquals("emby.local", emby.single().host)
        assertEquals(8096, emby.single().port)
        assertTrue(emby.single().authenticated)
        assertSame(plex, preferences.serverProfiles)
        assertSame(jellyfin, preferences.jellyfinServerProfiles)
        assertSame(emby, preferences.embyServerProfiles)

        raw.edit().putString("server_profiles_v1",
            """[{"id":"p","name":"Plex","host":"replacement.local"}]""")
            .putString("jellyfin_server_profiles_v1", "broken")
            .putString("emby_server_profiles_v1", "[]").commit()
        assertEquals("replacement.local", preferences.serverProfiles.single().host)
        assertEquals("nas.local", plex.single().host)
        assertTrue(preferences.jellyfinServerProfiles.isEmpty())
        assertTrue(preferences.embyServerProfiles.isEmpty())
        raw.edit().putString("jellyfin_server_profiles_v1",
            """[{"id":"j2","name":"New","host":"new.local"}]""").commit()
        assertEquals("j2", preferences.jellyfinServerProfiles.single().id)
        assertFalse(preferences.jellyfinServerProfiles.single().authenticated)
    }

    @Test fun validatedFileSourcesAreReusedWithoutMutatingPriorSnapshots() {
        val raw = memoryPreferences()
        val preferences = AppPreferences(raw)
        raw.edit().putString("file_sources", """[
            {"id":"nas","name":" First ","kind":"smb","host":"nas.local","share":"media"},
            {"id":"nas","name":"Duplicate","kind":"smb","host":"other.local","share":"media"},
            {"id":"invalid","name":"Invalid","kind":"smb","host":"","share":"media"}
        ]""").commit()
        val first = preferences.fileSources
        assertEquals(1, first.size)
        assertEquals("First", first.single().name)
        assertSame(first, preferences.fileSources)
        // Unrelated changes do not discard the snapshot.
        raw.edit().putBoolean("unrelated", true).commit()
        assertSame(first, preferences.fileSources)
        raw.edit().putString("file_sources",
            """[{"id":"nas","name":"New","kind":"smb","host":"new.local","share":"media"}]""").commit()
        assertEquals("new.local", preferences.fileSources.single().host)
        assertEquals("nas.local", first.single().host)
        raw.edit().remove("file_sources").commit()
        assertTrue(preferences.fileSources.isEmpty())
    }

    @Test fun sharedSnapshotsCannotBeModifiedThroughMutableListCast() {
        val raw = memoryPreferences()
        raw.edit().putString("server_profiles_v1",
            """[{"id":"p","name":"Plex","host":"nas.local"}]""").commit()
        val preferences = AppPreferences(raw)
        val snapshot = preferences.serverProfiles
        assertTrue(runCatching { (snapshot as MutableList).clear() }.isFailure)
        assertEquals("p", preferences.serverProfiles.single().id)
    }
}
