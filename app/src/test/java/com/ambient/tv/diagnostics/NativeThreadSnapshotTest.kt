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
}
