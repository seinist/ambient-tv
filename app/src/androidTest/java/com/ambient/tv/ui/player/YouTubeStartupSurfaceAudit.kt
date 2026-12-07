package com.ambient.tv.ui.player

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.Surface
import android.view.SurfaceView
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Captured on main, then revalidated on main when PixelCopy returns. */
internal data class YouTubeStartupSurfaceTarget(
    val handle: PlaybackHandle,
    val generation: Long,
    val view: SurfaceView,
    val surface: Surface,
    val traceStartedNs: Long,
    val output: String,
) {
    fun sameSource(other: YouTubeStartupSurfaceTarget): Boolean =
        handle === other.handle && generation == other.generation && view === other.view &&
            surface === other.surface && traceStartedNs == other.traceStartedNs && output == other.output
}

internal data class YouTubeStartupSurfaceEvidence(
    val target: YouTubeStartupSurfaceTarget,
    val observedAtNs: Long,
) {
    val upperBoundMs: Long get() = (observedAtNs - target.traceStartedNs) / 1_000_000L
}

private data class StartupSurfaceSample(
    val target: YouTubeStartupSurfaceTarget,
    val pixels: IntArray,
    val observedAtNs: Long,
)

/**
 * Instrumentation only: sample the real video SurfaceView (not the OSD or audio clock).
 * PixelCopy reads its latest queued buffer, not the physical panel's present fence.
 * The second matching, moving fixture sample is a conservative observation deadline,
 * not a measurement of the first frame's exact timestamp. Never use this as a runtime gate.
 */
internal fun awaitYouTubeStartupSurfaceMotion(
    timeoutMs: Long = 75_000L,
    currentTarget: () -> YouTubeStartupSurfaceTarget?,
): YouTubeStartupSurfaceEvidence {
    val main = Handler(Looper.getMainLooper())
    check(Looper.myLooper() !== main.looper)
    val deadline = android.os.SystemClock.elapsedRealtime() + timeoutMs
    var previous: StartupSurfaceSample? = null
    while (android.os.SystemClock.elapsedRealtime() < deadline) {
        val sample = copyStartupSurfaceSample(main, currentTarget)
        if (sample != null && previous != null && previous.target.sameSource(sample.target) &&
            sample.observedAtNs >= previous.observedAtNs &&
            youtubeStartupMotionEvidence(previous.pixels, sample.pixels)) {
            return YouTubeStartupSurfaceEvidence(sample.target, sample.observedAtNs)
        }
        // Never compare across surface recreation, source replacement, errors or lost ownership.
        previous = sample
        Thread.sleep(150)
    }
    error("No moving fixture pixels on a current YouTube video surface; no startup timing asserted")
}

private fun copyStartupSurfaceSample(
    main: Handler,
    currentTarget: () -> YouTubeStartupSurfaceTarget?,
): StartupSurfaceSample? {
    val done = CountDownLatch(1)
    val result = AtomicReference<Result<StartupSurfaceSample?>>()
    fun complete(value: Result<StartupSurfaceSample?>) {
        result.set(value)
        done.countDown()
    }
    check(main.post {
        val target = try { currentTarget() } catch (failure: Throwable) {
            complete(Result.failure(failure))
            return@post
        }
        if (target == null) {
            complete(Result.success(null))
            return@post
        }
        val bitmap = try { Bitmap.createBitmap(32, 24, Bitmap.Config.ARGB_8888) } catch (failure: Throwable) {
            complete(Result.failure(failure))
            return@post
        }
        try {
            PixelCopy.request(target.view, bitmap, { code ->
                val observed = System.nanoTime()
                val value = runCatching {
                    if (code != PixelCopy.SUCCESS || currentTarget()?.sameSource(target) != true) null
                    else {
                        val pixels = IntArray(bitmap.width * bitmap.height)
                        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                        StartupSurfaceSample(target, pixels, observed)
                    }
                }
                bitmap.recycle()
                complete(value)
            }, main)
        } catch (_: IllegalArgumentException) {
            // The producer can retire a Surface between the validity check and the request.
            bitmap.recycle()
            complete(Result.success(null))
        } catch (failure: Throwable) {
            bitmap.recycle()
            complete(Result.failure(failure))
        }
    })
    // Abort the audit rather than enqueueing a second copy while one is outstanding.
    // A late callback still owns and recycles its bitmap.
    check(done.await(3, TimeUnit.SECONDS)) { "Startup PixelCopy/main callback timed out" }
    return result.get().getOrThrow()
}
