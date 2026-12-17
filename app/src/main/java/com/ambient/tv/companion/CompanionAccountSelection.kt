package com.ambient.tv.companion

import com.ambient.tv.data.local.SettingsBackup
import com.ambient.tv.data.local.SpotifyAccountBackup
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal data class CompanionAccountChoice(val key: String, val label: String)

internal fun syncAccountChoices(source: SettingsBackup): List<CompanionAccountChoice> = buildList {
    source.servers.forEach { add(CompanionAccountChoice("plex:${it.profile.id}", "Plex · ${it.profile.name}")) }
    source.jellyfinServers.forEach { add(CompanionAccountChoice("jellyfin:${it.profile.id}", "Jellyfin · ${it.profile.name}")) }
    source.embyServers.forEach { add(CompanionAccountChoice("emby:${it.profile.id}", "Emby · ${it.profile.name}")) }
    source.fileSources.filter { it.kind != "local" }.forEach { add(CompanionAccountChoice("files:${it.id}", "${it.kind.uppercase()} · ${it.name}")) }
    source.dlnaServers.forEach { add(CompanionAccountChoice("dlna:${it.id}", "DLNA · ${it.name}")) }
    source.iptvSources.orEmpty().forEach { add(CompanionAccountChoice("iptv:${it.id}", "IPTV · ${it.name}")) }
    if (!source.openSubtitlesApiKey.isNullOrBlank()) add(CompanionAccountChoice("opensubtitles", "OpenSubtitles"))
    if (source.tvheadendHost.isNotBlank()) add(CompanionAccountChoice("tvheadend", "TVHeadend · ${source.tvheadendHost}"))
    source.smartTubeAccounts.orEmpty().forEach { add(CompanionAccountChoice("smarttube:${it.id}", "SmartTube · ${it.name}")) }
    if (source.spotifyAccount.signedIn() || source.spotifyClientId.isNotBlank())
        add(CompanionAccountChoice("spotify", "Spotify · ${source.spotifyAccount?.name.orEmpty().ifBlank { source.spotifyDeviceName }}"))
    // Monogram's API application; the Telegram session itself is never transferred.
    if (source.monogramApiCredentials != null || source.telegramEnabled) add(CompanionAccountChoice(MONOGRAM_CHOICE, "Monogram"))
    source.wireGuardProfile?.takeIf { it.endpointHost.isNotBlank() }?.let { add(CompanionAccountChoice(WIREGUARD_CHOICE, "WireGuard · ${it.endpointHost}")) }
    if (!source.tmdbApiKey.isNullOrBlank()) add(CompanionAccountChoice("tmdb", "TMDB"))
    if (!source.extras?.credentials?.fanartApiKey.isNullOrBlank()) add(CompanionAccountChoice(FANART_CHOICE, "fanart.tv"))
    if (source.extras?.credentials?.gameMetadata?.isEmpty == false)
        add(CompanionAccountChoice(GAME_METADATA_CHOICE, "ScreenScraper / TheGamesDB"))
    source.extras?.sessions?.retroAchievements?.let { add(CompanionAccountChoice(RETROACHIEVEMENTS_CHOICE, "RetroAchievements · ${it.user}")) }
    source.extras?.sessions?.x?.let { x ->
        add(CompanionAccountChoice(X_CHOICE, "X" + (x.screenName?.takeIf(String::isNotBlank)?.let { " · @$it" } ?: "")))
    }
    // RomM: address and account; the receiver signs in itself unless a password sign-in travels.
    source.extras?.connections?.takeIf { !it.rommUsername.isNullOrBlank() }?.rommServerUrl?.takeIf(String::isNotBlank)?.let { url ->
        add(CompanionAccountChoice(ROMM_CHOICE, "RomM · " + (url.toHttpUrlOrNull()?.host ?: url)))
    }
    // Moonlight: each computer's address; pairing is done again on the receiving device.
    source.extras?.connections?.moonlightHosts.orEmpty().forEach { host ->
        add(CompanionAccountChoice(MOONLIGHT_CHOICE_PREFIX + host.id, "Moonlight · " + host.name.ifBlank {
            com.ambient.tv.moonlight.MoonlightHostAddress.displayHost(host.host) }))
    }
}

/** A WireGuard identity used on two devices at once makes the peer flap between them, so it is opt-in. */
internal const val WIREGUARD_CHOICE = "wireguard"
internal const val MONOGRAM_CHOICE = "monogram"
internal const val GAME_METADATA_CHOICE = "game_metadata"
internal const val FANART_CHOICE = "fanart"
internal const val RETROACHIEVEMENTS_CHOICE = "retroachievements"
internal const val X_CHOICE = "x"
internal const val ROMM_CHOICE = "romm"
internal const val MOONLIGHT_CHOICE_PREFIX = "moonlight:"
internal fun defaultSyncAccounts(choices: List<CompanionAccountChoice>) = choices.map { it.key }.toSet() - WIREGUARD_CHOICE

internal fun SpotifyAccountBackup?.signedIn() = this != null && (refreshToken != null || accessToken != null)

/** Provider-qualified IDs keep coincident IDs on different providers independent. */
internal fun selectSyncAccounts(source: SettingsBackup, selected: Set<String>): SettingsBackup = source.copy(
    extras = source.extras?.copy(
        connections = source.extras.connections?.let { selectConnections(it, selected) },
        credentials = source.extras.credentials?.copy(
            gameMetadata = source.extras.credentials.gameMetadata.takeIf { GAME_METADATA_CHOICE in selected },
            fanartApiKey = source.extras.credentials.fanartApiKey.takeIf { FANART_CHOICE in selected },
            rommPassword = source.extras.credentials.rommPassword.takeIf { ROMM_CHOICE in selected },
        ),
        sessions = source.extras.sessions?.copy(
            retroAchievements = source.extras.sessions.retroAchievements.takeIf { RETROACHIEVEMENTS_CHOICE in selected },
            x = source.extras.sessions.x.takeIf { X_CHOICE in selected },
        ),
    ),
    iptvSources = source.iptvSources?.filter { "iptv:${it.id}" in selected },
    openSubtitlesApiKey = source.openSubtitlesApiKey.takeIf { "opensubtitles" in selected },
    openSubtitlesUsername = source.openSubtitlesUsername.takeIf { "opensubtitles" in selected },
    openSubtitlesPassword = source.openSubtitlesPassword.takeIf { "opensubtitles" in selected },
    servers = source.servers.filter { "plex:${it.profile.id}" in selected },
    jellyfinServers = source.jellyfinServers.filter { "jellyfin:${it.profile.id}" in selected },
    embyServers = source.embyServers.filter { "emby:${it.profile.id}" in selected },
    fileSources = source.fileSources.filter { it.kind != "local" && "files:${it.id}" in selected },
    dlnaServers = source.dlnaServers.filter { "dlna:${it.id}" in selected },
    smbPasswords = source.smbPasswords.filterKeys { id -> source.fileSources.any { it.id == id && it.usesPassword && "files:$id" in selected } },
    sshKeys = source.sshKeys.filterKeys { id -> source.fileSources.any { it.id == id && it.kind == com.ambient.tv.data.files.FileKinds.SFTP && "files:$id" in selected } },
    tvheadendEnabled = "tvheadend" in selected && source.tvheadendEnabled,
    tvheadendHost = source.tvheadendHost.takeIf { "tvheadend" in selected }.orEmpty(),
    tvheadendUsername = source.tvheadendUsername.takeIf { "tvheadend" in selected }.orEmpty(),
    tvheadendPassword = source.tvheadendPassword.takeIf { "tvheadend" in selected },
    tvheadendMacAddress = source.tvheadendMacAddress.takeIf { "tvheadend" in selected },
    tmdbApiKey = source.tmdbApiKey.takeIf { "tmdb" in selected },
    smartTubeAccounts = source.smartTubeAccounts?.filter { "smarttube:${it.id}" in selected },
    spotifyAccount = source.spotifyAccount.takeIf { "spotify" in selected },
    spotifyClientId = source.spotifyClientId.takeIf { "spotify" in selected }.orEmpty(),
    monogramApiCredentials = source.monogramApiCredentials.takeIf { MONOGRAM_CHOICE in selected },
    wireGuardProfile = source.wireGuardProfile.takeIf { WIREGUARD_CHOICE in selected },
    wireGuardPrivateKey = source.wireGuardPrivateKey.takeIf { WIREGUARD_CHOICE in selected },
    wireGuardPresharedKey = source.wireGuardPresharedKey.takeIf { WIREGUARD_CHOICE in selected },
)

/** The connection group with only the chosen accounts: TVHeadend's port, RomM, the chosen Moonlight computers. */
private fun selectConnections(
    connections: com.ambient.tv.data.local.ConnectionSettingsExtras,
    selected: Set<String>,
): com.ambient.tv.data.local.ConnectionSettingsExtras? {
    val tvheadend = "tvheadend" in selected
    val romm = ROMM_CHOICE in selected
    val hosts = connections.moonlightHosts?.filter { MOONLIGHT_CHOICE_PREFIX + it.id in selected }
    val moonlight = !hosts.isNullOrEmpty()
    if (!tvheadend && !romm && !moonlight) return null
    val hostIds = hosts.orEmpty().map { it.id }.toSet()
    return connections.copy(
        tvheadendHtspPort = connections.tvheadendHtspPort.takeIf { tvheadend },
        rommEnabled = connections.rommEnabled.takeIf { romm },
        rommServerUrl = connections.rommServerUrl.takeIf { romm },
        rommUsername = connections.rommUsername.takeIf { romm },
        moonlightEnabled = connections.moonlightEnabled.takeIf { moonlight },
        moonlightHosts = hosts.takeIf { moonlight },
        moonlightHostProfiles = connections.moonlightHostProfiles?.filterKeys { it in hostIds }.takeIf { moonlight },
    )
}
