package com.ambient.tv.ui.moonlight

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ambient.tv.R
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.moonlight.MoonlightDiscoveredHost
import com.ambient.tv.moonlight.MoonlightDiscovery
import com.ambient.tv.moonlight.MoonlightHost
import com.ambient.tv.moonlight.MoonlightBrowseOwner
import com.ambient.tv.moonlight.withConfiguredMoonlightHost
import com.ambient.tv.moonlight.MoonlightHostAddress
import com.ambient.tv.moonlight.MoonlightServerInfoClient
import com.ambient.tv.moonlight.MoonlightSystemTransport
import com.ambient.tv.moonlight.MoonlightPairResult
import com.ambient.tv.moonlight.MoonlightApp
import com.ambient.tv.moonlight.MoonlightLibraryStore
import com.ambient.tv.moonlight.MoonlightStreamProfile
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

data class MoonlightSettingsUiState(
    val enabled: Boolean = false,
    val hosts: List<MoonlightHost> = emptyList(),
    val discovered: List<MoonlightDiscoveredHost> = emptyList(),
    val scanning: Boolean = false,
    val checkingId: String? = null,
    val status: Map<String, String> = emptyMap(),
    val nativeAvailable: Boolean = false,
    val streamProfile: MoonlightStreamProfile = MoonlightStreamProfile(),
    val hostProfiles: Map<String, MoonlightStreamProfile> = emptyMap(),
    val pairedIds: Set<String> = emptySet(),
    val pairingHostId: String? = null,
    val pairingPin: String? = null,
    val pairingBusy: Boolean = false,
    val resetBusy: Boolean = false,
    val appLists: Map<String, List<MoonlightApp>> = emptyMap(),
    val loadingAppsId: String? = null,
    val error: String? = null,
)

/** Sunshine setup. Pairing and the catalog are real only in the explicit native build. */
@HiltViewModel
class MoonlightSettingsViewModel @Inject constructor(
    private val preferences: AppPreferences,
    private val discovery: MoonlightDiscovery,
    private val serverInfo: MoonlightServerInfoClient,
    private val transport: MoonlightSystemTransport,
    private val libraryStore: MoonlightLibraryStore,
    private val catalogRepository: com.ambient.tv.moonlight.MoonlightCatalogRepository,
    private val engine: com.ambient.tv.moonlight.MoonlightStreamEngine,
    private val wolManager: com.ambient.tv.wol.WolManager,
    @ApplicationContext private val context: Context,
) : ViewModel() {
    private val mutable = MutableStateFlow(MoonlightSettingsUiState(
        enabled = preferences.moonlightEnabled,
        hosts = preferences.moonlightHosts,
        nativeAvailable = transport.available,
        streamProfile = preferences.moonlightStreamProfile,
        hostProfiles = preferences.moonlightHostProfiles,
        pairedIds = preferences.moonlightHosts.filter { transport.locallyPaired(it.id) }.map { it.id }.toSet(),
    ))
    val state: StateFlow<MoonlightSettingsUiState> = mutable.asStateFlow()
    private var scanJob: Job? = null
    private var pairJob: Job? = null

    init {
        viewModelScope.launch {
            com.ambient.tv.modules.SystemModuleAvailability.states.collect {
                mutable.update { it.copy(nativeAvailable = transport.available) }
            }
        }
    }

    init {
        viewModelScope.launch {
            preferences.moonlightConfigurationChanges().collect {
                synchronized(preferences.moonlightHostLock) { refreshConfiguredHosts() }
            }
        }
    }

    /** Called under the host configuration lock; never retain a preview for a redirected ID. */
    private fun refreshConfiguredHosts(identityChanged: Boolean = false) {
        val hosts = preferences.moonlightHosts
        val enabled = preferences.moonlightEnabled
        val previous = mutable.value
        val retained = if (enabled) hosts.filter { it in previous.hosts }.map { it.id }.toSet() else emptySet()
        val paired = if (enabled) hosts.filter { transport.locallyPaired(it.id) }.map { it.id }.toSet() else emptySet()
        val pairingRetired = previous.pairingHostId?.let { it !in retained } == true
        mutable.update { it.copy(enabled = enabled, hosts = hosts,
            hostProfiles = preferences.moonlightHostProfiles, streamProfile = preferences.moonlightStreamProfile,
            status = it.status.filterKeys { id -> id in retained },
            pairedIds = paired, appLists = it.appLists.filterKeys { id -> id in retained && id in paired },
            pairingPin = if (pairingRetired) null else it.pairingPin,
            error = if (identityChanged) context.getString(R.string.moonlight_identity_changed) else it.error) }
        if (pairingRetired) pairJob?.cancel()
    }

    private fun <T> withHost(host: MoonlightHost, action: () -> T): T? =
        withConfiguredMoonlightHost(preferences.moonlightHostLock, host,
            { preferences.moonlightHosts }, { preferences.moonlightEnabled }, action)

    private fun rejectRetiredHost() = synchronized(preferences.moonlightHostLock) {
        refreshConfiguredHosts(identityChanged = true)
    }

    fun updateProfile(next: MoonlightStreamProfile) {
        try {
            val profile = next.validated()
            preferences.moonlightStreamProfile = profile
            mutable.update { it.copy(streamProfile = profile, error = null) }
        } catch (_: IllegalArgumentException) {
            mutable.update { it.copy(error = context.getString(R.string.moonlight_profile_invalid)) }
        }
    }

    fun updateHostProfile(host: MoonlightHost, profile: MoonlightStreamProfile?) {
        try {
            if (withHost(host) {
                    preferences.setMoonlightHostProfile(host.id, profile)
                    mutable.update { it.copy(hostProfiles = preferences.moonlightHostProfiles, error = null) }
                    true
                } != true) rejectRetiredHost()
        } catch (_: IllegalArgumentException) {
            mutable.update { it.copy(error = context.getString(R.string.moonlight_profile_invalid)) }
        }
    }

    fun setEnabled(enabled: Boolean) {
        if (mutable.value.pairingBusy || mutable.value.resetBusy) return
        preferences.moonlightEnabled = enabled
        mutable.update { it.copy(enabled = enabled, error = null) }
        if (!enabled) scanJob?.cancel()
    }

    fun addHost(address: String, portText: String, name: String = "", mac: String = "") {
        val port = portText.toIntOrNull()
        val canonical = port?.let { MoonlightHostAddress.normalize(address, it) }
        if (canonical == null) {
            mutable.update { it.copy(error = context.getString(R.string.moonlight_invalid_host)) }
            return
        }
        synchronized(preferences.moonlightHostLock) {
            val existing = preferences.moonlightHosts
            if (existing.any { it.host == canonical && it.port == port }) {
                mutable.update { it.copy(error = context.getString(R.string.moonlight_duplicate_host)) }
                return
            }
            if (existing.size >= 16) {
                mutable.update { it.copy(error = context.getString(R.string.moonlight_too_many_hosts)) }
                return
            }
            val result = runCatching {
                MoonlightHost(UUID.randomUUID().toString(), canonical, port, name, mac).validated()
            }
            val profile = result.getOrNull()
            if (profile == null) {
                mutable.update { it.copy(error = context.getString(R.string.moonlight_invalid_host)) }
                return
            }
            preferences.moonlightHosts = existing + profile
            mutable.update { it.copy(hosts = preferences.moonlightHosts, error = null) }
        }
    }

    fun removeHost(host: MoonlightHost) {
        val id = host.id
        if (mutable.value.pairingBusy && mutable.value.pairingHostId == id) return
        // Removing a host is an explicit trust reset for exactly the rendered host.
        if (withHost(host) {
                transport.forget(id)
                libraryStore.clearHost(id)
                preferences.moonlightHostProfiles = preferences.moonlightHostProfiles - id
                preferences.moonlightHosts = preferences.moonlightHosts.filterNot { it.id == id }
                mutable.update { it.copy(hosts = preferences.moonlightHosts,
                    hostProfiles = preferences.moonlightHostProfiles, status = it.status - id,
                    pairedIds = it.pairedIds - id, appLists = it.appLists - id, error = null) }
                true
            } != true) rejectRetiredHost()
    }

    fun checkHost(host: MoonlightHost) {
        if (mutable.value.checkingId != null) return
        val id = host.id
        if (withHost(host) {
                mutable.update { it.copy(checkingId = id, error = null) }
                true
            } != true) { rejectRetiredHost(); return }
        viewModelScope.launch {
            try {
                val info = serverInfo.probe(host)
                withHost(host) { mutable.update { it.copy(status = it.status +
                    (id to context.getString(R.string.moonlight_probe_ok, info.name))) } }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                withHost(host) { mutable.update { it.copy(status = it.status +
                    (id to context.getString(R.string.moonlight_probe_failed))) } }
            } finally {
                mutable.update { it.copy(checkingId = null) }
            }
        }
    }

    /** Display the PIN to enter on Sunshine. It is generated by the upstream protocol. */
    fun startPairing(host: MoonlightHost) {
        val hostId = host.id
        if (!transport.available || mutable.value.resetBusy || pairJob?.isActive == true ||
            transport.locallyPaired(hostId)) return
        val admitted = withHost(host) {
            val owner = transport.pairingOwner(hostId) ?: return@withHost null
            val pin = transport.newPairingPin()
            if (!pin.matches(Regex("[0-9]{4}"))) return@withHost null
            mutable.update { it.copy(pairingBusy = true, pairingHostId = hostId, pairingPin = pin, error = null) }
            owner to pin
        } ?: run { rejectRetiredHost(); return }
        val (owner, pin) = admitted
        val target = owner.host
        pairJob = viewModelScope.launch {
            try {
                // On mobile data or in another Wi-Fi the PC's home address cannot answer: say so
                // instead of a PIN that waits for a request Sunshine never receives.
                if (wolManager.serverUnreachableFromHere(target.host)) {
                    mutable.update { it.copy(error = context.getString(R.string.moonlight_pair_not_home)) }
                    return@launch
                }
                val result = transport.pair(owner, pin)
                val error = when (result) {
                    is MoonlightPairResult.Paired, MoonlightPairResult.AlreadyPaired -> null
                    MoonlightPairResult.IncorrectPin -> R.string.moonlight_pair_wrong_pin
                    MoonlightPairResult.Busy -> R.string.moonlight_pair_busy
                    MoonlightPairResult.Unavailable -> R.string.moonlight_pair_unavailable
                    MoonlightPairResult.Rejected -> R.string.moonlight_pair_failed
                }
                if (withHost(host) {
                        if (transport.pairingOwner(hostId) != owner) false
                        else {
                            mutable.update { it.copy(
                                pairedIds = it.hosts.filter { candidate -> transport.locallyPaired(candidate.id) }.map { candidate -> candidate.id }.toSet(),
                                error = error?.let { res -> context.getString(res) },
                            ) }
                            true
                        }
                    } != true) throw SecurityException("Moonlight pairing owner changed")
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: SecurityException) {
                mutable.update { it.copy(error = context.getString(R.string.moonlight_identity_changed)) }
            } catch (_: com.ambient.tv.moonlight.MoonlightUnreachableException) {
                mutable.update { it.copy(error = context.getString(R.string.moonlight_pair_no_answer)) }
            } catch (_: com.ambient.tv.moonlight.MoonlightTlsException) {
                mutable.update { it.copy(error = context.getString(R.string.moonlight_pair_tls)) }
            } catch (_: Exception) {
                mutable.update { it.copy(error = context.getString(R.string.moonlight_pair_failed)) }
            } finally {
                mutable.update { it.copy(pairingBusy = false, pairingHostId = null, pairingPin = null) }
            }
            if (transport.pairingOwner(hostId) == owner && transport.locallyPaired(hostId))
                loadApplications(host)
        }
    }

    fun cancelPairing() { pairJob?.cancel() }

    fun forgetPairing(host: MoonlightHost) {
        val hostId = host.id
        if (mutable.value.pairingBusy || mutable.value.resetBusy || mutable.value.loadingAppsId != null) return
        if (withHost(host) {
                transport.forget(hostId)
                libraryStore.clearHost(hostId)
                mutable.update { it.copy(pairedIds = it.pairedIds - hostId, appLists = it.appLists - hostId,
                    status = it.status - hostId, error = null) }
                true
            } != true) rejectRetiredHost()
    }

    fun resetClientIdentity() {
        if (mutable.value.pairingBusy || mutable.value.resetBusy || mutable.value.loadingAppsId != null ||
            engine.isBusy()) return
        mutable.update { it.copy(resetBusy = true, error = null) }
        viewModelScope.launch {
            try {
                transport.resetClientIdentity()
                preferences.moonlightHosts.forEach { libraryStore.clearHost(it.id) }
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) {
                mutable.update { it.copy(error = context.getString(R.string.moonlight_reset_failed)) }
            } finally {
                mutable.update { it.copy(resetBusy = false, pairedIds = preferences.moonlightHosts
                    .filter { host -> transport.locallyPaired(host.id) }.map { host -> host.id }.toSet(),
                    appLists = emptyMap(), status = emptyMap()) }
            }
        }
    }

    /** The application catalog comes exclusively from pinned mutually authenticated HTTPS. */
    fun loadApplications(host: MoonlightHost) {
        val hostId = host.id
        if (!transport.available || mutable.value.loadingAppsId != null || mutable.value.resetBusy) return
        val owner = withHost(host) {
            libraryStore.peerIdentity(hostId)?.let { identity ->
                mutable.update { it.copy(loadingAppsId = hostId, error = null) }
                MoonlightBrowseOwner(host, identity)
            }
        } ?: run { rejectRetiredHost(); return }
        fun publish(update: (MoonlightSettingsUiState) -> MoonlightSettingsUiState) {
            withHost(host) {
                if (libraryStore.peerIdentity(hostId) == owner.identity) mutable.update(update)
            }
        }
        viewModelScope.launch {
            try {
                val catalog = catalogRepository.refresh(owner, com.ambient.tv.data.browse.BrowseLoadPriority.VISIBLE, forceCatalog = true)
                publish { it.copy(appLists = it.appLists + (hostId to catalog.apps)) }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: SecurityException) {
                publish { it.copy(appLists = it.appLists - hostId, error = context.getString(R.string.moonlight_identity_changed)) }
            } catch (_: Exception) {
                publish { it.copy(error = context.getString(R.string.moonlight_apps_failed)) }
            } finally {
                mutable.update { it.copy(loadingAppsId = null) }
            }
        }
    }

    fun discover() {
        if (!preferences.moonlightEnabled || scanJob?.isActive == true) return
        // Sunshine announces itself only inside the same Wi-Fi/LAN, and Android 17 hides that
        // network without the local network permission: say which one is missing.
        val blocked = when {
            !com.ambient.tv.util.LocalNetworkAccess.isGranted(context) -> R.string.local_network_missing
            !hasLocalNetwork() -> R.string.moonlight_discovery_no_lan
            else -> null
        }
        com.ambient.tv.diagnostics.DiagnosticLog.info("moonlight", "PC search: start (permission=" +
            com.ambient.tv.util.LocalNetworkAccess.isGranted(context) + ", lan=" + hasLocalNetwork() + ")")
        if (blocked != null) {
            mutable.update { it.copy(discovered = emptyList(), error = context.getString(blocked)) }
            return
        }
        scanJob = viewModelScope.launch {
            mutable.update { it.copy(scanning = true, discovered = emptyList(), error = null) }
            try {
                withTimeout(10_000L) {
                    discovery.browse().collect { found ->
                        mutable.update { state ->
                            val fresh = state.discovered.filterNot { it.host == found.host && it.port == found.port }
                            state.copy(discovered = (fresh + found).take(32))
                        }
                    }
                }
            } catch (_: TimeoutCancellationException) {
                // Expected bounded discovery window.
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                com.ambient.tv.diagnostics.DiagnosticLog.warn("moonlight", "PC search failed: ${error.javaClass.simpleName}")
                mutable.update { it.copy(error = context.getString(R.string.moonlight_discovery_failed)) }
            } finally {
                val found = mutable.value.discovered.size
                com.ambient.tv.diagnostics.DiagnosticLog.info("moonlight", "PC search: $found found")
                mutable.update {
                    it.copy(scanning = false,
                        error = it.error ?: context.getString(R.string.moonlight_discovery_none).takeIf { found == 0 })
                }
            }
        }
    }

    /** A Wi-Fi or Ethernet network: mDNS never crosses mobile data or a VPN. */
    @Suppress("DEPRECATION")
    private fun hasLocalNetwork(): Boolean {
        val connectivity = context.getSystemService(android.net.ConnectivityManager::class.java) ?: return true
        return connectivity.allNetworks.any { network ->
            connectivity.getNetworkCapabilities(network)?.let {
                it.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) ||
                    it.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)
            } == true
        }
    }
}
