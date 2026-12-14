package com.ambient.tv.data.local

import com.ambient.tv.companion.CompanionBackupPolicy
import com.ambient.tv.data.files.FileSource
import com.ambient.tv.domain.model.EmbyServerProfile
import com.ambient.tv.domain.model.JellyfinServerProfile
import com.ambient.tv.domain.model.ServerProfile
import kotlinx.serialization.json.Json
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

    @Test fun sourceScopeDoesNotFollowAnotherPrincipalOrPinnedPeer() {
        val prefs = AppPreferences(memoryPreferences())
        val smb = FileSource(id = "nas", name = "NAS", kind = "smb", host = "nas.local",
            share = "Games", username = "me", domain = "HOME")
        val webdav = smb.copy(kind = "webdav", port = 443, share = "/Games", secure = true)
        val sftp = webdav.copy(kind = "sftp", port = 22, serverKey = "SHA256:" + "a".repeat(43))
        val nfs = smb.copy(kind = "nfs", port = 2049, share = "/Games")
        for ((old, replacement) in listOf(smb to smb.copy(username = "other"),
            smb to smb.copy(domain = "OTHER"), smb to smb.copy(guest = true),
            webdav to webdav.copy(secure = false), sftp to sftp.copy(serverKey = "SHA256:" + "b".repeat(43)),
            nfs to nfs.copy(nfsUid = 1000), nfs to nfs.copy(nfsGid = 1000))) {
            prefs.fileSources = listOf(old)
            val scope = prefs.filePlaybackScopes.getValue(old.id)
            prefs.gameLibraryFolders = listOf(com.ambient.tv.games.library.GameLibraryFolder(
                id = "folder", sourceId = old.id, path = "SNES", systemId = "snes"))
            prefs.gameLibraryOverrides = listOf(com.ambient.tv.games.library.GamePortableState(
                old.id, "SNES/game.sfc", favorite = true))
            prefs.fileSources = listOf(old.copy(name = "Renamed", wolWaitSeconds = 120))
            assertEquals(scope, prefs.filePlaybackScopes.getValue(old.id))
            assertEquals(1, prefs.gameLibraryFolders.size)
            assertEquals(1, prefs.gameLibraryOverrides.size)
            prefs.fileSources = listOf(replacement)
            assertNotEquals(scope, prefs.filePlaybackScopes.getValue(old.id))
            assertTrue(prefs.gameLibraryFolders.isEmpty())
            assertTrue(prefs.gameLibraryOverrides.isEmpty())
        }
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

    private class BackupFixture(hostPrefix: String) {
        val prefs = AppPreferences(memoryPreferences())
        val tokens = TokenStore(memoryPreferences(), prefs)
        val manager = SettingsBackupManager(prefs, tokens)
        init {
            prefs.replaceServerProfiles(listOf(ServerProfile("plex", "Plex", "$hostPrefix-plex.local")), "plex")
            prefs.replaceJellyfinServerProfiles(listOf(JellyfinServerProfile("jf", "Jellyfin",
                "$hostPrefix-jf.local", userId = "user", username = "account", authenticated = true)), "jf")
            prefs.replaceEmbyServerProfiles(listOf(EmbyServerProfile("emby", "Emby",
                "$hostPrefix-emby.local", userId = "user", username = "account", authenticated = true)), "emby")
            prefs.fileSources = listOf(FileSource(id = "nas", name = "NAS", kind = "smb",
                host = "$hostPrefix-nas.local", share = "media", username = "account"))
            tokens.setTokenForServer("plex", "$hostPrefix-plex-token")
            tokens.setJellyfinTokenForServer("jf", "$hostPrefix-jf-token")
            tokens.setEmbyTokenForServer("emby", "$hostPrefix-emby-token")
            tokens.setSmbPassword("nas", "$hostPrefix-nas-password")
        }
    }

    @Test fun warmedSourceSnapshotsFollowRealBackupImportWithoutRetargetingCredentials() {
        val target = BackupFixture("receiver")
        val source = BackupFixture("sender")
        val prefs = target.prefs
        val oldPlex = prefs.serverProfiles
        val oldJf = prefs.jellyfinServerProfiles
        val oldEmby = prefs.embyServerProfiles
        val oldFiles = prefs.fileSources
        val oldScope = prefs.filePlaybackScopes.getValue("nas")
        target.manager.importJson(target.manager.exportJson(includeCredentials = false))
        assertEquals(oldScope, prefs.filePlaybackScopes.getValue("nas"))
        assertEquals("receiver-plex-token", target.tokens.tokenForServer("plex"))
        assertEquals("receiver-jf-token", target.tokens.jellyfinTokenForServer("jf"))
        assertEquals("receiver-emby-token", target.tokens.embyTokenForServer("emby"))
        assertEquals("receiver-nas-password", target.tokens.smbPasswordForSource("nas"))
        val exported = source.manager.exportJson(includeCredentials = false)
        assertFalse(exported.contains(source.prefs.filePlaybackScopes.getValue("nas")))
        target.manager.importJson(exported)
        assertEquals("sender-plex.local", prefs.serverProfiles.single().host)
        assertEquals("sender-jf.local", prefs.jellyfinServerProfiles.single().host)
        assertEquals("sender-emby.local", prefs.embyServerProfiles.single().host)
        assertEquals("sender-nas.local", prefs.fileSources.single().host)
        assertFalse(prefs.jellyfinServerProfiles.single().authenticated)
        assertFalse(prefs.embyServerProfiles.single().authenticated)
        assertNotEquals(oldScope, prefs.filePlaybackScopes.getValue("nas"))
        assertNotEquals(source.prefs.filePlaybackScopes.getValue("nas"), prefs.filePlaybackScopes.getValue("nas"))
        assertNull(target.tokens.tokenForServer("plex"))
        assertNull(target.tokens.jellyfinTokenForServer("jf"))
        assertNull(target.tokens.embyTokenForServer("emby"))
        assertNull(target.tokens.smbPasswordForSource("nas"))
        assertEquals("receiver-plex.local", oldPlex.single().host)
        assertEquals("receiver-jf.local", oldJf.single().host)
        assertEquals("receiver-emby.local", oldEmby.single().host)
        assertEquals("receiver-nas.local", oldFiles.single().host)
        assertSame(prefs.serverProfiles, prefs.serverProfiles)
        assertSame(prefs.jellyfinServerProfiles, prefs.jellyfinServerProfiles)
        assertSame(prefs.embyServerProfiles, prefs.embyServerProfiles)
        assertSame(prefs.fileSources, prefs.fileSources)
        target.manager.importJson(source.manager.exportJson(includeCredentials = true))
        assertEquals("sender-plex-token", target.tokens.tokenForServer("plex"))
        assertEquals("sender-jf-token", target.tokens.jellyfinTokenForServer("jf"))
        assertEquals("sender-emby-token", target.tokens.embyTokenForServer("emby"))
        assertEquals("sender-nas-password", target.tokens.smbPasswordForSource("nas"))
    }

    @Test fun companionAccountsMergeKeepsWarmedLocalSourcesAndRemapsCollidingRemoteIds() {
        val receiver = BackupFixture("receiver")
        val sender = BackupFixture("sender")
        val prefs = receiver.prefs
        val oldPlex = prefs.serverProfiles
        val oldJf = prefs.jellyfinServerProfiles
        val oldEmby = prefs.embyServerProfiles
        val oldFiles = prefs.fileSources
        val oldScope = prefs.filePlaybackScopes.getValue("nas")
        val senderScope = sender.prefs.filePlaybackScopes.getValue("nas")
        val json = Json { ignoreUnknownKeys = true }
        val incoming = json.decodeFromString(SettingsBackup.serializer(), sender.manager.exportJson(true))
        val current = json.decodeFromString(SettingsBackup.serializer(), receiver.manager.exportJson(true))
        val merged = CompanionBackupPolicy.merge(incoming, current, "accounts", overwrite = true, deviceSettings = false)
        assertFalse(merged.contains(senderScope))
        assertFalse(merged.contains(oldScope))
        receiver.manager.importJson(merged)
        assertEquals(oldPlex.single(), prefs.serverProfiles.single { it.id == "plex" })
        assertEquals(oldJf.single(), prefs.jellyfinServerProfiles.single { it.id == "jf" })
        assertEquals(oldEmby.single(), prefs.embyServerProfiles.single { it.id == "emby" })
        assertEquals(oldFiles.single(), prefs.fileSources.single { it.id == "nas" })
        val newPlex = prefs.serverProfiles.single { it.host == "sender-plex.local" }
        val newJf = prefs.jellyfinServerProfiles.single { it.host == "sender-jf.local" }
        val newEmby = prefs.embyServerProfiles.single { it.host == "sender-emby.local" }
        val newNas = prefs.fileSources.single { it.host == "sender-nas.local" }
        assertNotEquals("plex", newPlex.id)
        assertNotEquals("jf", newJf.id)
        assertNotEquals("emby", newEmby.id)
        assertNotEquals("nas", newNas.id)
        assertEquals("receiver-plex-token", receiver.tokens.tokenForServer("plex"))
        assertEquals("receiver-jf-token", receiver.tokens.jellyfinTokenForServer("jf"))
        assertEquals("receiver-emby-token", receiver.tokens.embyTokenForServer("emby"))
        assertEquals("receiver-nas-password", receiver.tokens.smbPasswordForSource("nas"))
        assertEquals("sender-plex-token", receiver.tokens.tokenForServer(newPlex.id))
        assertEquals("sender-jf-token", receiver.tokens.jellyfinTokenForServer(newJf.id))
        assertEquals("sender-emby-token", receiver.tokens.embyTokenForServer(newEmby.id))
        assertEquals("sender-nas-password", receiver.tokens.smbPasswordForSource(newNas.id))
        assertEquals(oldScope, prefs.filePlaybackScopes.getValue("nas"))
        val newScope = prefs.filePlaybackScopes.getValue(newNas.id)
        assertNotEquals(oldScope, newScope)
        assertNotEquals(senderScope, newScope)
        // Re-importing the same account payload must not allocate another source identity.
        val next = json.decodeFromString(SettingsBackup.serializer(), receiver.manager.exportJson(true))
        receiver.manager.importJson(CompanionBackupPolicy.merge(incoming, next, "accounts",
            overwrite = true, deviceSettings = false))
        assertEquals(2, prefs.serverProfiles.size)
        assertEquals(2, prefs.jellyfinServerProfiles.size)
        assertEquals(2, prefs.embyServerProfiles.size)
        assertEquals(2, prefs.fileSources.size)
        assertEquals(newScope, prefs.filePlaybackScopes.getValue(newNas.id))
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
