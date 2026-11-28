package com.ambient.tv.ui.player

import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import androidx.lifecycle.Lifecycle
import com.swordfish.libretrodroid.GLRetroView
import com.swordfish.libretrodroid.GLRetroViewData
import com.swordfish.libretrodroid.LibretroDroid
import com.swordfish.libretrodroid.Variable
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/** Real production LibretroDroid view, in an isolated app UID (not adb shell). */
internal class CoreDeviceAudit(
    private val instrumentation: Instrumentation,
    private val log: (String) -> Unit,
) {
    private fun <T> main(action: () -> T): T {
        val result = AtomicReference<Result<T>>()
        instrumentation.runOnMainSync { result.set(runCatching(action)) }
        return result.get().getOrThrow()
    }

    private fun await(label: String, condition: () -> Boolean) {
        val until = SystemClock.elapsedRealtime() + 30_000
        while (SystemClock.elapsedRealtime() < until) {
            if (condition()) return
            Thread.sleep(100)
        }
        error("Timed out: $label")
    }

    private fun sha(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val bytes = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(bytes)
                if (count < 0) break
                md.update(bytes, 0, count)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    fun run(args: Bundle) = runBlocking {
        val context = instrumentation.targetContext
        check(context.packageName.endsWith(".coreaudit")) { "Use isolated audit APK" }
        val root = File(context.cacheDir, "core-audit-input").canonicalFile
        val core = File(root, "core.so").canonicalFile
        check(core.parentFile == root && core.isFile)
        val expected = requireNotNull(args.getString("coreSha"))
        check(expected.matches(Regex("[0-9a-f]{64}")) && sha(core) == expected)
        check(core.setReadOnly()) { "Core must not be writable when loaded" }
        val content = File(root, "content").canonicalFile
        val romName = String(android.util.Base64.decode(requireNotNull(args.getString("rom64")), android.util.Base64.DEFAULT), Charsets.UTF_8)
        val rom = File(content, romName).canonicalFile
        check(rom.toPath().startsWith(content.toPath()) && rom.isFile)
        val bios = File(root, "bios").canonicalFile
        check(bios.isDirectory && bios.parentFile == root)
        val save = File(root, "save").apply { check(mkdir()) }
        val renderer = requireNotNull(args.getString("renderer"))
        check(renderer in setOf("gles", "vulkan", "auto"))
        val options = File(root, "options.txt").readLines().filter { it.isNotBlank() }.map { line ->
            val parts = line.split('=', limit = 2)
            check(parts.size == 2 && parts[0].isNotBlank() && !parts[0].startsWith("@")) {
                "App audit requires explicit core options without controller directives"
            }
            Variable(parts[0], parts[1])
        }.toTypedArray()
        val diagnostics = File(root, "jit-counters.txt")
        Os.setenv("AMBIENT_JIT_DIAGNOSTICS", diagnostics.absolutePath, true)
        val pageSize = Os.sysconf(OsConstants._SC_PAGESIZE)
        val activity = instrumentation.startActivitySync(
            Intent(context, PlaybackAuditActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra("coreAudit", true)
        ) as PlaybackAuditActivity
        val view = main {
            GLRetroView(activity, GLRetroViewData(activity).apply {
                coreFilePath = core.absolutePath
                gameFilePath = rom.absolutePath
                systemDirectory = bios.absolutePath
                savesDirectory = save.absolutePath
                variables = options
                preferVulkan = renderer == "vulkan"
                preferLowLatencyAudio = true
            })
        }
        val frames = AtomicInteger()
        val errors = AtomicReference<String?>()
        val observer = launch(kotlinx.coroutines.Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
            view.getGLRetroEvents().collect {
                if (it == GLRetroView.GLRetroEvents.FrameRendered) frames.incrementAndGet()
            }
        }
        val errorObserver = launch(kotlinx.coroutines.Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
            view.getGLRetroErrors().collect { errors.set(it.toString()) }
        }
        try {
            main {
                activity.setContentView(view)
                activity.lifecycle.addObserver(view)
                check(activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
                view.resumeEmulation()
            }
            await("production frames") { check(errors.get() == null) { "Core error: "+errors.get() }; frames.get() >= 5 }
            if (renderer == "vulkan") {
                await("Vulkan frame") { LibretroDroid.getVulkanFrameStatus() and 1 != 0 }
            } else if (renderer == "gles") {
                check(LibretroDroid.getVulkanFrameStatus() and 1 == 0) { "Unexpected Vulkan renderer" }
            }
            val frameHashes = mutableSetOf<Int>()
            var visible = false
            repeat(8) {
                val bitmap = checkNotNull(view.captureRawFrame(maxWidth = 480)) { "No actual rendered frame" }
                try {
                    val pixels = IntArray(bitmap.width * bitmap.height)
                    bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                    visible = visible || pixels.any { it and 0x00ffffff != 0 }
                    frameHashes += pixels.contentHashCode()
                } finally { bitmap.recycle() }
                Thread.sleep(150)
            }
            check(visible && frameHashes.size > 1) { "Black or static output" }
            main { view.pauseEmulation() }
            val state = view.serializeState()
            check(state.isNotEmpty())
            check(view.unserializePersistedState(state))
            check(view.serializeState().isNotEmpty()) { "Restored state is not serializable" }
            view.initRewindBuffer(120, 256L * 1024 * 1024)
            main { view.rewindEnabled = true; view.resumeEmulation() }
            await("production rewind history") { view.getRewindBufferHistoryFrames() >= 4 }
            main { view.pauseEmulation() }
            check(view.previewRewind(4L) > 0) { "Rewind did not move to a previous frame" }
            val before = frames.get()
            main { view.resumeEmulation() }
            await("frames after rewind branch") { frames.get() >= before + 5 }
            check(errors.get() == null) { "Core error: "+errors.get() }
            check(sha(core) == expected)
            val counts = diagnostics.takeIf { it.isFile }?.readLines().orEmpty()
            if (args.getString("jit") == "citra") {
                check(counts.any { it.startsWith("native_ticks_events ") } &&
                      counts.any { it.startsWith("fastmem_mapped ") } &&
                      counts.any { it.startsWith("compiled_blocks ") } &&
                      counts.any { it.startsWith("fastmem_blocks ") } &&
                      counts.any { it.startsWith("fastmem_direct_reads ") } &&
                      counts.any { it.startsWith("fastmem_direct_writes ") })
            } else if (args.getString("jit") == "yabause") {
                check(counts.any { it.startsWith("native_blocks ") })
            }
            log("CORE APP EVIDENCE sha=$expected page_size=$pageSize renderer=$renderer frames=" + frames.get() + " rewind=true state=true")
        } finally {
            observer.cancelAndJoin()
            errorObserver.cancelAndJoin()
            val closed = CountDownLatch(1)
            val failure = AtomicReference<Throwable?>()
            try {
                main {
                    view.pauseEmulation()
                    view.destroyNative { error -> failure.set(error); closed.countDown() }
                }
                check(closed.await(30, TimeUnit.SECONDS)) { "Native teardown stalled" }
                failure.get()?.let { throw it }
            } finally {
                main { activity.lifecycle.removeObserver(view); activity.finish() }
                Os.unsetenv("AMBIENT_JIT_DIAGNOSTICS")
            }
        }
    }
}
