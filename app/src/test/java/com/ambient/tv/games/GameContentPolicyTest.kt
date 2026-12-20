package com.ambient.tv.games

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class GameContentPolicyTest {
    private val hash = "a".repeat(64)
    private fun pack(id: String = "dos-test", name: String = "doom1.wad") = GameContentPackage(
        id, "Test package", "doom", listOf("prboom"), "playable",
        "https://buildbot.libretro.com/assets/cores/DOOM/example.zip",
        hash, 10, "Test license", "https://example.org/license", "zip",
        listOf(GameContentMember(name, name, 5, hash)), name,
    )
    private fun rejected(vararg entries: GameContentPackage) {
        assertTrue(runCatching { GameContentPolicy.validate(GameContentManifest(1, entries.toList())) }.isFailure)
    }

    @Test fun bundledCatalogueUsesRealSystemsAndVerifiedLayout() {
        val file = listOf(File("src/main/assets/libretro-content.json"), File("app/src/main/assets/libretro-content.json")).first { it.isFile }
        val manifest = GameContentPolicy.decode(file.readBytes())
        assertTrue(manifest.packages.size >= 100)
        assertTrue(manifest.packages.map { it.system }.distinct().size >= 20)
        assertEquals(listOf("prboom-data", "doom-shareware"), GameContentPolicy.ordered(manifest, "doom-shareware").map { it.id })
        assertEquals("DATA/LEVEL2.PSX", manifest.packages.single { it.id == "tomb-raider-demo" }.launch)
        assertNull(manifest.packages.single { it.id == "cannonball-data" }.launch)
    }

    @Test fun rejectsUnsafeSourceAndCrossSystemCore() {
        val p = pack()
        for (url in listOf("http://buildbot.libretro.com/assets/cores/a.zip",
            "https://buildbot.libretro.com.evil.example/assets/cores/a.zip",
            "https://evil@buildbot.libretro.com/assets/cores/a.zip",
            "https://buildbot.libretro.com/assets/cores/%2e%2e/a.zip",
            "https://buildbot.libretro.com/assets/cores/a.zip?x=y",
            "https://buildbot.libretro.com/other/a.zip")) rejected(p.copy(url = url))
        rejected(p.copy(cores = listOf("ppsspp")))
        rejected(p.copy(launch = "missing.wad"))
    }

    @Test fun rejectsTraversalAndCollidingPaths() {
        val p = pack()
        rejected(p.copy(files = p.files + GameContentMember("../evil", "../evil", 1, hash)))
        rejected(p.copy(files = p.files + GameContentMember("other", "DOOM1.WAD", 1, hash)))
        rejected(p.copy(files = p.files + GameContentMember("script.sh", "script.sh", 1, hash)))
        rejected(p.copy(files = p.files + GameContentMember("big", "big", GameContentPolicy.MAX_EXPANDED, hash)))
    }

    @Test fun dependenciesMustExistAndBeAcyclic() {
        val a = pack("a"); val b = pack("b")
        rejected(a.copy(dependencies = listOf("b")))
        rejected(a.copy(dependencies = listOf("b")), b.copy(dependencies = listOf("a")))
        val manifest = GameContentManifest(1, listOf(a.copy(dependencies = listOf("b")), b))
        GameContentPolicy.validate(manifest)
        assertEquals(listOf("b", "a"), GameContentPolicy.ordered(manifest, "a").map { it.id })
    }
}
