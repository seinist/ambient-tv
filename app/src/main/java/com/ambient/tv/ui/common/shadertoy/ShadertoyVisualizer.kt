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
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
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
 * PCM; [nativeAudioSource] reads VLC (1) or MPV (2) through projectM's native tap.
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
    val nativeSource = remember { AtomicInteger(0) }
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

    // Effects started earlier call this too: read live values, never captured ones.
    suspend fun load(key: String) {
        val browser = currentBrowser.value
        val id = generation.incrementAndGet()
        val spec = browser.spec(key)
        if (generation.get() != id) return
        browser.currentKey = key
        if (spec == null) {
            browser.markFailed(key)
            return
        }
        if (browser.failedKey == key) browser.failedKey = null
        prepared.set(PreparedShader(key, spec, id))
        if (currentBrowser.value.resolutionKey == ShadertoyResolution.AUTO)
            renderLines = adaptive.start(key, currentMaxLines.value, browser.preset(key)?.load ?: 2)
        glView?.requestRender()
    }

    LaunchedEffect(browser, browser.pendingRevision, browser.loaded) {
        if (!browser.loaded) return@LaunchedEffect
        val pending = browser.consumePending()
        when {
            pending != null -> load(pending)
            prepared.get()?.key != browser.currentKey || browser.currentKey == null ->
                browser.initialPreset()?.let { load(it.key) }
        }
    }

    // A shader that did not compile: the rotation moves on, a chosen one stays and says so.
    LaunchedEffect(browser.failedKey, browser.locked) {
        val failed = browser.failedKey ?: return@LaunchedEffect
        if (failed != browser.currentKey || browser.locked) return@LaunchedEffect
        delay(1_500)
        browser.nextPreset()?.takeIf { it.key != failed }?.let { load(it.key) }
    }

    LaunchedEffect(browser, browser.presets().size, browser.intervalSeconds, browser.locked, resumed) {
        if (browser.presets().isEmpty() || !resumed || browser.locked) return@LaunchedEffect
        while (true) {
            delay(browser.intervalSeconds.coerceIn(10, 600) * 1000L)
            if (!browser.locked) browser.nextPreset()?.let { load(it.key) }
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
        val attached = resumed && nativeAudioSource != 0 && com.ambient.tv.ui.player.backend.NativePcmTap.attach(nativeAudioSource)
        nativeSource.set(if (attached) nativeAudioSource else 0)
        onDispose {
            nativeSource.set(0)
            if (attached) com.ambient.tv.ui.player.backend.NativePcmTap.detach(nativeAudioSource)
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
                            prepared.get()?.let { next ->
                                if (next.generation != state.generation) {
                                    val error = state.load(next.key, next.generation, next.spec) { input ->
                                        currentBrowser.value.image(next.key, input)
                                    }
                                    adaptive.hold(System.nanoTime() + 1_500_000_000L)
                                    if (error != null) {
                                        timber.log.Timber.w("Shadertoy %s does not compile: %s", next.key, error)
                                        view.post { if (!released.get()) currentBrowser.value.markFailed(next.key) }
                                    }
                                }
                            }
                            state.draw(currentFps.value)
                            if (currentAuto.value) {
                                adaptive.observe(System.nanoTime(), currentFps.value)?.let { lines ->
                                    val capped = lines.coerceAtMost(currentMaxLines.value)
                                    view.post { if (!released.get()) renderLines = capped }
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
            browser.loaded && browser.presets().isEmpty() -> Text(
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
    private val nativeSource: AtomicInteger,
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
    private val bytes = ByteArray(ShadertoyAudioTexture.SIZE)
    private val upload = ByteBuffer.allocateDirect(ShadertoyAudioTexture.SIZE).order(ByteOrder.nativeOrder())
    private val pcm = FloatArray(8192)

    fun contextCreated() {
        // Objects of a lost context are invalid; never delete their names in the new one.
        program = null
        generation = -1L
        audioTexture = ShadertoyProgram.createDataTexture(ShadertoyAudioTexture.BANDS, 2)
        keyboardTexture = ShadertoyProgram.createDataTexture(256, 3)
        halfFloat = ShadertoyProgram.halfFloatBuffers()
    }

    fun resize(newWidth: Int, newHeight: Int) {
        width = newWidth
        height = newHeight
        program?.resize(width, height, halfFloat)
    }

    /** Builds [spec]; returns the compile error, or null when it runs. */
    fun load(key: String, id: Long, spec: ShadertoyProgramSpec, image: (ShadertoyInput.Image) -> android.graphics.Bitmap?): String? {
        generation = id
        program?.release()
        program = null
        started = System.nanoTime()
        lastFrame = 0L
        return try {
            program = ShadertoyProgram.create(spec, image).also { it.resize(width, height, halfFloat) }
            null
        } catch (error: ShadertoyCompileException) {
            error.message
        } catch (error: RuntimeException) {
            timber.log.Timber.w(error, "Shadertoy %s failed to load", key)
            error.message ?: error.javaClass.simpleName
        }
    }

    fun draw(fps: Int) {
        val source = nativeSource.get()
        if (source != 0) {
            val frames = com.ambient.tv.ui.player.backend.NativePcmTap.read(source, pcm)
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
