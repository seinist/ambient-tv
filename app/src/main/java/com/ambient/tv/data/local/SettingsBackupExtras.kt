package com.ambient.tv.data.local

import kotlinx.serialization.Serializable

/**
 * Settings added in schema 80. Keep additions grouped: SettingsBackup's generated constructors
 * are close to the JVM parameter-slot limit. Missing groups or fields preserve the receiver.
 * The groups also let sharing copy preferences, device tuning and connections independently.
 */
@Serializable
data class SettingsBackupExtras(
    val portable: PortableSettingsExtras? = null,
    val device: DeviceSettingsExtras? = null,
    val connections: ConnectionSettingsExtras? = null,
    /** Present only when the user explicitly includes credentials. Never contains built-in keys. */
    val credentials: CredentialSettingsExtras? = null,
    /** My Media's libraries, options and watched state (no pictures, no metadata). */
    val myMedia: com.ambient.tv.data.mymedia.MyMediaBackupData? = null,
    /** Present only when the user explicitly includes sign-in sessions (never a Telegram session). */
    val sessions: SessionSettingsExtras? = null,
)

@Serializable
data class PortableSettingsExtras(
    val handheldVideoZoomGestures: Boolean? = null,
    val handheldVideoZoomSnap: Boolean? = null,
    val handheldVideoAutoFill: Boolean? = null,
    val handheldVideoKeepZoom: Boolean? = null,
    val allContinueSystems: Set<String>? = null,
    val filterBarShown: Boolean? = null,
    val launcherIntegrationEnabled: Boolean? = null,
    val settingsLevelKey: String? = null,
    val autoPictureInPicture: Boolean? = null,
    /** The X switch and card selection; the X session travels only with sign-in sessions ([SessionSettingsExtras]). */
    val xEnabled: Boolean? = null,
    val xMediaSelectionBehaviorKey: String? = null,
    /** Local X subscriptions (accounts only; nothing of the X session). */
    val xSubscriptionsJson: String? = null,
    val projectmShowPresetName: Boolean? = null,
    val projectmPresetShuffle: Boolean? = null,
    val gaplessMusicEnabled: Boolean? = null,
    val teletextSubtitleChoice: String? = null,
    val lyricsVisible: Boolean? = null,
    val lyricsOnlineEnabled: Boolean? = null,
    val frameDropOverlayHistory: Boolean? = null,
    /** Null in older exports preserves the receiver’s watchdog policy. */
    val filterWatchdogMode: String? = null,
    val performanceOsdEnabled: Boolean? = null,
    val performanceOsdMode: Int? = null,
    val performanceOsdLevel: Int? = null,
    val gameFrameDiagnosticsMode: Int? = null,
    val performanceOsdPosition: Int? = null,
    val statisticsCardPositions: Set<String>? = null,
    val statisticsCardLevels: Set<String>? = null,
    val statisticsCardMetrics: Set<String>? = null,
    val statisticsCardActivation: Set<String>? = null,
    val statisticsCardOptions: Set<String>? = null,
    val statisticsProfiles: Set<String>? = null,
    val performanceOsdOpacity: Int? = null,
    val performanceGraphWindowSeconds: Int? = null,
    val performanceGraphSmooth: Boolean? = null,
    val performanceGraphAutoScale: Boolean? = null,
    val performanceGraphCpu: Boolean? = null,
    val performanceGraphMetric: String? = null,
    val performanceOsdInterval: Long? = null,
    /** Opt-in Next Up layout. Omitted by old backups; keeps the receiving device's choice. */
    val nextUpMinimalEnabled: Boolean? = null,
    /** Title and artwork above the OSD timeline. Null from old backups keeps the receiver's choice. */
    val playerOsdHeaderVisible: Boolean? = null,
    val youtubeNextUpStillWatching: Int? = null,
    val nextUpConfirmationTimeoutSeconds: Int? = null,
    /** Accent light gesture, independent of the material. Null from old backups keeps the receiver's choice. */
    val accentGestureKey: String? = null,
    val smartTubeNextUp: SourceNextUpSettings? = null,
    val monogramNextUp: MonogramNextUpSettings? = null,
    /** Opt-in UI navigation transition. Null from old/partial backups preserves the receiver. */
    val viewTransitionStyleKey: String? = null,
    /** Null from old/partial backups keeps the receiver's mouse pointer timeout. */
    val mousePointerHideSeconds: Int? = null,
    val liveTvReminderAutoSwitch: Boolean? = null,
    /** YouTube live reminders have their own switch and lead time. Null keeps the receiver's. */
    val youtubeReminderAutoSwitch: Boolean? = null,
    val youtubeReminderLeadMinutes: Int? = null,
    /** Reminders row on Home. Null keeps the receiver's. */
    val liveTvRemindersOnHome: Boolean? = null,
    /** Jump marks per title (same title keys as the title video settings), as stored JSON. */
    val playbackBookmarks: String? = null,
    val autoUpdateCheck: Boolean? = null,
    val projectmFavorites: Set<String>? = null,
    /** Remote/keyboard key bindings (action key -> "keyCode:long"). */
    val keyBindings: Map<String, String>? = null,
    /** Controller options and button overrides (see ui.gamepad.GamepadConfig). */
    val gamepadSettings: Map<String, String>? = null,
    /** Game input players and layouts (see ui.gamepad.retro.RetroInputConfig). */
    val retroInputSettings: Map<String, String>? = null,
    /** Game picture filters and core options (see games.GameSettingsState). */
    val gameSettings: Map<String, String>? = null,
    /** Console browse mode, density, sorting and ROM-title priority (no ROMs or catalog cache). */
    val gameLibraryOptions: Map<String, String>? = null,
    /** Portable ROM title overrides, favorites and recent launches (no ROM data). */
    val gameLibraryOverrides: List<com.ambient.tv.games.library.GamePortableState>? = null,
    /** Source-linked ROM folder assignments live in Extras to stay under JVM 255-slot limit. */
    val gameLibraryFolders: List<com.ambient.tv.games.library.GameLibraryFolder>? = null,
    val gameMetadataOptions: com.ambient.tv.games.metadata.GameMetadataOptions? = null,
    /** Portable playback quality; no GameStream certificates or private client keys. */
    val moonlightStreamProfile: com.ambient.tv.moonlight.MoonlightStreamProfile? = null,
    val moonlightLibraryView: String? = null,
    val moonlightGridColumns: Int? = null,
    val moonlightListRows: Int? = null,
    val moonlightSortKey: String? = null,
    val moonlightSortDescending: Boolean? = null,
)

@Serializable
data class DeviceSettingsExtras(
    val imageCacheMb: Int? = null,
    val cardImages1080: Boolean? = null,
    /** Explicit device tuning; old/partial backups preserve the receiving device. */
    val vlcExperimentalFeaturesEnabled: Boolean? = null,
    val vlcHdrGpuEnabled: Boolean? = null,
    /** MPV Vulkan on Mali: compressed intermediate images (expert); old/partial backups preserve the device. */
    val mpvFragmentFbos: Boolean? = null,
    /** projectM HDR wide-gamut look; old/partial backups preserve the receiving device. */
    val projectmHdrVivid: Boolean? = null,
    /** Own SVP profiles (they hold device tuning); old/partial backups keep this device's list. */
    val svpProfiles: List<SvpProfile>? = null,
)

@Serializable
data class ConnectionSettingsExtras(
    val tvheadendHtspPort: Int? = null,
    /**
     * RomM switch, address and account name. A device token is the paired device's own; only a
     * password sign-in travels (in [CredentialSettingsExtras.rommPassword]).
     */
    val rommEnabled: Boolean? = null,
    val rommServerUrl: String? = null,
    val rommUsername: String? = null,
    /** Host metadata is portable, but pairing certificates and AndroidKeyStore client keys are not. */
    val moonlightEnabled: Boolean? = null,
    val moonlightHosts: List<com.ambient.tv.moonlight.MoonlightHost>? = null,
    val moonlightHostProfiles: Map<String, com.ambient.tv.moonlight.MoonlightStreamProfile>? = null,
    /** User-chosen server names by machine key; null (older backups) keeps the device's names. */
    val serverNames: Map<String, String>? = null,
    /** Network icon beside clock and weather; null (older backups) keeps the device's choice. */
    val networkIconMode: String? = null,
    /** Each server's own wake wait by machine key; null (older backups) keeps the device's. */
    val wolRetryCounts: Map<String, Int>? = null,
)

@Serializable
data class CredentialSettingsExtras(
    val gameMetadata: com.ambient.tv.games.metadata.GameMetadataCredentials? = null,
    /** The user's own fanart.tv key (artwork); never a built-in key. */
    val fanartApiKey: String? = null,
    /**
     * RomM password, only for a sign-in with user name and password. A RomM device token belongs
     * to the device that was paired and never travels.
     */
    val rommPassword: String? = null,
)

/** Sign-in sessions of accounts without a server profile of their own. */
@Serializable
data class SessionSettingsExtras(
    val retroAchievements: RetroAchievementsSessionBackup? = null,
    val x: XSessionBackup? = null,
)

/** The RetroAchievements account token (the password is never kept). */
@Serializable
data class RetroAchievementsSessionBackup(val user: String, val token: String) {
    fun validated(): RetroAchievementsSessionBackup = also {
        require(user.isNotBlank() && user.length <= 64 && user.none { it.isISOControl() })
        require(token.isNotBlank() && token.length <= 256 && token.none { it.isWhitespace() })
    }
}

/** The x.com session cookies of the signed-in account and its display data. */
@Serializable
data class XSessionBackup(
    val authToken: String,
    val csrfToken: String,
    val userId: String? = null,
    val screenName: String? = null,
    val name: String? = null,
    val avatarUrl: String? = null,
) {
    fun validated(): XSessionBackup = also {
        // Cookie values: nothing that could end the cookie or start another header.
        listOf(authToken, csrfToken).forEach {
            require(it.isNotBlank() && it.length <= 4096 && it.none { ch -> ch.isWhitespace() || ch.isISOControl() || ch in ";,\"" })
        }
        require(userId == null || userId.length <= 64 && userId.none { it.isWhitespace() || it.isISOControl() || it in ";," })
        require(screenName == null || screenName.length <= 64 && screenName.none { it.isISOControl() })
        require(name == null || name.length <= 256 && name.none { it.isISOControl() })
        require(avatarUrl == null || avatarUrl.length <= 2048 && avatarUrl.none { it.isWhitespace() || it.isISOControl() })
    }
}
