package com.ambient.tv.ui.common.shadertoy

import android.app.ActivityManager
import android.content.Context
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.ambient.tv.R
import com.ambient.tv.ui.common.projectm.VisualizerPresetNameOverlay
import com.ambient.tv.ui.performance.LocalPerformanceProfile
import com.ambient.tv.ui.player.backend.AudioPcmSink
import com.ambient.tv.ui.player.backend.AudioSpectrumAnalyzer
import com.ambient.tv.ui.player.backend.NativePcmTap
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

object ShadertoyAvailability {
    /** Shadertoy programs are GLSL ES 3.00: the device needs OpenGL ES 3.0. */
    fun isSupported(context: Context): Boolean =
        (context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)
            ?.deviceConfigurationInfo?.reqGlEsVersion?.let { it >= 0x30000 } == true
}

private class PreparedShader(val key: String, val spec: ShadertoyProgramSpec, val generation: Long)

/**
 * Shadertoy audio visualizer, the counterpart of projectM's: [analyzer] feeds Media3 and Spotify
 * PCM; [nativeAudioSource] reads VLC (1) or MPV (2) through the APK's PCM tap.
 */
@Composable
fun ShadertoyVisualizer(
    analyzer: AudioSpectrumAnalyzer?,
    showControls: Boolean,
    modifier: Modifier = Modifier,
    browser: ShadertoyBrowser = LocalShadertoyBrowser.current ?: rememberShadertoyBrowser(),
    nativeAudioSource: Int = 0,
) {
    val performance = LocalPerformanceProfile.current
    val throttled = performance.throttleProjectM
    val lifecycleOwner = LocalLifecycleOwner.current
    var resumed by remember(lifecycleOwner) { mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    var glView by remember { mutableStateOf<GLSurfaceView?>(null) }
    var viewSize by remember { mutableStateOf(IntSize.Zero) }
    val audio = remember { ShadertoyAudioTexture() }
    val adaptive = remember { ShadertoyAdaptiveResolution() }
    val prepared = remember { AtomicReference<PreparedShader?>(null) }
    val generation = remember { AtomicLong() }
    val released = remember { AtomicBoolean(false) }
    val nativeSource = remember { AtomicReference<NativePcmTap.Reader?>(null) }
    var renderLines by remember { mutableIntStateOf(0) }
    val refreshRate = glView?.display?.refreshRate?.takeIf { it.isFinite() && it >= 24f } ?: 60f
    val targetFps = minOf(if (throttled) 30 else browser.fps, refreshRate.roundToInt())
    val currentFps = rememberUpdatedState(targetFps)
    val pacedRendering = targetFps < refreshRate.roundToInt() - 1
    val autoResolution = browser.resolutionKey == ShadertoyResolution.AUTO
    val currentAuto = rememberUpdatedState(autoResolution && resumed)
    val currentBrowser = rememberUpdatedState(browser)
    val displayLines = glView?.display?.mode?.let { minOf(it.physicalWidth, it.physicalHeight) } ?: 0
    val maxLines = ShadertoyResolution.maxLines(browser.resolutionKey, displayLines, throttled)
    val currentMaxLines = rememberUpdatedState(maxLines)

    val choices = browser.presets()
    // A changed filter or deletion can remove the current preset even when the list size stays
    // the same. A manual lock survives filtering, but never deletion.
    LaunchedEffect(browser, browser.loaded, choices, browser.locked, browser.pendingRevision) {
        if (!browser.loaded) return@LaunchedEffect
        val selected = browser.initialPreset()?.key
        if (selected != browser.currentKey) {
            browser.failedKey = null
            browser.currentKey = selected
        }
    }

    // Only this effect publishes programs. A new selection cancels any in-flight disk read.
    LaunchedEffect(browser, browser.currentKey, browser.pendingRevision) {
        val key = browser.currentKey
        val id = generation.incrementAndGet()
        val spec = key?.let { browser.spec(it) }
        if (browser.currentKey != key || generation.get() != id) return@LaunchedEffect
        if (key == null || spec == null) {
            prepared.set(null)
            if (key != null) browser.markFailed(key)
        } else {
            if (browser.resolutionKey == ShadertoyResolution.AUTO)
                renderLines = adaptive.start(key, currentMaxLines.value, browser.preset(key)?.load ?: 2)
            prepared.set(PreparedShader(key, spec, id))
        }
        glView?.requestRender()
    }

    // The rotation and failure recovery share one cancellable timer. A single preset need not
    // be compiled again at every interval, and a user selection always takes precedence.
    LaunchedEffect(browser, choices, browser.currentKey, browser.failedKey, browser.intervalSeconds, browser.locked, resumed) {
        val key = browser.currentKey ?: return@LaunchedEffect
        if (choices.isEmpty() || !resumed || browser.locked) return@LaunchedEffect
        delay(if (browser.failedKey == key) 1_500L else browser.intervalSeconds.coerceIn(10, 600) * 1000L)
        if (!browser.locked && browser.currentKey == key) {
            browser.nextPreset()?.takeIf { it.key != key }?.let {
                browser.failedKey = null
                browser.currentKey = it.key
            }
        }
    }

    LaunchedEffect(autoResolution, maxLines) {
        renderLines = if (autoResolution) {
            adaptive.start(browser.currentKey ?: "", maxLines, browser.preset(browser.currentKey)?.load ?: 2)
        } else maxLines
    }
    LaunchedEffect(renderLines) { browser.renderLines = renderLines }

    LaunchedEffect(glView, viewSize, renderLines) {
        val view = glView ?: return@LaunchedEffect
        val metrics = view.resources.displayMetrics
        val size = ShadertoyResolution.bufferSize(renderLines, viewSize.width, viewSize.height, metrics.widthPixels, metrics.heightPixels)
        if (size == null) view.holder.setSizeFromLayout() else view.holder.setFixedSize(size.first, size.second)
    }

    DisposableEffect(lifecycleOwner, glView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    resumed = true
                    glView?.onResume()
                }
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> {
                    resumed = false
                    glView?.onPause()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        resumed = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        if (resumed) glView?.onResume() else glView?.onPause()
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Media3 and Spotify: the analyzer's PCM sink. Never blocks the audio thread.
    DisposableEffect(analyzer, resumed) {
        val sink = AudioPcmSink { samples -> audio.pushStereo(samples) }
        if (resumed) analyzer?.addPcmSink(sink)
        onDispose { analyzer?.removePcmSink(sink) }
    }

    // VLC and MPV: their decoded PCM through the APK's native tap, read on the GL thread.
    DisposableEffect(nativeAudioSource, resumed) {
        val reader = if (resumed) NativePcmTap.attach(nativeAudioSource) else null
        nativeSource.set(reader)
        onDispose {
            nativeSource.compareAndSet(reader, null)
            reader?.close()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            released.set(true)
            val view = glView
            view?.queueEvent { (view.tag as? ShadertoyGlState)?.release() }
            view?.onPause()
            audio.reset()
        }
    }

    Box(modifier.background(Color.Black)) {
        AndroidView(
            modifier = Modifier.fillMaxSize().onSizeChanged { viewSize = it },
            factory = { ctx ->
                GLSurfaceView(ctx).apply {
                    glView = this
                    setEGLContextClientVersion(3)
                    setEGLConfigChooser(8, 8, 8, 8, 0, 0)
                    preserveEGLContextOnPause = true
                    val view = this
                    val state = ShadertoyGlState(audio, nativeSource)
                    tag = state
                    setRenderer(object : GLSurfaceView.Renderer {
                        override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
                            // A new context: everything of the old one is gone.
                            state.contextCreated()
                        }

                        override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
                            adaptive.resetTiming()
                            adaptive.hold(System.nanoTime() + 1_000_000_000L)
                            state.resize(width, height)
                        }

                        override fun onDrawFrame(gl: GL10?) {
                            if (released.get()) return
                            val next = prepared.get()
                            if (next == null) {
                                state.clearProgram()
                            } else if (next.generation != state.generation) {
                                val error = state.load(next.key, next.generation, next.spec) { input ->
                                    currentBrowser.value.image(next.key, input)
                                }
                                adaptive.hold(System.nanoTime() + 1_500_000_000L)
                                if (error != null) {
                                    timber.log.Timber.w("Shadertoy %s failed: %s", next.key, error)
                                    view.post {
                                        if (!released.get() && next.generation == generation.get() &&
                                            currentBrowser.value.currentKey == next.key
                                        ) currentBrowser.value.markFailed(next.key)
                                    }
                                }
                            }
                            state.draw(currentFps.value)
                            if (currentAuto.value && next != null && state.hasProgram) {
                                adaptive.observe(System.nanoTime(), currentFps.value)?.let { lines ->
                                    view.post {
                                        if (!released.get() && currentAuto.value && next.generation == generation.get())
                                            renderLines = lines.coerceAtMost(currentMaxLines.value)
                                    }
                                }
                            }
                        }
                    })
                    renderMode = if (pacedRendering) GLSurfaceView.RENDERMODE_WHEN_DIRTY else GLSurfaceView.RENDERMODE_CONTINUOUSLY
                }
            },
        )

        LaunchedEffect(glView, pacedRendering, resumed, targetFps) {
            val view = glView ?: return@LaunchedEffect
            view.renderMode = if (pacedRendering || !resumed) GLSurfaceView.RENDERMODE_WHEN_DIRTY else GLSurfaceView.RENDERMODE_CONTINUOUSLY
            if (!pacedRendering || !resumed) return@LaunchedEffect
            // Align requests with display frames, keep fractional cadence and avoid catch-up bursts.
            val period = 1_000_000_000L / targetFps
            var next = 0L
            while (true) {
                withFrameNanos { now ->
                    if (next == 0L || now + 500_000L >= next) {
                        view.requestRender()
                        next = if (next == 0L || now - next >= period) now + period else next + period
                    }
                }
            }
        }

        val current = browser.preset(browser.currentKey)
        when {
            browser.loaded && current == null && choices.isEmpty() -> Text(
                stringResource(if (browser.hasBuiltIns || browser.filter != ShadertoySettings.FILTER_ALL) R.string.shadertoy_no_presets
                    else R.string.shadertoy_no_builtin_presets),
                modifier = Modifier.align(Alignment.Center).widthIn(max = 560.dp).padding(24.dp),
                color = Color.White.copy(alpha = 0.75f),
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center,
            )
            browser.failedKey != null && browser.failedKey == browser.currentKey -> Text(
                stringResource(R.string.shadertoy_compile_failed, current?.name.orEmpty()),
                modifier = Modifier.align(Alignment.Center).widthIn(max = 560.dp).padding(24.dp),
                color = Color.White.copy(alpha = 0.75f),
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center,
            )
            else -> VisualizerPresetNameOverlay(
                key = current?.key,
                name = current?.let { preset -> if (preset.author.isBlank()) preset.name else "${preset.name} · ${preset.author}" },
                enabled = browser.showPresetName,
                modifier = Modifier.align(Alignment.TopCenter)
                    .padding(horizontal = 24.dp)
                    .padding(top = if (showControls) 80.dp else 24.dp),
            )
        }
    }
}

/** GL-thread state of one visualizer surface. */
private class ShadertoyGlState(
    private val audio: ShadertoyAudioTexture,
    private val nativeSource: AtomicReference<NativePcmTap.Reader?>,
) {
    var generation = -1L
        private set
    private var program: ShadertoyProgram? = null
    private var audioTexture = 0
    private var keyboardTexture = 0
    private var halfFloat = false
    private var width = 0
    private var height = 0
    private var started = 0L
    private var lastFrame = 0L
    private var audioUploaded = false
    private val bytes = ByteArray(ShadertoyAudioTexture.SIZE)
    private val upload = ByteBuffer.allocateDirect(ShadertoyAudioTexture.SIZE).order(ByteOrder.nativeOrder())
    private val pcm = FloatArray(4096)

    fun contextCreated() {
        // Objects of a lost context are invalid; never delete their names in the new one.
        program = null
        generation = -1L
        audioTexture = ShadertoyProgram.createDataTexture(ShadertoyAudioTexture.BANDS, 2)
        if (!audioUploaded) bytes.fill(128.toByte(), ShadertoyAudioTexture.BANDS)
        upload.clear()
        upload.put(bytes)
        ShadertoyProgram.uploadAudio(audioTexture, upload)
        keyboardTexture = ShadertoyProgram.createDataTexture(256, 3)
        halfFloat = ShadertoyProgram.halfFloatBuffers()
    }

    fun resize(newWidth: Int, newHeight: Int) {
        width = newWidth
        height = newHeight
        if (program?.resize(width, height, halfFloat) == false) {
            // Retry once through load(), which reports the failure to the active browser.
            clearProgram()
        }
    }

    val hasProgram: Boolean get() = program != null

    fun clearProgram() {
        program?.release()
        program = null
        generation = -1L
    }

    /** Builds [spec]; returns the compile error, or null when it runs. */
    fun load(key: String, id: Long, spec: ShadertoyProgramSpec, image: (ShadertoyInput.Image) -> android.graphics.Bitmap?): String? {
        generation = id
        program?.release()
        program = null
        started = System.nanoTime()
        lastFrame = 0L
        return try {
            program = ShadertoyProgram.create(spec, image).also {
                if (!it.resize(width, height, halfFloat)) {
                    it.release()
                    return "Cannot allocate shader buffers"
                }
            }
            null
        } catch (error: ShadertoyCompileException) {
            error.message
        } catch (error: Exception) {
            timber.log.Timber.w(error, "Shadertoy %s failed to load", key)
            error.message ?: error.javaClass.simpleName
        }
    }

    fun draw(fps: Int) {
        val source = nativeSource.get()
        if (source != null) {
            val frames = source.read(pcm)
            if (frames > 0) audio.pushStereo(pcm, frames)
        }
        val current = program
        if (current == null || width <= 0 || height <= 0) {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glClearColor(0f, 0f, 0f, 1f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            return
        }
        if (current.usesAudio && audio.render(bytes)) {
            audioUploaded = true
            upload.clear()
            upload.put(bytes)
            ShadertoyProgram.uploadAudio(audioTexture, upload)
        }
        val now = System.nanoTime()
        val delta = if (lastFrame == 0L) 1f / fps else ((now - lastFrame) / 1e9f).coerceIn(0f, 0.25f)
        lastFrame = now
        current.draw(((now - started) / 1e9).toFloat(), delta, fps.toFloat(), audioTexture, keyboardTexture)
    }

    fun release() {
        program?.release()
        program = null
        if (audioTexture != 0) GLES30.glDeleteTextures(2, intArrayOf(audioTexture, keyboardTexture), 0)
        audioTexture = 0
        keyboardTexture = 0
    }
}
