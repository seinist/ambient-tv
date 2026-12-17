package com.ambient.tv.ui.home

import com.ambient.tv.data.local.HomeRowDefinition

/** Single source for both the screen and the row loader. Null denotes the combined Home. */
internal fun homeOverviewProvider(
    plexOnly: Boolean, jellyfinOnly: Boolean, embyOnly: Boolean, myMediaOnly: Boolean,
): String? = when {
    plexOnly -> HomeRowDefinition.SYSTEM_PLEX
    jellyfinOnly -> HomeRowDefinition.SYSTEM_JELLYFIN
    embyOnly -> HomeRowDefinition.SYSTEM_EMBY
    myMediaOnly -> HomeRowDefinition.SYSTEM_MY_MEDIA
    else -> null
}

/** The offline notice and recovery checks must describe the sources on this page. */
internal fun homeBrowseProviders(
    plexConfigured: Boolean,
    jellyfinConfigured: Boolean,
    embyConfigured: Boolean,
    plexOnly: Boolean,
    jellyfinOnly: Boolean,
    embyOnly: Boolean,
    myMediaOnly: Boolean = false,
): List<String> = buildList {
    // My Media's own page reads only the local database: no server is loaded or woken there.
    if (myMediaOnly) return@buildList
    if (plexConfigured && !jellyfinOnly && !embyOnly) add("plex")
    if (jellyfinConfigured && !plexOnly && !embyOnly) add("jellyfin")
    if (embyConfigured && !plexOnly && !jellyfinOnly) add("emby")
}
