package com.ambient.tv.data.local

import kotlinx.serialization.Serializable

/**
 * A named SVP setup: the preset base ([mode]) and every SVP value, including the device ones
 * (transport/copy-back, Vulkan/CPU, threads, processing scale, seamless start, HDR two-pass).
 * Image options link to it through [SvpOptions.profileId]; updating a profile rewrites every
 * linked place, so a series or resolution profile follows it.
 */
@Serializable
data class SvpProfile(
    val id: String,
    val name: String,
    val mode: String = "balanced",
    val svp: SvpOptions = SvpOptions(),
) {
    fun normalized() = copy(
        name = name.trim().take(MAX_NAME).ifEmpty { "SVP" },
        mode = normalizeSvpMode(mode).takeIf { it != "off" } ?: "balanced",
        svp = svp.normalized().copy(profileId = null),
    )

    companion object {
        const val MAX_PROFILES = 12
        const val MAX_NAME = 32

        /** Starting points, editable and deletable like any own profile. */
        val templates = listOf(
            SvpProfile("template-anime", "Anime", "balanced", SvpOptions(artifacts = 3, scene = 1)),
            SvpProfile("template-sport", "Sport/50 Hz", "light", SvpOptions(rateDivisor = 2, filmOnly = false)),
        )
    }
}

/** Selected profile values for a player, keeping the link ([SvpOptions.profileId]). */
internal fun SvpProfile.applied(): Pair<String, SvpOptions> = normalized().let { it.mode to it.svp.copy(profileId = id) }

/** True while a linked player's values still equal its profile. */
internal fun svpProfileMatches(mode: String, options: SvpOptions, profile: SvpProfile): Boolean {
    val p = profile.normalized()
    return mode == p.mode && options.normalized().copy(profileId = null) == p.svp
}

/**
 * Values of a stored place after its linked profile changed: the profile's values, or (deleted
 * profile) the default (lightest) preset with default values. Unlinked places stay untouched.
 */
internal fun svpRelinked(
    mode: String, options: SvpOptions, profiles: List<SvpProfile>, id: String, defaults: SvpOptions = SvpOptions(),
): Pair<String, SvpOptions>? {
    if (options.profileId != id) return null
    return profiles.firstOrNull { it.id == id }?.applied() ?: (VideoImageCatalog.svpDefaultMode to defaults)
}

internal fun MpvImageOptions.relinkedSvp(profiles: List<SvpProfile>, id: String): MpvImageOptions =
    svpRelinked(svpMode, svp, profiles, id, SvpOptions.MPV_DEFAULT)?.let { (mode, options) -> copy(svpMode = mode, svp = options) } ?: this

internal fun VlcImageOptions.relinkedSvp(profiles: List<SvpProfile>, id: String): VlcImageOptions =
    svpRelinked(svpMode, svp, profiles, id)?.let { (mode, options) -> copy(svpMode = mode, svp = options) } ?: this

/** Unique name: "Ausgewogen", "Ausgewogen 2", ... */
internal fun uniqueSvpProfileName(base: String, profiles: List<SvpProfile>, except: String? = null): String {
    val taken = profiles.filter { it.id != except }.map { it.name.lowercase() }.toSet()
    val clean = base.trim().take(SvpProfile.MAX_NAME - 3).ifEmpty { "SVP" }
    if (clean.lowercase() !in taken) return clean
    return (2..99).map { "$clean $it" }.first { it.lowercase() !in taken }
}
