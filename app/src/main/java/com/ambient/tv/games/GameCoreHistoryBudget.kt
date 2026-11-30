package com.ambient.tv.games

import java.io.IOException

/** Keep only core lookup metadata; never retain an unbounded release history on a TV. */
internal class CoreReleaseHistoryBudget(
    private val maxAssets: Int = 120_000,
    private val maxNameChars: Long = 8L * 1024 * 1024,
) {
    private val tags = HashSet<String>()
    private var assetCount = 0
    private var nameChars = 0L

    fun compactAssets(tag: String, names: Sequence<String>): Set<String> {
        if (!validCoreReleaseTag(tag)) throw GameCoreSignatureException("Invalid core release tag")
        if (!tags.add(tag)) throw IOException("Duplicate core release tag in paged history")
        val kept = LinkedHashSet<String>()
        for (name in names) {
            if (name != "manifest.json" && name != "manifest.json.sig" &&
                !name.endsWith("_libretro_android.so.zip")) continue
            if (!kept.add(name)) throw GameCoreSignatureException("Duplicate core release asset")
            if (assetCount >= maxAssets || name.length.toLong() > maxNameChars - nameChars)
                throw IOException("Core release history exceeds retained metadata budget")
            assetCount++
            nameChars += name.length
        }
        return kept
    }
}
