package com.ambient.tv.games

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class GameArchivePathsTest {
    @Test fun rejectsCaseAndFileDirectoryCollisionsAtEveryDepth() {
        val base = Files.createTempDirectory("archive-paths").toFile()
        try {
            for (i in 0..127) {
                val root = File(base, "case$i")
                val paths = GameArchivePaths(root)
                paths.file("Game/Tracks/track$i.bin").writeText("1")
                assertTrue(paths.file("Game/Tracks/other$i.bin").parentFile!!.isDirectory)
                for (name in listOf("game/Tracks/x.bin", "Game/tracks/x.bin", "Game/Tracks/TRACK$i.BIN",
                    "Game/Tracks/track$i.bin/child", "Game/Tracks", "Game/Tracks/track$i.bin")) {
                    assertThrows(GameArchiveException::class.java) { paths.file(name) }
                }
                assertEquals("1", File(root, "Game/Tracks/track$i.bin").readText())
            }
        } finally { base.deleteRecursively() }
    }

    @Test fun rejectsSymlinksAndExistingTargetsWithoutModifyingThem() {
        val base = Files.createTempDirectory("archive-path-links").toFile()
        try {
            val root = File(base, "content").apply { mkdir() }
            val outside = File(base, "outside").apply { mkdir() }
            val sentinel = File(outside, "rom.gba").apply { writeText("original") }
            Files.createSymbolicLink(File(root, "dir").toPath(), outside.toPath())
            Files.createSymbolicLink(File(root, "rom.gba").toPath(), sentinel.toPath())
            Files.createSymbolicLink(File(root, "dangling").toPath(), File(outside, "none").toPath())
            for (name in listOf("dir/rom.gba", "rom.gba", "dangling", "../outside/rom.gba",
                "/absolute", "C:/x", ".hidden", "a//b", "a/./b", "x\u0000.bin",
                List(65) { "x" }.joinToString("/"), "x".repeat(4097))) {
                assertThrows(GameArchiveException::class.java) { GameArchivePaths(root).file(name) }
            }
            assertEquals("original", sentinel.readText())
            val existing = File(root, "existing.bin").apply { writeText("keep") }
            assertThrows(GameArchiveException::class.java) { GameArchivePaths(root).file(existing.name) }
            assertEquals("keep", existing.readText())
            val alias = File(base, "root-link")
            Files.createSymbolicLink(alias.toPath(), root.toPath())
            assertThrows(GameArchiveException::class.java) { GameArchivePaths(alias).file("new.bin") }
            val parentAlias = File(base, "parent-link")
            Files.createSymbolicLink(parentAlias.toPath(), outside.toPath())
            assertTrue(GameArchivePaths(File(parentAlias, "cache")).file("game.bin").parentFile!!.isDirectory)
            assertTrue(GameArchivePaths(File(base, "normal")).file("A\\B\\game.bin").path.endsWith("A/B/game.bin"))
            parentAlias.delete()
            alias.delete()
            File(root, "dir").delete()
        } finally { base.deleteRecursively() }
    }
}
