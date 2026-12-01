package com.ambient.tv.games.metadata

/** Build only candidates the caller can return, in name-major/platform-minor order. */
internal fun <A, B, R> boundedGameMetadataCandidates(
    names: List<A>, platforms: List<B>, limit: Int, create: (A, B) -> R,
): List<R> = buildList {
    if (limit <= 0) return@buildList
    for (name in names) {
        for (platform in platforms) {
            add(create(name, platform))
            if (size == limit) return@buildList
        }
    }
}
