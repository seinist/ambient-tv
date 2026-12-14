package com.ambient.tv.connectivity

import com.ambient.tv.server.EmbyConnectionManager
import com.ambient.tv.server.JellyfinConnectionManager
import com.ambient.tv.server.ServerConnectionManager
import com.ambient.tv.server.TvheadendConnectionManager
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException

/** Why a media service is asked to connect; decides the kind of check and appears in the log. */
enum class ConnectReason {
    /** Home or the app starts and needs the service. */
    START,
    /** A system page or its menu entry opens. */
    OPEN,
    /** A launcher entry, a title or a channel should play. */
    PLAY,
    /** The app returns from the background or the network changed: confirm again. */
    RESUME,
    /** A playing title lost its server: confirm again (and wake where allowed). */
    RECOVER,
    /** A button (retry, wake, connect). */
    MANUAL,
}

/**
 * The one entry point every trigger uses to connect a media service (Plex, Jellyfin, Emby,
 * TVHeadend). Concurrent requests for a service join its running connect, and a machine is woken
 * once for all its services (see [com.ambient.tv.wol.MachineWakeRegistry]). Every request is
 * written to the diagnostic log with who asked, why, the result and how long it took, so a
 * start-up order on a device can be read from one log export.
 */
@Singleton
class ServerConnections @Inject constructor(
    private val plex: ServerConnectionManager,
    private val jellyfin: JellyfinConnectionManager,
    private val emby: EmbyConnectionManager,
    private val tvheadend: TvheadendConnectionManager,
) {
    /**
     * Connects [system] for [reason]. START, OPEN and PLAY reuse a fresh connection; RESUME and
     * RECOVER confirm it again; MANUAL starts a new connect (and wake) even after a cancelled one.
     * [onWaking] is told when the connect wakes the machine.
     */
    suspend fun ensure(system: String, reason: ConnectReason, onWaking: (() -> Unit)? = null): Boolean {
        val started = System.nanoTime()
        com.ambient.tv.diagnostics.DiagnosticLog.info("connect", "$system: requested ($reason)")
        val result = try {
            when (reason) {
                ConnectReason.START, ConnectReason.OPEN, ConnectReason.PLAY -> when (system) {
                    "plex" -> plex.ensureConnected()
                    "jellyfin" -> jellyfin.ensureConnected()
                    "emby" -> emby.ensureConnected()
                    "tvheadend" -> tvheadend.ensureConnected()
                    else -> false
                }
                ConnectReason.RESUME, ConnectReason.RECOVER -> when (system) {
                    "plex" -> plex.recheckOnResume(onWaking)
                    "jellyfin" -> jellyfin.recheckOnResume(onWaking)
                    "emby" -> emby.recheckOnResume(onWaking)
                    "tvheadend" -> tvheadend.recheckOnResume(onWaking)
                    else -> false
                }
                ConnectReason.MANUAL -> when (system) {
                    "plex" -> plex.reconnect()
                    "jellyfin" -> jellyfin.reconnect()
                    "emby" -> emby.reconnect()
                    "tvheadend" -> tvheadend.reconnect()
                    else -> false
                }
            }
        } catch (cancelled: CancellationException) {
            com.ambient.tv.diagnostics.DiagnosticLog.info("connect", "$system: cancelled ($reason, ${elapsedMs(started)} ms)")
            throw cancelled
        }
        com.ambient.tv.diagnostics.DiagnosticLog.info("connect",
            "$system: ${if (result) "ready" else "not ready"} ($reason, ${elapsedMs(started)} ms)")
        return result
    }

    private fun elapsedMs(startedNanos: Long) = (System.nanoTime() - startedNanos) / 1_000_000L
}
