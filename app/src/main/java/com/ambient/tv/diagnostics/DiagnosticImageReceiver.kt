package com.ambient.tv.diagnostics

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import com.ambient.tv.BuildConfig
import com.ambient.tv.data.local.MpvImageOptions
import com.ambient.tv.ui.player.BackgroundPlaybackSession
import com.ambient.tv.ui.player.backend.MpvPlaybackController
import com.ambient.tv.util.runBestEffort
import timber.log.Timber

/**
 * Device benchmarking in LOGCAT_DIAGNOSTICS builds only: changes the running MPV session's
 * image options from adb without touching any saved setting, e.g.
 * `adb shell am broadcast -a com.ambient.tv.DIAG_MPV_IMAGE --es scaler fsrcnnx8 --es deband off`.
 * Keys: scaler, cscale, dscale, deband, sharpening, denoise, deblock, grain, svp, transport,
 * sigmoid (true/false), svpScale (0/1/2), svpRate (1/2/3), deint (off/on/auto) with deintFilter,
 * prop "name=value" for one raw mpv property.
 */
internal object DiagnosticImageReceiver {
    const val ACTION = "com.ambient.tv.DIAG_MPV_IMAGE"
    /**
     * Game core options for device tests, e.g. `--es core ppsspp` alone logs the stored options;
     * with `--es key ppsspp_internal_resolution --es value 480x272` sets one for all games of that
     * core (`--es value -` removes it again, back to the core default). `--es vulkan 1|0` and
     * `--es transport auto|0|1` change the core's renderer and the frame transport.
     */
    const val GAME_ACTION = "com.ambient.tv.DIAG_GAME_OPTION"
    private val PLATFORM_PREFIXES = listOf("java.", "javax.", "android.os.", "android.view.", "android.app.",
        "com.android.", "dalvik.", "libcore.", "sun.")

    fun register(context: Context) {
        if (!BuildConfig.LOGCAT_DIAGNOSTICS) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = apply(context, intent)
        }
        val filter = IntentFilter(ACTION).apply { addAction(GAME_ACTION) }
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        else context.registerReceiver(receiver, filter)
    }

    private fun applyGameOption(intent: Intent) {
        val id = intent.getStringExtra("core") ?: return
        val core = com.ambient.tv.games.GameSystems.all.firstNotNullOfOrNull { it.core(id) }
        if (core == null) { Timber.w("DIAG game: unknown core %s", id); return }
        intent.getStringExtra("vulkan")?.let { on ->
            com.ambient.tv.games.GameSettings.update { it.withVulkan(core, on == "1") }
        }
        intent.getStringExtra("transport")?.let { mode ->
            com.ambient.tv.games.GameSettings.update { it.withFrameTransportMode(mode) }
        }
        val key = intent.getStringExtra("key")
        if (key != null) {
            val value = intent.getStringExtra("value")?.takeIf { it != "-" }
            com.ambient.tv.games.GameSettings.update { it.withCoreOption(core, key, value) }
        }
        val state = com.ambient.tv.games.GameSettings.state
        Timber.i("DIAG game: %s vulkan=%s transport=%s stored=%s defaults=%s", core.id, state.vulkan(core),
            state.frameTransportMode, state.coreOptions(core), core.defaultOptions)
    }

    private fun apply(context: Context, intent: Intent) {
        if (intent.action == GAME_ACTION) { applyGameOption(intent); return }
        intent.getStringExtra("sampleMain")?.toIntOrNull()?.let { samples ->
            sampleMainThread(samples, java.io.File(context.getExternalFilesDir(null), "main-sample.txt"))
            return
        }
        val controller = BackgroundPlaybackSession.activeHandle() as? MpvPlaybackController
        if (controller == null) {
            Timber.w("DIAG image: no active MPV session")
            return
        }
        if (intent.getBooleanExtra("status", false)) {
            Timber.i("DIAG status: interpolation=%s svp=%s", controller.usesFrameInterpolation, controller.svpState())
            return
        }
        val current = controller.imageOptions
        val next = intent.withOverrides(current)
        Timber.i("DIAG image: %s", next)
        if (next != current) controller.updateImageOptions(next)
        intent.getStringExtra("prop")?.split('=', limit = 2)?.takeIf { it.size == 2 }?.let { (name, value) ->
            controller.diagnosticProperty(name, value)
        }
        intent.getStringExtra("deint")?.let { mode ->
            controller.setDeinterlace(mode != "off", intent.getStringExtra("deintFilter") ?: "auto", mode == "auto")
        }
    }

    private fun Intent.withOverrides(o: MpvImageOptions): MpvImageOptions {
        fun s(key: String) = getStringExtra(key)
        fun i(key: String) = s(key)?.toIntOrNull()
        var svp = o.svp
        i("svpScale")?.let { svp = svp.copy(processingScale = it) }
        i("svpRate")?.let { svp = svp.copy(rateDivisor = it) }
        return o.copy(
            scaler = s("scaler") ?: o.scaler,
            chromaScaler = s("cscale") ?: o.chromaScaler,
            downscaler = s("dscale") ?: o.downscaler,
            deband = s("deband") ?: o.deband,
            sharpening = s("sharpening") ?: o.sharpening,
            denoise = s("denoise") ?: o.denoise,
            deblock = s("deblock") ?: o.deblock,
            filmGrain = s("grain") ?: o.filmGrain,
            svpMode = s("svp") ?: o.svpMode,
            frameTransport = s("transport") ?: o.frameTransport,
            sigmoid = s("sigmoid")?.toBooleanStrictOrNull() ?: o.sigmoid,
            svp = svp,
        ).normalized()
    }

    /**
     * Poor man's profiler for release diagnostics builds: samples the main thread's stack and logs
     * the most frequent app frames, e.g. to find UI work that runs on every display frame.
     */
    private fun sampleMainThread(samples: Int, out: java.io.File) {
        val main = android.os.Looper.getMainLooper().thread
        Thread {
            val counts = HashMap<String, Int>()
            val frames = StringBuilder()
            var busy = 0
            repeat(samples.coerceIn(1, 2000)) {
                val stack = main.stackTrace
                val idle = stack.firstOrNull()?.let { it.className == "android.os.MessageQueue" && it.methodName == "nativePollOnce" } == true
                if (!idle) {
                    busy++
                    // Full stacks inside a display frame, in Java format for R8 retrace.
                    if (stack.any { it.className == "android.view.Choreographer" && it.methodName == "doFrame" }) {
                        frames.append("java.lang.Throwable: sample\n")
                        stack.take(60).forEach { frames.append("\tat ").append(it).append('\n') }
                    }
                    stack.map { "${it.className}.${it.methodName}" }
                        // Release builds are minified: keep every non-platform frame (retrace with mapping.txt).
                        .filterNot { f -> PLATFORM_PREFIXES.any { f.startsWith(it) } }
                        .distinct()
                        .forEach { counts[it] = (counts[it] ?: 0) + 1 }
                }
                Thread.sleep(10)
            }
            runBestEffort { out.writeText(frames.toString()) }
            Timber.i("DIAG main sample: busy %d/%d -> %s", busy, samples, out)
            counts.entries.sortedByDescending { it.value }.take(80).forEach { (frame, n) ->
                Timber.i("DIAG main sample %4d %s", n, frame)
            }
        }.apply { name = "diag-main-sampler" }.start()
    }
}
