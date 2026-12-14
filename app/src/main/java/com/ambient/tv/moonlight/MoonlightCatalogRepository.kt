package com.ambient.tv.moonlight

import com.ambient.tv.connectivity.HostConnectivity
import com.ambient.tv.data.browse.BrowseLoadCoordinator
import com.ambient.tv.data.browse.BrowseLoadPriority
import com.ambient.tv.data.local.AppPreferences
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.withLock

/** Single authenticated catalog path for browse, setup, Home and playback authorization.
 * A lightweight pinned server-info probe renews availability without downloading unchanged apps.
 * Never wakes a host or establishes VPN merely because a browse consumer is present.
 */
@Singleton
class MoonlightCatalogRepository @Inject constructor(
    private val prefs: AppPreferences,
    private val transport: MoonlightSystemTransport,
    private val store: MoonlightLibraryStore,
    private val browse: BrowseLoadCoordinator,
    private val connectivity: HostConnectivity,
) {
    private val slots = Semaphore(2)
    private val hostLocks = Array(32) { kotlinx.coroutines.sync.Mutex() }

    suspend fun artwork(host: MoonlightHost, appId: Int, priority: BrowseLoadPriority): MoonlightArtwork? =
        artworkFor(host, appId, priority, expectedIdentity = null)

    internal suspend fun artwork(owner: MoonlightBrowseOwner, appId: Int, priority: BrowseLoadPriority): MoonlightArtwork? =
        artworkFor(owner.host, appId, priority, expectedIdentity = owner.identity)

    private suspend fun artworkFor(host: MoonlightHost, appId: Int, priority: BrowseLoadPriority,
                                   expectedIdentity: String?): MoonlightArtwork? = withContext(Dispatchers.IO) {
        val identity = store.peerIdentity(host.id) ?: return@withContext null
        if (expectedIdentity != null && identity != expectedIdentity) return@withContext null
        val owner = MoonlightBrowseOwner(host, identity)
        fun current() = prefs.moonlightEnabled && prefs.moonlightHosts.any { it == host } &&
            store.peerIdentity(host.id) == identity
        if (!current()) return@withContext null
        if (store.isRecentlyOnline(host.id) && store.shouldLoadArtwork(host.id, appId, identity)) {
            browse.request("moonlight", moonlightArtworkFlightKey(host, identity, appId), priority) {
                if (current() && store.isRecentlyOnline(host.id) && store.shouldLoadArtwork(host.id, appId, identity)) {
                    try {
                        val bytes = transport.artwork(owner, appId)
                        if (current() && store.saveArtwork(host.id, appId, bytes, identity) == null)
                            store.artworkUnavailable(host.id, appId, identity)
                    } catch (cancel: CancellationException) { throw cancel }
                    catch (_: Exception) { if (current()) store.artworkUnavailable(host.id, appId, identity) }
                }
            }
        }
        if (!current()) return@withContext null
        store.artworkInfo(host.id, appId)?.takeIf { current() }
    }

    suspend fun refresh(host: MoonlightHost, priority: BrowseLoadPriority, forceCatalog: Boolean = false, renewProof: Boolean = false): MoonlightHostCatalog =
        refreshFor(host, priority, forceCatalog, renewProof, expectedIdentity = null)

    internal suspend fun refresh(owner: MoonlightBrowseOwner, priority: BrowseLoadPriority,
                                 forceCatalog: Boolean = false, renewProof: Boolean = false): MoonlightHostCatalog =
        refreshFor(owner.host, priority, forceCatalog, renewProof, expectedIdentity = owner.identity)

    private suspend fun refreshFor(host: MoonlightHost, priority: BrowseLoadPriority, forceCatalog: Boolean,
                                   renewProof: Boolean, expectedIdentity: String?): MoonlightHostCatalog {
        val identity = withContext(Dispatchers.IO) { store.peerIdentity(host.id) }
            ?: throw SecurityException("Moonlight host not paired")
        if (expectedIdentity != null && identity != expectedIdentity) throw SecurityException("Moonlight host changed")
        val owner = MoonlightBrowseOwner(host, identity)
        fun current() = prefs.moonlightEnabled && prefs.moonlightHosts.any { it == host } &&
            store.peerIdentity(host.id) == identity
        if (!transport.available || !current()) throw SecurityException("Moonlight host changed")
        if (!forceCatalog && !renewProof && store.isCatalogFresh(host.id) && store.isRecentlyOnline(host.id))
            store.catalog(host.id)?.let { if (it.peerIdentity == identity && current()) return it }
        val strictProof = renewProof && priority != BrowseLoadPriority.BACKGROUND
        // Requests with different guarantees must not share a flight. Re-evaluate freshness
        // under the host lock to reuse another caller's completed proof safely.
        val result = browse.request("moonlight", moonlightCatalogFlightKey(host, identity, forceCatalog, renewProof, strictProof), priority) {
            hostLocks[(host.id.hashCode() and Int.MAX_VALUE) % hostLocks.size].withLock {
            slots.withPermit {
                if (!current()) throw SecurityException("Moonlight host changed")
                // A request admitted while another was running can reuse that request's proof.
                // Forced catalog refresh still wins, and trust is checked under the host lock.
                val stamped = store.proofStamp(host.id)
                val preloaderHasRecentProof = priority == BrowseLoadPriority.BACKGROUND &&
                    moonlightBackgroundProofReusable(stamped, android.os.SystemClock.elapsedRealtime())
                if (!forceCatalog && store.isCatalogFresh(host.id) && store.isRecentlyOnline(host.id) &&
                    (!renewProof || preloaderHasRecentProof)) {
                    store.catalog(host.id)?.takeIf { it.peerIdentity == identity && current() }?.let { return@withPermit it }
                }
                val token = store.beginRequest(host.id, expectedIdentity = identity)
                    ?: throw SecurityException("Moonlight host changed or not paired")
                if (token.identity != identity || !current()) throw SecurityException("Moonlight host changed")
                val check = connectivity.beginEndpoint("moonlight:${host.id}", host.host, host.port)
                try {
                    // Forced refreshes and lightweight probes serialize per endpoint.
                    if (forceCatalog || !store.isCatalogFresh(host.id)) {
                        val catalog = transport.applications(owner)
                        if (!current() || !store.putCatalog(host.id, catalog, token))
                            throw SecurityException("Moonlight host changed")
                    } else {
                        val proof = transport.proof(owner)
                        if (!current() || proof.identity != identity || !store.markOnline(token, proof.runningAppId))
                            throw SecurityException("Moonlight host changed")
                    }
                    if (!current() || !store.isCurrent(token)) throw SecurityException("Moonlight host changed")
                    connectivity.online(check)
                    store.catalog(host.id) ?: throw SecurityException("Moonlight catalog unavailable")
                } catch (cancel: CancellationException) { throw cancel }
                catch (error: SecurityException) {
                    // An obsolete configuration is not evidence that the newly
                    // configured peer failed authentication.
                    if (current()) store.invalidateCatalog(host.id, token)
                    throw error
                } catch (error: Exception) {
                    if (current() && store.isCurrent(token)) {
                        store.markOffline(host.id, token)
                        connectivity.failure(check)
                    }
                    throw error
                }
            }
            }
        }
        // Each consumer validates its captured configuration even when joining
        // a shared result or resuming after an endpoint/trust change.
        if (!current() || result.peerIdentity != identity) throw SecurityException("Moonlight host changed")
        return result
    }
}

/**
 * Reuse only a proof young enough to survive the next round and probe. A proof that
 * arrived during a long queue wait is not necessarily still young at admission.
 */
internal fun moonlightBackgroundProofReusable(stamped: Long?, now: Long): Boolean {
    if (stamped == null || stamped < 0 || now < stamped) return false
    val age = now - stamped
    return age in 0 until MOONLIGHT_PROBE_TTL_MS - MOONLIGHT_PROBE_INTERVAL_MS - MOONLIGHT_PROBE_RENEW_MARGIN_MS
}

/** Covers the preloader round itself, the next probe's round trip and scheduling delay. */
internal const val MOONLIGHT_PROBE_RENEW_MARGIN_MS = 10_000L
