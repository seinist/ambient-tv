package com.ambient.tv.ui.player

import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class Media3EffectPrecisionTest {
    @Test fun delayedConstructionsUseTheirOwnPolicyAndContextCapability() {
        var queries = 0
        fun resolve(supported: Boolean) = Media3EffectPrecision.resolve(false) {
            queries++
            supported
        }
        // The default outside a construction must never inherit an old chain.
        assertFalse(resolve(true))
        val full = { Media3EffectPrecision.withPolicy(true) { listOf(resolve(true), resolve(false)) } }
        val reduced = { Media3EffectPrecision.withPolicy(false) { listOf(resolve(true), resolve(true)) } }
        repeat(128) {
            assertEquals(listOf(false, false), reduced())
            assertEquals(listOf(true, true), full())
            assertFalse(resolve(true))
            assertEquals(listOf(false, false), Media3EffectPrecision.withPolicy(true) {
                listOf(resolve(false), resolve(true))
            })
        }
        assertEquals(256, queries)
    }

    @Test fun nestedConstructionRestoresOuterPolicyAndExceptionsDoNotLeak() {
        val failure = IllegalStateException("shader compilation")
        var queries = 0
        fun resolve() = Media3EffectPrecision.resolve(false) { queries++; true }
        assertTrue(Media3EffectPrecision.withPolicy(true) {
            assertTrue(resolve())
            assertFalse(Media3EffectPrecision.withPolicy(false) { resolve() })
            val error = runCatching {
                Media3EffectPrecision.withPolicy(false) {
                    assertFalse(resolve())
                    throw failure
                }
            }.exceptionOrNull()
            assertSame(failure, error)
            resolve()
        })
        assertEquals(1, queries)
        assertFalse(resolve())
        val error = runCatching {
            Media3EffectPrecision.withPolicy(true) {
                Media3EffectPrecision.resolve(false) { throw failure }
            }
        }.exceptionOrNull()
        assertSame(failure, error)
        assertFalse(resolve())
        assertEquals(1, queries)
    }

    @Test fun actualHdrAlwaysWinsWithoutConsultingTheSdrPolicyOrGl() {
        for (policy in listOf(false, true)) {
            Media3EffectPrecision.withPolicy(policy) {
                assertTrue(Media3EffectPrecision.resolve(true) { error("unexpected GL capability query") })
            }
        }
        assertTrue(Media3EffectPrecision.resolve(true) { error("unexpected GL capability query") })
    }

    @Test fun concurrentGlThreadsCannotChangeEachOthersPolicy() {
        val executor = Executors.newFixedThreadPool(2)
        val barrier = CyclicBarrier(2)
        try {
            val tasks = listOf(false, true).map { policy ->
                executor.submit {
                    repeat(128) {
                        Media3EffectPrecision.withPolicy(policy) {
                            barrier.await(10, TimeUnit.SECONDS)
                            assertEquals(policy, Media3EffectPrecision.resolve(false) { true })
                            barrier.await(10, TimeUnit.SECONDS)
                            assertEquals(policy, Media3EffectPrecision.resolve(false) { true })
                        }
                        assertFalse(Media3EffectPrecision.resolve(false) { true })
                    }
                }
            }
            tasks.forEach { it.get(30, TimeUnit.SECONDS) }
        } finally {
            executor.shutdownNow()
        }
    }
}
