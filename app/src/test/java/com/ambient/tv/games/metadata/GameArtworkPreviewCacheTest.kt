package com.ambient.tv.games.metadata

import java.io.File
import java.nio.file.Files
import java.util.concurrent.Executors
import java.util.concurrent.CountDownLatch
import org.junit.Test

class GameArtworkPreviewCacheTest {
    @Test fun publicationBudgetOwnershipAndParallelDownloads() {
        var assertions = 0
        fun checkIt(v: Boolean) { check(v); assertions++ }
        fun key(i: Int) = i.toString(16).padStart(64, '0')
        val top = Files.createTempDirectory("preview-test").toFile()
        try {
            var time = 10_000L
            val root = File(top,"cache")
            val cache = GameArtworkPreviewCache(root, 10, 100, 3, 12) { time }
            fun publish(owner: Int, id: Int, bytes: Int): File? {
                val stage = cache.begin(key(owner))
                try {
                    stage.file.writeBytes(ByteArray(bytes) { id.toByte() })
                    return cache.publish(stage,key(id),{}, { true })
                } finally { cache.discard(stage) }
            }
            checkIt(cache.get(key(1),key(1)) == null)
            checkIt(publish(1,1,4)!!.readBytes().all { it == 1.toByte() })
            time++; publish(2,2,4); time++; publish(2,3,4); time++
            checkIt(publish(1,4,7) != null)
            checkIt(cache.get(key(1),key(1)) == null)
            checkIt(cache.get(key(2),key(2)) == null)
            checkIt(cache.get(key(2),key(3)) != null)
            checkIt(cache.get(key(1),key(4)) != null)
            checkIt(root.walkTopDown().filter { it.isFile }.sumOf { it.length() } <= 12)
            time += 100
            checkIt(cache.get(key(1),key(4)) == null)
            cache.reconcile { true }
            checkIt(root.walkTopDown().none { it.isFile })
            val active = cache.begin(key(5)); active.file.writeText("a")
            cache.removeOwner(key(5))
            checkIt(active.file.exists())
            checkIt(cache.publish(active,key(7),{}, {true}) == null)
            cache.discard(active)
            checkIt(!active.file.exists())
            val retry = cache.begin(key(6)); retry.file.writeText("x"); retry.file.delete(); retry.file.writeText("y")
            checkIt(cache.publish(retry,key(8),{}, {true})!!.readText() == "y")
            cache.discard(retry)
            val stale = cache.begin(key(9)); stale.file.writeText("a")
            checkIt(cache.publish(stale,key(9),{}, {false}) == null)
            cache.discard(stale)
            val changed = cache.begin(key(10)); changed.file.writeText("a")
            checkIt(runCatching { cache.publish(changed,key(10),{it.appendText("b")},{true}) }.isFailure)
            cache.discard(changed)
            val outside = File(top,"outside").apply { mkdir() }; val sentinel = File(outside,"sentinel").apply { writeText("keep") }
            Files.createSymbolicLink(File(root,key(11)).toPath(),outside.toPath())
            checkIt(runCatching { cache.begin(key(11)) }.isFailure)
            cache.removeOwner(key(11)); cache.reconcile { false }
            checkIt(sentinel.readText() == "keep")
            val unsafe = cache.begin(key(12)); Files.createSymbolicLink(unsafe.file.toPath(),sentinel.toPath())
            checkIt(runCatching { cache.publish(unsafe,key(12),{}, {true}) }.isFailure)
            cache.discard(unsafe); checkIt(sentinel.readText() == "keep")
            val old = cache.begin(key(13)); old.file.writeText("old")
            val owner = File(root,key(13)); val moved = File(root,"moved")
            checkIt(owner.renameTo(moved)); owner.mkdir()
            checkIt(cache.publish(old,key(13),{}, {true}) == null)
            cache.discard(old); checkIt(File(moved,old.file.parentFile!!.name+"/payload").readText() == "old")
            val orphan = File(File(root,key(14)).apply {mkdir()},"preview-stage-12345").apply {mkdir()}
            File(orphan,"payload").writeText("orphan"); cache.reconcile { true }; checkIt(!orphan.exists())
            val invalidated = cache.begin(key(15)); invalidated.file.writeText("a")
            var checks = 0
            checkIt(cache.publish(invalidated,key(15),{}, {
                if (++checks == 3) cache.removeOwner(key(15))
                true
            }) == null)
            cache.discard(invalidated)
            val mutated = cache.begin(key(16)); mutated.file.writeText("a")
            checks = 0
            checkIt(runCatching { cache.publish(mutated,key(16),{}, {
                if (++checks == 3) mutated.file.appendText("b")
                true
            }) }.isFailure)
            cache.discard(mutated)
            val legacy = File(File(root,key(17)).apply {mkdir()},"preview-12345.tmp").apply {writeText("old")}
            cache.reconcile { true }; checkIt(!legacy.exists())
            val partial = cache.begin(key(18))
            val part = File(partial.file.parentFile,".artwork-12345.part").apply { writeText("transfer") }
            cache.reconcile { true }; checkIt(part.exists())
            cache.discard(partial); checkIt(!part.exists())
            val orphanTransfer = File(File(root,key(19)).apply {mkdir()},"preview-stage-6789").apply {mkdir()}
            File(orphanTransfer,".artwork-12345.part").writeText("orphan")
            cache.reconcile { true }; checkIt(!orphanTransfer.exists()); checkIt(!orphanTransfer.parentFile!!.exists())
            val parallelRoot = File(top,"parallel")
            val parallel = GameArtworkPreviewCache(parallelRoot, 10, 1000, 5, 15) { 20_000 }
            val pool = Executors.newFixedThreadPool(8); val gate = CountDownLatch(1)
            try {
                val jobs = (1..80).map { n -> pool.submit<Boolean> {
                    gate.await(); val stage = parallel.begin(key(n % 4))
                    try { stage.file.writeBytes(ByteArray(4)); parallel.publish(stage,key(n),{}, {true}) != null }
                    finally { parallel.discard(stage) }
                } }
                gate.countDown(); jobs.forEach { checkIt(it.get()) }
            } finally { pool.shutdownNow() }
            val files = parallelRoot.walkTopDown().filter { it.isFile }.toList()
            checkIt(files.size <= 5); checkIt(files.sumOf { it.length() } <= 15)
            checkIt(parallelRoot.walkTopDown().none { it.name.startsWith("preview-stage-") })
            check(assertions == 114)
        } finally { top.deleteRecursively() }
    }
}
