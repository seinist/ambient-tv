package com.ambient.tv.games

private val coreIdPattern = Regex("[a-z0-9_]{1,128}")
private val coreTagPattern = Regex("[a-z0-9-]{1,160}")
private val coreRepoPattern = Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")
private val coreDigestPattern = Regex("[0-9a-fA-F]{64}")
private val coreAbis = setOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")

internal fun validCoreReleaseTag(tag: String): Boolean = coreTagPattern.matches(tag)

internal fun validCoreManifestEntries(entries: List<GameCoreBuild>, profile: String = "baseline"): Boolean {
    if (profile !in setOf("baseline", "optimized", "optimized-a57")) return false
    val allowedAbis = if (profile == "optimized-a57") setOf("arm64-v8a") else coreAbis
    val identities = HashSet<Pair<String, String>>()
    return entries.all { entry ->
        coreIdPattern.matches(entry.core) && entry.abi in allowedAbis &&
            entry.asset == "${entry.abi}--${entry.core}_libretro_android.so.zip" &&
            coreDigestPattern.matches(entry.sha256) && entry.size > 0 &&
            identities.add(entry.core to entry.abi)
    }
}

/** Never follow a download URL supplied by unsigned release-list metadata. */
internal fun canonicalCoreReleaseUrl(repo: String, tag: String, asset: String): String {
    require(coreRepoPattern.matches(repo) && repo.split('/').none { it == "." || it == ".." })
    require(validCoreReleaseTag(tag))
    require(asset.matches(Regex("[A-Za-z0-9_.-]{1,256}")) && asset != "." && asset != "..")
    return "https://github.com/$repo/releases/download/$tag/$asset"
}
