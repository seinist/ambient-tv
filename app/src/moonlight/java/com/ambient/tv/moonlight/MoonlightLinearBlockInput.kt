package com.ambient.tv.moonlight

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import androidx.annotation.RequiresApi
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** The renderer can reference this contract even on Android versions below API 30. */
internal interface MoonlightBlockInput {
    fun configure(format: MediaFormat, surface: Surface)
    fun startOutput()
    fun queue(length: Int, timestamp: Long, flags: Int, timeoutUs: Long, fill: (ByteBuffer) -> Boolean): Boolean
    fun close(): Boolean
}

/**
 * One callback owner per decoder generation. Only input indices cross threads;
 * the native picture view is filled synchronously before the JNI callback returns.
 */
@RequiresApi(30)
internal class MoonlightLinearBlockInput(
    private val decoder: MediaCodec,
    codecName: String,
    pacing: String,
    fps: Int,
    private val onFormat: (MediaFormat) -> Unit,
    private val onReleased: (Long) -> Unit,
    private val onFailure: () -> Unit,
) : MoonlightBlockInput {
    private val names = arrayOf(codecName)
    private val indices = ArrayBlockingQueue<Int>(64)
    private val thread = HandlerThread("moonlight-linear-block").apply { start() }
    private val handler = Handler(thread.looper)
    private val closing = AtomicBoolean(false)
    private val active = AtomicBoolean(false)
    private val failed = AtomicBoolean(false)
    private val notified = AtomicBoolean(false)
    // Only the callback looper accesses this flag. Never retain OutputFrame.format
    // beyond releaseOutputBuffer: Android limits its lifetime to the owned slot.
    private var formatDelivered = false
    private val pacer = MoonlightFramePacer(pacing, fps)

    private fun fail() {
        failed.set(true)
        notifyFailure()
    }

    private fun notifyFailure() {
        if (!closing.get() && failed.get() && active.get() && notified.compareAndSet(false, true)) onFailure()
    }

    override fun configure(format: MediaFormat, surface: Surface) {
        // Probe allocation/mapping as well as advertised codec compatibility.
        val probe = checkNotNull(MediaCodec.LinearBlock.obtain(4096, names)) {
            "Codec cannot allocate a LinearBlock for the compatibility probe"
        }
        try {
            val mapped = probe.map()
            check(!mapped.isReadOnly && mapped.isDirect && mapped.capacity() >= 4096)
        } finally { probe.recycle() }
        decoder.setCallback(object : MediaCodec.Callback() {
            override fun onInputBufferAvailable(codec: MediaCodec, index: Int) {
                if (!closing.get() && !indices.offer(index)) fail()
            }
            override fun onOutputBufferAvailable(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
                if (closing.get()) return
                try {
                    // Block-model output carries its metadata in OutputFrame. CTS
                    // uses the hardware-buffer presence to identify a video picture.
                    // Close the temporary Java handle without mapping or copying it.
                    val frame = codec.getOutputFrame(index)
                    val pts = frame.presentationTimeUs
                    val flags = frame.flags
                    val hardware = frame.hardwareBuffer
                    val hasPicture = hardware != null
                    hardware?.close()
                    // A Surface decoder yields graphic frames. getLinearBlock() throws
                    // on graphic output, so never probe the other storage type here.
                    if (active.get() && hasPicture && (!formatDelivered || frame.changedKeys.isNotEmpty())) {
                        pacer.reset()
                        onFormat(frame.format)
                        formatDelivered = true
                    }
                    val render = active.get() && !failed.get() && hasPicture &&
                        flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0
                    if (render) {
                        codec.releaseOutputBuffer(index, pacer.presentationTime(System.nanoTime()))
                        onReleased(pts)
                    } else codec.releaseOutputBuffer(index, false)
                } catch (_: Exception) { fail() }
            }
            override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) {
                if (!closing.get()) {
                    pacer.reset()
                    // The next actual graphic frame delivers its own format synchronously.
                    formatDelivered = false
                }
            }
            override fun onError(codec: MediaCodec, e: MediaCodec.CodecException) { fail() }
        }, handler)
        decoder.configure(format, surface, null, MediaCodec.CONFIGURE_FLAG_USE_BLOCK_MODEL)
    }

    override fun startOutput() {
        active.set(true)
        notifyFailure()
    }

    override fun queue(length: Int, timestamp: Long, flags: Int, timeoutUs: Long,
              fill: (ByteBuffer) -> Boolean): Boolean {
        if (closing.get() || failed.get() || !active.get() || length <= 0) return false
        var index: Int? = null
        var submitted = false
        var block: MediaCodec.LinearBlock? = null
        try {
            index = indices.poll(timeoutUs.coerceAtLeast(0), TimeUnit.MICROSECONDS) ?: return false
            if (closing.get() || failed.get()) return false
            val acquired = MediaCodec.LinearBlock.obtain(length, names) ?: run {
                // Android's allocator is nullable. Treat exhaustion as an experimental
                // decoder failure and let the existing conservative reconnect handle it.
                fail()
                return false
            }
            block = acquired
            val mapped = acquired.map()
            if (mapped.isReadOnly || mapped.capacity() < length || !mapped.isDirect) {
                fail()
                return false
            }
            mapped.clear()
            if (!fill(mapped)) return false
            // Use CONFIG/EOS only; the bitstream carries IDR, and codecs need not use the key-frame input flag.
            val queueFlags = flags and (MediaCodec.BUFFER_FLAG_CODEC_CONFIG or MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            // From here the slot's ownership is uncertain on failure; never reinsert it.
            submitted = true
            decoder.getQueueRequest(index).setLinearBlock(acquired, 0, length)
                .setPresentationTimeUs(timestamp).setFlags(queueFlags).queue()
            return true
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return false
        } catch (_: Exception) {
            fail()
            return false
        } finally {
            // The framework retains the queued memory until the codec releases it.
            try { block?.recycle() } catch (_: Exception) { fail() }
            if (!submitted && index != null && !closing.get() && !failed.get() && !indices.offer(index)) fail()
        }
    }

    /** Must succeed before the owner can stop or release MediaCodec. */
    override fun close(): Boolean {
        closing.set(true)
        active.set(false)
        thread.quitSafely()
        if (Thread.currentThread() === thread) return false
        try { thread.join(1500) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
        if (thread.isAlive) return false
        indices.clear()
        return true
    }
}
