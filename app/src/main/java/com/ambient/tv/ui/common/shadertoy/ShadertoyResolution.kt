package com.ambient.tv.ui.common.shadertoy

import kotlin.math.roundToInt

/**
 * Render size of the Shadertoy visualizer. Shadertoy programs cost per pixel (many ray-march a
 * scene for each one), so the picture renders at fewer lines than the display and the compositor
 * scales it up, as Kodi's add-on does. Keys are vertical lines; "auto" adapts to the shader.
 */
object ShadertoyResolution {
    const val AUTO = "auto"
    private val explicitLines = listOf(360, 540, 720, 1080, 1440, 2160)
    val keys: List<String> = listOf(AUTO) + explicitLines.map(Int::toString)
    /** Steps of the automatic choice, from cheapest. */
    internal val autoSteps = listOf(360, 450, 540, 720, 900, 1080)
    internal const val AUTO_START = 540

    /** First Auto size for a preset of [load] 1 (light) to 4 (heavy), before it is measured. */
    internal fun autoStart(load: Int): Int = when (load) {
        1 -> 720
        3 -> 450
        4 -> 360
        else -> AUTO_START
    }
    private const val THROTTLED_LINES = 540

    fun normalize(key: String?): String = key?.takeIf { it in keys } ?: AUTO

    fun options(displayLines: Int): List<String> {
        val limit = displayLines.coerceAtLeast(1080)
        return listOf(AUTO) + explicitLines.filter { it <= limit }.map(Int::toString)
    }

    fun displayedKey(key: String?, displayLines: Int): String {
        val normalized = normalize(key)
        val offered = options(displayLines)
        return if (normalized in offered) normalized else offered.last()
    }

    /** Most lines for this display and performance profile; auto never exceeds 1080. */
    fun maxLines(key: String?, displayLines: Int, throttled: Boolean): Int {
        val normalized = normalize(key)
        val requested = if (normalized == AUTO) autoSteps.last() else normalized.toInt()
        val displayCapped = if (displayLines > 0) requested.coerceAtMost(displayLines) else requested
        return if (throttled) displayCapped.coerceAtMost(THROTTLED_LINES) else displayCapped
    }

    /** Buffer for a view at [lines] of the window's shorter side; null while the layout is unknown. */
    fun bufferSize(lines: Int, viewWidth: Int, viewHeight: Int, windowWidth: Int, windowHeight: Int): Pair<Int, Int>? {
        if (viewWidth <= 0 || viewHeight <= 0 || windowWidth <= 0 || windowHeight <= 0 || lines <= 0) return null
        val scale = lines.toFloat() / minOf(windowWidth, windowHeight)
        return even(viewWidth * scale) to even(viewHeight * scale)
    }

    private fun even(value: Float): Int = ((value / 2f).roundToInt() * 2).coerceAtLeast(2)
}

/**
 * Render-thread controller for the automatic size. It starts at 540 lines (or where the same
 * shader settled before), drops a step within a second of sustained slow frames, and climbs one
 * step after four smooth seconds. A step that turned out too slow becomes the shader's ceiling, so
 * the size never oscillates. Shader compiles and resizes are excluded via [hold].
 */
// Started from the UI thread, observed on the GL thread: the state changes under one lock.
internal class ShadertoyAdaptiveResolution(private val memory: MutableMap<String, Int> = remembered) {
    private var key: String? = null
    private var steps: List<Int> = ShadertoyResolution.autoSteps
    var lines: Int = ShadertoyResolution.AUTO_START
        private set
    private var ceiling = Int.MAX_VALUE
    private var last = 0L
    private var windowStart = 0L
    private var frames = 0
    private var slow = 0
    private var stalls = 0
    private var stable = 0
    private var raisedAt = 0L
    @Volatile private var holdUntil = 0L

    /**
     * Starts a shader: [maxLines] is the display/performance limit, [load] its measured cost class.
     * Returns its first size.
     */
    @Synchronized
    fun start(presetKey: String, maxLines: Int, load: Int = 2): Int {
        key = presetKey
        steps = ShadertoyResolution.autoSteps.filter { it <= maxLines }.ifEmpty { listOf(maxLines) }
        ceiling = Int.MAX_VALUE
        raisedAt = 0L
        lines = memory[presetKey]?.let { remembered -> steps.lastOrNull { it <= remembered } }
            ?: steps.lastOrNull { it <= ShadertoyResolution.autoStart(load) } ?: steps.first()
        resetTiming()
        return lines
    }

    fun hold(untilNs: Long) {
        if (untilNs > holdUntil) holdUntil = untilNs
    }

    @Synchronized
    fun resetTiming() {
        last = 0
        stalls = 0
        windowStart = 0
        frames = 0
        slow = 0
        stable = 0
    }

    /** One rendered frame at [now]; returns the new line count when the size should change. */
    @Synchronized
    fun observe(now: Long, fps: Int): Int? {
        val period = 1_000_000_000L / fps.coerceAtLeast(1)
        // Ignore an isolated pause. Repeated very slow frames must still lower Auto, even
        // below four fps where a normal sampling window would otherwise never finish.
        val stalled = now - last > 250_000_000L
        if (now < holdUntil || last == 0L || now <= last) {
            stalls = 0
            last = now
            windowStart = now
            frames = 0
            slow = 0
            return null
        }
        val elapsed = now - last
        last = now
        stalls = if (stalled) stalls + 1 else 0
        if (stalls == 1) {
            windowStart = now
            frames = 0
            slow = 0
            stable = 0
            return null
        }
        frames++
        if (elapsed > period * 14 / 10) slow++
        if (stalls < 3 && (now - windowStart < 1_000_000_000L || frames < 8)) return null
        stalls = 0
        val overloaded = slow * 4 > frames
        val smooth = slow * 20 <= frames
        windowStart = now
        frames = 0
        slow = 0
        val index = steps.indexOf(lines)
        val next = when {
            overloaded && index > 0 -> {
                // Too slow right after climbing: the previous step is this shader's limit.
                if (raisedAt != 0L && now - raisedAt < 6_000_000_000L) ceiling = steps[index - 1]
                raisedAt = 0L
                stable = 0
                steps[index - 1]
            }
            smooth && ++stable >= 4 && index < steps.lastIndex && steps[index + 1] <= ceiling -> {
                stable = 0
                raisedAt = now
                steps[index + 1]
            }
            else -> {
                if (!smooth) stable = 0
                return null
            }
        }
        lines = next
        key?.takeIf(String::isNotEmpty)?.let { memory[it] = next }
        return next
    }

    companion object {
        /** The size each shader settled at, for this process. */
        private val remembered: MutableMap<String, Int> = java.util.concurrent.ConcurrentHashMap()
    }
}
