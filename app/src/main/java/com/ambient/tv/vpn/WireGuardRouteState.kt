package com.ambient.tv.vpn

sealed interface WireGuardRouteState {
    data object Idle : WireGuardRouteState
    data object Connecting : WireGuardRouteState
    data object Up : WireGuardRouteState
    /** [missingConfig]: no complete profile or key is imported; retrying cannot help. */
    data class Failed(val message: String, val missingConfig: Boolean = false) : WireGuardRouteState
}
