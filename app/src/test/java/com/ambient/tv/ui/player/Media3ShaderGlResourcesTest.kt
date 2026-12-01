package com.ambient.tv.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class Media3ShaderGlResourcesTest {
    @Test fun rollsBackEveryAcquiredResourceOnFailure() {
        for (count in 1..16) for (failAt in 0..count) {
            val owner = Media3ShaderResources()
            val freed = mutableListOf<Int>()
            val failure = IllegalStateException("injected")
            val caught = runCatching {
                owner.build {
                    repeat(count) { index ->
                        acquire<Int>({ if (index == failAt) throw failure else index }, { freed += it })
                    }
                    throw failure
                }
            }.exceptionOrNull()
            assertSame(failure, caught)
            assertEquals((0 until failAt).reversed().toList(), freed)
            owner.release()
            assertEquals(failAt, freed.size)
            assertTrue(runCatching { owner.acquire<Int>({ 1 }, {}) }.isFailure)
        }
    }

    @Test fun releaseIsIndependentReverseOrderedAndExactlyOnce() {
        for (count in 1..16) for (mask in listOf(0, 1, (1 shl count) - 1)) {
            val owner = Media3ShaderResources()
            val freed = mutableListOf<Int>()
            val errors = List(count) { IllegalStateException("release $it") }
            owner.build {
                repeat(count) { i -> acquire<Int>({ i }, { freed += it; if (mask and (1 shl it) != 0) throw errors[it] }) }
            }
            val caught = runCatching { owner.release() }.exceptionOrNull()
            val expectedErrors = errors.filterIndexed { i, _ -> mask and (1 shl i) != 0 }.reversed()
            assertSame(expectedErrors.firstOrNull(), caught)
            assertEquals(expectedErrors.drop(1), caught?.suppressed?.toList().orEmpty())
            assertEquals((0 until count).reversed().toList(), freed)
            owner.release()
            assertEquals(count, freed.size)
        }
    }

    @Test fun rollbackPreservesPrimaryAndReleaseAttemptsAllSteps() {
        val owner = Media3ShaderResources()
        val primary = IllegalArgumentException("acquire")
        val cleanup = IllegalStateException("cleanup")
        val caught = runCatching {
            owner.build {
                acquire<Int>({ 1 }, { throw cleanup })
                acquire<Int>({ 2 }, { throw primary })
                throw primary
            }
        }.exceptionOrNull()
        assertSame(primary, caught)
        assertEquals(listOf(cleanup), primary.suppressed.toList())
        val steps = mutableListOf<Int>()
        val first = IllegalStateException("first")
        val second = IllegalStateException("second")
        assertSame(first, runCatching {
            media3ReleaseShaderResources({ steps += 1; throw first }, { steps += 2; throw second }, { steps += 3 })
        }.exceptionOrNull())
        assertEquals(listOf(1, 2, 3), steps)
        assertEquals(listOf(second), first.suppressed.toList())
    }
}
