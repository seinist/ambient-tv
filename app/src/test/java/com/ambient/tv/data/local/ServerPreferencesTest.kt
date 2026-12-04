package com.ambient.tv.data.local

import org.junit.Assert.assertEquals
import org.junit.Test

class ServerPreferencesTest {
    @Test fun aServerWithoutItsOwnWaitUsesTheDefault() {
        val preferences = AppPreferences(memoryPreferences())
        preferences.wolRetryCount = 1
        preferences.wolRetryCounts = mapOf("mac:aabbccddeeff" to 3, "host:nas" to 99)
        assertEquals(3, preferences.wolRetryCountFor("mac:aabbccddeeff"))
        // An invalid stored value is dropped and the default applies.
        assertEquals(1, preferences.wolRetryCountFor("host:nas"))
        assertEquals(1, preferences.wolRetryCountFor(null))
    }

    @Test fun serverNamesKeepOnlyRealNames() {
        val preferences = AppPreferences(memoryPreferences())
        preferences.serverNames = mapOf("mac:aabbccddeeff" to "  Heimserver  ", "host:nas" to " ")
        assertEquals(mapOf("mac:aabbccddeeff" to "Heimserver"), preferences.serverNames)
    }
}
