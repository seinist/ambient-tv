package com.ambient.tv.companion

import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.data.local.SettingsBackup
import com.ambient.tv.data.local.SettingsBackupManager
import com.ambient.tv.data.local.TokenStore
import com.ambient.tv.data.local.memoryPreferences
import com.ambient.tv.moonlight.MoonlightHost
import com.ambient.tv.moonlight.MoonlightStreamProfile
import com.ambient.tv.x.XAccountStore
import com.ambient.tv.x.XSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** RetroAchievements, X, RomM and Moonlight through selection, wire document, merge and importer. */
class CompanionAccountTransferTest {
    private class Device {
        val preferences = AppPreferences(memoryPreferences())
        val tokens = TokenStore(memoryPreferences(), preferences)
        val x = XAccountStore(memoryPreferences())
        val backups = SettingsBackupManager(preferences, tokens, null, xAccounts = x)
        fun snapshot(sessions: Boolean = true): SettingsBackup =
            backups.previewJson(backups.exportJson(includeCredentials = true, includeSessions = sessions))
    }

    private val session = XSession("0123456789abcdef", "fedcba9876543210", "42", "ambient", "Ambient", "https://pbs.twimg.com/a.jpg")
    private val gamingPc = MoonlightHost("pc-1", "192.168.1.20", name = "Gaming PC")

    private fun sender() = Device().apply {
        tokens.retroAchievementsUser = "player"
        tokens.retroAchievementsToken = "ra-token"
        x.save(session)
        preferences.rommEnabled = true
        preferences.rommServerUrl = "https://romm.example"
        preferences.rommUsername = "ana"
        preferences.rommAuthMode = "basic"
        tokens.rommPassword = "secret"
        preferences.moonlightEnabled = true
        preferences.moonlightHosts = listOf(gamingPc)
        preferences.moonlightHostProfiles = mapOf("pc-1" to MoonlightStreamProfile(width = 1280, height = 720))
    }

    private fun transfer(from: Device, to: Device, selected: Set<String>? = null, credentials: Boolean = true,
        sessions: Boolean = true, overwrite: Boolean = false) {
        val snapshot = from.snapshot()
        val chosen = selectSyncAccounts(snapshot, selected ?: defaultSyncAccounts(syncAccountChoices(snapshot)))
        val wire = CompanionBackupPolicy.prepare(chosen, credentials, "accounts", sessions)
        // The receiver sanitizes again, then merges into its own complete snapshot.
        val safe = CompanionBackupPolicy.prepare(to.backups.previewJson(wire), credentials, "accounts", sessions)
        to.backups.importJson(CompanionBackupPolicy.merge(to.backups.previewJson(safe), to.snapshot(), "accounts", overwrite, false))
    }

    @Test fun everyAccountIsOfferedAndCanBeLeftOut() {
        val snapshot = sender().snapshot()
        val keys = syncAccountChoices(snapshot).map { it.key }
        assertTrue(keys.containsAll(listOf(RETROACHIEVEMENTS_CHOICE, X_CHOICE, ROMM_CHOICE, MOONLIGHT_CHOICE_PREFIX + "pc-1")))
        assertTrue(syncAccountChoices(snapshot).any { it.label == "X · @ambient" })
        assertTrue(syncAccountChoices(snapshot).any { it.label == "RomM · romm.example" })
        assertTrue(syncAccountChoices(snapshot).any { it.label == "Moonlight · Gaming PC" })
        val none = selectSyncAccounts(snapshot, emptySet())
        assertNull(none.extras?.sessions?.retroAchievements)
        assertNull(none.extras?.sessions?.x)
        assertNull(none.extras?.credentials?.rommPassword)
        assertNull(none.extras?.connections)
        val rommOnly = selectSyncAccounts(snapshot, setOf(ROMM_CHOICE)).extras?.connections
        assertEquals("ana", rommOnly?.rommUsername)
        assertNull(rommOnly?.moonlightHosts)
    }

    @Test fun sessionsAndPasswordSignTheReceiverIn() {
        val receiver = Device().apply {
            preferences.moonlightHosts = listOf(MoonlightHost("tv-own", "192.168.1.30", name = "Office"))
        }
        transfer(sender(), receiver)
        assertEquals("player", receiver.tokens.retroAchievementsUser)
        assertEquals("ra-token", receiver.tokens.retroAchievementsToken)
        assertEquals(session, receiver.x.current())
        assertTrue(receiver.preferences.xEnabled)
        assertEquals("https://romm.example", receiver.preferences.rommServerUrl)
        assertEquals("ana", receiver.preferences.rommUsername)
        assertTrue(receiver.preferences.rommEnabled)
        assertEquals("basic", receiver.preferences.rommAuthMode)
        assertEquals("secret", receiver.tokens.rommPassword)
        // The receiver's own computer stays; the sender's is added with its stream profile.
        assertEquals(listOf("tv-own", "pc-1"), receiver.preferences.moonlightHosts.map { it.id })
        assertEquals(1280, receiver.preferences.moonlightHostProfiles["pc-1"]?.width)
        assertTrue(receiver.preferences.moonlightEnabled)
    }

    @Test fun withoutSessionsAndCredentialsOnlyAddressesTravel() {
        val receiver = Device()
        transfer(sender(), receiver, credentials = false, sessions = false)
        assertNull(receiver.tokens.retroAchievementsUser)
        assertNull(receiver.x.current())
        assertEquals("https://romm.example", receiver.preferences.rommServerUrl)
        // Signs in itself (device pairing or password) before RomM is used.
        assertEquals("", receiver.preferences.rommAuthMode)
        assertNull(receiver.tokens.rommPassword)
        assertEquals(listOf("pc-1"), receiver.preferences.moonlightHosts.map { it.id })
    }

    @Test fun aWorkingRommSignInAndExistingSessionsStay() {
        val receiver = Device().apply {
            preferences.rommServerUrl = "https://romm.example"
            preferences.rommUsername = "ana"
            preferences.rommAuthMode = "token"
            tokens.rommToken = "rmm_device"
            tokens.retroAchievementsUser = "other"
            tokens.retroAchievementsToken = "other-token"
        }
        transfer(sender(), receiver)
        assertEquals("token", receiver.preferences.rommAuthMode)
        assertEquals("rmm_device", receiver.tokens.rommToken)
        assertNull(receiver.tokens.rommPassword)
        assertEquals("other", receiver.tokens.retroAchievementsUser)
        transfer(sender(), receiver, overwrite = true)
        assertEquals("player", receiver.tokens.retroAchievementsUser)
        // Overwrite still never replaces a paired device token of the same account.
        assertEquals("token", receiver.preferences.rommAuthMode)
    }

    @Test fun anotherRommAccountIsReplacedOnlyWithOverwriteAndNeverKeepsItsPassword() {
        val receiver = Device().apply {
            preferences.rommServerUrl = "https://other.example"
            preferences.rommUsername = "bob"
            preferences.rommAuthMode = "basic"
            tokens.rommPassword = "bobs"
        }
        transfer(sender(), receiver)
        assertEquals("https://other.example", receiver.preferences.rommServerUrl)
        assertEquals("bobs", receiver.tokens.rommPassword)
        // Without the sender's password the new account must sign in; bob's password is not reused.
        transfer(sender(), receiver, credentials = false, overwrite = true)
        assertEquals("https://romm.example", receiver.preferences.rommServerUrl)
        assertEquals("ana", receiver.preferences.rommUsername)
        assertEquals("", receiver.preferences.rommAuthMode)
    }

    @Test fun aComputerAtTheSameAddressKeepsItsIdAndPairing() {
        val receiver = Device().apply {
            preferences.moonlightHosts = listOf(MoonlightHost("paired", "192.168.1.20", name = "Old name"))
        }
        transfer(sender(), receiver)
        assertEquals(listOf("paired"), receiver.preferences.moonlightHosts.map { it.id })
        assertEquals("Old name", receiver.preferences.moonlightHosts.single().name)
        transfer(sender(), receiver, overwrite = true)
        assertEquals(listOf("paired"), receiver.preferences.moonlightHosts.map { it.id })
        assertEquals("Gaming PC", receiver.preferences.moonlightHosts.single().name)
        assertEquals(1280, receiver.preferences.moonlightHostProfiles["paired"]?.width)
    }

    @Test fun aTakenIdGetsANewOne() {
        val receiver = Device().apply {
            preferences.moonlightHosts = listOf(MoonlightHost("pc-1", "192.168.1.99", name = "Other"))
        }
        transfer(sender(), receiver)
        val hosts = receiver.preferences.moonlightHosts
        assertEquals(2, hosts.size)
        assertEquals("192.168.1.99", hosts.first { it.id == "pc-1" }.host)
        assertFalse(hosts.last().id == "pc-1")
        assertEquals("192.168.1.20", hosts.last().host)
    }
}
