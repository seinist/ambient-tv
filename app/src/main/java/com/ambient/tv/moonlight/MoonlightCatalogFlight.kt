package com.ambient.tv.moonlight

/** An admitted browse operation cannot adopt a newly configured or re-paired peer. */
internal data class MoonlightBrowseOwner(val host: MoonlightHost, val identity: String) {
    fun matches(currentHost: MoonlightHost, currentIdentity: String?): Boolean =
        host == currentHost && identity == currentIdentity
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
