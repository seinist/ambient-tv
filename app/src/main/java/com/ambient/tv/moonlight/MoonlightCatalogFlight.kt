package com.ambient.tv.moonlight

/** An admitted browse operation cannot adopt a newly configured or re-paired peer. */
internal data class MoonlightBrowseOwner(val host: MoonlightHost, val identity: String) {
    fun matches(currentHost: MoonlightHost, currentIdentity: String?): Boolean =
        host == currentHost && identity == currentIdentity
}

/** Settings callbacks carry the rendered profile, not a mutable host ID. */
internal fun <T> withConfiguredMoonlightHost(
    lock: Any,
    host: MoonlightHost,
    configured: () -> List<MoonlightHost>,
    enabled: () -> Boolean,
    action: () -> T,
): T? = synchronized(lock) {
    if (!enabled() || configured().none { it == host }) null else action()
}

/** The PIN belongs to the exact selected profile and its device-local trust epoch. */
internal data class MoonlightPairingOwner(val host: MoonlightHost, val epoch: Long) {
    fun matches(currentHost: MoonlightHost?, currentEpoch: Long): Boolean =
        host == currentHost && epoch == currentEpoch
}

/** Use the same host mutation lock for both admission and final trust commit.
 * Never call with a suspending block: networking happens outside this lock. */
internal fun <T> withMoonlightPairingOwner(
    lock: Any,
    owner: MoonlightPairingOwner,
    currentHost: () -> MoonlightHost?,
    currentEpoch: () -> Long,
    block: () -> T,
): T = synchronized(lock) {
    if (!owner.matches(currentHost(), currentEpoch()))
        throw SecurityException("Moonlight pairing owner changed")
    block()
}

/** Single-flight identity must cover the same captured configuration as the caller's validity guard. */
private fun moonlightHostFlightKey(host: MoonlightHost, identity: String): String = buildString {
    // Length-prefixed fields avoid delimiter collisions (IPv6, display name).
    for (field in listOf(host.id, host.host, host.port.toString(), host.name, host.macAddress, identity)) {
        append(field.length).append(':').append(field)
    }
}

internal fun moonlightCatalogFlightKey(
    host: MoonlightHost, identity: String, force: Boolean, renew: Boolean = false, strict: Boolean = false,
): String {
    val guarantee = when {
        force -> "catalog"
        strict -> "strict-proof"
        renew -> "renew-proof"
        else -> "ordinary"
    }
    return "catalog:$guarantee:" + moonlightHostFlightKey(host, identity)
}

internal fun moonlightArtworkFlightKey(host: MoonlightHost, identity: String, appId: Int): String =
    "art:$appId:" + moonlightHostFlightKey(host, identity)
