package com.ambient.tv.livetv

import com.ambient.tv.connectivity.HostHealth
import com.ambient.tv.notifications.FailureKind
import com.ambient.tv.notifications.classifyFailure

/** A saved TV server must not borrow the currently selected media server's health. */
internal fun liveTvHostSource(sourceId: String, system: String): String =
    if (system == "tvheadend") "tvheadend" else sourceId

/** Cache fallback, an EPG error and a rejected login are not evidence of an offline machine. */
internal fun liveTvSourceOffline(hasNetwork: Boolean, host: HostHealth): Boolean =
    !hasNetwork || host == HostHealth.OFFLINE

/** A temporary endpoint failure can be retried without mislabelling the source as offline. */
internal fun liveTvRefreshRetryable(error: Throwable): Boolean {
    val failure = classifyFailure(error)
    return failure.kind in setOf(FailureKind.HOST, FailureKind.UNREACHABLE, FailureKind.TIMEOUT, FailureKind.VPN, FailureKind.WAKE) ||
        failure.httpCode?.let { it == 408 || it in 500..599 } == true
}

/**
 * The Live TV machine is shown as "home network only" and has not answered a probe: a read
 * cannot succeed from here (log 2026-12-04: Live TV waited for 8 s timeouts on mobile data).
 */
internal fun liveTvHomeOnly(
    machine: String?,
    health: HostHealth,
    overview: com.ambient.tv.connectivity.ConnectivityOverview,
): Boolean = machine != null && health != HostHealth.ONLINE &&
    overview.servers.any { it.machine == machine && it.phase == com.ambient.tv.connectivity.ServerPhase.HOME_ONLY }
