package com.ambient.tv.games

import java.io.IOException
import org.junit.Test

class GameCoreArchiveLengthTest {
    @Test fun signedAndUnsignedLengthAndBudgetBoundaries() {
        val values = listOf(Long.MIN_VALUE, -2L, -1L, 0L) + (1L..64L) + Long.MAX_VALUE
        for (budget in values) for (reported in values) {
            for (signedSize in listOf<Long?>(null) + values) {
                val integrity = signedSize?.let { CoreArchiveIntegrity("a".repeat(64), it) }
                val result = runCatching { validatedCoreArchiveLength(reported, budget, integrity) }
                val failure = result.exceptionOrNull()
                when {
                    signedSize != null && signedSize !in 1..budget ->
                        check(failure is GameCoreSignatureException)
                    budget <= 0 || reported < -1 ->
                        check(failure is IOException && failure !is GameCoreSignatureException)
                    signedSize != null && reported >= 0 && reported != signedSize ->
                        check(failure is GameCoreSignatureException)
                    reported >= 0 && reported !in 1..budget ->
                        check(failure is IOException && failure !is GameCoreSignatureException)
                    else -> {
                        check(result.isSuccess)
                        check(result.getOrThrow() == reported.takeIf { it >= 0 })
                    }
                }
            }
        }
    }
}
