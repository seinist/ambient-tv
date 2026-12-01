package com.ambient.tv.games

import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Test

class GameCoreIndexConcurrentTest {
    private val profiles = listOf("baseline", "optimized", "optimized-a57")
    private fun tag(profile: String, n: Int) =
        if (profile == "baseline") "cores-$n" else "core-experiments-$profile--$n"
    private fun time(n: Int) = Instant.parse("2026-11-30T00:00:00Z").plusSeconds(n.toLong()).toString()
    private fun digest(n: Int) = n.toString(16).padStart(64, '0')
    private fun guard(root: File) = CoreIndexRevisionGuard(store = FileCoreIndexRevisionStore(root))
    private fun fixture(action: (File) -> Unit) {
        val temp = Files.createTempDirectory("core-index-concurrent-test").toFile()
        try { action(File(temp, "ledger")) } finally { temp.deleteRecursively() }
    }
    private fun rejected(action: () -> Unit) {
        check(runCatching(action).exceptionOrNull() is GameCoreSignatureException)
    }

    @Test fun cachedAbsenceAndCachedRevisionAreInvalidatedAcrossGuardInstances() = fixture { root ->
        for (profile in profiles) {
            val reader = guard(root)
            reader.checkMissing(profile)
            check(reader.matchesCached(profile, null, null, null))
            for (n in 1..32) {
                guard(root).accept(profile, tag(profile, n), time(n), digest(n))
                check(!reader.matchesCached(profile, null, null, null))
                check(reader.matchesCached(profile, tag(profile, n), time(n), digest(n)))
                rejected { reader.checkMissing(profile) }
                if (n > 1) {
                    check(!reader.matchesCached(profile, tag(profile, n - 1), time(n - 1), digest(n - 1)))
                    rejected { reader.accept(profile, tag(profile, n - 1), time(n + 1), digest(n - 1)) }
                }
            }
        }
        check(profiles.all { guard(root).matchesCached(it, tag(it, 32), time(32), digest(32)) })
    }

    @Test fun competingGuardsCannotLoseAcceptedTagsOrRegressHighWaterMark() = fixture { root ->
        val profile = "baseline"
        val count = 64
        val guards = (1..count).map { guard(root).also { it.checkMissing(profile) } }
        val executor = Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        try {
            val jobs = guards.mapIndexed { index, g ->
                executor.submit<Boolean> {
                    start.await()
                    val n = index + 1
                    try { g.accept(profile, tag(profile, n), time(n), digest(n)); true }
                    catch (_: GameCoreSignatureException) { false }
                }
            }
            start.countDown()
            val accepted = jobs.mapIndexedNotNull { index, job ->
                (index + 1).takeIf { job.get(20, TimeUnit.SECONDS) }
            }
            val snapshot = checkNotNull(FileCoreIndexRevisionStore(root).load(profile))
            check(count in accepted)
            check(snapshot.tag == tag(profile, count))
            check(snapshot.tags == accepted.map { tag(profile, it) }.toSet())
            for (n in 1 until count)
                rejected { guard(root).accept(profile, tag(profile, n), time(n), digest(n)) }
        } finally {
            start.countDown()
            executor.shutdownNow()
        }
    }

    @Test fun liveGuardRejectsLostReplacedOrCorruptPersistentState() = fixture { root ->
        val profile = "baseline"
        val reader = guard(root)
        reader.accept(profile, tag(profile, 1), time(1), digest(1))
        val file = File(root, "$profile.bin")
        val previous = file.readBytes()
        reader.accept(profile, tag(profile, 2), time(2), digest(2))
        val current = file.readBytes()
        file.writeBytes(previous)
        rejected { reader.matchesCached(profile, tag(profile, 2), time(2), digest(2)) }
        rejected { reader.accept(profile, tag(profile, 3), time(3), digest(3)) }
        check(file.readBytes().contentEquals(previous))
        check(file.delete())
        rejected { reader.checkMissing(profile) }
        rejected { reader.accept(profile, tag(profile, 3), time(3), digest(3)) }
        check(!file.exists())
        file.writeBytes(current.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() })
        rejected { reader.matchesCached(profile, tag(profile, 2), time(2), digest(2)) }
        file.writeBytes(current)
        reader.accept(profile, tag(profile, 3), time(3), digest(3))
        check(guard(root).matchesCached(profile, tag(profile, 3), time(3), digest(3)))
    }

    @Test fun lockAliasFailsClosedWithoutWritingExternalFile() = fixture { root ->
        val victim = File(root.parentFile, "external").apply { writeText("unchanged") }
        val lock = File(root.parentFile, "${root.name}.baseline.lock")
        Files.createSymbolicLink(lock.toPath(), victim.toPath())
        rejected { guard(root).checkMissing("baseline") }
        rejected { guard(root).accept("baseline", tag("baseline", 1), time(1), digest(1)) }
        check(victim.readText() == "unchanged")
        check(!root.exists())
    }
}
