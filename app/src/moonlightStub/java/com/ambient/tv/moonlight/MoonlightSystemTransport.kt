package com.ambient.tv.moonlight

import javax.inject.Inject
import javax.inject.Singleton

/** No fake pairing or playable catalog when native Moonlight is not built. */
@Singleton
class MoonlightSystemTransport @Inject constructor() {
    val available = false
    fun newPairingPin(): String = ""
    fun locallyPaired(hostId: String): Boolean = false
    suspend fun pair(hostId: String, pin: String): MoonlightPairResult = MoonlightPairResult.Unavailable
    internal fun pairingOwner(hostId: String): MoonlightPairingOwner? = null
    internal suspend fun pair(owner: MoonlightPairingOwner, pin: String): MoonlightPairResult = pair(owner.host.id, pin)
    suspend fun applications(hostId: String): MoonlightAppCatalog =
        throw UnsupportedOperationException("Moonlight native transport is not included")
    internal suspend fun applications(owner: MoonlightBrowseOwner): MoonlightAppCatalog = applications(owner.host.id)
    suspend fun verify(hostId: String): String = throw UnsupportedOperationException("Moonlight native transport is not included")
    suspend fun proof(hostId: String): MoonlightHostProof = throw UnsupportedOperationException("Moonlight native transport is not included")
    internal suspend fun proof(owner: MoonlightBrowseOwner): MoonlightHostProof = proof(owner.host.id)
    suspend fun artwork(hostId: String, appId: Int): ByteArray =
        throw UnsupportedOperationException("Moonlight native transport not installed")
    internal suspend fun artwork(owner: MoonlightBrowseOwner, appId: Int): ByteArray = artwork(owner.host.id, appId)
    suspend fun quitRemoteApp(hostId: String, expectedAppId: Int): Boolean = false
    suspend fun resetClientIdentity() = Unit
    fun forget(hostId: String) = Unit
}
