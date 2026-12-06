package com.ambient.tv.romm

internal data class RommCatalogPagePlan(val count: Int, val nextOffset: Int?)

/** Offset and safety budget count raw server records, even if some cannot be displayed. */
internal fun rommCatalogPagePlan(
    offset: Int, requested: Int, maxRecords: Int, rawCount: Int, total: Int?, unpaged: Boolean,
): RommCatalogPagePlan {
    require(offset in 0 until maxRecords && requested in 1..(maxRecords - offset) && rawCount >= 0)
    val count = minOf(rawCount, maxRecords - offset)
    val consumed = offset + count
    val knownTotal = total?.takeIf { it >= 0 }
    val more = !unpaged && count > 0 && consumed < maxRecords &&
        (knownTotal?.let { consumed < it } ?: (rawCount >= requested))
    return RommCatalogPagePlan(count, consumed.takeIf { more })
}
