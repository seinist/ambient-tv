package com.ambient.tv.games.metadata

import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LibretroArtworkPackTest {
    @get:Rule val temporary = TemporaryFolder()
    private val repository = "Nintendo_-_Nintendo_DS"
    private val primary = "https://thumbnails.libretro.com/Nintendo%20-%20Nintendo%20DS/Named_Boxarts/Game%20(Europe).png".toHttpUrl()
    private val content = byteArrayOf(1, 2, 3, 4)

    private fun archive(vararg entries: Pair<String, ByteArray>): File = temporary.newFile().also { file ->
        ZipOutputStream(file.outputStream()).use { zip ->
            entries.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
    }

    @Test fun exactNamespaceAndImageKindOnlyAndArchiveDeletedOnClose() = runBlocking {
        val file = archive(
            "$repository-master/Named_Boxarts/Game (Europe).png" to content,
            "$repository-master/Named_Snaps/Game (Europe).png" to byteArrayOf(7),
            "other-master/Named_Boxarts/Game (Europe).png" to byteArrayOf(8),
            "$repository-master/README.md" to byteArrayOf(9))
        val target = temporary.newFile()
        LibretroArtworkPack.open(repository, file).use { pack ->
            assertTrue(pack.copyArtwork(primary, target))
            assertArrayEquals(content, target.readBytes())
            assertFalse(pack.copyArtwork(primary.newBuilder().setPathSegment(0, "Nintendo - Nintendo DSi").build(), target))
            assertFalse(pack.copyArtwork(primary.newBuilder().setPathSegment(2, "Unlisted.png").build(), target))
            assertTrue(pack.copyArtwork(primary.newBuilder().setPathSegment(1, "Named_Snaps").build(), target))
            assertArrayEquals(byteArrayOf(7), target.readBytes())
        }
        assertFalse(file.exists())
    }

    @Test fun invalidPathsAndOversizedEntriesAreNotExtractedOrIndexed() = runBlocking {
        val file = archive(
            "$repository-master/Named_Boxarts/Game (Europe).png" to content,
            "$repository-master/Named_Boxarts/../Escape.png" to byteArrayOf(1),
            "$repository-master/Named_Boxarts/TooBig.png" to ByteArray(GameMetadataProviders.MAX_IMAGE_BYTES.toInt() + 1))
        val destination = temporary.newFile()
        LibretroArtworkPack.open(repository, file).use { pack ->
            assertFalse(pack.copyArtwork(primary.newBuilder().setPathSegment(2, "TooBig.png").build(), destination))
            assertTrue(pack.copyArtwork(primary, destination))
            assertArrayEquals(content, destination.readBytes())
        }
        assertFalse(File(temporary.root, "Escape.png").exists())
    }

    @Test fun aliasEntriesYieldTheImageTheyLinkTo() = runBlocking {
        val image = ByteArray(2000) { it.toByte() }
        val dir = "$repository-master/Named_Boxarts"
        val file = archive("$dir/Original.png" to image, "$dir/Game (Europe).png" to "Second.png".toByteArray(),
            "$dir/Second.png" to "Original.png".toByteArray(), "$dir/Loop.png" to "Pool.png".toByteArray(),
            "$dir/Pool.png" to "Loop.png".toByteArray(), "$dir/Lost.png" to "Missing.png".toByteArray())
        val target = temporary.newFile()
        LibretroArtworkPack.open(repository, file).use { pack ->
            assertTrue(pack.copyArtwork(primary, target))
            assertArrayEquals(image, target.readBytes())
            for (name in listOf("Loop.png", "Lost.png"))
                assertFalse(name, pack.copyArtwork(primary.newBuilder().setPathSegment(2, name).build(), target))
        }
    }

    @Test fun unsupportedOrCorruptArchiveIsRejected() {
        val empty = archive("$repository-master/README.md" to content)
        assertTrue(runCatching { LibretroArtworkPack.open(repository, empty) }.exceptionOrNull() is IOException)
        val invalid = temporary.newFile().apply { writeText("not a ZIP") }
        assertTrue(runCatching { LibretroArtworkPack.open(repository, invalid) }.exceptionOrNull() is IOException)
    }

    @Test fun archiveEndpointIsStrictlyAllowlistedAndBudgetReservesFreeDisk() {
        val url = libretroPackUrl(repository)!!
        assertTrue(allowedGameProviderHost(LIBRETRO_PACK_PROVIDER, url))
        assertFalse(allowedGameProviderHost(LIBRETRO_PACK_PROVIDER, url.newBuilder().host("example.org").build()))
        assertFalse(allowedGameProviderHost(LIBRETRO_PACK_PROVIDER, url.newBuilder().addQueryParameter("token", "value").build()))
        assertNull(libretroPackUrl("unknown-repository"))
        val mib = 1024L * 1024
        assertEquals(0L, libretroPackBudget(256L * mib))
        assertEquals(256L * mib, libretroPackBudget(1024L * mib))
        assertEquals(2048L * mib, libretroPackBudget(8192L * mib))
    }
}
