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

/**
 * Offset pagination is only safe if the complete observed release list has unique tags.
 * Observe even unrelated/draft entries, since a repeated filtered entry can hide a core
 * release when the remote list changes between pages. Keep the extra identity set bounded.
 */
internal class CoreReleaseHistoryPageGuard(
    private val maxTags: Int = 3_000,
    private val maxTagChars: Long = 8L * 1024 * 1024,
) {
    init { require(maxTags >= 0 && maxTagChars >= 0) }

    private val observed = HashSet<String>()
    private var retainedChars = 0L

    fun observePage(requested: Int, tags: List<String>, checkActive: () -> Unit = {}) {
        checkActive()
        requireCoreHistoryPageSize(requested, tags.size)
        if (tags.size > maxTags - observed.size)
            throw IOException("Core release history exceeds observed tag budget")
        val pending = HashSet<String>()
        var addedChars = 0L
        for (tag in tags) {
            checkActive()
            if (tag.isBlank()) throw IOException("Missing core release history tag")
            if (tag in observed || !pending.add(tag))
                throw IOException("Duplicate release tag in paged core history")
            if (tag.length.toLong() > maxTagChars - retainedChars - addedChars)
                throw IOException("Core release history exceeds observed tag budget")
            addedChars += tag.length.toLong()
        }
        checkActive()
        observed.addAll(pending)
        retainedChars += addedChars
    }
}

/** Published releases must carry a real UTC timestamp; malformed history is not absence. */
internal fun requireCoreReleasePublished(published: String?): java.time.Instant =
    published?.let(::parseCoreIndexCreated)
        ?: throw IOException("Invalid core release publication time")

/**
 * Bind every signed build to the observed release inventory before publishing a cache entry.
 * The caller has already checked manifest identities and compacted the asset inventory.
 */
internal fun <T> indexCoreReleaseAssets(
    entries: List<T>, assets: Set<String>, asset: (T) -> String, checkActive: () -> Unit = {},
): Map<String, T> {
    checkActive()
    if ("manifest.json" !in assets || "manifest.json.sig" !in assets)
        throw GameCoreSignatureException("Missing release manifest or signature")
    if (entries.size != assets.size - 2)
        throw GameCoreSignatureException("Core release inventory does not match signed manifest")
    val indexed = HashMap<String, T>()
    for (entry in entries) {
        checkActive()
        val name = asset(entry)
        if (!name.endsWith("_libretro_android.so.zip") || name !in assets || indexed.containsKey(name))
            throw GameCoreSignatureException("Core release asset does not match signed manifest")
        indexed[name] = entry
    }
    checkActive()
    return indexed
}
