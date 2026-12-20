package com.ambient.tv.diagnostics

import java.io.File

/**
 * Where the app's native threads wait, read from /proc/self/task without touching them: thread
 * name, state, the kernel function it sleeps in (wchan) and its current system call. A frozen
 * player cannot be asked anything, but its threads can still be looked at. A futex wait points
 * at a lock or condition inside mpv/FFmpeg, an ioctl at the GPU or codec driver, binder at a
 * system service (codec2). Only player-related threads are listed; never throws.
 */
internal object NativeThreadSnapshot {
    /** mpv (core, vo, demux, ao), libVLC, our owner thread, MediaCodec/codec2, AImageReader, EGL/Mali. */
    private val PLAYER_THREAD = Regex(
        "(?i)mpv|vlc|vo|demux|ao/|codec|c2|mtk|imagerea|egl|mali|gpu|ambient|svp|ffmpeg|av:|playback|binder|surface|render",
    )
    private const val MAX_THREADS = 48

    /**
     * Threads worth asking for their native stack: the player's own, the codec and the GPU driver.
     * Idle pools (binder, Mali utility workers), the UI renderer and the reporting threads are not.
     */
    private val STACK_THREAD = Regex("(?i)mpv|vlc|^vo|demux|ao/|codec|c2|mtk|imagerea|egl|gpu|ambient|svp|ffmpeg|av:|playback|surface|mali-cmar|mali-compiler")
    private val NO_STACK_THREAD = Regex("(?i)^com\\.|binder|renderthread|renderer-|surfacesync|mpv-stall|log-relay|watchdog")
    internal const val MAX_STACK_THREADS = 24

    /** Native stack sampler, installed once the mpv shim is loaded (tids, names → text or null). */
    @Volatile var stackSampler: ((IntArray, Array<String>) -> String?)? = null

    /**
     * [stacks] adds each player thread's native stack (see ambientmpv.c) when the mpv shim is
     * loaded. It signals those threads and may take up to ~0.8 s: only for stalls and hangs.
     */
    fun capture(
        taskDir: File = File("/proc/self/task"),
        is64Bit: Boolean? = null,
        stacks: Boolean = false,
        sampler: ((IntArray, Array<String>) -> String?)? = stackSampler,
    ): String = runCatching {
        val bits64 = is64Bit ?: android.os.Process.is64Bit()
        val tasks = taskDir.listFiles().orEmpty().filter { it.name.all(Char::isDigit) }.sortedBy { it.name.toInt() }
        val threads = tasks.mapNotNull { task ->
            val name = read(task, "comm") ?: return@mapNotNull null
            if (!PLAYER_THREAD.containsMatchIn(name)) return@mapNotNull null
            task.name to name to describe(task.name, name, read(task, "stat"), read(task, "wchan"), read(task, "syscall"), bits64)
        }
        val lines = threads.map { it.second }
        val shown = lines.take(MAX_THREADS)
        val stackText = if (stacks && sampler != null) {
            val chosen = stackCandidates(threads.map { it.first })
            if (chosen.isEmpty()) null
            else runCatching { sampler(chosen.map { it.first.toInt() }.toIntArray(), chosen.map { it.second }.toTypedArray()) }
                .getOrNull()?.trimEnd()?.takeIf { it.isNotEmpty() }
        } else null
        (listOf("Native threads (${lines.size} of ${tasks.size}):") + shown +
            (if (lines.size > shown.size) listOf("… ${lines.size - shown.size} more") else emptyList()) +
            listOfNotNull(stackText))
            .joinToString("\n")
    }.getOrElse { "Native threads: unavailable (${it.javaClass.simpleName})" }

    /** (tid, name) pairs to sample, the player's core threads first, at most [MAX_STACK_THREADS]. */
    internal fun stackCandidates(threads: List<Pair<String, String>>): List<Pair<String, String>> =
        threads.filter { (_, name) -> STACK_THREAD.containsMatchIn(name) && !NO_STACK_THREAD.containsMatchIn(name) }
            .sortedBy { (_, name) -> if (Regex("(?i)mpv|^vo|ao/|demux|vlc|codec|imagerea").containsMatchIn(name)) 0 else 1 }
            .take(MAX_STACK_THREADS)

    private fun read(task: File, name: String): String? =
        runCatching { File(task, name).readText().trim() }.getOrNull()?.takeIf { it.isNotEmpty() }

    /** One line: "tid name state=S wchan=futex_wait_queue syscall=futex". */
    internal fun describe(tid: String, name: String, stat: String?, wchan: String?, syscall: String?, is64Bit: Boolean): String {
        // stat: "tid (comm) S ..." – comm may contain spaces and parentheses; the state follows the last ')'.
        val state = stat?.substringAfterLast(')')?.trim()?.substringBefore(' ').orEmpty().ifEmpty { "?" }
        val wait = wchan?.takeIf { it != "0" } ?: "-"
        val call = syscall?.substringBefore(' ')?.let { first ->
            first.toIntOrNull()?.let { syscallName(it, is64Bit) } ?: first
        } ?: "-"
        return "$tid $name state=$state wchan=$wait syscall=$call"
    }

    /** The waits that tell a lock (futex) from a driver (ioctl) or a poll loop; numbers otherwise. */
    internal fun syscallName(number: Int, is64Bit: Boolean): String = (if (is64Bit) when (number) {
        98 -> "futex"; 29 -> "ioctl"; 73 -> "ppoll"; 22 -> "epoll_pwait"; 101 -> "nanosleep"
        115 -> "clock_nanosleep"; 63 -> "read"; 64 -> "write"; 207 -> "recvfrom"; 206 -> "sendto"
        else -> null
    } else when (number) {
        240 -> "futex"; 54 -> "ioctl"; 336 -> "ppoll"; 346 -> "epoll_pwait"; 162 -> "nanosleep"
        265 -> "clock_nanosleep"; 3 -> "read"; 4 -> "write"; 292 -> "recvfrom"; 290 -> "sendto"
        407 -> "clock_nanosleep_time64"; 422 -> "futex_time64"; 414 -> "ppoll_time64"
        else -> null
    }) ?: "#$number"
}
