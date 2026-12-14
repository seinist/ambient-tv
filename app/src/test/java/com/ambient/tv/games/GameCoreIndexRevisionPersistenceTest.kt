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

    private fun anchor(root: File, profile: String) = File(root.parentFile, "${root.name}.$profile.anchor")

    @Test fun missingOrReplayedPrimaryCannotResetAnchorAfterRestart() = fixture { root ->
        for (profile in profiles) {
            fun guard() = CoreIndexRevisionGuard(store = FileCoreIndexRevisionStore(root))
            guard().accept(profile, tag(profile, 1), time(1), hash)
            val primary = File(root, "$profile.bin")
            val old = primary.readBytes()
            guard().accept(profile, tag(profile, 2), time(2), hash)
            val latest = primary.readBytes()
            check(anchor(root, profile).readBytes().contentEquals(latest))
            check(primary.delete())
            rejected { guard().checkMissing(profile) }
            rejected { guard().accept(profile, tag(profile, 3), time(3), hash) }
            primary.writeBytes(old)
            rejected { guard().accept(profile, tag(profile, 1), time(1), hash) }
            rejected { guard().accept(profile, tag(profile, 3), time(3), hash) }
            check(anchor(root, profile).readBytes().contentEquals(latest))
            primary.writeBytes(latest)
            guard().accept(profile, tag(profile, 2), time(2), hash)
        }
        check(root.deleteRecursively())
        for (profile in profiles) rejected {
            CoreIndexRevisionGuard(store = FileCoreIndexRevisionStore(root)).checkMissing(profile)
        }
        check(!root.exists())
    }

    @Test fun forwardPrimaryRepairsAnchorAfterInterruptedPublicationAndMigratesOldLedger() = fixture { root ->
        val profile = "baseline"
        fun guard() = CoreIndexRevisionGuard(store = FileCoreIndexRevisionStore(root))
        guard().accept(profile, tag(profile, 1), time(1), hash)
        val primary = File(root, "$profile.bin")
        val witness = anchor(root, profile)
        val first = witness.readBytes()
        // The old ACI1 layout had no independent anchor.
        check(witness.delete())
        guard().accept(profile, tag(profile, 1), time(1), hash)
        check(witness.readBytes().contentEquals(first))
        guard().accept(profile, tag(profile, 2), time(2), hash)
        guard().accept(profile, tag(profile, 3), time(3), hash)
        val latest = primary.readBytes()
        // Simulate process interruption after primary replacement, before anchor replacement.
        witness.writeBytes(first)
        guard().accept(profile, tag(profile, 3), time(3), hash)
        check(witness.readBytes().contentEquals(latest))
        rejected { guard().accept(profile, tag(profile, 2), time(4), hash) }
    }

    @Test fun divergentOrRewrittenPrimaryAndCorruptAnchorFailClosed() = fixture { root ->
        val profile = "baseline"
        fun guard() = CoreIndexRevisionGuard(store = FileCoreIndexRevisionStore(root))
        guard().accept(profile, "cores-1", time(1), hash)
        guard().accept(profile, "cores-2", time(2), hash)
        val primary = File(root, "$profile.bin")
        val witness = anchor(root, profile)
        val latest = primary.readBytes()
        val alternative = File(root.parentFile, "alternative")
        val alternateStore = FileCoreIndexRevisionStore(alternative)
        alternateStore.save(profile, CoreIndexRevisionSnapshot("cores-3", time(3), hash, setOf("cores-1", "cores-3")))
        primary.writeBytes(File(alternative, "$profile.bin").readBytes())
        rejected { guard().checkMissing(profile) }
        check(witness.readBytes().contentEquals(latest))
        val rewrite = File(root.parentFile, "rewrite")
        FileCoreIndexRevisionStore(rewrite).save(profile,
            CoreIndexRevisionSnapshot("cores-2", time(2), "b".repeat(64), setOf("cores-1", "cores-2")))
        primary.writeBytes(File(rewrite, "$profile.bin").readBytes())
        rejected { guard().accept(profile, "cores-2", time(2), "b".repeat(64)) }
        primary.writeBytes(latest)
        for (index in latest.indices) {
            witness.writeBytes(latest.copyOf().also { it[index] = (it[index].toInt() xor 1).toByte() })
            rejected { guard().accept(profile, "cores-3", time(3), hash) }
        }
        witness.writeBytes(latest)
        guard().accept(profile, "cores-2", time(2), hash)
        val external = File(root.parentFile, "external-anchor").apply { writeBytes(latest) }
        check(witness.delete())
        Files.createSymbolicLink(witness.toPath(), external.toPath())
        rejected { guard().checkMissing(profile) }
        check(external.readBytes().contentEquals(latest))
        check(witness.delete())
        check(witness.mkdir())
        rejected { guard().accept(profile, "cores-3", time(3), hash) }
    }

    @Test fun directStoreCallsAreLockedAndCannotRewriteAcceptedHistory() = fixture { root ->
        val profile = "baseline"
        val store = FileCoreIndexRevisionStore(root)
        val first = CoreIndexRevisionSnapshot("cores-1", time(1), hash, setOf("cores-1"))
        val second = CoreIndexRevisionSnapshot("cores-2", time(2), hash, setOf("cores-1", "cores-2"))
        store.withLock(profile) {
            check(store.load(profile) == null)
            store.save(profile, first)
            store.save(profile, second)
            check(store.load(profile) == second)
        }
        check(runCatching { store.save(profile, first) }.exceptionOrNull() is IOException)
        check(runCatching { store.save(profile, second.copy(digest = "b".repeat(64))) }.exceptionOrNull() is IOException)
        check(store.load(profile) == second)
        check(root.listFiles()!!.none { it.name.endsWith(".tmp") })
        check(root.parentFile!!.listFiles()!!.none { it.name.endsWith(".tmp") })
    }

    @Test fun independentGuardsSerializeConcurrentProfileUpdates() = fixture { root ->
        val profile = "baseline"
        val pool = java.util.concurrent.Executors.newFixedThreadPool(8)
        try {
            val tasks = (1..80).map { n ->
                pool.submit<Boolean> {
                    try {
                        CoreIndexRevisionGuard(store = FileCoreIndexRevisionStore(root))
                            .accept(profile, tag(profile, n), time(n), hash)
                        true
                    } catch (_: GameCoreSignatureException) { false }
                }
            }
            val accepted = tasks.mapIndexedNotNull { i, future ->
                (i + 1).takeIf { future.get(30, java.util.concurrent.TimeUnit.SECONDS) }
            }
            check(80 in accepted)
            val snapshot = checkNotNull(FileCoreIndexRevisionStore(root).load(profile))
            check(snapshot.tag == tag(profile, 80))
            check(snapshot.tags == accepted.map { tag(profile, it) }.toSet())
            check(anchor(root, profile).readBytes().contentEquals(File(root, "$profile.bin").readBytes()))
        } finally { pool.shutdownNow() }
    }

    @Test fun independentlyConstructedStoresShareNestedLockAndRejectReplacedLockPath() = fixture { root ->
        val profile = "baseline"
        val firstStore = FileCoreIndexRevisionStore(root)
        val secondStore = FileCoreIndexRevisionStore(root)
        val first = CoreIndexRevisionSnapshot("cores-1", time(1), hash, setOf("cores-1"))
        val second = CoreIndexRevisionSnapshot("cores-2", time(2), hash, setOf("cores-1", "cores-2"))
        firstStore.withLock(profile) {
            secondStore.save(profile, first)
            check(secondStore.load(profile) == first)
        }
        val lock = File(root.parentFile, "${root.name}.$profile.lock")
        val detached = File(root.parentFile, "detached.lock")
        val failure = runCatching {
            firstStore.withLock(profile) {
                Files.move(lock.toPath(), detached.toPath())
                check(lock.createNewFile())
                secondStore.save(profile, second)
            }
        }.exceptionOrNull()
        check(failure is IOException)
        check(firstStore.load(profile) == first)
        check(anchor(root, profile).readBytes().contentEquals(File(root, "$profile.bin").readBytes()))
        secondStore.save(profile, second)
        check(firstStore.load(profile) == second)
    }

    @Test fun interruptedStagesAreCleanedPerProfileWithoutFollowingSymlinks() = fixture { root ->
        val profile = "baseline"
        val store = FileCoreIndexRevisionStore(root)
        val first = CoreIndexRevisionSnapshot("cores-1", time(1), hash, setOf("cores-1"))
        val second = CoreIndexRevisionSnapshot("cores-2", time(2), hash, setOf("cores-1", "cores-2"))
        store.save(profile, first)
        val primaryStage = File(root, ".$profile.bin.revision.tmp")
        val anchorStage = File(root.parentFile, ".${root.name}.$profile.anchor.revision.tmp")
        val otherStage = File(root, ".optimized.bin.revision.tmp")
        val unrelated = File(root.parentFile, "unrelated.tmp").apply { writeText("keep") }
        primaryStage.writeText("interrupted primary")
        anchorStage.writeText("interrupted anchor")
        otherStage.writeText("other profile")
        check(store.load(profile) == first)
        check(!primaryStage.exists() && !anchorStage.exists())
        check(otherStage.readText() == "other profile")
        check(unrelated.readText() == "keep")
        Files.createSymbolicLink(anchorStage.toPath(), unrelated.toPath())
        rejected { CoreIndexRevisionGuard(store = store).accept(profile, second.tag, second.created, second.digest) }
        check(Files.isSymbolicLink(anchorStage.toPath()))
        check(unrelated.readText() == "keep")
        check(anchorStage.delete())
        store.save(profile, second)
        check(store.load(profile) == second)
        check(!primaryStage.exists() && !anchorStage.exists())
        check(otherStage.isFile)
        check(store.load("optimized") == null)
        check(!otherStage.exists())
    }
}
