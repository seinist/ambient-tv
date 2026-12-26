package com.ambient.tv.ui.player.backend

import com.ambient.tv.util.runBestEffort
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.MediaPlayer

/** A process-lifetime quarantine must keep the JNI/Java owners strongly reachable.
 * A later player must never inherit an output whose native retirement is unknown. */
internal object VlcNativeRetirement {
    private val retained = mutableListOf<Pair<MediaPlayer, LibVLC>>()
    private val retainedUnopened = mutableListOf<LibVLC>()
    private val retainedAnalysisResources = mutableListOf<Any>()
    private const val NATIVE_LIMIT_MS = 15_000L
    @Volatile private var poisoned = false
    val isQuarantined: Boolean get() = poisoned
    @Synchronized private fun poison(cause: Throwable) {
        if (!poisoned) {
            poisoned = true
            nativeAudioReleases.beginRelease().completeExceptionally(NativeOutputReleaseUncertain(cause))
        }
    }
    fun ensureAvailable() {
        if (poisoned) throw IllegalStateException("VLC native output quarantined")
        if (runCatching { query?.invoke(null) == true }.getOrElse {
                poison(it); throw NativeOutputReleaseUncertain(it)
            }) {
            val cause = IllegalStateException("VLC GPU output quarantined")
            poison(cause)
            throw NativeOutputReleaseUncertain(cause)
        }
    }
    private val query by lazy {
        runCatching { MediaPlayer::class.java.getMethod("ambientOutputQuarantined") }.getOrNull()
    }

    val supported: Boolean get() = query != null

    /** Diagnostics: which native call hung, and where every VLC thread stood at that moment. */
    private fun logSlowRetirement(operation: String) {
        timber.log.Timber.w("VLC native %s still running after %d ms; retaining ownership until completion", operation, NATIVE_LIMIT_MS)
        val threads = runCatching {
            Thread.getAllStackTraces().filterKeys { it.name.startsWith("vlc") }.map { (thread, stack) ->
                "VLC thread ${thread.name} state=${thread.state}\n  " + stack.take(12).joinToString("\n  ")
            }
        }.getOrDefault(emptyList())
        threads.forEach { timber.log.Timber.w(it) }
        // Java stacks end at the JNI call; where the native threads wait shows what libVLC waits on.
        val native = com.ambient.tv.diagnostics.NativeThreadSnapshot.capture(stacks = true)
        timber.log.Timber.w("VLC %s hang, %s", operation, native)
        // libVLC's own last lines: what the stop was waiting for (in full once a hang armed it).
        val libVlcLines = VlcStopTrace.recentNativeLines()
        runBestEffort { VlcStopTrace.armAfterHang() }
        // The optional log is usually off when this happens: keep the evidence regardless.
        runBestEffort {
            com.ambient.tv.diagnostics.CrashReports.recordIncident("player_hang",
                "VLC native $operation still running after $NATIVE_LIMIT_MS ms",
                (threads + native + listOf("libVLC log (last ${VlcStopTrace.INCIDENT_LINES} lines):\n" +
                    (libVlcLines ?: "(none: libVLC logs errors only until a hang arms full logging for the next players)")))
                    .joinToString("\n"))
        }
    }

    private fun <T> timed(operation: String, block: () -> T): T {
        val started = android.os.SystemClock.elapsedRealtime()
        return block().also {
            val took = android.os.SystemClock.elapsedRealtime() - started
            if (took > 500L) timber.log.Timber.w("VLC native %s took %d ms", operation, took)
        }
    }

    @Synchronized private fun quarantine(player: MediaPlayer, library: LibVLC, cause: Throwable): Nothing {
        if (retained.none { it.first === player }) {
            retained += player to library
        }
        poison(cause)
        throw NativeOutputReleaseUncertain(cause)
    }

    @Synchronized fun quarantineAnalysis(player: MediaPlayer?, library: LibVLC, resource: Any, cause: Throwable) {
        retainedAnalysisResources.add(resource)
        if (player != null) {
            if (retained.none { it.first === player }) retained += player to library
        } else if (retainedUnopened.none { it === library }) retainedUnopened.add(library)
        poison(cause)
    }

    fun verify(player: MediaPlayer, library: LibVLC) {
        try { ensureAvailable() } catch (e: Throwable) { quarantine(player, library, e) }
    }

    /** A MediaPlayer constructor failed. Retain the actual new library on
     * uncertainty and register its cleanup before another backend can open. */
    fun releaseUnopenedLibrary(library: LibVLC) {
        val ownership = nativeAudioReleases.beginRelease(recoverableRetirement = true)
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        armRecoverableRetirementDeadline(nativeAudioReleases, ownership,
            delay = { ms, block -> main.postDelayed({ block() }, ms) })
        fun failed(cause: Throwable) {
            synchronized(this) {
                if (retainedUnopened.none { it === library }) retainedUnopened.add(library)
                poison(cause)
            }
            ownership.completeExceptionally(NativeOutputReleaseUncertain(cause))
        }
        try {
            kotlin.concurrent.thread(name = "vlc-create-failure-release", isDaemon = true) {
                try {
                    ensureAvailable()
                    retire("unopened library release", true) { library.release() }
                    ensureAvailable()
                    ownership.complete(Unit)
                } catch (e: Throwable) { failed(e) }
            }
        } catch (e: Throwable) { failed(e) }
    }

    private fun <T> retire(operation: String, recoverable: Boolean, onSlow: () -> Unit = {}, block: () -> T): T =
        timed(operation) {
            if (recoverable) awaitRecoverableNativeOperation(NATIVE_LIMIT_MS, {
                runBestEffort { onSlow() }
                logSlowRetirement(operation)
            }, block)
            else try { boundedNativeOperation(NATIVE_LIMIT_MS, block) }
            catch (e: java.util.concurrent.TimeoutException) {
                runBestEffort { logSlowRetirement(operation) }
                throw e
            }
        }

    fun stop(player: MediaPlayer, library: LibVLC, recoverable: Boolean = true, onSlow: () -> Unit = {}) {
        verify(player, library)
        try { retire("stop", recoverable, onSlow) { player.stop() } }
        catch (e: Throwable) { timber.log.Timber.e(e, "VLC native stop failed; quarantining output"); quarantine(player, library, e) }
        verify(player, library)
    }

    fun releaseLibrary(player: MediaPlayer, library: LibVLC, recoverable: Boolean = true, release: () -> Unit) {
        verify(player, library)
        try { retire("library release", recoverable, block = release) }
        catch (e: Throwable) { timber.log.Timber.e(e, "VLC native library release failed; quarantining output"); quarantine(player, library, e) }
        verify(player, library)
    }

    // Surface/UI detachment is done on the main thread by the caller before
    // this worker runs. AWindow.detachViews is then an idempotent no-op.
    fun release(player: MediaPlayer, library: LibVLC, recoverable: Boolean = true) {
        verify(player, library)
        try { retire("release", recoverable) { player.release() } }
        catch (e: Throwable) { timber.log.Timber.e(e, "VLC native release failed; quarantining output"); quarantine(player, library, e) }
        verify(player, library)
    }
}
