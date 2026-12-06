package com.ambient.tv.companion

import com.ambient.tv.data.files.FileSource
import com.ambient.tv.data.local.ServerBackup
import com.ambient.tv.data.local.JellyfinServerBackup
import com.ambient.tv.data.local.EmbyServerBackup
import com.ambient.tv.domain.model.ServerProfile
import com.ambient.tv.domain.model.JellyfinServerProfile
import com.ambient.tv.domain.model.EmbyServerProfile
import com.ambient.tv.data.local.PortableSettingsExtras
import com.ambient.tv.data.local.SettingsBackup
import com.ambient.tv.data.local.SettingsBackupExtras
import com.ambient.tv.games.library.GameLibraryFolder
import com.ambient.tv.games.library.GamePortableState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GameLibraryCompanionSyncTest {
    private val json = CompanionBackupPolicy.json
    private val videoSource = FileSource(id = "tv-media", name = "Video NAS",
        kind = "smb", host = "nas.home", share = "Media", showInFiles = true)
    private val gameSource = videoSource.copy(id = "handheld-retro",
        name = "Retro NAS", showInFiles = false)

    private fun extras(folders: List<GameLibraryFolder> = emptyList(),
        games: List<GamePortableState>? = null) = SettingsBackupExtras(
        portable = PortableSettingsExtras(gameLibraryFolders = folders, gameLibraryOverrides = games))

    private fun transfer(source: SettingsBackup, target: SettingsBackup): SettingsBackup {
        val prepared = CompanionBackupPolicy.prepare(source, credentials = false, mode = "settings")
        val incoming = json.decodeFromString<SettingsBackup>(prepared)
        return json.decodeFromString<SettingsBackup>(
            CompanionBackupPolicy.merge(incoming, target, "settings",
                overwrite = true, deviceSettings = true))
    }

    @Test fun gameOnlySourceReusesReceiverVideoShareWithoutHidingIt() {
        val folder = GameLibraryFolder(id = "folder-snes", sourceId = gameSource.id,
            path = "Games/SNES", systemId = "snes")
        val source = SettingsBackup(schemaVersion = 83, exportedAtEpochMs = 2,
            fileSources = listOf(gameSource), extras = extras(listOf(folder)))
        val target = SettingsBackup(schemaVersion = 83, exportedAtEpochMs = 1,
            fileSources = listOf(videoSource), extras = extras())
        val merged = transfer(source, target)
        assertEquals(1, merged.fileSources.size)
        assertEquals(videoSource.id, merged.fileSources.single().id)
        assertTrue(merged.fileSources.single().showInFiles)
        val mapped = requireNotNull(merged.extras?.portable?.gameLibraryFolders).single()
        assertEquals(videoSource.id, mapped.sourceId)
        assertFalse(mapped.alsoShowInFiles)
    }

    @Test fun newGameOnlyNetworkSourceStaysHiddenFromFilesAfterSync() {
        val source = SettingsBackup(schemaVersion = 83, exportedAtEpochMs = 2,
            fileSources = listOf(gameSource), extras = extras(listOf(
                GameLibraryFolder(id = "folder-snes", sourceId = gameSource.id,
                    path = "SNES", systemId = "snes"))))
        val merged = transfer(source, SettingsBackup(schemaVersion = 83, exportedAtEpochMs = 1))
        assertEquals(1, merged.fileSources.size)
        assertFalse(merged.fileSources.single().showInFiles)
        assertEquals(gameSource.id, merged.extras!!.portable!!.gameLibraryFolders!!.single().sourceId)
    }

    @Test fun companionMovesPerGameUserChoicesToTheMatchedNas() {
        val source = SettingsBackup(schemaVersion = 83, exportedAtEpochMs = 2,
            fileSources = listOf(gameSource), extras = extras(
                folders = listOf(GameLibraryFolder(id = "games", sourceId = gameSource.id,
                    path = "Games/SNES", systemId = "snes")),
                games = listOf(GamePortableState(
                    sourceId = gameSource.id, path = "Games/SNES/Chrono.sfc",
                    title = "Chrono Trigger", favorite = true, lastPlayed = 1234L))))
        val target = SettingsBackup(schemaVersion = 83, exportedAtEpochMs = 1,
            fileSources = listOf(videoSource))
        val result = transfer(source, target)
        val titles = requireNotNull(result.extras?.portable?.gameLibraryOverrides)
        assertEquals(1, titles.size)
        assertEquals(videoSource.id, titles.single().sourceId)
        assertTrue(titles.single().favorite)
        assertEquals("Chrono Trigger", titles.single().title)
    }

    @Test fun gameOnlySafPathsNeverTravelToAnotherDevice() {
        val local = FileSource(id = "phone-local", name = "Phone games",
            kind = "local", treeUri = "content://provider/tree/primary%3AGames",
            showInFiles = false)
        val source = SettingsBackup(schemaVersion = 83, exportedAtEpochMs = 2,
            fileSources = listOf(local), extras = extras(
                folders = listOf(GameLibraryFolder(id = "local-games",
                    sourceId = local.id, path = "primary:Games", systemId = "snes")),
                games = listOf(GamePortableState(sourceId = local.id,
                    path = "primary:Games/Metroid.sfc", favorite = true))))
        val payload = CompanionBackupPolicy.prepare(source, false, "settings")
        val prepared = json.decodeFromString<SettingsBackup>(payload)
        assertTrue(prepared.fileSources.isEmpty())
        assertTrue(prepared.extras?.portable?.gameLibraryFolders.orEmpty().isEmpty())
        assertTrue(prepared.extras?.portable?.gameLibraryOverrides.orEmpty().isEmpty())
    }

    @Test fun duplicateSenderSourceIdsCannotRouteFoldersGamesOrCredentials() {
        val ambiguous = gameSource.copy(host = "other-nas.home")
        val source = SettingsBackup(schemaVersion = 83, exportedAtEpochMs = 2,
            fileSources = listOf(gameSource, ambiguous),
            smbPasswords = mapOf(gameSource.id to "ambiguous-password"),
            extras = extras(listOf(GameLibraryFolder(id = "folder", sourceId = gameSource.id, path = "SNES", systemId = "snes")),
                listOf(GamePortableState(gameSource.id, "SNES/game.sfc", favorite = true))))
        val prepared = json.decodeFromString<SettingsBackup>(
            CompanionBackupPolicy.prepare(source, credentials = true, mode = "settings"))
        assertTrue(prepared.fileSources.isEmpty())
        assertTrue(prepared.smbPasswords.isEmpty())
        assertTrue(prepared.extras?.portable?.gameLibraryFolders.orEmpty().isEmpty())
        val target = SettingsBackup(schemaVersion = 83, exportedAtEpochMs = 1)
        val direct = json.decodeFromString<SettingsBackup>(
            CompanionBackupPolicy.merge(source, target, "settings", true, true))
        assertTrue(direct.fileSources.isEmpty())
        assertTrue(direct.smbPasswords.isEmpty())
        assertTrue(direct.extras?.portable?.gameLibraryOverrides.orEmpty().isEmpty())
    }

    @Test fun reusedSenderIdCannotAttachAnOrphanedReceiverRowToNewNas() {
        val source = SettingsBackup(schemaVersion = 83, exportedAtEpochMs = 2,
            fileSources = listOf(gameSource))
        val target = SettingsBackup(schemaVersion = 83, exportedAtEpochMs = 1,
            extras = extras(listOf(GameLibraryFolder(id = "orphan-folder", sourceId = gameSource.id,
                path = "SNES", systemId = "snes")),
                listOf(GamePortableState(gameSource.id, "SNES/game.sfc", favorite = true))))
        for (mode in listOf("settings", "accounts")) {
            val merged = json.decodeFromString<SettingsBackup>(
                CompanionBackupPolicy.merge(source, target, mode, true, true))
            assertEquals(gameSource.id, merged.fileSources.single().id)
            assertTrue(merged.extras?.portable?.gameLibraryFolders.orEmpty().isEmpty())
            assertTrue(merged.extras?.portable?.gameLibraryOverrides.orEmpty().isEmpty())
        }
    }

    @Test fun preferencesModeCannotApplyUnmappedGameGraphEvenForDirectMerge() {
        val local = GamePortableState(videoSource.id, "local.sfc", favorite = true)
        val sender = SettingsBackup(schemaVersion = 83, exportedAtEpochMs = 2,
            fileSources = listOf(gameSource),
            extras = extras(games = listOf(GamePortableState(gameSource.id, "remote.sfc", favorite = true))))
        val target = SettingsBackup(schemaVersion = 83, exportedAtEpochMs = 1,
            fileSources = listOf(videoSource), extras = extras(games = listOf(local)))
        val result = json.decodeFromString<SettingsBackup>(
            CompanionBackupPolicy.merge(sender, target, "preferences", true, true))
        assertEquals(listOf(local), result.extras?.portable?.gameLibraryOverrides)
    }

    @Test fun generatedFolderIdCollisionAfterReceiverEditGetsFreshSuffix() {
        val folder = GameLibraryFolder(id = "same-id", sourceId = gameSource.id, path = "SNES", systemId = "snes")
        val sender = SettingsBackup(schemaVersion = 83, exportedAtEpochMs = 2,
            fileSources = listOf(gameSource), extras = extras(listOf(folder)))
        val target = SettingsBackup(schemaVersion = 83, exportedAtEpochMs = 1,
            fileSources = listOf(videoSource), extras = extras(listOf(
                GameLibraryFolder(id = "same-id", sourceId = videoSource.id, path = "Other", systemId = "snes"))))
        val first = transfer(sender, target)
        val folders = requireNotNull(first.extras?.portable?.gameLibraryFolders)
        val generated = folders.single { it.path == "SNES" }
        val edited = first.copy(extras = extras(folders.map {
            if (it.id == generated.id) it.copy(path = "Edited") else it
        }))
        val second = transfer(sender, edited)
        val finalFolders = requireNotNull(second.extras?.portable?.gameLibraryFolders)
        assertEquals(3, finalFolders.size)
        assertEquals(3, finalFolders.map { it.id }.toSet().size)
        assertEquals(generated.id + "-1", finalFolders.single { it.path == "SNES" }.id)
    }

    @Test fun omittedGameGraphDoesNotBecomeExplicitEmptyGraphOnWire() {
        val source = SettingsBackup(schemaVersion = 83, exportedAtEpochMs = 2,
            fileSources = listOf(gameSource),
            extras = SettingsBackupExtras(portable = PortableSettingsExtras()))
        val prepared = json.decodeFromString<SettingsBackup>(
            CompanionBackupPolicy.prepare(source, credentials = false, mode = "settings"))
        assertEquals(null, prepared.extras?.portable?.gameLibraryFolders)
        assertEquals(null, prepared.extras?.portable?.gameLibraryOverrides)
    }

    @Test fun differentSmbSecurityContractNeverInheritsReceiverCredentials() {
        val receiver = videoSource.copy(smbVersion = 2, encrypt = true)
        for (sender in listOf(receiver.copy(encrypt = false), receiver.copy(smbVersion = 1, encrypt = false))) {
            val source = SettingsBackup(schemaVersion = 83, exportedAtEpochMs = 2,
                fileSources = listOf(sender))
            val target = SettingsBackup(schemaVersion = 83, exportedAtEpochMs = 1,
                fileSources = listOf(receiver), smbPasswords = mapOf(receiver.id to "receiver-password"))
            val merged = transfer(source, target)
            assertEquals(receiver, merged.fileSources.single { it.id == receiver.id })
            val newSource = merged.fileSources.single { it.id != receiver.id }
            assertEquals(sender.copy(id = newSource.id), newSource)
            assertEquals(mapOf(receiver.id to "receiver-password"), merged.smbPasswords)
        }
    }

    @Test fun differentWebDavTransportOrPinnedPeerNeverInheritsReceiverCredentials() {
        val webdav = FileSource(id = "same-nas", name = "NAS", kind = "webdav",
            host = "nas.home", port = 443, share = "/Games", secure = true)
        val sftp = FileSource(id = "same-nas", name = "NAS", kind = "sftp",
            host = "nas.home", port = 22, share = "/Games", username = "games",
            serverKey = "SHA256:" + "a".repeat(43))
        for ((receiver, sender) in listOf(
            webdav to webdav.copy(secure = false),
            sftp to sftp.copy(serverKey = "SHA256:" + "b".repeat(43)),
        )) {
            val source = SettingsBackup(schemaVersion = 83, exportedAtEpochMs = 2,
                fileSources = listOf(sender), extras = extras(listOf(
                    GameLibraryFolder(id = "sender-folder", sourceId = sender.id, path = "SNES", systemId = "snes"))))
            val target = SettingsBackup(schemaVersion = 83, exportedAtEpochMs = 1,
                fileSources = listOf(receiver), smbPasswords = mapOf(receiver.id to "receiver-password"))
            val merged = transfer(source, target)
            assertEquals(2, merged.fileSources.size)
            assertEquals(receiver, merged.fileSources.single { it.id == receiver.id })
            val newSource = merged.fileSources.single { it.id != receiver.id }
            assertEquals(sender.copy(id = newSource.id), newSource)
            assertEquals(mapOf(receiver.id to "receiver-password"), merged.smbPasswords)
            assertEquals(newSource.id, merged.extras?.portable?.gameLibraryFolders?.single()?.sourceId)
        }
    }

    @Test fun sourceIdentityDoesNotConflateFieldsContainingTheOldTupleSeparator() {
        val receiver = videoSource.copy(username = "a\u0000b", domain = "c")
        val sender = videoSource.copy(username = "a", domain = "b\u0000c")
        val target = SettingsBackup(schemaVersion = 83, exportedAtEpochMs = 1, fileSources = listOf(receiver))
        val source = SettingsBackup(schemaVersion = 83, exportedAtEpochMs = 2, fileSources = listOf(sender))
        val merged = transfer(source, target)
        assertEquals(2, merged.fileSources.size)
        assertEquals(receiver, merged.fileSources.single { it.id == receiver.id })
    }

    @Test fun ambiguousSenderEndpointsCannotOverwriteOrExportCredentials() {
        val sender = SettingsBackup(schemaVersion = 83, exportedAtEpochMs = 2,
            fileSources = listOf(gameSource, gameSource.copy(id = "alias")),
            smbPasswords = mapOf(gameSource.id to "first", "alias" to "second"))
        val target = SettingsBackup(schemaVersion = 83, exportedAtEpochMs = 1,
            fileSources = listOf(videoSource), smbPasswords = mapOf(videoSource.id to "original"))
        val prepared = json.decodeFromString<SettingsBackup>(
            CompanionBackupPolicy.prepare(sender, credentials = true, mode = "settings"))
        assertTrue(prepared.fileSources.isEmpty())
        assertTrue(prepared.smbPasswords.isEmpty())
        // Settings replacement requires the explicit TV confirmation (overwrite).
        assertThrows(IllegalArgumentException::class.java) {
            CompanionBackupPolicy.merge(sender, target, "settings", false, true)
        }
        val merged = json.decodeFromString<SettingsBackup>(
            CompanionBackupPolicy.merge(sender, target, "settings", true, true))
        assertEquals(target.fileSources, merged.fileSources)
        assertEquals(target.smbPasswords, merged.smbPasswords)
    }

    @Test fun ambiguousReceiverEndpointsAndIdsAreNeverCredentialTargets() {
        val sender = SettingsBackup(schemaVersion = 83, exportedAtEpochMs = 2,
            fileSources = listOf(gameSource), smbPasswords = mapOf(gameSource.id to "remote"),
            extras = extras(listOf(GameLibraryFolder(id = "new", sourceId = gameSource.id,
                path = "Games", systemId = "snes"))))
        for (other in listOf(videoSource.copy(id = "another"), videoSource.copy(host = "other-nas.home"))) {
            val target = SettingsBackup(schemaVersion = 83, exportedAtEpochMs = 1,
                fileSources = listOf(videoSource, other), smbPasswords = mapOf(videoSource.id to "original"))
            val merged = json.decodeFromString<SettingsBackup>(
                CompanionBackupPolicy.merge(sender, target, "settings", true, true))
            assertEquals(target.fileSources, merged.fileSources)
            assertEquals(target.smbPasswords, merged.smbPasswords)
            assertTrue(merged.extras?.portable?.gameLibraryFolders.orEmpty().isEmpty())
        }
    }

    @Test fun orphanedCredentialIdIsReservedWhenImportingNewNas() {
        val sender = SettingsBackup(schemaVersion = 83, exportedAtEpochMs = 2,
            fileSources = listOf(gameSource))
        val target = SettingsBackup(schemaVersion = 83, exportedAtEpochMs = 1,
            smbPasswords = mapOf(gameSource.id to "old-password"),
            sshKeys = mapOf(gameSource.id to "old-key"))
        val merged = transfer(sender, target)
        val newId = merged.fileSources.single().id
        assertTrue(newId != gameSource.id)
        assertFalse(newId in merged.smbPasswords)
        assertFalse(newId in merged.sshKeys)
    }

    @Test fun ambiguousMediaAccountsCannotExportSessionsOrReplaceReceiverAccounts() {
        val plex = ServerBackup(ServerProfile("p", "Plex", "plex.home"), "plex-token")
        val jellyfin = JellyfinServerBackup(JellyfinServerProfile("j", "Jellyfin", "jf.home"),
            "jf-token", "jf-password")
        val emby = EmbyServerBackup(EmbyServerProfile("e", "Emby", "emby.home"),
            "emby-token", "emby-password")
        val target = SettingsBackup(schemaVersion = 83, exportedAtEpochMs = 1,
            servers = listOf(plex), jellyfinServers = listOf(jellyfin), embyServers = listOf(emby))
        val sender = target.copy(exportedAtEpochMs = 2,
            servers = listOf(plex.copy(token = "bad"), plex.copy(profile = plex.profile.copy(host = "other.home"))),
            jellyfinServers = listOf(jellyfin.copy(password = "bad"), jellyfin.copy(profile = jellyfin.profile.copy(id = "alias-j"))),
            embyServers = listOf(emby.copy(password = "bad"), emby.copy(profile = emby.profile.copy(id = "alias-e"))))
        val prepared = json.decodeFromString<SettingsBackup>(
            CompanionBackupPolicy.prepare(sender, credentials = true, mode = "settings"))
        assertTrue(prepared.servers.isEmpty())
        assertTrue(prepared.jellyfinServers.isEmpty())
        assertTrue(prepared.embyServers.isEmpty())
        for (mode in listOf("accounts", "settings")) {
            // Settings mode only merges after the explicit TV confirmation.
            for (overwrite in if (mode == "settings") listOf(true) else listOf(false, true)) {
                val merged = json.decodeFromString<SettingsBackup>(
                    CompanionBackupPolicy.merge(sender, target, mode, overwrite, true))
                assertEquals(target.servers, merged.servers)
                assertEquals(target.jellyfinServers, merged.jellyfinServers)
                assertEquals(target.embyServers, merged.embyServers)
            }
        }
    }

    @Test fun danglingReceiverActiveIdCannotSelectUnrelatedNewAccount() {
        val first = ServerBackup(ServerProfile("stale", "First", "first.home"), "first-token")
        val second = ServerBackup(ServerProfile("chosen", "Second", "second.home"), "second-token")
        val sender = SettingsBackup(schemaVersion = 83, exportedAtEpochMs = 2,
            servers = listOf(first, second), activeServerId = second.profile.id)
        val target = SettingsBackup(schemaVersion = 83, exportedAtEpochMs = 1, activeServerId = first.profile.id)
        val merged = json.decodeFromString<SettingsBackup>(
            CompanionBackupPolicy.merge(sender, target, "settings", true, true))
        assertEquals(2, merged.servers.size)
        assertTrue(merged.servers.none { it.profile.id == first.profile.id })
        assertEquals(second.profile.id, merged.activeServerId)
    }
}
