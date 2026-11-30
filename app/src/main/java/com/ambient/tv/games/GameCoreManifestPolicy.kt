package com.ambient.tv.games

private val coreIdPattern = Regex("[a-z0-9_]{1,128}")
private val coreTagPattern = Regex("[a-z0-9-]{1,160}")
private val coreRepoPattern = Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")
private val coreDigestPattern = Regex("[0-9a-fA-F]{64}")
private val coreAbis = setOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")

internal fun validCoreReleaseTag(tag: String): Boolean = coreTagPattern.matches(tag)

/** The same compressed archive limit is enforced by manifest validation and installation. */
internal const val MAX_SIGNED_CORE_ARCHIVE_BYTES = 128L * 1024 * 1024

internal fun coreManifestAssetName(core: String, abi: String): String =
    "$abi--${core}_libretro_android.so.zip"

/** Validate every signed entry before publishing any lookup result. Never overwrite a duplicate. */
internal fun validatedCoreManifestIndex(
    entries: List<GameCoreBuild>, profile: String = "baseline", checkActive: () -> Unit = {},
): Map<String, GameCoreBuild>? {
    checkActive()
    if (profile !in setOf("baseline", "optimized", "optimized-a57")) return null
    val allowedAbis = if (profile == "optimized-a57") setOf("arm64-v8a") else coreAbis
    val indexed = HashMap<String, GameCoreBuild>()
    for (entry in entries) {
        checkActive()
        if (!coreIdPattern.matches(entry.core) || entry.abi !in allowedAbis ||
            entry.asset != coreManifestAssetName(entry.core, entry.abi) ||
            !coreDigestPattern.matches(entry.sha256) || entry.size !in 1..MAX_SIGNED_CORE_ARCHIVE_BYTES ||
            indexed.containsKey(entry.asset)) return null
        indexed[entry.asset] = entry
    }
    checkActive()
    return indexed
}

internal fun validCoreManifestEntries(entries: List<GameCoreBuild>, profile: String = "baseline"): Boolean =
    validatedCoreManifestIndex(entries, profile) != null

/** Never follow a download URL supplied by unsigned release-list metadata. */
internal fun canonicalCoreReleaseUrl(repo: String, tag: String, asset: String): String {
    require(coreRepoPattern.matches(repo) && repo.split('/').none { it == "." || it == ".." })
    require(validCoreReleaseTag(tag))
    require(asset.matches(Regex("[A-Za-z0-9_.-]{1,256}")) && asset != "." && asset != "..")
    return "https://github.com/$repo/releases/download/$tag/$asset"
}
