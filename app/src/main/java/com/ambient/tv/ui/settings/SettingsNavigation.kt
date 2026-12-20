package com.ambient.tv.ui.settings

import androidx.compose.runtime.*
import com.ambient.tv.R
import java.util.Locale

internal val LocalSettingsSearchLanding = staticCompositionLocalOf<String?> { null }

/** Optional scoped wake target after a normal Settings category alias. */
internal fun settingsShortcutCategory(key: String?): SettingsCategory? =
    SettingsCategory.fromKey(key?.substringBefore(':'))

internal fun settingsShortcutWakeTarget(key: String?): String? {
    if (settingsShortcutCategory(key) != SettingsCategory.WAKE) return null
    return key?.substringAfter(':', missingDelimiterValue = "")?.lowercase(Locale.ROOT)
        ?.takeIf { it in setOf("plex", "jellyfin", "emby", "tvheadend", "files", "dlna") }
}

/** Explicit Games subpages are stable shortcuts from the library, not untrusted list keys. */
internal fun settingsShortcutGamesTarget(key: String?): String? {
    if (settingsShortcutCategory(key) != SettingsCategory.GAMES) return null
    return key?.substringAfter(':', missingDelimiterValue = "")?.lowercase(Locale.ROOT)
        ?.takeIf { it in setOf("home", "library", "systems", "metadata", "controls", "play", "storage", "content") }
}

/** A small, explicit allowlist of stable lazy-list anchors for external Settings shortcuts.
 * A source-provided string never becomes an arbitrary list key or search query. */
internal fun settingsShortcutItemKey(key: String?): String? {
    val category = settingsShortcutCategory(key) ?: return null
    val target = key?.substringAfter(':', missingDelimiterValue = "")?.lowercase(Locale.ROOT).orEmpty()
    return when (category) {
        SettingsCategory.APPEARANCE -> target.takeIf { it in setOf("hdr", "scale", "accent", "theme") }?.let { "appearance:$it" }
        SettingsCategory.PLAYBACK -> target.takeIf { it in setOf("back", "renderer", "test-duration") }?.let { "playback:$it" }
        SettingsCategory.BACKGROUND -> target.takeIf { it == "video" }?.let { "background:$it" }
        SettingsCategory.SEEK -> target.takeIf { it == "controls" }?.let { "seek:$it" }
        SettingsCategory.SPOTIFY -> target.takeIf { it == "account" }?.let { "spotify:$it" }
        SettingsCategory.TELEGRAM -> target.takeIf { it == "account" }?.let { "telegram-account" }
        SettingsCategory.PLEX, SettingsCategory.JELLYFIN, SettingsCategory.EMBY ->
            target.takeIf { it == "customization" }?.let { "${category.name.lowercase(Locale.ROOT)}:$it" }
        else -> null
    }
}

/** Keep search intent available to lazy rows after the one-shot navigation signal is consumed. */
internal class SettingsSearchLanding {
    private var query: String? = null

    fun accept(pendingQuery: String?): String? {
        if (pendingQuery != null) query = pendingQuery
        return query
    }
}

/**
 * Areas by what the user wants to do: look, Home, sources, picture and sound, the course of playback,
 * games and input, network and devices, and the app itself. No area lists more than five pages.
 */
internal enum class SettingsArea(val titleRes: Int) {
    /** Entry: the set-up sources and the pages that show a state (network, storage, backup, updates). */
    OVERVIEW(R.string.settings_area_overview),
    /** Every source in one list: media servers, live TV, streaming services and game servers. */
    SYSTEMS(R.string.settings_area_systems),
    START(R.string.settings_area_start),
    HOME(R.string.settings_area_home),
    /** Player and display, picture, sound and subtitles. */
    AV(R.string.settings_area_av),
    /** The course of playback: seeking and the next episode, live TV, photos and the visualizer. */
    PLAYBACK(R.string.settings_area_playback),
    /** Games and every input mapping (menus, playback, games). */
    CONTROLS(R.string.settings_area_controls),
    /** Servers and Wake-on-LAN, VPN, phone and TV, the UPnP receiver. */
    NETWORK(R.string.settings_area_network),
    /** Storage, backup, notifications, diagnostics and About. */
    APP(R.string.settings_area_app),
}

/** The source area lists only systems that are already set up. */
internal fun SettingsArea.groupsMediaSources(): Boolean = this == SettingsArea.SYSTEMS

/**
 * Television: an area whose pages open as a second level of the settings menu. The overview is a
 * view of its own, and sources keep their cards (filters, add a source).
 */
internal fun SettingsArea.listsPagesInMenu(): Boolean = this != SettingsArea.OVERVIEW && !groupsMediaSources()

/**
 * The lowest settings level at which a page is listed. Most pages are listed for Simple and show
 * fewer rows there (rows carry their own level, as in Kodi); a page is Advanced or Expert only
 * when everything on it is.
 */
internal val SettingsCategory.level: com.ambient.tv.ui.common.SettingsLevel get() = when (this) {
    SettingsCategory.ADVANCED -> com.ambient.tv.ui.common.SettingsLevel.EXPERT
    SettingsCategory.IMAGE, SettingsCategory.VISUALIZER, SettingsCategory.RECEIVER, SettingsCategory.DIAGNOSTICS ->
        com.ambient.tv.ui.common.SettingsLevel.ADVANCED
    else -> com.ambient.tv.ui.common.SettingsLevel.SIMPLE
}

/** Areas with at least one page at [level]; source areas always stay (their systems and the add row). */
internal fun settingsAreasFor(level: com.ambient.tv.ui.common.SettingsLevel): List<SettingsArea> =
    SettingsArea.entries.filter { area ->
        area == SettingsArea.OVERVIEW || area.groupsMediaSources() ||
            SettingsCategory.entries.any { it.area == area && level.shows(it.level) }
    }

/** Pages the overview lists after the set-up sources, in this order; each also stays in its own area. */
internal val settingsOverviewPages = listOf(
    SettingsCategory.ACCOUNTS, SettingsCategory.WAKE, SettingsCategory.WIREGUARD, SettingsCategory.COMPANION, SettingsCategory.STORAGE,
    SettingsCategory.BACKUP, SettingsCategory.NOTIFICATIONS, SettingsCategory.ABOUT,
)

/** True when [area]'s index lists [category]: its own area, or the overview for sources and state pages. */
internal fun SettingsCategory.listedIn(area: SettingsArea): Boolean =
    this.area == area || (area == SettingsArea.OVERVIEW && (isMediaSource() || this in settingsOverviewPages))

/** Order of the overview: sources first (declaration order), then [settingsOverviewPages]. */
internal fun settingsOverviewOrder(category: SettingsCategory): Int =
    settingsOverviewPages.indexOf(category).let { if (it >= 0) SettingsCategory.entries.size + it else category.ordinal }

/**
 * Pages shown as a section of another page instead of being listed on their own, so related
 * settings stay together. They keep their enum entries: links, deep links, search and the page
 * code still name them, and opening one opens its host on that section.
 */
internal fun SettingsCategory.mergedInto(): SettingsCategory? = when (this) {
    SettingsCategory.CLOCK -> SettingsCategory.LANGUAGE
    SettingsCategory.BACKGROUND -> SettingsCategory.APPEARANCE
    SettingsCategory.NEXT_UP -> SettingsCategory.SEEK
    SettingsCategory.VISUALIZER -> SettingsCategory.PHOTOS
    else -> null
}

/** The pages [host] shows below its own rows, each as a section headed by its title. */
internal fun settingsMergedPages(host: SettingsCategory): List<SettingsCategory> =
    SettingsCategory.entries.filter { it.mergedInto() == host }

/** The page that actually opens for [category]: its host when it is merged into one. */
internal fun settingsPageHost(category: SettingsCategory): SettingsCategory = category.mergedInto() ?: category

/**
 * The first section heading a merged page brings itself, or null when the host adds one with the
 * page's title. Next episode already comes in sections (skipping, next title, sleep).
 */
internal fun settingsMergedOwnHeading(merged: SettingsCategory): Int? = when (merged) {
    SettingsCategory.NEXT_UP -> R.string.settings_section_general_skipping
    else -> null
}

/** The section heading key of a merged page on its host (a folded-section key, see foldedSettingsSections). */
internal fun settingsMergedSectionKey(merged: SettingsCategory): String =
    "fold:${settingsMergedOwnHeading(merged) ?: merged.titleRes}"

/** Declaration order is the display order within each area. */
internal enum class SettingsCategory(val area: SettingsArea, val titleRes: Int, val hintRes: Int) {
    /** Also shows the clock page ([settingsMergedPages]). */
    LANGUAGE(SettingsArea.START, R.string.settings_page_language_clock_title, R.string.settings_page_language_clock_hint),
    /** Also shows the background page ([settingsMergedPages]). */
    APPEARANCE(SettingsArea.START, R.string.settings_page_design_title, R.string.settings_page_design_hint),
    BACKGROUND(SettingsArea.START, R.string.settings_background_page_title, R.string.settings_page_background_hint),
    CLOCK(SettingsArea.START, R.string.settings_clock_title, R.string.settings_page_clock_hint),
    WEATHER(SettingsArea.START, R.string.weather_title, R.string.weather_settings_hint),
    HOME(SettingsArea.HOME, R.string.settings_home_rows_title, R.string.settings_page_home_hint),
    LIBRARY(SettingsArea.HOME, R.string.settings_library_title, R.string.settings_page_library_hint),
    /** Media-card activation behavior (formerly titled Navigation). */
    MEDIA_SELECTION(SettingsArea.HOME, R.string.settings_media_selection_title, R.string.settings_page_media_selection_hint),
    SCREENSAVER(SettingsArea.START, R.string.settings_screensaver_title, R.string.settings_page_screensaver_hint),
    NAV_SOUNDS(SettingsArea.START, R.string.settings_nav_sounds_title, R.string.settings_nav_sounds_page_hint),
    /** Plex system page (legacy enum name NETWORK kept as fromKey alias). */
    PLEX(SettingsArea.SYSTEMS, R.string.settings_network_title, R.string.settings_page_network_hint),
    JELLYFIN(SettingsArea.SYSTEMS, R.string.settings_jellyfin_title, R.string.settings_page_jellyfin_hint),
    EMBY(SettingsArea.SYSTEMS, R.string.settings_emby_title, R.string.settings_page_emby_hint),
    TVHEADEND(SettingsArea.SYSTEMS, R.string.settings_tvh_title, R.string.settings_page_tvheadend_hint),
    DLNA(SettingsArea.SYSTEMS, R.string.dlna_title, R.string.settings_page_dlna_hint),
    /** RomM game server: library, firmware, saves and save states for the game player. */
    ROMM(SettingsArea.SYSTEMS, R.string.romm_title, R.string.romm_settings_hint),
    MOONLIGHT(SettingsArea.SYSTEMS, R.string.moonlight_title, R.string.moonlight_settings_hint),
    FILES(SettingsArea.SYSTEMS, R.string.files_title, R.string.settings_page_files_hint),
    /** Own library of films, shows and music from the Files sources; Kodi takeover. */
    MY_MEDIA(SettingsArea.SYSTEMS, R.string.my_media_title, R.string.settings_page_my_media_hint),
    YOUTUBE(SettingsArea.SYSTEMS, R.string.settings_youtube_group, R.string.settings_page_youtube_hint),
    TELEGRAM(SettingsArea.SYSTEMS, R.string.telegram_title, R.string.settings_page_telegram_hint),
    /** Read-only X media library (unofficial web client). */
    X(SettingsArea.SYSTEMS, R.string.x_title, R.string.settings_page_x_hint),
    SPOTIFY(SettingsArea.SYSTEMS, R.string.settings_spotify_title, R.string.settings_page_spotify_hint),
    RADIO(SettingsArea.SYSTEMS, R.string.radio_title, R.string.settings_page_radio_hint),
    TRAILERS(SettingsArea.SYSTEMS, R.string.trailers_title, R.string.trailers_setup_hint),
    /** M3U playlists with XMLTV guides; offered as a setup card until a playlist is saved. */
    IPTV(SettingsArea.SYSTEMS, R.string.iptv_title, R.string.iptv_settings_hint),
    /** Every sign-in and access key in one list, each opening the page that keeps it. */
    ACCOUNTS(SettingsArea.SYSTEMS, R.string.accounts_title, R.string.accounts_hint),
    /** System libraries (engines as modules): install, update, roll back, remove; restart to apply. */
    MODULES(SettingsArea.SYSTEMS, R.string.module_settings_title, R.string.module_settings_page_hint),
    WAKE(SettingsArea.NETWORK, R.string.settings_network_wake, R.string.settings_network_wake_hint),
    /** WireGuard tunnel page (legacy enum name VPN kept as fromKey alias). */
    WIREGUARD(SettingsArea.NETWORK, R.string.settings_vpn_title, R.string.settings_page_vpn_hint),
    COMPANION(SettingsArea.NETWORK, R.string.settings_network_devices, R.string.settings_companion_hint),
    RECEIVER(SettingsArea.NETWORK, R.string.settings_network_receiver, R.string.renderer_settings_hint),
    PLAYBACK(SettingsArea.AV, R.string.settings_page_player_display_title, R.string.settings_page_player_display_hint),
    IMAGE(SettingsArea.AV, R.string.settings_hub_image, R.string.settings_page_image_hint),
    AUDIO(SettingsArea.AV, R.string.settings_hub_audio, R.string.settings_page_audio_hint),
    SUBTITLES(SettingsArea.AV, R.string.subtitle_policy_title, R.string.settings_page_subtitles_hint),
    /** Seek jump distance; also shows the next-episode page ([settingsMergedPages]). */
    SEEK(SettingsArea.PLAYBACK, R.string.settings_page_seek_next_title, R.string.settings_page_seek_next_hint),
    NEXT_UP(SettingsArea.PLAYBACK, R.string.settings_skipping_title, R.string.settings_page_next_up_hint),
    LIVE_TV(SettingsArea.PLAYBACK, R.string.settings_live_tv_title, R.string.settings_page_live_tv_hint),
    VISUALIZER(SettingsArea.PLAYBACK, R.string.settings_audio_visualizer, R.string.settings_page_visualizer_hint),
    /** Also shows the visualizer page ([settingsMergedPages]). */
    PHOTOS(SettingsArea.PLAYBACK, R.string.settings_page_photos_visualizer_title, R.string.settings_page_photos_visualizer_hint),
    /** Games (libretro): BIOS files, loaded cores, game copy cache. */
    GAMES(SettingsArea.CONTROLS, R.string.games_settings_title, R.string.games_settings_hint),
    NOTIFICATIONS(SettingsArea.APP, R.string.notice_history, R.string.notice_history_hint),
    TRANSFER(SettingsArea.APP, R.string.settings_companion_transfer, R.string.settings_companion_transfer_hint),
    BACKUP(SettingsArea.APP, R.string.settings_backup_title, R.string.settings_page_backup_hint),
    /** Where the rebuildable data (caches, databases, game library) lives: internal or a drive. */
    STORAGE(SettingsArea.APP, R.string.settings_storage_title, R.string.settings_page_storage_hint),
    DIAGNOSTICS(SettingsArea.APP, R.string.settings_diagnostics_title, R.string.settings_page_diagnostics_hint),
    /** Remote/keyboard keys the user put actions on (ui.keyboard.KeyBindings). */
    KEY_BINDINGS(SettingsArea.CONTROLS, R.string.input_mapping_ui_title, R.string.input_mapping_ui_hint),
    /** Game controllers: navigation, sticks and button layout (ui.gamepad). */
    CONTROLLER(SettingsArea.CONTROLS, R.string.input_mapping_player_title, R.string.input_mapping_player_hint),
    /** Players and key layouts of controllers, keyboards and remotes in games (ui.gamepad.retro). */
    GAME_CONTROLS(SettingsArea.CONTROLS, R.string.input_mapping_games_title, R.string.input_mapping_games_hint),
    /** Pointer page; Spotify developer client ID lives on the Spotify system page. */
    ADVANCED(SettingsArea.APP, R.string.settings_advanced_title, R.string.settings_page_advanced_hint),
    ABOUT(SettingsArea.APP, R.string.settings_about_title, R.string.settings_page_about_hint),
;

    companion object {
        fun fromKey(key: String?): SettingsCategory? = when (key?.lowercase(Locale.ROOT)) {
            null, "" -> null
            "plex", "network" -> PLEX
            "vpn", "wireguard" -> WIREGUARD
            "upnp", "receiver", "renderer" -> RECEIVER
            "wol", "wake", "mac" -> WAKE
            "sync", "transfer" -> TRANSFER
            "tvh", "tvheadend" -> TVHEADEND
            "iptv", "m3u" -> IPTV
            "monogram", "telegram", "mtproto" -> TELEGRAM.takeIf { com.ambient.tv.modules.SystemModuleAvailability.monogramOffered }
            "x", "twitter" -> X
            "mymedia", "my_media", "meine_medien", "kodi", "library_local" -> MY_MEDIA
            "accounts", "konten", "schluessel", "schlüssel" -> ACCOUNTS
            "live_tv", "livetv", "timeshift", "reminders" -> LIVE_TV
            "locale", "language" -> LANGUAGE
            "nav", "navigation", "media_selection", "mediaselection" -> MEDIA_SELECTION
            "companion", "phone", "handy", "devices" -> COMPANION
            "info", "about" -> ABOUT
            "libraries", "library" -> LIBRARY
            "picture", "video", "image" -> IMAGE
            "sound", "audio" -> AUDIO
            "nav_sounds", "navigation_sounds", "sound_editor" -> NAV_SOUNDS
            "photo", "photos", "slideshow" -> PHOTOS
            "seek", "playback_behavior" -> SEEK
            "keys", "key_bindings", "keybindings", "remote", "tasten" -> KEY_BINDINGS
            "controller", "gamepad", "joystick" -> CONTROLLER
            "game_controls", "retropad" -> GAME_CONTROLS
            "games", "spiele", "bios", "cores", "libretro" -> GAMES
            "modules", "module", "systembibliotheken", "system_libraries", "engines" -> MODULES
            "moonlight", "sunshine", "gamestream" -> MOONLIGHT.takeIf { com.ambient.tv.moonlight.MoonlightFeature.setupAvailable }
            "log", "logs", "logging", "debug", "diagnostics" -> DIAGNOSTICS
            "storage", "speicher", "external", "usb", "sdcard", "sd" -> STORAGE
            // Empty ADVANCED hub page removed; deep-link to the Spotify page (account section holds the client ID).
            "advanced", "developer", "clientid", "client_id" -> SPOTIFY
            else -> entries.firstOrNull { it.name.equals(key, ignoreCase = true) }
        }
    }
}

/**
 * The remote's Search key opens Settings search like the header chip: a fresh key-down only
 * (no repeat), TV layout only, never while a text field or the leave dialog has focus.
 */
internal fun settingsSearchKeyOpens(
    isSearchKey: Boolean,
    keyDown: Boolean,
    repeatCount: Int,
    handheld: Boolean,
    textFieldFocused: Boolean,
    dialogOpen: Boolean,
): Boolean = isSearchKey && keyDown && repeatCount == 0 && !handheld && !textFieldFocused && !dialogOpen

/** Search all terms, including aliases such as WOL, even when their words are reordered. */
internal fun settingsSearchMatches(query: String, text: String): Boolean {
    val terms = query.lowercase(Locale.ROOT).trim().split(Regex("\\s+")).filter(String::isNotBlank)
    val haystack = text.lowercase(Locale.ROOT)
    return terms.all(haystack::contains)
}

/**
 * Hierarchical Back: page → area index → area rail → caller. Search returns to the
 * area rail; an added system returns to the add catalog. Previously visited sibling pages
 * are never replayed. A direct page shortcut instead returns straight to its caller.
 */
internal data class SettingsHubNav(
    val page: SettingsCategory? = null,
    val search: Boolean = false,
    val returnToSearch: Boolean = false,
    val areaMenu: Boolean = false,
    val addingSystems: Boolean = false,
    val returnToAdd: Boolean = false,
    val directEntry: Boolean = false,
) {
    fun pop(): SettingsHubNav? = when {
        page != null && directEntry -> null
        page != null -> when {
            returnToSearch -> copy(
                page = null,
                search = true,
                areaMenu = false,
                addingSystems = false,
                returnToAdd = false,
            )
            returnToAdd -> copy(page = null, search = false, areaMenu = false, addingSystems = true)
            else -> copy(page = null, search = false, areaMenu = false, addingSystems = false, returnToAdd = false)
        }
        search -> copy(search = false, returnToSearch = false, areaMenu = true)
        addingSystems -> copy(addingSystems = false, returnToAdd = false, areaMenu = false)
        !areaMenu -> copy(areaMenu = true)
        else -> null
    }

    fun leftClosesPage(): Boolean = page != null
}

/** A normal Settings entry starts on the left area rail; shortcuts start on their page. */
internal fun settingsEntryNav(initialPage: SettingsCategory?): SettingsHubNav =
    SettingsHubNav(page = initialPage, areaMenu = initialPage == null, directEntry = initialPage != null)

/** Registered only while Settings is composed, including sidebar/miniplayer exits. */
typealias SettingsExitGuard = (action: () -> Unit) -> Unit


/** Semantic destinations survive inserted section headings and conditional settings. */
/** The lowest level that shows rows this page hides at [level]; null when the page is complete. */
internal fun SettingsCategory.hiddenRowsLevel(level: com.ambient.tv.ui.common.SettingsLevel): com.ambient.tv.ui.common.SettingsLevel? {
    val prefix = when (this) {
        SettingsCategory.NEXT_UP -> "next-up:"
        SettingsCategory.SEEK -> "seek:"
        SettingsCategory.AUDIO -> "audio:"
        SettingsCategory.LIVE_TV -> "live-tv:"
        else -> null
    }
    val rows = if (this == SettingsCategory.PLAYBACK) {
        com.ambient.tv.ui.common.playbackLeveledRows.map { com.ambient.tv.ui.common.playbackRowLevel(it) }
    } else com.ambient.tv.ui.common.settingRowLevels.filterKeys { prefix != null && it.startsWith(prefix) }.values
    return (rows.filterNot { level.shows(it) } +
        settingsMergedPages(this).mapNotNull { if (level.shows(it.level)) it.hiddenRowsLevel(level) else it.level }).minOrNull()
}

/** The level a search hit needs: the page's, or the higher level of the row the query points at. */
internal fun settingsSearchLevel(category: SettingsCategory, query: String): com.ambient.tv.ui.common.SettingsLevel {
    val row = when (settingsSearchTargetKey(category, query)) {
        "playback:test-duration" -> com.ambient.tv.ui.common.playbackRowLevel("test-duration")
        "playback:renderer" -> com.ambient.tv.ui.common.playbackRowLevel("player")
        else -> com.ambient.tv.ui.common.SettingsLevel.SIMPLE
    }
    // A hit in a merged page needs that page's level (the visualizer section is Advanced).
    val q = query.lowercase()
    val merged = settingsMergedPages(category).firstOrNull { page ->
        settingsSearchTargetKey(page, q) != null || settingsMergedSearchTerms(page).any { it in q }
    }?.level ?: com.ambient.tv.ui.common.SettingsLevel.SIMPLE
    return maxOf(category.level, row, merged)
}

internal fun settingsSearchTargetKey(category: SettingsCategory, query: String): String? {
    val q = query.lowercase()
    if (q.isBlank()) return null
    // A hit in a merged page lands on its row, or at least on its section of the host.
    val merged = settingsMergedPages(category).firstNotNullOfOrNull { page ->
        settingsSearchTargetKey(page, q)
            ?: settingsMergedSectionKey(page).takeIf { settingsMergedSearchTerms(page).any { it in q } }
    }
    val own = settingsOwnSearchTargetKey(category, q)
    // Seeking always names its single control; any word of the merged page is the better target.
    return if (category == SettingsCategory.SEEK) merged ?: own else own ?: merged
}

private fun settingsOwnSearchTargetKey(category: SettingsCategory, q: String): String? {
    return when (category) {
        SettingsCategory.APPEARANCE -> when {
            listOf("hdr", "sdr").any { it in q } -> "appearance:hdr"
            listOf("auflösung", "aufloesung", "resolution", "1080", "render").any { it in q } -> "appearance:render-resolution"
            listOf("scale", "skal", "größe", "groesse", "size", "zoom").any { it in q } -> "appearance:scale"
            listOf("accent", "akzent", "colour", "color", "farbe").any { it in q } -> "appearance:accent"
            listOf("theme", "thema", "oled", "dim", "dark", "dunkel").any { it in q } -> "appearance:theme"
            else -> null
        }
        SettingsCategory.SEEK -> "seek:controls"
        SettingsCategory.KEY_BINDINGS -> when {
            listOf("maus", "zeiger", "mouse", "pointer", "cursor", "touchpad", "airmouse").any { it in q } -> "input:pointer-hide"
            else -> null
        }
        SettingsCategory.PLAYBACK -> when {
            listOf("zurück", "zurueck", "minimier", "minimiz", "weiterspiel", "hintergrund", "background").any { it in q } ||
                Regex("\\bback\\b").containsMatchIn(q) -> "playback:back"
            listOf("drop", "bildaussetzer", "prüfdauer", "duration").any { it in q } -> "playback:test-duration"
            listOf("backend", "player", "mpv", "vlc", "media3").any { it in q } -> "playback:renderer"
            else -> null
        }
        SettingsCategory.BACKGROUND -> when {
            listOf("video", "dim", "abdunk", "opacity").any { it in q } -> "background:video"
            else -> null
        }
        SettingsCategory.SPOTIFY -> when {
            listOf("developer", "entwickler", "client", "advanced").any { it in q } -> "spotify:account"
            else -> null
        }
        SettingsCategory.TELEGRAM -> when {
            listOf("api", "hash", "anmeld", "login", "account", "konto", "code", "qr",
                "phone", "telefon", "monogram", "telegram", "mtproto").any { it in q } ->
                    "telegram-account"
            else -> null
        }
        SettingsCategory.PLEX, SettingsCategory.JELLYFIN, SettingsCategory.EMBY -> {
            val customization = settingsSearchPrefersStartPageTab(q) ||
                listOf("submenu", "untermenü", "untermenue", "sidebar", "seitenmenü", "seitenmenue", "library", "bibliothek").any { it in q }
            if (customization) "${category.name.lowercase(Locale.ROOT)}:customization" else null
        }
        else -> null
    }
}

/** Words that point a search on a host page at one of its merged pages. */
internal fun settingsMergedSearchTerms(merged: SettingsCategory): List<String> = when (merged) {
    SettingsCategory.CLOCK -> listOf("uhr", "zeit", "datum", "clock", "time", "date", "24h", "12h", "sekunde", "second", "netzwerksymbol", "network icon")
    SettingsCategory.BACKGROUND -> listOf("hintergrund", "background", "lichtstimmung", "lichtschein", "backdrop", "hero", "artwork")
    SettingsCategory.NEXT_UP -> listOf("intro", "abspann", "credits", "nächste", "naechste", "next", "folge", "episode", "überspring", "ueberspring", "skip", "autoplay")
    SettingsCategory.VISUALIZER -> listOf("visual", "spektrum", "spectrum", "milkdrop", "projectm", "shadertoy", "shader")
    else -> emptyList()
}

/** Prefer Start-page tab when search mentions home widgets; otherwise submenu chips. */
internal fun settingsSearchPrefersStartPageTab(query: String): Boolean {
    val q = query.lowercase()
    return listOf("home", "start", "widget", "reihe", "row").any { it in q }
}

/** The Wake page lists saved server profiles above the machine groups when there is a choice to make. */
internal fun hasWakeProfilePicker(state: SettingsUiState): Boolean =
    state.savedServers.size > 1 || state.savedJellyfinServers.size > 1 || state.savedEmbyServers.size > 1


/** A nested settings view intercepts Back before its parent category or caller is left. */
internal class SettingsNestedBackState {
    private var owner: Any? = null
    var onBack: (() -> Unit)? = null
        private set
    var path by mutableStateOf<List<String>>(emptyList())
        private set

    fun register(owner: Any, path: List<String>, onBack: (() -> Unit)?) {
        this.owner = owner
        this.path = path
        this.onBack = onBack
    }
    fun unregister(owner: Any) { if (this.owner === owner) clear() }
    fun clear() { owner = null; path = emptyList(); onBack = null }
}

/** An outgoing page may only remove its own handler, not a newly mounted destination. */
@Composable
internal fun RegisterSettingsNestedRoute(
    state: SettingsNestedBackState?, path: List<String>, active: Boolean = path.isNotEmpty(),
    showPathWhenInactive: Boolean = false, back: () -> Unit,
) {
    val owner = remember { Any() }
    val latestBack by rememberUpdatedState(back)
    SideEffect {
        when {
            active -> state?.register(owner, path) { latestBack() }
            showPathWhenInactive && path.isNotEmpty() -> state?.register(owner, path, null)
            else -> state?.unregister(owner)
        }
    }
    DisposableEffect(state, owner) { onDispose { state?.unregister(owner) } }
}

internal val LocalSettingsAncestorPath = staticCompositionLocalOf<List<String>> { emptyList() }

internal val LocalSettingsNestedBack = staticCompositionLocalOf<SettingsNestedBackState?> { null }

/**
 * One view the settings showed: an area's index, a page, the search (with its query) or the
 * catalog of systems to add. Back walks these views in reverse before it reaches the menu.
 */
internal data class SettingsViewEntry(
    val area: SettingsArea,
    val page: SettingsCategory? = null,
    val search: Boolean = false,
    val query: String = "",
    val addingSystems: Boolean = false,
    val directEntry: Boolean = false,
    /** Phone: an area's pages are open (false: the list of areas, which stands in for the overview). */
    val areaOpen: Boolean = true,
    val openerKey: String? = null,
    val openerItem: String? = null,
) {
    /** The same view, whatever its scroll position, query or origin. */
    fun sameView(other: SettingsViewEntry): Boolean = when {
        page != null || other.page != null -> page == other.page
        search || other.search -> search == other.search
        addingSystems || other.addingSystems -> addingSystems == other.addingSystems
        else -> area == other.area && areaOpen == other.areaOpen
    }
}

/** Steps Back can walk; older ones fall back to the menu levels. */
internal const val SETTINGS_HISTORY_LIMIT = 20

/**
 * The history after [current] gives way to [next]. Every change of view is a step (also between
 * sibling pages). A view that is already in the history cuts it back to before that view, so the
 * path never runs in circles. Showing the same view again adds nothing.
 */
internal fun settingsHistoryPush(
    history: List<SettingsViewEntry>,
    current: SettingsViewEntry,
    next: SettingsViewEntry,
    limit: Int = SETTINGS_HISTORY_LIMIT,
): List<SettingsViewEntry> {
    if (current.sameView(next)) return history
    val path = history + current
    val earlier = path.indexOfFirst { it.sameView(next) }
    return (if (earlier >= 0) path.subList(0, earlier) else path).takeLast(limit)
}

private const val HISTORY_FIELD = '\u001f'
private const val HISTORY_RECORD = '\u001e'

/** Compact saveable form (survives configuration changes and process death). */
internal fun encodeSettingsHistory(history: List<SettingsViewEntry>): String = history.joinToString(HISTORY_RECORD.toString()) { entry ->
    listOf(
        entry.area.name, entry.page?.name.orEmpty(),
        if (entry.search) "1" else "0", if (entry.addingSystems) "1" else "0",
        if (entry.directEntry) "1" else "0", if (entry.areaOpen) "1" else "0",
        entry.query.filterNot { it == HISTORY_FIELD || it == HISTORY_RECORD },
        entry.openerKey.orEmpty().filterNot { it == HISTORY_FIELD || it == HISTORY_RECORD }.take(300),
        entry.openerItem.orEmpty().filterNot { it == HISTORY_FIELD || it == HISTORY_RECORD }.take(300),
    ).joinToString(HISTORY_FIELD.toString())
}

/** Entries naming an area or page this build no longer has are dropped. */
internal fun decodeSettingsHistory(code: String): List<SettingsViewEntry> =
    if (code.isEmpty()) emptyList() else code.split(HISTORY_RECORD).mapNotNull { record ->
        val fields = record.split(HISTORY_FIELD, limit = 9)
        if (fields.size != 7 && fields.size != 9) return@mapNotNull null
        val area = SettingsArea.entries.firstOrNull { it.name == fields[0] } ?: return@mapNotNull null
        val page = if (fields[1].isEmpty()) null else SettingsCategory.entries.firstOrNull { it.name == fields[1] } ?: return@mapNotNull null
        SettingsViewEntry(area, page, search = fields[2] == "1", query = fields[6], addingSystems = fields[3] == "1",
            directEntry = fields[4] == "1", areaOpen = fields[5] == "1",
            openerKey = fields.getOrNull(7)?.ifBlank { null }, openerItem = fields.getOrNull(8)?.ifBlank { null })
    }
