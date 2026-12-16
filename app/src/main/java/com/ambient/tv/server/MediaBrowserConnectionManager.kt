package com.ambient.tv.server

import android.content.Context
import com.ambient.tv.R
import com.ambient.tv.data.mediabrowser.MediaBrowserRepository
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.network.LocalNetworkPolicy
import com.ambient.tv.network.NetworkEndpoint
import com.ambient.tv.wol.MacAddressResolver
import com.ambient.tv.wol.WolManager
import com.ambient.tv.connectivity.ResumeConnectivityMonitor
import javax.inject.Provider
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import okhttp3.Request

/** The provider-specific settings of one Jellyfin-compatible server, read fresh on every access. */
internal interface MediaBrowserConnectionSettings {
    val activeServerId: String?
    val configured: Boolean
    val host: String
    val port: Int
    val useHttps: Boolean
    val basePath: String
    val macAddress: String?
    val wireGuardEnabled: Boolean
    val autoWakeEnabled: Boolean
    fun updateActiveServerMac(mac: String)
    suspend fun ensureWireGuard(): Result<Unit>
}

/**
 * Connection handling shared by Jellyfin and Emby, which differ only in their host-health key
 * and in where their settings are stored. Each provider keeps its own singleton, state, connect
 * run and reconnect pause. Everything provider-specific arrives through the constructor, because
 * [state] starts collecting during construction.
 */
abstract class MediaBrowserConnectionManager internal constructor(
    private val context: Context,
    private val preferences: AppPreferences,
    private val hosts: com.ambient.tv.connectivity.HostConnectivity,
    private val browseReconnects: com.ambient.tv.data.browse.BrowseReconnects,
    private val repository: MediaBrowserRepository,
    private val wolManager: WolManager,
    private val macResolver: MacAddressResolver,
    private val resumeConnectivity: Provider<ResumeConnectivityMonitor>,
    connectionPool: ConnectionPool,
    dispatcher: Dispatcher,
    private val system: String,
    private val settings: MediaBrowserConnectionSettings,
) {
    private val client = OkHttpClient.Builder()
        .connectionPool(connectionPool)
        .dispatcher(dispatcher)
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS)
        .addInterceptor(com.ambient.tv.diagnostics.DiagnosticHttpInterceptor).build()
    private val _state = MutableStateFlow<ServerConnectionState>(ServerConnectionState.NotConfigured)
    val state: StateFlow<ServerConnectionState> = combine(_state, hosts.states) { service, _ ->
        val hostHealth = hosts.health(system)
        // Invalidate the cached identity on a confirmed outage. A later open machine port
        // must not resurrect an old Online state before this service answers its own API.
        if (com.ambient.tv.connectivity.shouldInvalidateConfirmedService(service, hostHealth)) {
            // Do not override a newer Checking/Waking/Online result from a concurrent connect.
            _state.compareAndSet(service, ServerConnectionState.Offline)
        }
        com.ambient.tv.connectivity.hostAwareConnectionState(service, hostHealth)
    }.stateIn(CoroutineScope(SupervisorJob() + Dispatchers.Default), SharingStarted.Eagerly, _state.value)
    @Volatile private var lastSuccessfulCheckMs = 0L
    private var lastServerId: String? = null
    private fun endpointKey() = listOf(settings.activeServerId, settings.host, settings.port, settings.useHttps, settings.basePath).joinToString("|")
    /** Short checks only (background probe); a wake never holds it. */
    private val connectionMutex = Mutex()
    private val connectRun = SharedConnectRun(CoroutineScope(SupervisorJob() + Dispatchers.IO))
    /** Synchronous ownership check; the derived UI state may still show the previous result. */
    fun isConnecting(): Boolean = connectRun.active


    private val reconnectPause = ReconnectPause()

    fun isAutomaticReconnectPaused(): Boolean = reconnectPause.isPaused(endpointKey())

    fun pauseAutomaticReconnect() { reconnectPause.pause(endpointKey()) }

    /** Stop the app-scoped cold-start wake, not just the caller waiting on it. */
    fun cancelStartupWake() {
        pauseAutomaticReconnect()
        connectRun.cancel()
    }

    /** An explicit user retry re-enables waking without changing saved WOL preferences. */
    fun allowWakeRetry() { reconnectPause.clear() }

    /** Joins a connect that is already running instead of starting a second one behind it. */
    suspend fun reconnect(): Boolean = withContext(Dispatchers.IO) {
        reconnectPause.clear()
        if (!connectRun.active) lastSuccessfulCheckMs = 0L
        val endpoint = endpointKey()
        connectRun.joinOrStart(endpoint) { connect(forceNewWake = true) }.also {
            if (it && endpoint == endpointKey()) browseReconnects.request(system)
        }
    }

    /**
     * A passive health request: no wake, VPN setup, or intermediate UI state. While a connect
     * runs it reports the result itself, so this returns at once instead of queueing behind it.
     * [retryForMs] keeps retrying a service that is still starting (5xx, refused) that long.
     */
    suspend fun checkInBackground(force: Boolean = false, retryForMs: Long = 0L): Boolean = withContext(Dispatchers.IO) {
        if (connectRun.active) return@withContext false
        connectionMutex.withLock {
            // A passive probe must also run for a normally unpaused offline server.
            // A dismissed wake remains dismissed: only a confirmed service response clears it.
            if (!shouldProbeInBackground(
                    configured = settings.configured,
                    force = force,
                    serviceOnline = _state.value is ServerConnectionState.Online,
                    hostOnline = hosts.health(system) == com.ambient.tv.connectivity.HostHealth.ONLINE,
                )) return@withLock false
            if (preferences.localNetworkOnly &&
                !LocalNetworkPolicy.isPotentiallyLocalHost(settings.host)) return@withLock false
            val checkedEndpoint = endpointKey()
            val previousState = _state.value
            val previouslyConnectedEndpoint = lastServerId
            val connectGeneration = connectRun.generation
            val identity = retryTransient(System.currentTimeMillis() + retryForMs) { repository.getIdentity() }.getOrNull()
                ?: return@withLock false
            // A connect that started meanwhile owns the state; never overwrite its result.
            if (checkedEndpoint != endpointKey() || connectRun.startedSince(connectGeneration)) return@withLock false
            hosts.online(hosts.begin(system)) // Successful API probe overrides stale port failures.
            _state.value = ServerConnectionState.Online(identity)
            reconnectPause.onlineAgain()
            lastSuccessfulCheckMs = System.currentTimeMillis()
            lastServerId = checkedEndpoint
            if (shouldRequestBrowseRecovery(previousState, previouslyConnectedEndpoint, checkedEndpoint)) {
                browseReconnects.request(system)
            }
            true
        }
    }

    suspend fun ensureConnected(): Boolean = withContext(Dispatchers.IO) {
        connectRun.joinOrStart(endpointKey()) { connect() }
    }

    /**
     * Forced re-check (resume, playback recovery): joins a running wake, otherwise runs the full
     * wake with its whole budget - a server needing 30 s to boot outlasts any short wait.
     */
    suspend fun recheckOnResume(onWaking: (() -> Unit)? = null): Boolean = withContext(Dispatchers.IO) {
        // Invalidate even if an ordinary Home entry is currently reusing a cached connection.
        lastSuccessfulCheckMs = 0L
        val endpoint = endpointKey()
        watchWaking(_state, onWaking) {
            val joined = connectRun.joinOrStart(endpoint) { connect() }
            // A concurrent ensureConnected() may have returned its cached Online result
            // before invalidation. Repeat only if no fresh API confirmation was recorded.
            if (endpoint == endpointKey() && needsPostJoinResumeVerification(joined, lastSuccessfulCheckMs)) {
                connectRun.joinOrStart(endpoint) { connect() }
            } else joined
        }.also {
            if (it && endpoint == endpointKey()) browseReconnects.request(system)
        }
    }

    private suspend fun connect(forceNewWake: Boolean = false): Boolean {
        val before = _state.value
        val previouslyConnectedEndpoint = lastServerId
        var freshlyConfirmed = false
        val check = hosts.begin(system)
        val endpoint = endpointKey()
        return try {
            connectService(forceNewWake = forceNewWake, onConnected = { freshlyConfirmed = true }).also { connected ->
                if (endpoint == endpointKey()) {
                    if (!connected) hosts.failure(check)
                    else if (freshlyConfirmed && shouldRequestBrowseRecovery(before, previouslyConnectedEndpoint, endpoint))
                        browseReconnects.request(system)
                }
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            // Never leave "waking" behind: nothing would end it, and its card would keep waiting.
            if (isInFlightConnectState(_state.value)) {
                _state.value = settledStateAfterCancel(before, paused = reconnectPause.isPaused(endpoint))
            }
            throw cancelled
        }
    }

    private suspend fun connectService(
        wakeTimeoutMs: Long = 60_000L,
        wakePollMs: Long = 2_500L,
        wakeRetries: Int = preferences.wolRetryCountFor(hosts.machine(system)),
        onConnected: () -> Unit,
        forceNewWake: Boolean = false,
    ): Boolean {
        if (reconnectPause.isPaused(endpointKey())) return _state.value is ServerConnectionState.Online && hosts.health(system) != com.ambient.tv.connectivity.HostHealth.OFFLINE
        if (!settings.configured) { _state.value = ServerConnectionState.NotConfigured; return false }
        val host = NetworkEndpoint.normalizeHost(settings.host)
        if (preferences.localNetworkOnly && !LocalNetworkPolicy.isPotentiallyLocalHost(host)) {
            _state.value = ServerConnectionState.Error(context.getString(R.string.server_non_local_blocked)); return false
        }
        if (!settings.ensureWireGuard().fold(onSuccess = { true }, onFailure = { error ->
                _state.value = ServerConnectionState.Error(error.message ?: context.getString(R.string.wg_failed), ServerConnectionFailure.VPN)
                false
            })) return false
        val endpointKey = endpointKey()
        if (connectionReusable(_state.value is ServerConnectionState.Online && hosts.health(system) != com.ambient.tv.connectivity.HostHealth.OFFLINE, lastServerId, endpointKey,
                lastSuccessfulCheckMs, System.currentTimeMillis(), windowMs = 30_000L)) {
            resumeConnectivity.get().noteHealthyNow()
            return true
        }
        _state.value = ServerConnectionState.Checking
        val mac = settings.macAddress
        val unreachableFromHere = wolManager.serverUnreachableFromHere(
            settings.host, settings.host.takeIf { settings.wireGuardEnabled })
        // Success only once the service itself answers; another open port of the machine is not enough.
        val wait = waitForService(
            serviceReady = ::isReachable,
            machineAwake = { hosts.verifySystem(system) },
            hostHealth = { hosts.health(system) },
            // Only a wake this device can actually send (Wi-Fi/Ethernet or a WireGuard route, server in
                // the local network): on mobile data no countdown starts for nothing.
                canWake = settings.autoWakeEnabled && !mac.isNullOrBlank() && wolManager.wakePossible(
                    mac, settings.host, settings.host.takeIf { settings.wireGuardEnabled }),
            send = { attempt ->
                wolManager.sendWakeBurst(
                    mac.orEmpty(),
                    wireGuardHost = settings.host.takeIf { settings.wireGuardEnabled },
                    retry = forceNewWake || attempt > 0,
                    targetHost = settings.host,
                ).onFailure { if (it is com.ambient.tv.wol.WolNotOnLocalNetworkException) throw it }
            },
            retries = wakeRetries,
            windowMs = wakeTimeoutMs,
            pollMs = wakePollMs,
            onAnswered = { wolManager.machineAnswered(mac) },
            setState = { _state.value = it },
            unreachableFromHere = unreachableFromHere,
            machine = hosts.machine(system),
            sessions = com.ambient.tv.wol.MachineWakeSessions.registry,
            hostRecovered = { hosts.recentlyRecovered(system) },
        )
        wait.failure?.let {
            // Neither reachable nor wakeable from here: the whole machine is offline at once.
            if (unreachableFromHere && it == ServerConnectionState.Offline) hosts.markOffline(system)
            _state.value = it; return false
        }
        _state.value = ServerConnectionState.Connecting
        // A server that just started may still answer 503 or refuse once: retry within the wake budget.
        val identity = retryTransient(wait.identityDeadlineMs) { repository.getIdentity() }.getOrElse {
            _state.value = ServerConnectionState.Error(com.ambient.tv.notifications.failureReasonText(context, it, "${settings.host}:${settings.port}"),
                connectFailureCause(it)); return false
        }
        lastServerId = endpointKey
        lastSuccessfulCheckMs = System.currentTimeMillis()
        if (settings.macAddress.isNullOrBlank()) {
            macResolver.resolve(host, settings.port)?.macAddress?.let(settings::updateActiveServerMac)
        }
        hosts.online(hosts.begin(system)) // MAC discovery may have changed the shared machine key.
        _state.value = ServerConnectionState.Online(identity)
        resumeConnectivity.get().noteHealthyNow()
        onConnected()
        return true
    }

    suspend fun testCurrentServer() = withContext(Dispatchers.IO) {
        val vpn = settings.ensureWireGuard()
        if (vpn.isFailure) return@withContext Result.failure(vpn.exceptionOrNull() ?: IllegalStateException(context.getString(R.string.wg_failed)))
        repository.getIdentity()
    }

    private fun baseUrl(): String {
        val scheme = if (settings.useHttps) "https" else "http"
        return "$scheme://${NetworkEndpoint.authorityHost(settings.host)}:${settings.port}${settings.basePath}/System/Info/Public"
    }

    private suspend fun isReachable(): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            client.newCall(Request.Builder().url(baseUrl()).get().build()).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }
}
