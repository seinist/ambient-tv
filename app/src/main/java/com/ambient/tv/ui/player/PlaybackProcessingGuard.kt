package com.ambient.tv.ui.player

import android.content.Context
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.data.local.MpvImageOptions
import timber.log.Timber

/**
 * Crash and hang guard for heavy upscalers (EWA kernels, shader upscalers).
 *
 * Some of them can stall the GPU on weaker devices so badly that the player, and with it the
 * whole app, stops responding. The setting is stored, so every later start would hang again.
 * While such an upscaler runs this guard keeps a marker on disk. A clean player release or a
 * render check that held disarms it. If the process died with the marker set, the next start
 * resets that upscaler to the default everywhere it is stored and tells the user why.
 */
internal object PlaybackProcessingGuard {
    private const val PREFS = "playback_processing_guard"
    private const val KEY_BACKEND = "backend"
    private const val KEY_SCALER = "scaler"
    private const val KEY_PID = "pid"

    /** EWA kernels and shader upscalers: the ones expensive enough to stall a GPU. */
    fun heavyMpvScaler(scaler: String): Boolean =
        scaler.startsWith("ewa_") || com.ambient.tv.ui.player.backend.mpvHeavyLumaUpscaler(scaler)

    @Volatile private var armedScaler: String? = null

    /** Written synchronously: a hang right after this call must still find the marker. */
    fun arm(context: Context, backend: String, scaler: String) {
        if (armedScaler == "$backend:$scaler") return
        armedScaler = "$backend:$scaler"
        runCatching {
            prefs(context).edit().putString(KEY_BACKEND, backend).putString(KEY_SCALER, scaler)
                .putInt(KEY_PID, android.os.Process.myPid()).commit()
        }.onFailure { Timber.w(it, "Processing guard could not be armed") }
    }

    fun disarm(context: Context) {
        if (armedScaler == null) return
        armedScaler = null
        runCatching { prefs(context).edit().clear().apply() }
    }

    /**
     * The player stopped responding while a heavy upscaler was armed: reset it in the stored
     * settings at once (not only after a crash), announce it, and clear the marker.
     */
    fun onPlayerStalled(context: Context) {
        val armed = armedScaler ?: return
        val (backend, scaler) = armed.split(':', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        if (backend != "mpv" || scaler.isEmpty()) return
        val reset = runCatching { resetMpvScaler(com.ambient.tv.ui.player.videoImagePreferences(context), scaler) }.getOrDefault(false)
        Timber.w("Processing guard: player stalled with MPV upscaler %s; reset=%s", scaler, reset)
        if (reset) announceReset(scaler)
        armedScaler = null
        runCatching { prefs(context).edit().clear().commit() }
    }

    fun announceReset(scaler: String) {
        com.ambient.tv.notifications.AppNotifications.post(com.ambient.tv.notifications.AppNotice(
            key = "playback:upscaler-crash-reset",
            message = com.ambient.tv.R.string.notice_upscaler_reset_after_crash,
            args = listOf(com.ambient.tv.data.local.VideoImageCatalog.mpvScalers[scaler] ?: scaler),
            kind = com.ambient.tv.notifications.NoticeKind.PLAYBACK,
        ))
    }

    /**
     * At process start. Returns the reset upscaler's key when the previous process died while
     * it ran; the caller announces it. Never throws.
     */
    fun recoverAfterCrash(context: Context, preferences: AppPreferences): String? = runCatching {
        val prefs = prefs(context)
        val scaler = prefs.getString(KEY_SCALER, null) ?: return@runCatching null
        val backend = prefs.getString(KEY_BACKEND, null)
        val pid = prefs.getInt(KEY_PID, 0)
        // Same process (a restarted activity): the player is simply still running.
        if (pid == android.os.Process.myPid()) return@runCatching null
        prefs.edit().clear().commit()
        if (backend != "mpv") return@runCatching null
        val reset = resetMpvScaler(preferences, scaler)
        Timber.w("Processing guard: previous process died with MPV upscaler %s; reset=%s", scaler, reset)
        scaler.takeIf { reset }
    }.getOrNull()

    /** Replaces [scaler] with the default in the global options, resolution and title profiles. */
    internal fun resetMpvScaler(preferences: AppPreferences, scaler: String): Boolean {
        val safe = MpvImageOptions().scaler
        fun MpvImageOptions.fixed() = if (this.scaler == scaler) copy(scaler = safe) else this
        var changed = false
        preferences.mpvImageOptions.let { if (it.scaler == scaler) { preferences.mpvImageOptions = it.fixed(); changed = true } }
        preferences.resolutionVideoProfiles.let { profiles ->
            if (profiles.values.any { it.mpv?.scaler == scaler }) {
                preferences.resolutionVideoProfiles = profiles.mapValues { (_, p) -> p.copy(mpv = p.mpv?.fixed()) }
                changed = true
            }
        }
        preferences.titleVideoSettings.let { titles ->
            if (titles.values.any { it.mpv?.scaler == scaler }) {
                preferences.titleVideoSettings = titles.mapValues { (_, t) -> t.copy(mpv = t.mpv?.fixed()) }
                changed = true
            }
        }
        preferences.scopedVideoSettings.let { scoped ->
            if (scoped.values.any { it.mpv?.scaler == scaler }) {
                preferences.scopedVideoSettings = scoped.mapValues { (_, t) -> t.copy(mpv = t.mpv?.fixed()) }
                changed = true
            }
        }
        return changed
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
