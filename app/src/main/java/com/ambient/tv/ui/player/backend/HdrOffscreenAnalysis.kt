package com.ambient.tv.ui.player.backend

import android.content.Context
import android.graphics.ImageFormat
import android.hardware.HardwareBuffer
import android.media.ImageReader
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import com.ambient.tv.util.runBestEffort
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer

/**
 * Separate output surface with an actively drained consumer. The display is
 * never attached to this player. HDR statistics are measured before the
 * display transform, on the same synthesized native textures as playback.
 * Some Android Vulkan/codec drivers reject ImageReader swapchains. Such a
 * run is not usable unless native EOF published the entire scene cache.
 */
internal object HdrOffscreenAnalysis {
    private const val STALL_MS = 60_000L
    private const val MAX_MS = 12L*60*60*1000

    private class Sink : AutoCloseable {
        private val thread = HandlerThread("hdr-analysis-sink").apply { start() }
        val reader: ImageReader
        init {
            try {
                reader = ImageReader.newInstance(320,180,ImageFormat.PRIVATE,3,
                    HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT)
                reader.setOnImageAvailableListener({ r ->
                    runBestEffort { r.acquireLatestImage()?.close() }
                },Handler(thread.looper))
            } catch (e: Throwable) {
                thread.quitSafely()
                throw e
            }
        }
        override fun close() {
            reader.setOnImageAvailableListener(null,null)
            reader.close()
            thread.quitSafely()
        }
    }

    suspend fun mpv(session: HdrSceneSession, filter: String, hwdec: String, device: String,
                    report: ((Float?) -> Unit)? = null): Boolean =
        withContext(Dispatchers.IO) {
            val progress = HdrNativeProgress("MPV HDR offscreen")
            progress.track(session)
            val sink = try { Sink() } catch(failure:Throwable) { progress.finish();throw failure }
            progress.track(sink)
            val api = MpvNativeBridge
            val retirement = nativeAudioReleases.beginRelease()
            val handle = try { api.nativeCreate() } catch (failure: Throwable) {
                retirement.completeExceptionally(NativeOutputReleaseUncertain(failure))
                session.quarantine()
                MpvRetainedOwners.retain(sink)
                progress.fail(failure)
            }
            if (handle == 0L) {
                retirement.complete(Unit)
                runBestEffort { sink.close() }
                progress.finish()
                return@withContext false
            }
            try {
                    val options = linkedMapOf(
                        "vo" to "gpu-next", "gpu-api" to "vulkan", "gpu-context" to "androidvk",
                        "vulkan-device" to device, "hwdec" to hwdec, "hwdec-codecs" to "hevc",
                        "aid" to "no", "sid" to "no", "untimed" to "yes",
                        "video-sync" to "desync", "framedrop" to "no", "keep-open" to "no",
                        "idle" to "yes", "force-window" to "no", "sub-auto" to "no",
                        "target-prim" to "bt.709", "target-trc" to "srgb", "target-peak" to "100",
                        "vf" to filter,
                    )
                    if (options.any { (name,value) -> api.nativeSetOptionString(handle,name,value)<0 })
                        return@withContext false
                    progress.checkpoint()
                    if (api.nativeInitialize(handle)<0) return@withContext false
                    progress.checkpoint()
                    api.nativeAttachSurface(handle,sink.reader.surface)
                    if (api.nativeSetPropertyString(handle,"android-surface-size","320x180")<0 ||
                        api.nativeSetPropertyString(handle,"force-window","yes")<0 ||
                        api.nativeCommand(handle,arrayOf("loadfile",session.analysisPath(),"replace"))<0)
                        return@withContext false
                    val start = SystemClock.elapsedRealtime()
                    var last = start
                    var position = -1.0
                    while (true) {
                        progress.checkpoint()
                        currentCoroutineContext().ensureActive()
                        if (!session.valid()) return@withContext false
                        for (i in 0 until 128) {
                            when(api.nativePollEvent(handle)) {
                                0 -> break
                                1 -> return@withContext false
                                7 -> return@withContext api.nativeEndReason(handle)==0 &&
                                    api.nativePlaybackError(handle)>=0 && session.advance()
                            }
                        }
                        val next = api.nativeGetPropertyDouble(handle,"time-pos",-1.0)
                        val now = SystemClock.elapsedRealtime()
                        if (next>position) {
                            position=next;last=now
                            report?.invoke(api.nativeGetPropertyDouble(handle,"duration",-1.0)
                                .takeIf { it > 0.0 }?.let { (next/it).toFloat() })
                        }
                        if (now-last>STALL_MS || now-start>MAX_MS) return@withContext false
                        delay(25)
                    }
                    @Suppress("UNREACHABLE_CODE")
                    false
            } finally {
                // There is no event waiter for this handle. Destroy owns
                // the surface and stream shutdown; do not race a second stop.
                withContext(NonCancellable) {
                    try {
                        progress.cleanupStarted()
                        boundedNativeOperation(PREVIOUS_RELEASE_LIMIT_MS) { api.nativeDestroy(handle) }
                        retirement.complete(Unit)
                        runCatching { sink.close() }.onFailure { timber.log.Timber.w(it, "MPV analysis sink cleanup failed") }
                        progress.finish()
                    } catch (failure: Throwable) {
                        session.quarantine()
                        MpvRetainedOwners.retain(sink)
                        retirement.completeExceptionally(NativeOutputReleaseUncertain(failure))
                        progress.fail(failure)
                    }
                }
            }
        }

    suspend fun vlc(context: Context, session: HdrSceneSession, options: List<String>,
                    report: ((Float?) -> Unit)? = null): Boolean =
        withContext(Dispatchers.Main.immediate) {
            VlcNativeRetirement.ensureAvailable()
            // The owning controller already selected the VLC engine; this only rechecks it.
            VlcBackendAvailability.requireReady(context)
            val progress = HdrNativeProgress("VLC HDR offscreen",timeoutMs=60_000L)
            progress.track(session)
            val sink = try { Sink() } catch(failure:Throwable) { progress.finish();throw failure }
            progress.track(sink)
            val retirement = nativeAudioReleases.beginRelease()
            var library: LibVLC? = null
            var player: MediaPlayer? = null
            try {
                val lib = LibVLC(context, ArrayList(options + listOf("--no-audio", "--no-spu",
                    "--no-drop-late-frames", "--no-skip-frames", "--clock-jitter=0")))
                library = lib
                progress.track(lib)
                progress.checkpoint()
                val p = MediaPlayer(lib)
                player = p
                progress.track(p)
                progress.checkpoint()
                var terminal = false
                var error = false
                p.setEventListener { event ->
                    when (event.type) {
                        MediaPlayer.Event.EndReached, MediaPlayer.Event.Stopped -> terminal = true
                        MediaPlayer.Event.EncounteredError -> { terminal = true; error = true }
                    }
                }
                p.vlcVout.setVideoSurface(sink.reader.surface, null)
                p.vlcVout.attachViews()
                val media = Media(lib, Uri.fromFile(File(session.analysisPath())))
                try { p.media = media } finally { media.release() }
                p.play()
                val start = SystemClock.elapsedRealtime()
                var last = start
                var position = -1L
                var rateSet = false
                while (!terminal) {
                    progress.checkpoint()
                    currentCoroutineContext().ensureActive()
                    if (!session.valid() || VlcNativeRetirement.isQuarantined) return@withContext false
                    if (!rateSet && p.isPlaying) { p.setRate(4f); rateSet = true }
                    val now = SystemClock.elapsedRealtime()
                    val next = p.time
                    if (next > position) {
                        position = next; last = now
                        report?.invoke(p.length.takeIf { it > 0L }?.let { next.toFloat() / it })
                    }
                    if (now - last > STALL_MS || now - start > MAX_MS) return@withContext false
                    delay(50)
                }
                !error && session.advance()
            } finally {
                // Cancellation must not race native retirement or delete the backing file.
                withContext(NonCancellable) {
                    val lib = library
                    val p = player
                    try {
                        progress.cleanupStarted()
                        if (lib != null) {
                            if (p != null) {
                                VlcNativeRetirement.ensureAvailable()
                                p.setEventListener(null)
                                p.vlcVout.detachViews()
                                withContext(Dispatchers.IO) {
                                    VlcNativeRetirement.stop(p, lib, recoverable = false)
                                    progress.cleanupStarted()
                                    VlcNativeRetirement.release(p, lib, recoverable = false)
                                    progress.cleanupStarted()
                                    VlcNativeRetirement.releaseLibrary(p, lib, recoverable = false) { lib.release() }
                                }
                            } else withContext(Dispatchers.IO) {
                                VlcNativeRetirement.ensureAvailable()
                                boundedNativeOperation(15_000L) { lib.release() }
                                VlcNativeRetirement.ensureAvailable()
                            }
                        }
                        progress.finish()
                        retirement.complete(Unit)
                    } catch (failure: Throwable) {
                        session.quarantine()
                        if (lib != null) VlcNativeRetirement.quarantineAnalysis(p, lib, sink, failure)
                        retirement.completeExceptionally(NativeOutputReleaseUncertain(failure))
                        progress.fail(failure)
                    } finally {
                        if (!retirement.isCompletedExceptionally)
                            runCatching { sink.close() }.onFailure { timber.log.Timber.w(it, "VLC analysis sink cleanup failed") }
                    }
                }
            }
        }
}
