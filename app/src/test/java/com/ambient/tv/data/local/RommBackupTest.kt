package com.ambient.tv.data.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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
