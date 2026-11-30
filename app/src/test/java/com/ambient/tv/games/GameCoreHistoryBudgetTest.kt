package com.ambient.tv.games

import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class GameCoreHistoryBudgetTest {
    private val core = "arm64-v8a--vecx_libretro_android.so.zip"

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
}
