package com.ambient.tv.games

import java.io.IOException

/** Keep only core lookup metadata; never retain an unbounded release history on a TV. */
internal class CoreReleaseHistoryBudget(
    private val maxAssets: Int = 120_000,
    private val maxRetainedChars: Long = 8L * 1024 * 1024,
) {
    init {
        require(maxAssets >= 0 && maxRetainedChars >= 0)
    }

    private val tags = HashSet<String>()
    private var assetCount = 0
    private var retainedChars = 0L

    fun compactAssets(
        tag: String, names: Sequence<String>, published: String? = null,
        checkActive: () -> Unit = {},
    ): Set<String> {
        checkActive()
        if (!validCoreReleaseTag(tag)) throw GameCoreSignatureException("Invalid core release tag")
        if (tag in tags) throw IOException("Duplicate core release tag in paged history")
        // Commit accounting only after the entire release has been validated.
        var addedChars = 0L
        fun reserveChars(chars: Long) {
            if (chars > maxRetainedChars - retainedChars - addedChars)
                throw IOException("Core release history exceeds retained metadata budget")
            addedChars += chars
        }
        reserveChars(tag.length.toLong() + (published?.length?.toLong() ?: 0L))
        val kept = LinkedHashSet<String>()
        for (name in names) {
            checkActive()
            if (name != "manifest.json" && name != "manifest.json.sig" &&
                !name.endsWith("_libretro_android.so.zip")) continue
            if (name in kept) throw GameCoreSignatureException("Duplicate core release asset")
            if (kept.size >= maxAssets - assetCount)
                throw IOException("Core release history exceeds retained metadata budget")
            reserveChars(name.length.toLong())
            kept.add(name)
        }
        checkActive()
        tags.add(tag)
        assetCount += kept.size
        retainedChars += addedChars
        return kept
    }
}

/** A server must not return more releases than requested by the offset-based page contract. */
internal fun requireCoreHistoryPageSize(requested: Int, received: Int) {
    require(requested > 0)
    if (received !in 0..requested) throw IOException("Invalid core release history page size")
}
