package com.ambient.tv.games.metadata

import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import java.util.concurrent.CancellationException
import kotlin.random.Random
import org.junit.Test

class GameProviderLabelCacheTest {
    @Test fun expiryBoundary() {
        for (now in 0L..100) for (modified in -2L..102) for (age in 1L..4)
            check(gameProviderLabelsFresh(modified,now,age) == (modified in 0..now && now-modified<age))
    }

    @Test fun realSnapshotsAtomicWritesAndCancellation() {
        val top = Files.createTempDirectory("labels-test").toFile()
        try {
            val dir = File(top,"cache")
            val cache = GameProviderLabelCache(dir,65536,1000)
            val target = File(dir,"tgdb_platforms.json")
            check(cache.read("platforms",0) {} == null)
            val rng = Random(594)
            for (size in listOf(1,2,32767,32768,32769,65536)) {
                val bytes = rng.nextBytes(size)
                check(cache.write("platforms",bytes) {})
                Files.setLastModifiedTime(target.toPath(),FileTime.fromMillis(100))
                val snapshot = cache.read("platforms",101) {}!!
                check(snapshot.bytes.contentEquals(bytes)); check(snapshot.modified == 100L)
                check(cache.read("platforms",99) {} == null)
                check(cache.read("platforms",1100) {} == null)
            }
            check(!cache.write("platforms",ByteArray(65537)) {})
            check(target.length() == 65536L)
            val prior = target.readBytes()
            var calls = 0
            check(runCatching {
                cache.write("platforms",ByteArray(65536)) { if (++calls == 3) throw CancellationException() }
            }.exceptionOrNull() is CancellationException)
            check(target.readBytes().contentEquals(prior)); check(dir.listFiles()!!.size == 1)
            calls = 0
            check(runCatching {
                cache.read("platforms",101) { if (++calls == 3) throw CancellationException() }
            }.exceptionOrNull() is CancellationException)
            calls = 0
            check(cache.read("platforms",101) { if (++calls == 3) target.appendText("x") } == null)
            check(cache.read("platforms",101) {} == null)
            val outside = File(top,"outside").apply { writeText("sentinel") }
            target.delete(); Files.createSymbolicLink(target.toPath(),outside.toPath())
            check(cache.read("platforms",101) {} == null)
            check(!cache.write("platforms",byteArrayOf(1)) {})
            check(outside.readText() == "sentinel")
            target.delete(); dir.delete()
            val outsideDir = File(top,"other").apply { mkdir() }
            Files.createSymbolicLink(dir.toPath(),outsideDir.toPath())
            check(!cache.write("platforms",byteArrayOf(1)) {})
            check(outsideDir.listFiles()!!.isEmpty())
        } finally { top.deleteRecursively() }
    }
    @Test fun interruptedIoIsNotAReferenceCacheMiss() {
        val top = Files.createTempDirectory("labels-interrupt").toFile()
        try {
            val cache = GameProviderLabelCache(top, 65536, 1000)
            val bytes = ByteArray(65536) { 7 }
            check(cache.write("platforms", bytes) {})
            val target = File(top, "tgdb_platforms.json")
            Files.setLastModifiedTime(target.toPath(), FileTime.fromMillis(100))
            for (error in listOf(java.io.InterruptedIOException("stop"),
                java.nio.channels.ClosedByInterruptException())) {
                for (failAt in 1..5) {
                    var calls = 0
                    check(runCatching {
                        cache.read("platforms", 101) { if (++calls == failAt) throw error }
                    }.exceptionOrNull() === error)
                    calls = 0
                    check(runCatching {
                        cache.write("platforms", ByteArray(65536)) { if (++calls == failAt) throw error }
                    }.exceptionOrNull() === error)
                    check(target.readBytes().contentEquals(bytes))
                    check(top.listFiles()!!.size == 1)
                }
            }
        } finally { top.deleteRecursively() }
    }
    @Test fun replacedStageIsNeitherWrittenNorRemoved() {
        val top = Files.createTempDirectory("labels-stage-swap").toFile()
        try {
            val cache = GameProviderLabelCache(top, 65536, 1000)
            val previous = byteArrayOf(7, 8)
            check(cache.write("platforms", previous) {})
            val target = File(top, "tgdb_platforms.json")
            var calls = 0
            var foreign: File? = null
            check(!cache.write("platforms", ByteArray(65536)) {
                if (++calls == 2) {
                    val stage = top.listFiles()!!.single { it.name.endsWith(".part") }
                    Files.move(stage.toPath(), File(top, "original-stage").toPath())
                    foreign = stage.apply { writeText("foreign") }
                }
            })
            check(foreign!!.readText() == "foreign")
            check(target.readBytes().contentEquals(previous))
        } finally { top.deleteRecursively() }
    }
}
