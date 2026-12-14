package com.ambient.tv.connectivity

import com.ambient.tv.R
import com.ambient.tv.notifications.AppNotice
import com.ambient.tv.notifications.NoticePhase
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LoginProblemsTest {
    private fun notice(key: String, vararg systems: String) =
        AppNotice(key, R.string.notice_unreachable, systems = systems.toList(), phase = NoticePhase.ERROR)

    @Test fun aRetryCannotFixRejectedSignInsButStillHelpsAnOfflineService() {
        val login = listOf("plex", "tvheadend")
        assertTrue(onlyLoginProblems(notice(LOGIN_NOTICE_KEY, "plex"), login))
        assertTrue(onlyLoginProblems(notice("connection:mac:1", "plex", "tvheadend"), login))
        // Jellyfin on the same machine is merely offline: retrying is still useful.
        assertFalse(onlyLoginProblems(notice("connection:mac:1", "plex", "jellyfin"), login))
        assertFalse(onlyLoginProblems(notice("connection:mac:1", "plex"), emptyList()))
        assertFalse(onlyLoginProblems(notice("network"), login))
    }
}
