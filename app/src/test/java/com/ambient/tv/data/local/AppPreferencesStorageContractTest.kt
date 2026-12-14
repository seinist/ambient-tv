package com.ambient.tv.data.local

import kotlin.reflect.KMutableProperty1
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Pins what the plain settings store: the key, the default while nothing is stored, the value
 * written, and that a write touches no other key. Backups and "send to TV" depend on exactly
 * these keys, so a setting may change how it is declared but never what this test sees.
 */
class AppPreferencesStorageContractTest {
    private val storage = memoryPreferences()
    private val prefs = AppPreferences(storage)

    private fun <T> write(property: KMutableProperty1<AppPreferences, T>, key: String, value: T) {
        val others = storage.all - key
        property.set(prefs, value)
        assertEquals("$key: a write must not touch another key", others, storage.all - key)
        assertEquals("$key: read after write", value, property.get(prefs))
    }

    private fun boolean(property: KMutableProperty1<AppPreferences, Boolean>, key: String, default: Boolean) {
        storage.edit().remove(key).commit()
        assertEquals("$key: default", default, property.get(prefs))
        for (value in listOf(!default, default)) {
            write(property, key, value)
            assertEquals("$key: stored value", value, storage.all[key])
        }
        storage.edit().putBoolean(key, !default).commit()
        assertEquals("$key: reads what is stored", !default, property.get(prefs))
    }

    private fun string(property: KMutableProperty1<AppPreferences, String>, key: String, default: String) {
        storage.edit().remove(key).commit()
        assertEquals("$key: default", default, property.get(prefs))
        for (value in listOf("contract sample ", "", default)) {
            write(property, key, value)
            assertEquals("$key: stored value", value, storage.all[key])
        }
        storage.edit().putString(key, "stored elsewhere").commit()
        assertEquals("$key: reads what is stored", "stored elsewhere", property.get(prefs))
    }

    private fun nullableString(property: KMutableProperty1<AppPreferences, String?>, key: String) {
        storage.edit().remove(key).commit()
        assertNull("$key: default", property.get(prefs))
        for (value in listOf("contract sample ", "")) {
            write(property, key, value)
            assertEquals("$key: stored value", value, storage.all[key])
        }
        write(property, key, null)
        assertFalse("$key: null removes the entry", storage.contains(key))
        storage.edit().putString(key, "stored elsewhere").commit()
        assertEquals("$key: reads what is stored", "stored elsewhere", property.get(prefs))
    }

    @Test
    fun `switches keep their key and default`() {
        boolean(AppPreferences::youtubeTvLinkEnabled, "youtube_tv_link_enabled", false)
        boolean(AppPreferences::filterBarShown, "filter_bar_shown", true)
        boolean(AppPreferences::diagnosticLogEnabled, "diagnostic_log_enabled", false)
        boolean(AppPreferences::dlnaRendererEnabled, "dlna_renderer_enabled", false)
        boolean(AppPreferences::dlnaRendererAsk, "dlna_renderer_ask", true)
        boolean(AppPreferences::launcherIntegrationEnabled, "launcher_integration_enabled", true)
        boolean(AppPreferences::trailersEnabled, "trailers_enabled", true)
        boolean(AppPreferences::filesEnabled, "files_enabled", false)
        boolean(AppPreferences::photoKenBurns, "photo_ken_burns", false)
        boolean(AppPreferences::photoShuffle, "photo_shuffle", false)
        boolean(AppPreferences::photoIncludeSubfolders, "photo_include_subfolders", false)
        boolean(AppPreferences::photoShowInfo, "photo_show_info", false)
        boolean(AppPreferences::plexEnabled, "plex_enabled", true)
        boolean(AppPreferences::jellyfinEnabled, "jellyfin_enabled", false)
        boolean(AppPreferences::jellyfinUseHttps, "jellyfin_https", false)
        boolean(AppPreferences::wireGuardEnabled, "wireguard_enabled", false)
        boolean(AppPreferences::wireGuardPlexEnabled, "wireguard_plex_enabled", false)
        boolean(AppPreferences::wireGuardJellyfinEnabled, "wireguard_jellyfin_enabled", false)
        boolean(AppPreferences::wireGuardTvheadendEnabled, "wireguard_tvheadend_enabled", false)
        boolean(AppPreferences::jellyfinAutoWakeEnabled, "jellyfin_auto_wake_enabled", true)
        boolean(AppPreferences::embyEnabled, "emby_enabled", false)
        boolean(AppPreferences::embyUseHttps, "emby_https", false)
        boolean(AppPreferences::wireGuardEmbyEnabled, "wireguard_emby_enabled", false)
        boolean(AppPreferences::embyAutoWakeEnabled, "emby_auto_wake_enabled", true)
        boolean(AppPreferences::youtubeEnabled, "youtube_enabled", false)
        boolean(AppPreferences::radioEnabled, "radio_enabled", false)
        boolean(AppPreferences::moonlightEnabled, "moonlight_enabled", false)
        boolean(AppPreferences::moonlightSortDescending, "moonlight_sort_descending", false)
        boolean(AppPreferences::rommEnabled, "romm_enabled", false)
        boolean(AppPreferences::telegramEnabled, "telegram_enabled", false)
        boolean(AppPreferences::autoWakeEnabled, "auto_wake_enabled", true)
        boolean(AppPreferences::subtitlesEnabled, "subtitles_enabled", false)
        boolean(AppPreferences::forcedSubtitlesEnabled, "forced_subtitles_enabled", false)
        boolean(AppPreferences::fullSubtitlesOnForeignAudio, "full_subtitles_on_foreign_audio", false)
        boolean(AppPreferences::forcedSubtitlesInUiLanguage, "forced_subtitles_in_ui_language", false)
        boolean(AppPreferences::chooseServerOnStartup, "choose_server_on_startup", true)
        boolean(AppPreferences::localNetworkOnly, "local_network_only", true)
        boolean(AppPreferences::plexThemeMusicEnabled, "plex_theme_music_enabled", false)
        boolean(AppPreferences::jellyfinThemeMusicEnabled, "jellyfin_theme_music_enabled", false)
        boolean(AppPreferences::embyThemeMusicEnabled, "emby_theme_music_enabled", false)
        boolean(AppPreferences::autoSelectDisplayVersion, "auto_select_display_version", true)
        boolean(AppPreferences::svpAvailable, "svp_available", false)
        boolean(AppPreferences::displayChangeNotificationsEnabled, "display_change_notifications", false)
        boolean(AppPreferences::allowDoubleRefreshRate, "allow_double_refresh_rate", true)
        boolean(AppPreferences::allowThreeTwoPulldown, "allow_three_two_pulldown", true)
        boolean(AppPreferences::preferDoubleRefreshRate, "prefer_double_refresh_rate", true)
        boolean(AppPreferences::allowHighRefreshDoubling, "allow_high_refresh_doubling", false)
        boolean(AppPreferences::svpExplicitChoice, "svp_explicit_choice", false)
        boolean(AppPreferences::mpvImageExplicitChoice, "mpv_image_explicit_choice", false)
        boolean(AppPreferences::syncPlaybackToDisplay, "sync_playback_to_display", false)
        boolean(AppPreferences::showLibraryRowsOnHome, "show_library_rows_on_home", false)
        boolean(AppPreferences::showContinueWatchingRow, "show_continue_hub", true)
        boolean(AppPreferences::showRecentHomeRows, "show_recent_hubs", true)
        boolean(AppPreferences::showCollectionHomeRows, "show_collection_hubs", true)
        boolean(AppPreferences::highQualityAssetsEnabled, "high_quality_assets_enabled", false)
        boolean(AppPreferences::cardImages1080, "card_images_1080", false)
        boolean(AppPreferences::dualAccentEnabled, "dual_accent_enabled", false)
        boolean(AppPreferences::sdrToHdrEnabled, "sdr_to_hdr_enabled", false)
        boolean(AppPreferences::frameDropOverlayHistory, "frame_drop_overlay_history", false)
        boolean(AppPreferences::homeBackgroundEverywhere, "home_background_everywhere", false)
        boolean(AppPreferences::focusArtworkBackdrop, "focus_artwork_backdrop", true)
        boolean(AppPreferences::navSoundsEnabled, "nav_sounds_enabled", false)
        boolean(AppPreferences::playerTechBadgesVisible, "player_tech_badges_visible", true)
        boolean(AppPreferences::autoPictureInPicture, "handheld_auto_pip", true)
        boolean(AppPreferences::visibleBackgroundVideoPlayback, "visible_background_video_playback", false)
        boolean(AppPreferences::mpvHdrGpuEnabled, "mpv_hdr_gpu", false)
        boolean(AppPreferences::mpvFragmentFbos, "mpv_fragment_fbos", false)
        boolean(AppPreferences::vlcHdrGpuEnabled, "vlc_hdr_gpu", false)
        boolean(AppPreferences::vlcExperimentalFeaturesEnabled, "vlc_experimental_features_enabled", false)
        boolean(AppPreferences::mpvDebandEnabled, "mpv_deband", true)
        boolean(AppPreferences::projectmShowPresetName, "projectm_show_preset_name", true)
        boolean(AppPreferences::projectmPresetShuffle, "projectm_preset_shuffle", true)
        boolean(AppPreferences::projectmHdr4kAllowed, "projectm_hdr_4k", false)
        boolean(AppPreferences::projectmHdrVivid, "projectm_hdr_vivid", false)
        boolean(AppPreferences::youtubeSponsorBlockEnabled, "youtube_sponsorblock_enabled", true)
        boolean(AppPreferences::youtubeAutoCaptions, "youtube_auto_captions", true)
        boolean(AppPreferences::youtubeHistoryPaused, "youtube_history_paused", false)
        boolean(AppPreferences::youtubeHideShorts, "youtube_hide_shorts", false)
        boolean(AppPreferences::youtubeHideLiveInSubscriptions, "youtube_hide_live_subscriptions", false)
        boolean(AppPreferences::youtubeDeArrow, "youtube_dearrow", false)
        boolean(AppPreferences::youtubeSponsorBlockShowSegments, "youtube_sponsorblock_show_segments", true)
        boolean(AppPreferences::youtubeSubtitlesEnabled, "youtube_subtitles_enabled", false)
        boolean(AppPreferences::youtubeAutoplayNextEnabled, "youtube_autoplay_next_enabled", false)
        boolean(AppPreferences::nextUpEnabled, "next_up_enabled", true)
        boolean(AppPreferences::nextUpAutoplayEpisodes, "next_up_autoplay_episodes", false)
        boolean(AppPreferences::nextUpAutoplayCollections, "next_up_autoplay_collections", false)
        boolean(AppPreferences::nextUpOverlayEnabled, "next_up_overlay_enabled", true)
        boolean(AppPreferences::nextUpMinimalEnabled, "next_up_minimal_enabled", false)
        boolean(AppPreferences::screensaverEnabled, "screensaver_enabled", true)
        boolean(AppPreferences::screensaverShowClock, "screensaver_show_clock", true)
        boolean(AppPreferences::screensaverShowDate, "screensaver_show_date", true)
        boolean(AppPreferences::gaplessMusicEnabled, "gapless_music", true)
        boolean(AppPreferences::playerBackMinimizes, "player_back_minimizes", false)
        boolean(AppPreferences::handheldVideoZoomGestures, "handheld_video_zoom_gestures", true)
        boolean(AppPreferences::handheldVideoZoomSnap, "handheld_video_zoom_snap", true)
        boolean(AppPreferences::handheldVideoAutoFill, "handheld_video_auto_fill", false)
        boolean(AppPreferences::handheldVideoKeepZoom, "handheld_video_keep_zoom", false)
        boolean(AppPreferences::hbbtvConsent, "hbbtv_consent", false)
        boolean(AppPreferences::lyricsVisible, "lyrics_visible", true)
        boolean(AppPreferences::lyricsOnlineEnabled, "lyrics_online", false)
        boolean(AppPreferences::screensaverUse24HourClock, "screensaver_24h_clock", true)
        boolean(AppPreferences::screensaverUseArtwork, "screensaver_use_artwork", true)
        boolean(AppPreferences::tvheadendEnabled, "tvh_enabled", false)
        boolean(AppPreferences::tvheadendAutoWakeEnabled, "tvh_auto_wake_enabled", true)
        boolean(AppPreferences::tvheadendShowOnHome, "tvh_show_on_home", true)
    }

    @Test
    fun `texts keep their key and default`() {
        string(AppPreferences::screensaverPhotoAlbumKey, "screensaver_photo_album", "")
        string(AppPreferences::screensaverPhotoAlbumTitle, "screensaver_photo_album_title", "")
        string(AppPreferences::rommAuthMode, "romm_auth_mode", "")
        string(AppPreferences::rommServerVersion, "romm_server_version", "")
        string(AppPreferences::spotifyVisualizerModeKey, "spotify_visualizer_mode", "cover")
        string(AppPreferences::themeModeKey, "theme_mode", "dark")
        string(AppPreferences::audioVisualizerModeKey, "audio_visualizer_mode", "projectm")
        string(AppPreferences::projectmQualityKey, "projectm_quality", "balanced")
        string(AppPreferences::projectmPresetCategoryKey, "projectm_category", "all")
        string(AppPreferences::screensaverModeKey, "screensaver_mode", "ambient")
        string(AppPreferences::screensaverQualityKey, "screensaver_quality", "balanced")
        string(AppPreferences::tvheadendDeinterlaceModeKey, "tvh_deinterlace_mode", "off")
        string(AppPreferences::tvheadendDeinterlaceFilterKey, "tvh_deinterlace_filter", "auto")
    }

    @Test
    fun `optional texts keep their key and are removed by null`() {
        nullableString(AppPreferences::activeJellyfinServerId, "active_jellyfin_server_id")
        nullableString(AppPreferences::activeEmbyServerId, "active_emby_server_id")
        nullableString(AppPreferences::macAddress, "server_mac")
        nullableString(AppPreferences::activeServerId, "active_server_id")
        nullableString(AppPreferences::preferredSubtitleLanguage, "preferred_subtitle_language")
    }
}
