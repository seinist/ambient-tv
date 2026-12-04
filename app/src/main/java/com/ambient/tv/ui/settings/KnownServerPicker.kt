package com.ambient.tv.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.ambient.tv.R
import com.ambient.tv.connectivity.NetworkOverview
import com.ambient.tv.connectivity.ServerStatus

/**
 * Optional shortcut when a system is set up: pick a server the app already knows and its address
 * and wake settings are taken over. Typing an address or the LAN search stay as they are; with
 * no known server nothing is shown.
 */
@Composable
internal fun KnownServerPicker(
    modifier: Modifier = Modifier,
    /** The address the form already has: that server is marked as chosen. */
    currentHost: String = "",
    onPick: (ServerStatus) -> Unit,
) {
    val overview by NetworkOverview.state.collectAsState()
    val servers = overview.servers.filter { it.host.isNotBlank() }
    if (servers.isEmpty()) return
    val chosen = com.ambient.tv.connectivity.NetworkEndpointKeys.host(currentHost)
    SettingsSelect(
        modifier = modifier,
        label = stringResource(R.string.settings_known_server),
        description = stringResource(R.string.settings_known_server_hint),
        options = servers.map { server ->
            SettingsSelectOption(
                text = if (server.name == server.host) server.host else server.name + " · " + server.host,
                selected = chosen.isNotBlank() && com.ambient.tv.connectivity.NetworkEndpointKeys.host(server.host) == chosen,
                onClick = { onPick(server) },
            )
        },
    )
}
