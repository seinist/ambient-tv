package com.ambient.tv.moonlight

import com.ambient.tv.data.browse.BrowseLoadPriority
import com.ambient.tv.data.browse.BrowseWorkBudget
import com.ambient.tv.data.browse.OptionalBrowseRevoked
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.games.metadata.SharedGameArtworkPriority
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import java.util.concurrent.atomic.AtomicBoolean

internal const val MOONLIGHT_PROBE_INTERVAL_MS = 45_000L

/** Only configured, pinned peers are prefetched. No wake or untrusted discovery. */
@Singleton
class MoonlightBrowsePreloader @Inject constructor(
    private val prefs: AppPreferences,
    private val store: MoonlightLibraryStore,
    private val repository: MoonlightCatalogRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val started = AtomicBoolean()

    fun start() {
        if (!started.compareAndSet(false, true)) return
        // Both workers share the exact configured/paired snapshot. Register before reading
        // configuration and retire both sets of optional jobs when it changes.
        val configuredHosts = combine(prefs.moonlightConfigurationChanges(), store.trustRevisions) { _, _ ->
            if (prefs.moonlightEnabled) prefs.moonlightHosts.mapNotNull { host ->
                store.peerIdentity(host.id)?.let { MoonlightBrowseOwner(host, it) }
            } else emptyList()
        }.distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, emptyList())
        scope.launch {
            configuredHosts.collectLatest { hosts ->
                if (hosts.isEmpty()) return@collectLatest
                // Keep paired hosts fresh without discovery, WOL or VPN side effects.
                while (true) {
                    coroutineScope {
                        hosts.forEach { owner ->
                            launch {
                                try {
                                    BrowseWorkBudget.awaitIdleOr()
                                    BrowseWorkBudget.runWhileIdle {
                                        repository.refresh(owner, BrowseLoadPriority.BACKGROUND, renewProof = true)
                                    }
                                }
                                catch (_: OptionalBrowseRevoked) { /* Retry at the ordinary refresh cadence. */ }
                                catch (cancel: CancellationException) { throw cancel }
                                catch (_: Exception) { /* Keep any identity-bound local cache. */ }
                            }
                        }
                    }
                    kotlinx.coroutines.delay(MOONLIGHT_PROBE_INTERVAL_MS)
                }
            }
        }
        scope.launch {
            combine(SharedGameArtworkPriority.demands, store.availabilityRevisions, configuredHosts) { demands, revision, hosts ->
                Triple(demands, revision, hosts)
            }.collectLatest { (demands, _, hosts) ->
                    if (hosts.isEmpty()) return@collectLatest
                    coroutineScope {
                        demands.forEachIndexed { index, demand ->
                            val key = when {
                                demand.fileId.startsWith("moonlight:") -> demand.fileId.removePrefix("moonlight:")
                                demand.fileId.startsWith("search:moonlight:") -> demand.fileId.removePrefix("search:moonlight:")
                                else -> return@forEachIndexed
                            }
                            val owner = hosts.firstOrNull { it.host.id == key.substringBefore(':') } ?: return@forEachIndexed
                            val appId = key.substringAfter(':').toIntOrNull()?.takeIf { it > 0 } ?: return@forEachIndexed
                            launch {
                                try {
                                    if (index == 0) repository.artwork(owner, appId, BrowseLoadPriority.VISIBLE)
                                    else BrowseWorkBudget.awaitIdleThenRun {
                                        repository.artwork(owner, appId, BrowseLoadPriority.BACKGROUND)
                                    }
                                }
                                catch (cancel: CancellationException) { throw cancel }
                                catch (_: Exception) { /* Missing cover is normal. */ }
                            }
                        }
                    }
                }
        }
    }
}
