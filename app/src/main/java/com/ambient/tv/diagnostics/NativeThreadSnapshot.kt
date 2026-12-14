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

    fun capture(
        taskDir: File = File("/proc/self/task"),
        is64Bit: Boolean? = null,
    ): String = runCatching {
        val bits64 = is64Bit ?: android.os.Process.is64Bit()
        val tasks = taskDir.listFiles().orEmpty().filter { it.name.all(Char::isDigit) }.sortedBy { it.name.toInt() }
        val lines = tasks.mapNotNull { task ->
            val name = read(task, "comm") ?: return@mapNotNull null
            if (!PLAYER_THREAD.containsMatchIn(name)) return@mapNotNull null
            describe(task.name, name, read(task, "stat"), read(task, "wchan"), read(task, "syscall"), bits64)
        }
        val shown = lines.take(MAX_THREADS)
        (listOf("Native threads (${lines.size} of ${tasks.size}):") + shown +
            if (lines.size > shown.size) listOf("… ${lines.size - shown.size} more") else emptyList())
            .joinToString("\n")
    }.getOrElse { "Native threads: unavailable (${it.javaClass.simpleName})" }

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
