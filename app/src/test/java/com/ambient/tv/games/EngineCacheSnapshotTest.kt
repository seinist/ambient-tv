package com.ambient.tv.games

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

class EngineCacheSnapshotTest {
    @Test fun legacyCachesMigrateAndAllSourceAssetsRemainRequired() {
        val base = Files.createTempDirectory("engine-cache").toFile()
        try {
            val root = File(base, "content").apply { mkdir() }
            val marker = File(base, ".engine.complete")
            val assets = (0..63).map { EngineCacheAsset("id1/dir${it / 8}/asset$it.pak", it.toLong(), it * 10L) }
            for (asset in assets) File(root, asset.path).apply {
                parentFile!!.mkdirs()
                writeBytes(ByteArray(asset.size.toInt()))
            }
            for (count in 1..64) {
                val subset = assets.take(count)
                val snapshot = EngineCacheSnapshot(subset)
                assertEquals(snapshot.stamp, EngineCacheSnapshot(subset.reversed()).stamp)
                marker.writeText(snapshot.legacyStamp)
                assertTrue(snapshot.matches(marker, root))
                assertTrue(marker.readText().startsWith(snapshot.stamp + "\n"))
                assertTrue(snapshot.matches(marker, root))
                assertFalse(EngineCacheSnapshot(subset.map { it.copy(modified = it.modified + 1) }).matches(marker, root))
                val target = File(root, subset.last().path)
                target.appendBytes(byteArrayOf(1))
                assertFalse(snapshot.matches(marker, root))
                target.writeBytes(ByteArray(subset.last().size.toInt()))
                assertTrue(snapshot.matches(marker, root))
            }
            val snapshot = EngineCacheSnapshot(assets)
            snapshot.publish(marker, root)
            val valid = marker.readText()
            val config = File(root, "id1/config.cfg").apply { writeText("generated") }
            assertTrue(snapshot.matches(marker, root))
            writeGameCacheManifest(marker, root, snapshot.stamp, listOf(config), 4096)
            assertFalse(snapshot.matches(marker, root))
            marker.writeText(valid.substringBeforeLast('\n'))
            assertFalse(snapshot.matches(marker, root))
            marker.writeText(valid)
            assertTrue(snapshot.matches(marker, root))
            val target = File(root, assets.last().path)
            target.delete()
            val outside = File(base, "outside").apply { writeBytes(ByteArray(63)) }
            Files.createSymbolicLink(target.toPath(), outside.toPath())
            assertFalse(snapshot.matches(marker, root))
            marker.writeText(snapshot.legacyStamp)
            assertFalse(snapshot.matches(marker, root))
            assertEquals(63L, outside.length())
            target.delete()
            target.writeBytes(ByteArray(63))
            marker.delete()
            val other = File(base, "other").apply { writeText(snapshot.legacyStamp) }
            Files.createSymbolicLink(marker.toPath(), other.toPath())
            assertFalse(snapshot.matches(marker, root))
            marker.delete()
            snapshot.publish(marker, root)
            assertTrue(snapshot.matches(marker, root))
            assertEquals(snapshot.legacyStamp, other.readText())
        } finally { base.deleteRecursively() }
    }

    @Test fun unsafeOrCollidingSourcePathsAreRejectedBeforeCacheReset() {
        val assets = listOf(EngineCacheAsset("id1/dir/asset.pak", 1, 0))
        for (path in listOf("../x", ".hidden", "/x", "id1//x", "ID1/dir/z", "id1/Dir/z",
            "id1/dir/asset.pak/x", "id1/dir", "id1/dir/ASSET.PAK", "a\\b", "a\u0000b",
            "a".repeat(4097), List(65) { "x" }.joinToString("/"))) {
            assertThrows(IOException::class.java) {
                EngineCacheSnapshot(assets + EngineCacheAsset(path, 1, 1))
            }
        }
        assertThrows(IOException::class.java) { EngineCacheSnapshot(emptyList()) }
        assertThrows(IOException::class.java) { EngineCacheSnapshot(assets + assets.first()) }
        assertThrows(IOException::class.java) { EngineCacheSnapshot(listOf(EngineCacheAsset("a", -1, 0))) }
    }
}
