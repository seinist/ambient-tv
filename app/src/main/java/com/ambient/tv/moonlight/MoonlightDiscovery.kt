package com.ambient.tv.moonlight

import android.content.Context
import android.net.Network
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import com.ambient.tv.util.runBestEffort
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

data class MoonlightDiscoveredHost(val name: String, val host: String, val port: Int)

/**
 * Explicit, lifecycle-bound Sunshine mDNS discovery; no cold-start multicast or background scan.
 * Older Android NSD resolvers permit only a single outstanding resolve, so findings are queued.
 */
class MoonlightDiscovery @Inject constructor(@ApplicationContext context: Context) {
    private val manager = context.getSystemService(Context.NSD_SERVICE) as NsdManager
    private data class ServiceKey(val name: String, val network: Network?)

    @Suppress("DEPRECATION")
    fun browse(): Flow<MoonlightDiscoveredHost> = callbackFlow {
        val pending = MoonlightDiscoveryQueue<ServiceKey, NsdServiceInfo>(64)

        fun key(info: NsdServiceInfo): ServiceKey? {
            if (!info.serviceType.trimEnd('.').equals("_nvstream._tcp", ignoreCase = true)) return null
            return ServiceKey(info.serviceName, if (Build.VERSION.SDK_INT >= 33) info.network else null)
        }

        fun next() {
            // Synchronous resolver failures must not recurse through the pending queue.
            while (true) {
                val ticket = pending.take() ?: return
                val resolution = runCatching {
                    manager.resolveService(ticket.value, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                            if (pending.complete(ticket)) next()
                        }
                        override fun onServiceResolved(result: NsdServiceInfo) {
                            val address = result.host?.hostAddress
                            val valid = address?.let { MoonlightHostAddress.normalize(it, result.port) }
                            if (pending.complete(ticket) {
                                if (valid != null) trySend(MoonlightDiscoveredHost(result.serviceName.take(128), valid, result.port))
                            }) next()
                        }
                    })
                }
                if (resolution.isSuccess || !pending.complete(ticket)) return
            }
        }

        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) { close() }
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                close(IOException("Moonlight discovery unavailable (" + errorCode + ")"))
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) { close() }
            override fun onServiceLost(serviceInfo: NsdServiceInfo) { key(serviceInfo)?.let(pending::lost) }
            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                val identity = key(serviceInfo) ?: return
                if (pending.offer(identity, serviceInfo)) next()
            }
        }
        try {
            manager.discoverServices("_nvstream._tcp.", NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (error: Exception) {
            close(error)
        }
        awaitClose {
            pending.close()
            runBestEffort { manager.stopServiceDiscovery(listener) }
        }
    }
}
