package com.ambient.tv.ui.display

import android.app.Activity
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.PixelFormat
import android.media.ImageWriter
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import com.ambient.tv.R
import com.ambient.tv.util.runBestEffort
import timber.log.Timber
import kotlin.random.Random

/**
 * Experiment: does the TV's own picture processing (sharpness, noise reduction, motion
 * smoothing) also act on pictures that do not come from a decoder?
 *
 * A TV applies that processing on its video path. Everything the app renders with the GPU
 * normally arrives as RGB graphics and bypasses it. This screen shows the same moving 720p
 * test picture at 24 fps in two ways, switched with OK:
 *  - video format: YUV 4:2:0 buffers, as a decoder would queue them
 *  - graphics format: RGBA buffers, as a GPU renderer queues them
 * The viewer changes the TV's picture settings and compares both modes. If they only act in
 * video format, a GPU renderer that outputs YUV could keep the TV's processing.
 *
 * Deliberately no Compose and no player code: one SurfaceView, one writer thread.
 */
class PictureProcessingTestActivity : Activity(), SurfaceHolder.Callback {
    private lateinit var surfaceView: SurfaceView
    private lateinit var label: TextView
    private val main = Handler(Looper.getMainLooper())
    private val hideLabel = Runnable { label.visibility = View.INVISIBLE }
    @Volatile private var videoFormat = true
    @Volatile private var writer: Thread? = null
    @Volatile private var running = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        surfaceView = SurfaceView(this).apply {
            holder.setFixedSize(PICTURE_WIDTH, PICTURE_HEIGHT)
            holder.addCallback(this@PictureProcessingTestActivity)
        }
        label = TextView(this).apply {
            setTextColor(Color.WHITE)
            setBackgroundColor(0xB0000000.toInt())
            textSize = 18f
            setPadding(32, 20, 32, 20)
        }
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(surfaceView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            addView(label, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = 48 })
        })
        showLabel(null)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_SPACE -> {
            if (event.repeatCount == 0) {
                videoFormat = !videoFormat
                restartWriter()
                showLabel(null)
            }
            true
        }
        else -> {
            if (keyCode != KeyEvent.KEYCODE_BACK) showLabel(null)
            super.onKeyDown(keyCode, event)
        }
    }

    /** The text leaves after a few seconds: an overlay can itself change how the TV composes. */
    private fun showLabel(error: String?) {
        label.text = error ?: getString(
            if (videoFormat) R.string.pq_test_mode_video else R.string.pq_test_mode_graphics) +
            "\n" + getString(R.string.pq_test_instructions)
        label.visibility = View.VISIBLE
        main.removeCallbacks(hideLabel)
        if (error == null) main.postDelayed(hideLabel, LABEL_MS)
    }

    override fun surfaceCreated(holder: SurfaceHolder) = restartWriter()
    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
    override fun surfaceDestroyed(holder: SurfaceHolder) = stopWriter()

    override fun onStop() {
        super.onStop()
        stopWriter()
        if (!isFinishing) finish()
    }

    private fun stopWriter() {
        running = false
        writer?.let { thread ->
            thread.interrupt()
            runBestEffort { thread.join(2_000) }
        }
        writer = null
    }

    private fun restartWriter() {
        stopWriter()
        val surface = surfaceView.holder.surface?.takeIf { it.isValid } ?: return
        val yuv = videoFormat
        running = true
        writer = Thread({ write(surface, yuv) }, "pq-test-writer").also { it.start() }
    }

    private fun write(surface: Surface, yuv: Boolean) {
        val format = if (yuv) ImageFormat.YUV_420_888 else PixelFormat.RGBA_8888
        var imageWriter: ImageWriter? = null
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) runBestEffort {
                surface.setFrameRate(FRAME_RATE, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)
            }
            imageWriter = ImageWriter.newInstance(surface, 3, format)
            val pattern = PictureTestPattern(PICTURE_WIDTH, PICTURE_HEIGHT)
            val frameNs = (1_000_000_000.0 / FRAME_RATE).toLong()
            var next = System.nanoTime()
            var frame = 0
            var logged = false
            while (running) {
                val image = imageWriter.dequeueInputImage()
                try {
                    val planes = image.planes
                    if (!logged) {
                        logged = true
                        Timber.i("PQ test mode=%s format=0x%x size=%dx%d planes=%s", if (yuv) "video-yuv" else "graphics-rgba",
                            image.format, image.width, image.height,
                            planes.joinToString { "row=${it.rowStride}/pixel=${it.pixelStride}" })
                    }
                    val shift = (frame * SCROLL_PER_FRAME) % pattern.period
                    if (yuv) {
                        pattern.writeLuma(planes[0].buffer, planes[0].rowStride, image.height, shift)
                        for (index in 1 until planes.size) pattern.writeNeutralChroma(planes[index].buffer)
                    } else {
                        pattern.writeRgba(planes[0].buffer, planes[0].rowStride, image.height, shift)
                    }
                    image.timestamp = next
                } catch (failure: Throwable) {
                    image.close()
                    throw failure
                }
                imageWriter.queueInputImage(image)
                frame++
                next += frameNs
                val wait = next - System.nanoTime()
                if (wait > 0) Thread.sleep(wait / 1_000_000, (wait % 1_000_000).toInt())
                else if (wait < -frameNs * 4) next = System.nanoTime()
            }
        } catch (_: InterruptedException) {
            // Stopped or switched.
        } catch (failure: Throwable) {
            if (running) {
                Timber.w(failure, "PQ test mode=%s failed", if (yuv) "video-yuv" else "graphics-rgba")
                val message = getString(if (yuv) R.string.pq_test_video_unsupported else R.string.pq_test_failed)
                main.post { if (!isFinishing) showLabel(message) }
            }
        } finally {
            runBestEffort { imageWriter?.close() }
        }
    }

    private companion object {
        /** Below the panel resolution on purpose, so the TV's scaler and sharpening have work to do. */
        const val PICTURE_WIDTH = 1280
        const val PICTURE_HEIGHT = 720
        const val FRAME_RATE = 24f
        /** Fast enough that 24 fps on a 60 Hz panel visibly judders without motion smoothing. */
        const val SCROLL_PER_FRAME = 10
        const val LABEL_MS = 8_000L
    }
}

/**
 * The test picture as luma rows that repeat every [period] pixels, so a frame is written with
 * one bulk copy per row at a moving offset. Top third: bright bars on dark (motion judder).
 * Middle: one-pixel detail (sharpness and scaling). Bottom: grain on mid grey (noise reduction).
 */
internal class PictureTestPattern(private val width: Int, private val height: Int) {
    val period = 256
    private val rowWidth = width + period
    private val lumaRows: Array<ByteArray>
    private val rgbaRows: Array<ByteArray>
    private val neutral = ByteArray(4096) { 128.toByte() }

    init {
        val random = Random(7)
        // The grain tile repeats with the period so the scroll stays seamless.
        val grain = Array(GRAIN_ROWS) { ByteArray(period) { (128 + random.nextInt(-28, 29)).toByte() } }
        lumaRows = Array(ROW_KINDS) { kind ->
            ByteArray(rowWidth) { x ->
                val phase = x % period
                when {
                    kind == KIND_BARS -> if (phase < 24 || phase in 128 until 136) 235.toByte() else 24.toByte()
                    kind == KIND_DETAIL_A -> if (phase % 2 == 0) 220.toByte() else 40.toByte()
                    kind == KIND_DETAIL_B -> if (phase % 2 == 0) 40.toByte() else 220.toByte()
                    else -> grain[kind - KIND_GRAIN][phase]
                }
            }
        }
        rgbaRows = Array(ROW_KINDS) { kind ->
            ByteArray(rowWidth * 4).also { row ->
                for (x in 0 until rowWidth) {
                    // Video luma is limited range (16..235); graphics are full range.
                    val full = (((lumaRows[kind][x].toInt() and 0xFF) - 16) * 255 / 219).coerceIn(0, 255).toByte()
                    row[x * 4] = full; row[x * 4 + 1] = full; row[x * 4 + 2] = full; row[x * 4 + 3] = 0xFF.toByte()
                }
            }
        }
    }

    internal fun rowKind(y: Int): Int = when {
        y < height / 3 -> KIND_BARS
        y < height * 2 / 3 -> if (y % 2 == 0) KIND_DETAIL_A else KIND_DETAIL_B
        else -> KIND_GRAIN + y % GRAIN_ROWS
    }

    fun writeLuma(buffer: java.nio.ByteBuffer, rowStride: Int, rows: Int, shift: Int) =
        writeRows(buffer, rowStride, rows, lumaRows, shift, 1)

    fun writeRgba(buffer: java.nio.ByteBuffer, rowStride: Int, rows: Int, shift: Int) =
        writeRows(buffer, rowStride, rows, rgbaRows, shift, 4)

    private fun writeRows(buffer: java.nio.ByteBuffer, rowStride: Int, rows: Int, source: Array<ByteArray>, shift: Int, bytesPerPixel: Int) {
        val limit = buffer.limit()
        for (y in 0 until minOf(rows, height)) {
            val start = y * rowStride
            val length = minOf(width * bytesPerPixel, rowStride, limit - start)
            if (length <= 0) break
            buffer.position(start)
            buffer.put(source[rowKind(y)], (shift % period) * bytesPerPixel, length)
        }
    }

    /** Grey: U and V at 128, whether the planes are separate or interleaved. */
    fun writeNeutralChroma(buffer: java.nio.ByteBuffer) {
        buffer.position(0)
        while (buffer.hasRemaining()) buffer.put(neutral, 0, minOf(neutral.size, buffer.remaining()))
    }

    private companion object {
        const val KIND_BARS = 0
        const val KIND_DETAIL_A = 1
        const val KIND_DETAIL_B = 2
        const val KIND_GRAIN = 3
        const val GRAIN_ROWS = 16
        const val ROW_KINDS = KIND_GRAIN + GRAIN_ROWS
    }
}
