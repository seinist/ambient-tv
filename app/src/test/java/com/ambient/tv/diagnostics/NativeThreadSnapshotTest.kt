package com.ambient.tv.diagnostics

import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeThreadSnapshotTest {
    @Test
    fun `a thread line names state, kernel wait and system call`() {
        assertEquals("123 mpv/vo state=S wchan=futex_wait_queue syscall=futex",
            NativeThreadSnapshot.describe("123", "mpv/vo", "123 (mpv/vo) S 1 2 3", "futex_wait_queue", "240 0xabc 0x80", is64Bit = false))
        // Parentheses in the name, a running thread, no wchan symbol.
        assertEquals("7 a (b) c state=R wchan=- syscall=running",
            NativeThreadSnapshot.describe("7", "a (b) c", "7 (a (b) c) R 1", "0", "running", is64Bit = true))
        assertEquals("ioctl", NativeThreadSnapshot.syscallName(29, is64Bit = true))
        assertEquals("ioctl", NativeThreadSnapshot.syscallName(54, is64Bit = false))
        assertEquals("#9999", NativeThreadSnapshot.syscallName(9999, is64Bit = false))
    }

    @Test
    fun `only player threads are listed and unreadable files do not fail`() {
        val dir = Files.createTempDirectory("tasks").toFile()
        fun task(tid: String, comm: String, withStat: Boolean = true) = dir.resolve(tid).apply {
            mkdirs()
            resolve("comm").writeText("$comm\n")
            if (withStat) resolve("stat").writeText("$tid ($comm) D 1 2")
            resolve("wchan").writeText("dma_fence_wait")
            resolve("syscall").writeText("54 0x1 0x2")
        }
        task("10", "mpv/vo")
        task("11", "Jit thread pool")
        task("12", "CCodecWatchdog", withStat = false)
        val out = NativeThreadSnapshot.capture(dir, is64Bit = false)
        assertTrue(out, out.startsWith("Native threads (2 of 3):"))
        assertTrue(out, "10 mpv/vo state=D wchan=dma_fence_wait syscall=ioctl" in out)
        assertTrue(out, "12 CCodecWatchdog state=? wchan=dma_fence_wait syscall=ioctl" in out)
        assertFalse(out, "Jit" in out)
        assertTrue(NativeThreadSnapshot.capture(dir.resolve("missing"), is64Bit = true).startsWith("Native threads (0 of 0)"))
    }

    @Test
    fun `stacks are asked only on request, for player threads, core threads first`() {
        val dir = Files.createTempDirectory("tasks").toFile()
        fun task(tid: String, comm: String) = dir.resolve(tid).apply {
            mkdirs()
            resolve("comm").writeText("$comm\n")
            resolve("stat").writeText("$tid ($comm) S 1 2")
        }
        task("5", "com.ambient.tv")
        task("20", "mali-cmar-backe")
        task("21", "binder:5_1")
        task("30", "mpv-control")
        task("31", "ImageReader-16x")
        task("32", "mpv-stall-snaps")
        var asked: List<Pair<Int, String>>? = null
        val sampler = { tids: IntArray, names: Array<String> ->
            asked = tids.toList().zip(names.toList())
            "Native stacks (signal 40):\n30 mpv-control:\n  pc libc.so+0x1234 (syscall+0x1c)\n"
        }
        val plain = NativeThreadSnapshot.capture(dir, is64Bit = true, sampler = sampler)
        assertEquals(null, asked)
        assertFalse(plain, "Native stacks" in plain)
        val out = NativeThreadSnapshot.capture(dir, is64Bit = true, stacks = true, sampler = sampler)
        // The main thread, binder pools and the reporting thread itself are left alone.
        assertEquals(listOf(30 to "mpv-control", 31 to "ImageReader-16x", 20 to "mali-cmar-backe"), asked)
        assertTrue(out, out.endsWith("  pc libc.so+0x1234 (syscall+0x1c)"))
        assertTrue(out, out.indexOf("Native threads (") < out.indexOf("Native stacks"))
        // A failing or missing sampler (an older mpv module) leaves the /proc part intact.
        val failing = NativeThreadSnapshot.capture(dir, is64Bit = true, stacks = true, sampler = { _, _ -> error("no symbol") })
        assertTrue(failing, failing.startsWith("Native threads (") && "Native stacks" !in failing)
        val none = NativeThreadSnapshot.capture(dir, is64Bit = true, stacks = true, sampler = null)
        assertFalse(none, "Native stacks" in none)
    }

    @Test
    fun `at most the cap of threads is sampled`() {
        val threads = (1..40).map { it.toString() to "mpv-control" }
        assertEquals(NativeThreadSnapshot.MAX_STACK_THREADS, NativeThreadSnapshot.stackCandidates(threads).size)
    }
}
