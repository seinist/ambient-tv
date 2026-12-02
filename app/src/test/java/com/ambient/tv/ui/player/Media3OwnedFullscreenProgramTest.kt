package com.ambient.tv.ui.player

import androidx.media3.common.VideoFrameProcessingException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Media3OwnedFullscreenProgramTest {
    private class FakeCompiler : Media3FullscreenCompiler {
        var next = 1
        var checks = 0
        var failCheck = 0
        var zeroCreate = 0
        var failCompile = 0
        var failLink = false
        var failCleanup = false
        val failure = VideoFrameProcessingException("injected GL failure")
        val cleanup = IllegalStateException("injected cleanup failure")
        val programs = mutableSetOf<Int>()
        val shaders = mutableSetOf<Int>()
        val attached = mutableSetOf<Int>()
        val deleted = mutableSetOf<Int>()
        val sources = mutableListOf<String>()
        private fun create(names: MutableSet<Int>): Int {
            val name = next++
            if (name == zeroCreate) return 0
            check(names.add(name))
            return name
        }
        override fun createProgram() = create(programs)
        override fun createShader(type: Int) = create(shaders)
        override fun compile(shader: Int, source: String) {
            check(shader in shaders)
            sources.add(source)
            if (shader == failCompile) throw failure
        }
        override fun attach(program: Int, shader: Int) {
            check(program in programs && shader in shaders && attached.add(shader))
        }
        override fun link(program: Int) {
            check(program in programs && attached.size == 2)
            if (failLink) throw failure
        }
        override fun detach(program: Int, shader: Int) {
            check(program in programs && attached.remove(shader))
        }
        override fun deleteShader(shader: Int) {
            check(shader !in attached && shaders.remove(shader) && deleted.add(shader))
            if (failCleanup) throw cleanup
        }
        override fun deleteProgram(program: Int) {
            check(attached.isEmpty() && programs.remove(program) && deleted.add(program))
        }
        override fun check() {
            if (++checks == failCheck) throw failure
        }
        fun assertClean() {
            assertTrue(programs.isEmpty())
            assertTrue(shaders.isEmpty())
            assertTrue(attached.isEmpty())
        }
    }

    private fun failure(gl: FakeCompiler): Throwable {
        try {
            media3CompileOwnedFullscreenProgram("vertex", "fragment", gl)
            error("expected failure")
        } catch (t: VideoFrameProcessingException) {
            gl.assertClean()
            return t
        }
    }

    @Test fun successfulLinkReleasesBothShaderObjects() {
        val gl = FakeCompiler()
        val id = media3CompileOwnedFullscreenProgram("vertex", "fragment", gl)
        assertEquals(setOf(id), gl.programs)
        assertEquals(setOf(2, 3), gl.deleted)
        assertEquals(listOf("vertex", "fragment"), gl.sources)
        assertTrue(gl.shaders.isEmpty() && gl.attached.isEmpty())
        gl.deleteProgram(id)
        gl.assertClean()
    }

    @Test fun everyAllocationAndPostOperationCheckRollsBack() {
        val successful = FakeCompiler()
        media3CompileOwnedFullscreenProgram("vertex", "fragment", successful)
        for (check in 1..successful.checks) {
            val gl = FakeCompiler().apply { failCheck = check }
            assertTrue(failure(gl) === gl.failure)
        }
        for (allocation in 1..3) {
            val gl = FakeCompiler().apply { zeroCreate = allocation }
            failure(gl)
        }
    }

    @Test fun compileLinkAndCleanupFailuresPreserveOwnershipAndPrimaryError() {
        for (shader in 2..3) {
            val gl = FakeCompiler().apply { failCompile = shader }
            assertTrue(failure(gl) === gl.failure)
        }
        val link = FakeCompiler().apply { failLink = true }
        assertTrue(failure(link) === link.failure)
        val cleanup = FakeCompiler().apply { failLink = true; failCleanup = true }
        val result = failure(cleanup)
        assertTrue(result === cleanup.failure)
        assertEquals(listOf(cleanup.cleanup, cleanup.cleanup), result.suppressed.toList())
        assertEquals(setOf(1, 2, 3), cleanup.deleted)
    }
}
