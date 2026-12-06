package com.ambient.tv.moonlight

/** Session-owned compatibility scratch. Never used on the direct picture path. */
internal fun moonlightPictureScratchCapacity(current: Int, required: Int, limit: Int): Int {
    require(limit > 0 && current in 0..limit && required in 1..limit)
    if (required <= current) return current
    // First allocation is exact. Later growth trades a bounded amount of spare
    // capacity for fewer allocations as encoded picture sizes fluctuate.
    return maxOf(required.toLong(), current + current / 2L)
        .coerceAtMost(limit.toLong()).toInt()
}
