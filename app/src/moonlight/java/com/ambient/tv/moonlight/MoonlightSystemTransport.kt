package com.ambient.tv.moonlight

import javax.inject.Inject
import javax.inject.Singleton

/** Real GameStream control plane, linked only when MOONLIGHT_NATIVE=1. */
@Singleton
class MoonlightSystemTransport @Inject constructor(
    private val backend: MoonlightNativeTransport,
    private val trust: MoonlightHostTrust,
) {
    val available: Boolean get() = MoonlightFeature.nativeAvailable
    private fun requireAvailable() { check(available) { "Moonlight module unavailable" } }
    fun newPairingPin(): String { requireAvailable(); return backend.pairingPin() }
    fun locallyPaired(hostId: String): Boolean = trust.isPaired(hostId)
    suspend fun pair(hostId: String, pin: String): MoonlightPairResult =
        if (available) backend.pair(hostId, pin) else MoonlightPairResult.Unavailable
    internal fun pairingOwner(hostId: String): MoonlightPairingOwner? =
        if (available) backend.pairingOwner(hostId) else null
    internal suspend fun pair(owner: MoonlightPairingOwner, pin: String): MoonlightPairResult =
        if (available) backend.pair(owner, pin) else MoonlightPairResult.Unavailable
    suspend fun applications(hostId: String): MoonlightAppCatalog {
        requireAvailable(); return backend.loadApplications(hostId)
    }
    internal suspend fun applications(owner: MoonlightBrowseOwner): MoonlightAppCatalog {
        requireAvailable(); return backend.loadApplications(backend.verifiedHost(owner))
    }
    suspend fun verify(hostId: String): String {
        requireAvailable(); return backend.verifiedHost(hostId).identity
    }
    suspend fun proof(hostId: String): MoonlightHostProof {
        requireAvailable()
        val host = backend.verifiedHost(hostId)
        return MoonlightHostProof(host.identity, host.runningAppId)
    }
    internal suspend fun proof(owner: MoonlightBrowseOwner): MoonlightHostProof {
        requireAvailable()
        val host = backend.verifiedHost(owner)
        return MoonlightHostProof(host.identity, host.runningAppId)
    }
    suspend fun artwork(hostId: String, appId: Int): ByteArray {
        requireAvailable(); return backend.loadArtwork(hostId, appId)
    }
    internal suspend fun artwork(owner: MoonlightBrowseOwner, appId: Int): ByteArray {
        requireAvailable(); return backend.loadArtwork(owner, appId)
    }
    suspend fun quitRemoteApp(hostId: String, expectedAppId: Int): Boolean =
        available && backend.quitRemoteApp(hostId, expectedAppId)
    suspend fun resetClientIdentity() = backend.resetClientIdentity()
    fun forget(hostId: String) = backend.forgetHost(hostId)
}
