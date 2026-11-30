package com.ambient.tv.games

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.time.Instant
import org.junit.Test

class GameCoreIndexRevisionPersistenceTest {
    private val profiles = listOf("baseline", "optimized", "optimized-a57")
    private val hash = "a".repeat(64)
    private fun tag(profile: String, n: Int) =
        if (profile == "baseline") "cores-$n" else "core-experiments-$profile--$n"
    private fun time(n: Int) = Instant.parse("2026-11-30T00:00:00Z").plusSeconds(n.toLong()).toString()
    private fun rejected(action: () -> Unit) {
        check(runCatching(action).exceptionOrNull() is GameCoreSignatureException)
    }
    private fun fixture(action: (File) -> Unit) {
        val temp = Files.createTempDirectory("core-index-revision-test").toFile()
        try { action(File(temp, "ledger")) } finally { temp.deleteRecursively() }
    }

    @Test fun processRestartRetainsAllProfilesAndHistoricalTags() = fixture { root ->
        fun guard() = CoreIndexRevisionGuard(store = FileCoreIndexRevisionStore(root))
        for (profile in profiles) {
            guard().checkMissing(profile)
            for (n in 1..16) {
                guard().accept(profile, tag(profile, n), time(n), hash)
                val reopened = guard()
                reopened.accept(profile, tag(profile, n), time(n), hash)
                rejected { reopened.checkMissing(profile) }
                rejected { reopened.accept(profile, tag(profile, n), time(n), "b".repeat(64)) }
                rejected { reopened.accept(profile, tag(profile, n), time(n + 1), hash) }
                for (previous in 1 until n) {
                    rejected { guard().accept(profile, tag(profile, previous), time(previous), hash) }
                    rejected { guard().accept(profile, tag(profile, previous), time(n + 1), hash) }
                }
            }
        }
        check(root.listFiles()!!.size == profiles.size)
        val store = FileCoreIndexRevisionStore(root)
        for (profile in profiles) {
            val state = checkNotNull(store.load(profile))
            check(state.tag == tag(profile, 16))
            check(state.tags == (1..16).map { tag(profile, it) }.toSet())
        }
    }

    @Test fun corruptionTruncationAndFileAliasesNeverPermitFallback() = fixture { root ->
        val profile = "baseline"
        fun guard() = CoreIndexRevisionGuard(store = FileCoreIndexRevisionStore(root))
        guard().accept(profile, tag(profile, 1), time(1), hash)
        val ledger = File(root, "$profile.bin")
        val bytes = ledger.readBytes()
        for (index in bytes.indices) {
            ledger.writeBytes(bytes.copyOf().also { it[index] = (it[index].toInt() xor 1).toByte() })
            rejected { guard().checkMissing(profile) }
            rejected { guard().accept(profile, tag(profile, 2), time(2), hash) }
        }
        for (length in 0 until bytes.size) {
            ledger.writeBytes(bytes.copyOf(length))
            rejected { guard().checkMissing(profile) }
        }
        ledger.writeBytes(bytes + byteArrayOf(0))
        rejected { guard().checkMissing(profile) }
        ledger.writeBytes(bytes)
        guard().accept(profile, tag(profile, 1), time(1), hash)
        val external = File(root.parentFile, "external.bin").apply { writeBytes(bytes) }
        check(ledger.delete())
        Files.createSymbolicLink(ledger.toPath(), external.toPath())
        rejected { guard().accept(profile, tag(profile, 2), time(2), hash) }
        check(external.readBytes().contentEquals(bytes))
        check(ledger.delete())
        check(ledger.mkdir())
        rejected { guard().checkMissing(profile) }
    }

    @Test fun failedPersistenceDoesNotPublishRevisionAndRetrySucceeds() = fixture { root ->
        val delegate = FileCoreIndexRevisionStore(root)
        var fail = false
        val store = object : CoreIndexRevisionStore {
            override fun load(profile: String) = delegate.load(profile)
            override fun save(profile: String, snapshot: CoreIndexRevisionSnapshot) {
                if (fail) throw IOException("Injected persistence failure")
                delegate.save(profile, snapshot)
            }
        }
        val guard = CoreIndexRevisionGuard(store = store)
        guard.accept("baseline", "cores-1", time(1), hash)
        fail = true
        rejected { guard.accept("baseline", "cores-2", time(2), hash) }
        guard.accept("baseline", "cores-1", time(1), hash)
        check(delegate.load("baseline")!!.tag == "cores-1")
        fail = false
        guard.accept("baseline", "cores-2", time(2), hash)
        val reopened = CoreIndexRevisionGuard(store = delegate)
        rejected { reopened.accept("baseline", "cores-1", time(3), hash) }
        reopened.accept("baseline", "cores-2", time(2), hash)
    }

    @Test fun fullBoundedHistorySurvivesRestartWithoutEviction() = fixture { root ->
        val store = FileCoreIndexRevisionStore(root)
        val tags = (1..4096).map { "cores-$it" }.toSet()
        store.save("baseline", CoreIndexRevisionSnapshot("cores-4096", time(4096), hash, tags))
        val guard = CoreIndexRevisionGuard(store = FileCoreIndexRevisionStore(root))
        guard.accept("baseline", "cores-4096", time(4096), hash)
        rejected { guard.accept("baseline", "cores-1", time(4097), hash) }
        rejected { guard.accept("baseline", "cores-4097", time(4097), hash) }
        check(store.load("baseline")!!.tags == tags)
        guard.accept("optimized", tag("optimized", 1), time(1), hash)
        check(store.load("optimized")!!.tags.size == 1)
    }
}
