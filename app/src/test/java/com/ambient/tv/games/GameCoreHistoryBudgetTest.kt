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
        val budget = CoreReleaseHistoryBudget(4, core.length.toLong())
        assertEquals(setOf(core), budget.compactAssets("cores-1", sequenceOf(core)))
        assertTrue(runCatching { budget.compactAssets("cores-2", sequenceOf("manifest.json")) }.exceptionOrNull() is IOException)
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
