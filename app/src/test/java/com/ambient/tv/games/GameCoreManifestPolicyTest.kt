package com.ambient.tv.games

import org.junit.Assert.*
import org.junit.Test

class GameCoreManifestPolicyTest {
    private val hash = "a".repeat(64)
    private val build = GameCoreBuild("vecx", "arm64-v8a", "arm64-v8a--vecx_libretro_android.so.zip", hash, 1024)
    private val tag = "core-experiments-optimized--20261130-1-1"

    @Test fun validatesWholeSignedManifestBeforeSelectingAnyCore() {
        val valid = GameCoreManifest(tag = tag, profile = "optimized", cores = listOf(build))
        assertTrue(GameCoreChannel.matchesManifest(valid, tag, "optimized"))
        for (invalid in listOf(build.copy(core = "../vecx"), build.copy(abi = "mips"),
            build.copy(asset = "../" + build.asset), build.copy(sha256 = "g".repeat(64)),
            build.copy(sha256 = "a"), build.copy(size = 0), build.copy(size = -1))) {
            assertFalse(GameCoreChannel.matchesManifest(valid.copy(cores = listOf(build, invalid)), tag, "optimized"))
        }
        assertFalse(GameCoreChannel.matchesManifest(valid.copy(cores = listOf(build, build)), tag, "optimized"))
        assertTrue(GameCoreChannel.matchesManifest(valid.copy(cores = listOf(build,
            build.copy(abi = "x86", asset = "x86--vecx_libretro_android.so.zip"))), tag, "optimized"))
    }

    @Test fun publicManifestProfilesEnforceChannelTagAndAbi() {
        val tags = mapOf("baseline" to "cores-1", "optimized" to tag,
            "optimized-a57" to "core-experiments-optimized-a57--20261130-1-1")
        val abis = listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
        for ((profile, releaseTag) in tags) {
            for (abi in abis) {
                val entry = build.copy(abi = abi, asset = "$abi--vecx_libretro_android.so.zip")
                val manifest = GameCoreManifest(tag = releaseTag, profile = profile, cores = listOf(entry))
                val accepted = profile != "optimized-a57" || abi == "arm64-v8a"
                assertEquals(accepted, GameCoreChannel.matchesManifest(manifest, releaseTag, profile))
                for ((other, otherTag) in tags) {
                    if (other != profile) {
                        assertFalse(GameCoreChannel.matchesManifest(manifest.copy(tag = otherTag), otherTag, profile))
                    }
                }
            }
        }
        val a57Tag = tags.getValue("optimized-a57")
        val invalid = build.copy(core = "o2em", abi = "x86", asset = "x86--o2em_libretro_android.so.zip")
        assertFalse(GameCoreChannel.matchesManifest(GameCoreManifest(tag = a57Tag, profile = "optimized-a57",
            cores = listOf(build, invalid)), a57Tag, "optimized-a57"))
        assertFalse(GameCoreChannel.matchesManifest(GameCoreManifest(tag = "core-experiments-o3--1", profile = "o3"),
            "core-experiments-o3--1", "o3"))
    }

    @Test fun releaseUrlsAreDerivedFromConfiguredRepositoryAndCanonicalIdentity() {
        val repo = "seinist/ambient-tv"
        assertEquals("https://github.com/$repo/releases/download/$tag/${build.asset}",
            canonicalCoreReleaseUrl(repo, tag, build.asset))
        for (badTag in listOf("../a", "a/b", "a%2fb", "a?b", "A", "a".repeat(161)))
            assertTrue(runCatching { canonicalCoreReleaseUrl(repo, badTag, build.asset) }.isFailure)
        for (badAsset in listOf("../foo", "a/b", "a%2fb", ".", "..", "a?b"))
            assertTrue(runCatching { canonicalCoreReleaseUrl(repo, tag, badAsset) }.isFailure)
        for (badRepo in listOf("https://other/repo", "owner/../repo", "../repo", "owner/.."))
            assertTrue(runCatching { canonicalCoreReleaseUrl(badRepo, tag, build.asset) }.isFailure)
    }
}
