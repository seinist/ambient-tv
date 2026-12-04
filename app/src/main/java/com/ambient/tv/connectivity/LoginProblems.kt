package com.ambient.tv.connectivity

import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.data.local.plexLoginKey

/**
 * Services whose server answered but rejected the sign-in (HTTP 401/403). Unlike an outage they
 * are fixed in the settings, never by "retry" or a wake: the app says so, for every affected
 * service at once, and leads to each one's sign-in settings.
 */
internal fun loginProblemSystems(preferences: AppPreferences): List<String> {
    val rejected = preferences.loginRejected
    return buildList {
        if (preferences.hasPlexEndpoint && preferences.activeServerId?.let { plexLoginKey(it) in rejected } == true) add("plex")
        if (preferences.jellyfinEnabled && preferences.activeJellyfinServerId?.let { "jellyfin:$it" in rejected } == true) add("jellyfin")
        if (preferences.embyEnabled && preferences.activeEmbyServerId?.let { "emby:$it" in rejected } == true) add("emby")
        if (preferences.tvheadendLoginRejected) add("tvheadend")
    }
}

/** Notice key of the shared "sign-in rejected" status row. */
internal const val LOGIN_NOTICE_KEY = "login"

/** The row's failed services all have a rejected sign-in: a retry cannot change the answer. */
internal fun onlyLoginProblems(notice: com.ambient.tv.notifications.AppNotice, loginSystems: List<String>): Boolean =
    notice.key == LOGIN_NOTICE_KEY ||
        (notice.systems.isNotEmpty() && loginSystems.containsAll(notice.systems))
