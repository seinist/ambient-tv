package com.ambient.tv.data.files

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class GameContentPathsTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun resolvesAndroidFilesDirAliasEvenBeforeContentExists() {
        val real = temp.newFolder("real")
        val alias = File(temp.root, "android-files")
        Files.createSymbolicLink(alias.toPath(), real.toPath())
        val result = resolveGameContentPath(alias, "games/content/doom/doom-shareware")
        assertEquals(File(real.canonicalFile, "games/content/doom/doom-shareware"), result)
        assertTrue(result.mkdirs())
        File(result, "doom1.wad").writeText("test")
        assertEquals(File(result, "doom1.wad"), resolveGameContentPath(alias, "games/content/doom/doom-shareware/doom1.wad"))
    }

    @Test fun refusesSymlinksBelowTrustedRootIncludingDanglingLinks() {
        val base = temp.newFolder("files")
        val outside = temp.newFolder("outside")
        Files.createSymbolicLink(File(base, "games").toPath(), outside.toPath())
        assertFails { resolveGameContentPath(base, "games/content/doom") }
        File(base, "games").delete()
        val games = File(base, "games").apply { mkdir() }
        val link = File(games, "content")
        Files.createSymbolicLink(link.toPath(), File(outside, "missing").toPath())
        assertFails { resolveGameContentPath(base, "games/content/doom") }
        assertFalse(File(outside, "missing").exists())
    }

    @Test fun rejectsTraversalAndNonDirectoryAncestors() {
        val base = temp.newFolder("files")
        File(base, "games").writeText("not a directory")
        for (path in listOf("../other", "/absolute", "games//content", "games/./content", "games/content", "games\\content"))
            assertFails { resolveGameContentPath(base, path) }
    }

    private fun assertFails(action: () -> Unit) {
        assertTrue(runCatching(action).isFailure)
    }
}
