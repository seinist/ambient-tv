package com.ambient.tv.games

import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class GameCoreHistoryBudgetTest {
    private val core = "arm64-v8a--vecx_libretro_android.so.zip"

    @Test fun releasePageCardinalityMustRespectRequestedSize() {
        for (requested in 1..100) {
            for (received in 0..requested) requireCoreHistoryPageSize(requested, received)
            for (received in listOf(-1, requested + 1, Int.MAX_VALUE)) {
                assertThrows(IOException::class.java) {
                    requireCoreHistoryPageSize(requested, received)
                }
            }
        }
        for (requested in listOf(Int.MIN_VALUE, -1, 0)) {
            assertThrows(IllegalArgumentException::class.java) {
                requireCoreHistoryPageSize(requested, 0)
            }
        }
    }

    @Test fun unrelatedSourceAndEvidenceAssetsDoNotConsumeHistoryBudget() {
        val budget = CoreReleaseHistoryBudget(3, 100)
        assertEquals(setOf("manifest.json", core, "manifest.json.sig"),
            budget.compactAssets("cores-1", sequenceOf("source.tar.gz", "manifest.json", core, "manifest.json.sig")))
        assertTrue(budget.compactAssets("cores-2", generateSequence { "evidence.json" }.take(10000)).isEmpty())
        assertTrue(runCatching { budget.compactAssets("cores-3", sequenceOf(core)) }.exceptionOrNull() is IOException)
    }

    @Test fun characterBudgetIsCumulativeAcrossPages() {
        val budget = CoreReleaseHistoryBudget(4, ("cores-1".length + core.length).toLong())
        assertEquals(setOf(core), budget.compactAssets("cores-1", sequenceOf(core)))
        assertTrue(runCatching { budget.compactAssets("cores-2", sequenceOf("manifest.json")) }.exceptionOrNull() is IOException)
    }

    @Test fun releaseMetadataConsumesBudgetEvenWithoutCoreAssets() {
        val tag = "cores-1"
        val published = "2026-11-30T16:00:00Z"
        val budget = CoreReleaseHistoryBudget(0, (tag.length + published.length).toLong())
        assertTrue(budget.compactAssets(tag, sequenceOf("source.zip"), published).isEmpty())
        assertTrue(runCatching {
            budget.compactAssets("cores-2", emptySequence())
        }.exceptionOrNull() is IOException)
        assertTrue(runCatching {
            CoreReleaseHistoryBudget(0, 100).compactAssets(tag, emptySequence(), "x".repeat(101))
        }.exceptionOrNull() is IOException)
    }

    @Test fun failedReleaseDoesNotConsumeBudgetOrTag() {
        val tag = "cores-1"
        val budget = CoreReleaseHistoryBudget(1, (tag.length + core.length).toLong())
        assertThrows(IOException::class.java) {
            budget.compactAssets(tag, sequenceOf(core, "manifest.json"))
        }
        assertThrows(GameCoreSignatureException::class.java) {
            budget.compactAssets(tag, sequenceOf(core, core))
        }
        assertEquals(setOf(core), budget.compactAssets(tag, sequenceOf(core)))
        assertThrows(IOException::class.java) { budget.compactAssets(tag, emptySequence()) }
    }

    @Test fun cancellationDuringCompactionDoesNotConsumeBudget() {
        val tag = "cores-1"
        val names = listOf("source.zip", core, "evidence.json")
        for (cancelAt in 1..names.size + 2) {
            val budget = CoreReleaseHistoryBudget(1, (tag.length + core.length).toLong())
            var checks = 0
            assertThrows(java.util.concurrent.CancellationException::class.java) {
                budget.compactAssets(tag, names.asSequence()) {
                    if (++checks == cancelAt) throw java.util.concurrent.CancellationException()
                }
            }
            assertEquals(cancelAt, checks)
            assertEquals(setOf(core), budget.compactAssets(tag, names.asSequence()))
        }
        val empty = CoreReleaseHistoryBudget(0, tag.length.toLong())
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            var checks = 0
            empty.compactAssets(tag, emptySequence()) {
                if (++checks == 2) throw java.util.concurrent.CancellationException()
            }
        }
        assertTrue(empty.compactAssets(tag, emptySequence()).isEmpty())
    }

    @Test fun duplicateTagsAndAssetsAreNotTreatedAsAbsence() {
        val budget = CoreReleaseHistoryBudget()
        budget.compactAssets("cores-1", sequenceOf(core))
        assertTrue(runCatching { budget.compactAssets("cores-1", emptySequence()) }.exceptionOrNull() is IOException)
        assertTrue(runCatching {
            CoreReleaseHistoryBudget().compactAssets("cores-2", sequenceOf(core, core))
        }.exceptionOrNull() is GameCoreSignatureException)
        assertTrue(runCatching {
            CoreReleaseHistoryBudget().compactAssets("../bad", emptySequence())
        }.exceptionOrNull() is GameCoreSignatureException)
    }

    @Test fun allPageIdentitiesAreCheckedBeforeFilteringAndFailuresDoNotConsumeBudget() {
        val guard = CoreReleaseHistoryPageGuard(maxTags = 4, maxTagChars = 24)
        guard.observePage(2, listOf("other", "cores-1"))
        assertThrows(IOException::class.java) {
            guard.observePage(2, listOf("cores-2", "other"))
        }
        assertThrows(IOException::class.java) {
            guard.observePage(2, listOf("draft", "draft"))
        }
        assertThrows(IOException::class.java) {
            guard.observePage(2, listOf("draft", " "))
        }
        guard.observePage(2, listOf("draft", "cores-2"))
        guard.observePage(2, emptyList())
        assertThrows(IOException::class.java) {
            guard.observePage(2, listOf("x"))
        }
    }

    @Test fun pageGuardBoundsCharactersAndPreservesStateAfterCancellation() {
        for (cancelAt in 1..4) {
            val guard = CoreReleaseHistoryPageGuard(maxTags = 2, maxTagChars = 4)
            var checks = 0
            assertThrows(java.util.concurrent.CancellationException::class.java) {
                guard.observePage(2, listOf("aa", "bb")) {
                    if (++checks == cancelAt) throw java.util.concurrent.CancellationException()
                }
            }
            guard.observePage(2, listOf("aa", "bb"))
        }
        val guard = CoreReleaseHistoryPageGuard(maxTags = 2, maxTagChars = 4)
        assertThrows(IOException::class.java) { guard.observePage(2, listOf("aa", "bbb")) }
        guard.observePage(2, listOf("aa", "bb"))
        assertThrows(IOException::class.java) {
            CoreReleaseHistoryPageGuard().observePage(1, listOf("a", "b"))
        }
    }

    @Test fun publishedHistoryUsesValidUtcInstantsAndStableTieOrdering() {
        val dates = listOf("2026-11-30T10:00:00Z", "2026-12-01T00:00:00Z", "2026-11-30T10:00:00Z")
        assertEquals(listOf(1, 0, 2), dates.withIndex()
            .sortedByDescending { requireCoreReleasePublished(it.value) }.map { it.index })
        for (invalid in listOf(null, "", "2026-02-30T00:00:00Z", "2026-11-30T24:00:00Z",
            "0000-01-01T00:00:00Z", "2026-11-30T10:00:00+01:00")) {
            assertThrows(IOException::class.java) { requireCoreReleasePublished(invalid) }
        }
    }

    @Test fun legacyManifestInventoryMustMatchEverySignedBuildNotOnlyRequestedOne() {
        val other = "arm64-v8a--opera_libretro_android.so.zip"
        val metadata = setOf("manifest.json", "manifest.json.sig")
        val builds = listOf(core to 1, other to 2)
        assertEquals(builds.associateBy { it.first }, indexCoreReleaseAssets(builds, metadata + core + other, { it.first }))
        assertTrue(indexCoreReleaseAssets(emptyList<String>(), metadata, { it }).isEmpty())
        for ((entries, assets) in listOf(
            builds to (metadata + core),
            builds to (metadata + core + "arm64-v8a--unknown_libretro_android.so.zip"),
            builds.take(1) to (metadata + core + other),
            listOf(core to 1, core to 2) to (metadata + core + other),
            builds to (setOf("manifest.json") + core + other),
            listOf("manifest.json" to 1) to (metadata + core),
        )) {
            assertThrows(GameCoreSignatureException::class.java) {
                indexCoreReleaseAssets(entries, assets, { it.first })
            }
        }
        for (cancelAt in 1..4) {
            var checks = 0
            assertThrows(java.util.concurrent.CancellationException::class.java) {
                indexCoreReleaseAssets(builds, metadata + core + other, { it.first }) {
                    if (++checks == cancelAt) throw java.util.concurrent.CancellationException()
                }
            }
        }
    }
}
