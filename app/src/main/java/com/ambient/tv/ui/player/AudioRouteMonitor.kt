package com.ambient.tv.ui.player

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import com.ambient.tv.ui.player.backend.MpvBackendAvailability
import com.ambient.tv.util.runBestEffort

/**
 * Owned by the playback engine, including background playback with no audio panel.
 *
 * Device callbacks are debounced: an HDMI mode or refresh-rate switch removes and re-adds the
 * HDMI audio device within a second. Probing once after the burst settles means a renderer only
 * restarts when the route really ended up different, not twice for "gone" and "back".
 *
 * HDMI re-plugs (another TV or AVR, a new EDID after a mode switch) often keep the same HDMI
 * device, so no device callback arrives. ACTION_HDMI_AUDIO_PLUG covers that case.
 *
 * Android answers every registration with the devices that are already there. That first report
 * is marked `initial`: nothing came back, so it must not retry bitstreams this player has just
 * ruled out and rebuild the audio output in the middle of its start.
 */
internal class AudioRouteMonitor(context: Context, private val changed: (route: AudioRouteCapabilities, initial: Boolean) -> Unit) : AutoCloseable {
    private val context = context.applicationContext
    private val manager = this.context.getSystemService(AudioManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var closed = false
    private val firstReport = InitialRouteReport()
    private val debouncer = RouteChangeDebouncer(ROUTE_CHANGE_DEBOUNCE_MS,
        schedule = { task, delay -> handler.postDelayed(task, delay) },
        cancel = { task -> handler.removeCallbacks(task) },
        fire = ::refresh)
    private val callback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(devices: Array<out AudioDeviceInfo>) {
            logAudioDevices("added", devices)
            firstReport.devicesAdded()
            debouncer.trigger()
        }
        override fun onAudioDevicesRemoved(devices: Array<out AudioDeviceInfo>) {
            logAudioDevices("removed", devices)
            firstReport.changed()
            debouncer.trigger()
        }
    }
    private val hdmiPlug: BroadcastReceiver?
    init {
        manager?.registerAudioDeviceCallback(callback, handler)
        hdmiPlug = registerHdmiAudioPlug(this.context) {
            AudioPassthroughPolicy.invalidateCache()
            firstReport.changed()
            debouncer.trigger()
        }
    }
    private fun refresh() {
        if (!closed) changed(AudioPassthroughPolicy.probe(context).copy(mpvAvailable = MpvBackendAvailability.isAvailable),
            firstReport.take())
    }
    override fun close() {
        closed = true
        debouncer.close()
        manager?.unregisterAudioDeviceCallback(callback)
        hdmiPlug?.let { runBestEffort { context.unregisterReceiver(it) } }
    }
}

/**
 * Calls [changed] on the main thread for every HDMI audio plug or unplug after registration.
 * The initial sticky broadcast only reports the current state and is ignored.
 */
internal fun registerHdmiAudioPlug(context: Context, changed: () -> Unit): BroadcastReceiver? {
    val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (hdmiPlugIsChange(intent.getIntExtra(AudioManager.EXTRA_AUDIO_PLUG_STATE, -1), isInitialStickyBroadcast)) changed()
        }
    }
    // A protected system broadcast: delivered to non-exported receivers as well.
    return runCatching {
        ContextCompat.registerReceiver(context, receiver, IntentFilter(AudioManager.ACTION_HDMI_AUDIO_PLUG),
            ContextCompat.RECEIVER_NOT_EXPORTED)
        receiver
    }.getOrNull()
}

internal fun hdmiPlugIsChange(state: Int, initialSticky: Boolean): Boolean = state >= 0 && !initialSticky

/**
 * Last probed route, valid for [maxAgeMs]. [invalidate] also discards a probe that was already
 * running: its result could describe the output from before the change.
 */
internal class RouteCapabilitiesCache(private val maxAgeMs: Long) {
    private data class Entry(val at: Long, val route: AudioRouteCapabilities)
    @Volatile private var entry: Entry? = null
    @Volatile var generation = 0L
        private set

    fun get(now: Long): AudioRouteCapabilities? = entry?.takeIf { now - it.at in 0 until maxAgeMs }?.route

    @Synchronized fun store(startedAt: Long, startedGeneration: Long, route: AudioRouteCapabilities) {
        if (startedGeneration == generation) entry = Entry(startedAt, route)
    }

    @Synchronized fun invalidate() {
        generation++
        entry = null
    }
}

/**
 * Tells the device list Android delivers right after registering from a real change. Any further
 * event before the debounced probe makes that probe a real change. Main thread only.
 */
internal class InitialRouteReport {
    private var reported = false
    private var real = false

    fun devicesAdded() { if (reported) real = true else reported = true }
    fun changed() { reported = true; real = true }

    /** True when the probe that runs now only covers the initial list; later probes never do. */
    fun take(): Boolean = !real.also { real = true }
}

/** Quiet time after the last audio device callback before the route is probed. */
internal const val ROUTE_CHANGE_DEBOUNCE_MS = 1_500L

/** Runs [fire] once, [delayMs] after the last [trigger]; earlier triggers are replaced. */
internal class RouteChangeDebouncer(
    private val delayMs: Long,
    private val schedule: (Runnable, Long) -> Unit,
    private val cancel: (Runnable) -> Unit,
    private val fire: () -> Unit,
) {
    private var pending = false
    private val task = Runnable { pending = false; fire() }
    fun trigger() {
        if (pending) cancel(task)
        pending = true
        schedule(task, delayMs)
    }
    fun close() {
        if (pending) cancel(task)
        pending = false
    }
}

/** Diagnostics only: which output devices came or went (type, no names). */
private fun logAudioDevices(change: String, devices: Array<out AudioDeviceInfo>) {
    if (!com.ambient.tv.diagnostics.DiagnosticLog.enabled) return
    val sinks = devices.filter { it.isSink }
    if (sinks.isEmpty()) return
    logAudioRouteLine("Audio devices $change: " + sinks.joinToString { "${audioDeviceTypeName(it.type)}#${it.id}" })
}
