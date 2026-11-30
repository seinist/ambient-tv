package com.ambient.tv.games

import java.io.IOException

/** Keep only core lookup metadata; never retain an unbounded release history on a TV. */
internal class CoreReleaseHistoryBudget(
    private val maxAssets: Int = 120_000,
    private val maxRetainedChars: Long = 8L * 1024 * 1024,
) {
    private val tags = HashSet<String>()
    private var assetCount = 0
    private var retainedChars = 0L

    private fun reserveChars(chars: Long) {
        if (chars > maxRetainedChars - retainedChars)
            throw IOException("Core release history exceeds retained metadata budget")
        retainedChars += chars
    }

    fun compactAssets(tag: String, names: Sequence<String>, published: String? = null): Set<String> {
        if (!validCoreReleaseTag(tag)) throw GameCoreSignatureException("Invalid core release tag")
        if (tag in tags) throw IOException("Duplicate core release tag in paged history")
        reserveChars(tag.length.toLong() + (published?.length?.toLong() ?: 0L))
        tags.add(tag)
        val kept = LinkedHashSet<String>()
        for (name in names) {
            if (name != "manifest.json" && name != "manifest.json.sig" &&
                !name.endsWith("_libretro_android.so.zip")) continue
            if (!kept.add(name)) throw GameCoreSignatureException("Duplicate core release asset")
            if (assetCount >= maxAssets)
                throw IOException("Core release history exceeds retained metadata budget")
            reserveChars(name.length.toLong())
            assetCount++
        }
        return kept
    }
}
