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
