package com.ambient.tv.games.library

/**
 * Necessary (never sufficient) ASCII trigram signature of the exact persisted search keys.
 * Hash collisions and cross-field hits are permitted; SQL instr remains the authority.
 * Two signed longs keep candidate scanning and disk overhead bounded per game.
 */
internal data class GameSearchMask(val low: Long, val high: Long) {
    val empty: Boolean get() = low == 0L && high == 0L
    // Single-trigram queries frequently generate broad collision sets. Avoid even probing them.
    val worthProbing: Boolean get() = java.lang.Long.bitCount(low) + java.lang.Long.bitCount(high) >= 2

    fun contains(other: GameSearchMask): Boolean =
        (low and other.low) == other.low && (high and other.high) == other.high

    // String bindings are cast on both sides: Android rawQuery binds TEXT, not INTEGER.
    fun arguments(): Array<String> = arrayOf(low.toString(), low.toString(), high.toString(), high.toString())

    companion object {
        const val INDEX = "game_query_search_masks"
        const val CANDIDATES = "SELECT rowid FROM game_query INDEXED BY game_query_search_masks " +
            "WHERE search_mask_low IS NULL OR search_mask_high IS NULL OR " +
            "((search_mask_low & CAST(? AS INTEGER)) = CAST(? AS INTEGER) AND " +
            "(search_mask_high & CAST(? AS INTEGER)) = CAST(? AS INTEGER))"
        private const val MAX_KEY_LENGTH = 16_384
        private val ALL = GameSearchMask(-1L, -1L)

        /** Malformed/oversized keys deliberately cannot exclude a row. */
        private fun safeKey(value: String): Boolean {
            if (value.length > MAX_KEY_LENGTH) return false
            var i = 0
            while (i < value.length) {
                val c = value[i++]
                if (c == '\u0000' || c == '\uFFFD') return false
                if (Character.isHighSurrogate(c)) {
                    if (i >= value.length || !Character.isLowSurrogate(value[i++])) return false
                } else if (Character.isLowSurrogate(c)) return false
            }
            return true
        }

        fun fromKeys(vararg keys: String): GameSearchMask {
            var low = 0L
            var high = 0L
            for (key in keys) {
                if (!safeKey(key)) return ALL
                for (i in 0 until key.length - 2) {
                    val a = key[i].code
                    val b = key[i + 1].code
                    val c = key[i + 2].code
                    if ((a or b or c) > 127) continue
                    val hash = ((a * 73_856_093) xor (b * 19_349_663) xor (c * 83_492_791)) and 127
                    if (hash < 64) low = low or (1L shl hash)
                    else high = high or (1L shl (hash - 64))
                }
            }
            return GameSearchMask(low, high)
        }

        /** Short, non-ASCII-only and malformed queries use the exact legacy path. */
        fun forSearch(normalized: String): GameSearchMask? =
            if (!safeKey(normalized)) null else fromKeys(normalized).takeUnless { it.empty }
    }
}

/** Limit both temporary candidate storage and the risk of a broad-query regression. */
internal fun gameSearchCandidateLimit(total: Long): Int =
    if (total < 2_048) 0 else minOf(total / 3, 8_192).toInt()
