package com.ambient.tv.data.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Assert.assertNotEquals
import com.ambient.tv.romm.RommAccountStore
import com.ambient.tv.romm.RommAuth
import com.ambient.tv.romm.RommKeys
import com.ambient.tv.romm.RommNamespace
import okhttp3.HttpUrl.Companion.toHttpUrl

class RommBackupTest {
    private fun manager(preferences: AppPreferences, tokens: TokenStore = TokenStore(memoryPreferences(), preferences)) =
        SettingsBackupManager(preferences, tokens)

    @Test fun addressAndAccountTravelButEachDeviceSignsInItself() {
        val source = AppPreferences(memoryPreferences()).apply {
            rommEnabled = true
            rommServerUrl = "http://nas:8080"
            rommUsername = "player"
            rommAuthMode = "token"
        }
        val sourceTokens = TokenStore(memoryPreferences(), source).apply { rommToken = "rmm_secret" }
        val exported = manager(source, sourceTokens).exportJson()
        assertFalse("The device token never leaves the device", exported.contains("rmm_secret"))

        val target = AppPreferences(memoryPreferences())
        manager(target).importJson(exported)
        assertTrue(target.rommEnabled)
        assertEquals("http://nas:8080", target.rommServerUrl)
        assertEquals("player", target.rommUsername)
        assertEquals("", target.rommAuthMode)
        assertFalse(target.isRommConfigured)
    }

    @Test fun theSameServerKeepsThisDevicesSignIn() {
        val target = AppPreferences(memoryPreferences()).apply {
            rommServerUrl = "http://nas:8080"
            rommAuthMode = "basic"
        }
        val source = AppPreferences(memoryPreferences()).apply {
            rommEnabled = true
            rommServerUrl = "http://nas:8080"
        }
        manager(target).importJson(manager(source).exportJson())
        assertEquals("basic", target.rommAuthMode)
        assertTrue(target.isRommConfigured)
    }

    @Test fun caseSensitiveEndpointAndAccountChangesRequireSignIn() {
        for ((url, name) in listOf(
            "https://nas/romm" to "anna",
            "https://nas/RomM" to "Anna",
        )) {
            val target = AppPreferences(memoryPreferences()).apply {
                rommEnabled = true
                rommServerUrl = "https://nas/RomM"
                rommUsername = "anna"
                rommAuthMode = "token"
            }
            val tokens = TokenStore(memoryPreferences(), target).apply { rommToken = "existing_device_token" }
            val source = AppPreferences(memoryPreferences()).apply {
                rommEnabled = true
                rommServerUrl = url
                rommUsername = name
            }
            manager(target, tokens).importJson(manager(source).exportJson())
            assertEquals("", target.rommAuthMode)
            assertFalse(target.isRommConfigured)
            assertEquals(url, target.rommServerUrl)
            assertEquals(name, target.rommUsername)
        }
    }

    @Test fun legacyBindingSurvivesRestoreBeforeFirstAccountReadAndRelogin() {
        val storage = memoryPreferences()
        val secrets = memoryPreferences()
        val target = AppPreferences(storage).apply {
            rommEnabled = true; rommServerUrl = "https://nas/RomM"; rommUsername = "Player"; rommAuthMode = "token"
        }
        val tokens = TokenStore(secrets, target).apply { rommToken = "old-token" }
        val legacy = RommNamespace.legacy("https://nas/RomM", "Player")
        val source = AppPreferences(memoryPreferences()).apply {
            rommEnabled = true; rommServerUrl = "https://nas/romm"; rommUsername = "player"
        }
        manager(target, tokens).importJson(manager(source).exportJson())
        assertEquals("", target.rommAuthMode)
        val restarted = AppPreferences(storage)
        val accounts = RommAccountStore(restarted, TokenStore(secrets, restarted))
        accounts.signedIn("https://nas/romm".toHttpUrl(), RommAuth.Token("other"), "player", "1")
        assertNotEquals(legacy, accounts.account()!!.serverKey)
        accounts.signOut()
        accounts.signedIn("https://nas/RomM".toHttpUrl(), RommAuth.Token("rotated"), "Player", "1")
        assertEquals(legacy, accounts.account()!!.serverKey)
    }

    @Test fun restoreRetiresTheLiveAccountOwnerButEquivalentAddressDoesNot() {
        val target = AppPreferences(memoryPreferences()).apply {
            rommEnabled = true; rommServerUrl = "https://nas/RomM"; rommUsername = "Player"; rommAuthMode = "token"
        }
        val tokens = TokenStore(memoryPreferences(), target).apply { rommToken = "old" }
        val accounts = RommAccountStore(target, tokens)
        val owner = checkNotNull(accounts.captureOwner())
        fun restore(url: String) {
            val source = AppPreferences(memoryPreferences()).apply {
                rommEnabled = true; rommServerUrl = url; rommUsername = "Player"
            }
            manager(target, tokens).importJson(manager(source).exportJson())
        }
        restore("https://NAS:443/RomM/")
        assertTrue(accounts.isCurrent(owner))
        restore("https://nas/romm")
        assertFalse(accounts.isCurrent(owner))
        assertTrue(accounts.changes.value > owner.revision)
        assertFalse(accounts.publishIfCurrent(owner) { error("retired owner published") })
    }

    @Test fun legacyUppercaseApiSuffixCannotRedirectExistingCredentials() {
        for (suffix in listOf("API", "Api", "aPi")) {
            val storage = memoryPreferences()
            val secrets = memoryPreferences()
            val previousEndpoint = "https://nas/RomM"
            val target = AppPreferences(storage).apply {
                rommEnabled = true
                // Older backup restore stored the raw address but ignored API suffix case.
                rommServerUrl = "$previousEndpoint/$suffix"
                rommUsername = "Player"
                rommAuthMode = "token"
            }
            val tokens = TokenStore(secrets, target).apply { rommToken = "old-token" }
            val accounts = RommAccountStore(target, tokens)
            assertEquals(null, accounts.account())
            assertEquals("", target.rommAuthMode)
            assertEquals(previousEndpoint, target.rommServerUrl)
            val restarted = AppPreferences(storage)
            val restoredAccounts = RommAccountStore(restarted, TokenStore(secrets, restarted))
            restoredAccounts.signedIn("$previousEndpoint/$suffix".toHttpUrl(), RommAuth.Token("new"), "Player", "1")
            assertEquals(RommNamespace.exact("$previousEndpoint/$suffix", "Player"), restoredAccounts.account()!!.serverKey)
            restoredAccounts.signedIn(previousEndpoint.toHttpUrl(), RommAuth.Token("original"), "Player", "1")
            assertEquals(RommNamespace.legacy(previousEndpoint, "Player"), restoredAccounts.account()!!.serverKey)
        }
    }

    @Test fun aVerifiedBaseEndingInApiSurvivesPersistenceAndLegacyCorrection() {
        val target = AppPreferences(memoryPreferences()).apply {
            rommEnabled = true
            rommServerUrl = "https://nas/RomM/api/API"
            rommUsername = "Player"
            rommAuthMode = "token"
        }
        val tokens = TokenStore(memoryPreferences(), target).apply { rommToken = "old" }
        val accounts = RommAccountStore(target, tokens)
        assertEquals(null, accounts.account())
        assertEquals("", target.rommAuthMode)
        assertEquals("https://nas/RomM/api/api", target.rommServerUrl)
        val actualBase = checkNotNull(RommKeys.normalizeUrl(target.rommServerUrl))
        assertEquals("https://nas/RomM/api", actualBase.toString())
        accounts.signedIn(actualBase, RommAuth.Token("verified"), "Player", "1")
        assertEquals(actualBase, accounts.account()!!.baseUrl)
        assertEquals(RommNamespace.legacy(actualBase.toString(), "Player"), accounts.account()!!.serverKey)

        val fresh = AppPreferences(memoryPreferences())
        val freshAccounts = RommAccountStore(fresh, TokenStore(memoryPreferences(), fresh))
        freshAccounts.signedIn(actualBase, RommAuth.Token("fresh"), "Player", "1")
        assertEquals(actualBase, freshAccounts.account()!!.baseUrl)
        assertEquals(RommKeys.serverKey(actualBase, "Player"), freshAccounts.account()!!.serverKey)
    }

    @Test fun unsignedDeviceDoesNotPersistLegacyMarkerOnAccountRead() {
        val storage = memoryPreferences()
        val target = AppPreferences(storage)
        val accounts = RommAccountStore(target, TokenStore(memoryPreferences(), target))
        assertEquals(null, accounts.configuredAccount())
        assertFalse(storage.contains("romm_legacy_namespace_owner_v2"))
    }

    @Test fun newDeviceNeverAdoptsAnUnboundLegacyNamespace() {
        val target = AppPreferences(memoryPreferences())
        val accounts = RommAccountStore(target, TokenStore(memoryPreferences(), target))
        val url = "https://nas/RomM".toHttpUrl()
        accounts.signedIn(url, RommAuth.Token("new"), "Player", "1")
        assertEquals(RommKeys.serverKey(url, "Player"), accounts.account()!!.serverKey)
        assertNotEquals(RommNamespace.legacy(url.toString(), "Player"), accounts.account()!!.serverKey)
    }

    @Test fun anotherAccountOrAnAddressTypedDifferentlyIsHandledByWhatItIs() {
        val target = AppPreferences(memoryPreferences()).apply {
            rommServerUrl = "http://nas:8080"
            rommUsername = "anna"
            rommAuthMode = "token"
        }
        // The same server written another way keeps the sign-in.
        manager(target).importJson(manager(AppPreferences(memoryPreferences()).apply {
            rommEnabled = true
            rommServerUrl = "http://NAS:8080/"
            rommUsername = "anna"
        }).exportJson())
        assertEquals("token", target.rommAuthMode)
        // Another account on it does not: its data would be filed under that account.
        manager(target).importJson(manager(AppPreferences(memoryPreferences()).apply {
            rommEnabled = true
            rommServerUrl = "http://nas:8080"
            rommUsername = "ben"
        }).exportJson())
        assertEquals("", target.rommAuthMode)
        assertEquals("ben", target.rommUsername)
    }
}
