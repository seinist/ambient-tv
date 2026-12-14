package com.ambient.tv.ui.player

import android.content.Context
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.data.local.Media3ImageOptions
import com.ambient.tv.data.local.MpvImageOptions
import com.ambient.tv.data.local.VideoImageCatalog
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import timber.log.Timber

/**
 * Crash and hang guard for GPU picture processing: EWA kernels, shader upscalers, chroma and
 * downscaling shaders, sharpening, deband, denoise, deblock, film grain and super-resolution.
 *
 * Some of these can stall the GPU of a weaker device so badly that the player, and with it the
 * whole app, stops responding. They are stored settings, so every later start would hang again.
 * While such processing runs, this guard keeps a marker on disk naming the exact choices. Ten
 * seconds of real playback, a render check that held, lighter choices or a clean player release
 * remove it. If the process died with the marker set, or the player watchdog reports it stuck,
 * exactly those choices go back to their defaults wherever they are stored (global options,
 * resolution, title and series profiles), and the user is told which.
 */
internal object PlaybackProcessingGuard {
    private const val PREFS = "playback_processing_guard"
    private const val KEY_BACKEND = "backend"
    private const val KEY_FIELDS = "fields"
    private const val KEY_PID = "pid"
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /** EWA kernels and shader upscalers: the upscalers expensive enough to stall a GPU. */
    fun heavyMpvScaler(scaler: String): Boolean =
        scaler.startsWith("ewa_") || com.ambient.tv.ui.player.backend.mpvHeavyLumaUpscaler(scaler)

    /** MPV choices that run a GPU shader or a heavy kernel, with their stored values. */
    fun mpvHeavyFields(o: MpvImageOptions, loadedShaders: Collection<String>): Map<String, String> = buildMap {
        val defaults = MpvImageOptions()
        if (heavyMpvScaler(o.scaler)) put("scaler", o.scaler)
        if (o.chromaScaler in VideoImageCatalog.chromaShaders) put("chromaScaler", o.chromaScaler)
        if (o.downscaler == "ssim_down") put("downscaler", o.downscaler)
        // These run as shader hooks on the GPU path; only while something is really loaded.
        if (loadedShaders.isNotEmpty()) {
            if (o.sharpening != defaults.sharpening) put("sharpening", o.sharpening)
            if (o.deband != defaults.deband) put("deband", o.deband)
            if (o.denoise != defaults.denoise) put("denoise", o.denoise)
            if (o.deblock != defaults.deblock) put("deblock", o.deblock)
            if (o.filmGrain != defaults.filmGrain) put("filmGrain", o.filmGrain)
            if (o.superResolution) put("superResolution", "true")
        }
    }

    /** Media3: every chosen stage runs in its GPU effect chain. Colour sliders are cheap. */
    fun media3HeavyFields(o: Media3ImageOptions): Map<String, String> = buildMap {
        val defaults = Media3ImageOptions()
        if (o.scaler != defaults.scaler) put("scaler", o.scaler)
        if (o.downscaler != defaults.downscaler) put("downscaler", o.downscaler)
        if (o.sharpening != defaults.sharpening) put("sharpening", o.sharpening)
        if (o.deband != defaults.deband) put("deband", o.deband)
        if (o.denoise != defaults.denoise) put("denoise", o.denoise)
        if (o.deblock != defaults.deblock) put("deblock", o.deblock)
        if (o.filmGrain != defaults.filmGrain) put("filmGrain", o.filmGrain)
        if (o.superResolution) put("superResolution", "true")
    }

    private data class Armed(val backend: String, val fields: Map<String, String>)
    @Volatile private var armed: Armed? = null

    /**
     * Empty [fields] disarm. Written synchronously: a hang right after this call must still
     * find the marker on the next start.
     */
    fun arm(context: Context, backend: String, fields: Map<String, String>) {
        if (fields.isEmpty()) { disarm(context, backend); return }
        val next = Armed(backend, fields)
        if (armed == next) return
        armed = next
        runCatching {
            prefs(context).edit().putString(KEY_BACKEND, backend)
                .putString(KEY_FIELDS, JsonObject(fields.mapValues { JsonPrimitive(it.value) }).toString())
                .putInt(KEY_PID, android.os.Process.myPid()).commit()
        }.onFailure { Timber.w(it, "Processing guard could not be armed") }
    }

    fun isArmed(backend: String): Boolean = armed?.backend == backend

    /** Null [backend] disarms whatever is armed (one player runs at a time). */
    fun disarm(context: Context, backend: String? = null) {
        val current = armed ?: return
        if (backend != null && current.backend != backend) return
        armed = null
        val _ = runCatching { prefs(context).edit().clear().apply() }
    }

    /**
     * The player stopped responding with processing armed: reset it in the stored settings at
     * once (not only after a crash), announce it, and clear the marker.
     */
    fun onPlayerStalled(context: Context, backend: String) {
        val current = armed?.takeIf { it.backend == backend } ?: return
        val reset = runCatching { reset(videoImagePreferences(context), current.backend, current.fields) }.getOrDefault(emptyMap())
        Timber.w("Processing guard: %s stalled with %s; reset=%s", backend, current.fields, reset.keys)
        announceReset(reset)
        armed = null
        val _ = runCatching { prefs(context).edit().clear().commit() }
    }

    /**
     * At process start. Returns the choices that were reset because the previous process died
     * while they ran (empty if none); the caller announces them. Never throws.
     */
    fun recoverAfterCrash(context: Context, preferences: AppPreferences): Map<String, String> = runCatching {
        val prefs = prefs(context)
        val raw = prefs.getString(KEY_FIELDS, null) ?: return@runCatching emptyMap()
        val backend = prefs.getString(KEY_BACKEND, null).orEmpty()
        // Same process (a recreated activity): the player is simply still running.
        if (prefs.getInt(KEY_PID, 0) == android.os.Process.myPid()) return@runCatching emptyMap()
        prefs.edit().clear().commit()
        val fields = json.parseToJsonElement(raw).jsonObject.mapNotNull { (key, value) ->
            value.jsonPrimitive.contentOrNull?.let { key to it }
        }.toMap()
        val reset = reset(preferences, backend, fields)
        Timber.w("Processing guard: previous process died with %s %s; reset=%s", backend, fields, reset.keys)
        reset
    }.getOrDefault(emptyMap())

    /** Announces the reset choices by their shown names, e.g. "EWA Lanczos, KrigBilateral". */
    fun announceReset(reset: Map<String, String>) {
        if (reset.isEmpty()) return
        val names = reset.map { (field, value) -> displayName(field, value) }.distinct().joinToString(", ")
        com.ambient.tv.notifications.AppNotifications.post(com.ambient.tv.notifications.AppNotice(
            key = "playback:processing-crash-reset",
            message = com.ambient.tv.R.string.notice_processing_reset_after_crash,
            args = listOf(names),
            kind = com.ambient.tv.notifications.NoticeKind.PLAYBACK,
        ))
    }

    private fun displayName(field: String, value: String): String = when (field) {
        "scaler" -> VideoImageCatalog.mpvScalers[value] ?: VideoImageCatalog.media3Scalers[value] ?: value
        "chromaScaler" -> VideoImageCatalog.chromaShaders[value] ?: value
        "downscaler" -> VideoImageCatalog.downscalers[value] ?: value
        "superResolution" -> "SSimSuperRes"
        else -> "$field $value"
    }

    /**
     * Sets each recorded field back to its default where the stored value is still the recorded
     * one (a choice the user changed since stays). Returns the fields that were reset anywhere.
     */
    internal fun reset(preferences: AppPreferences, backend: String, fields: Map<String, String>): Map<String, String> {
        if (fields.isEmpty()) return emptyMap()
        val changed = mutableMapOf<String, String>()
        fun JsonObject.fixed(defaults: JsonObject): JsonObject? {
            var touched = false
            val next = toMutableMap()
            for ((field, value) in fields) {
                val current = this[field] as? JsonPrimitive ?: continue
                if (current.contentOrNull != value) continue
                next[field] = defaults[field] ?: continue
                changed[field] = value
                touched = true
            }
            return if (touched) JsonObject(next) else null
        }
        when (backend) {
            "mpv" -> {
                val defaults = json.encodeToJsonElement(MpvImageOptions.serializer(), MpvImageOptions()).jsonObject
                fun MpvImageOptions.fixed(): MpvImageOptions? = json.encodeToJsonElement(MpvImageOptions.serializer(), this).jsonObject
                    .fixed(defaults)?.let { json.decodeFromJsonElement(MpvImageOptions.serializer(), it) }
                preferences.mpvImageOptions.fixed()?.let { preferences.mpvImageOptions = it }
                preferences.resolutionVideoProfiles.let { profiles ->
                    val next = profiles.mapValues { (_, p) -> p.mpv?.fixed()?.let { p.copy(mpv = it) } ?: p }
                    if (next != profiles) preferences.resolutionVideoProfiles = next
                }
                preferences.titleVideoSettings.let { titles ->
                    val next = titles.mapValues { (_, t) -> t.mpv?.fixed()?.let { t.copy(mpv = it) } ?: t }
                    if (next != titles) preferences.titleVideoSettings = next
                }
                preferences.scopedVideoSettings.let { scoped ->
                    val next = scoped.mapValues { (_, t) -> t.mpv?.fixed()?.let { t.copy(mpv = it) } ?: t }
                    if (next != scoped) preferences.scopedVideoSettings = next
                }
            }
            "media3" -> {
                val defaults = json.encodeToJsonElement(Media3ImageOptions.serializer(), Media3ImageOptions()).jsonObject
                fun Media3ImageOptions.fixed(): Media3ImageOptions? = json.encodeToJsonElement(Media3ImageOptions.serializer(), this).jsonObject
                    .fixed(defaults)?.let { json.decodeFromJsonElement(Media3ImageOptions.serializer(), it).withProcessingFromChoices() }
                preferences.media3ImageOptions.fixed()?.let { preferences.media3ImageOptions = it }
                preferences.resolutionVideoProfiles.let { profiles ->
                    val next = profiles.mapValues { (_, p) -> p.media3?.fixed()?.let { p.copy(media3 = it) } ?: p }
                    if (next != profiles) preferences.resolutionVideoProfiles = next
                }
                preferences.titleVideoSettings.let { titles ->
                    val next = titles.mapValues { (_, t) -> t.media3?.fixed()?.let { t.copy(media3 = it) } ?: t }
                    if (next != titles) preferences.titleVideoSettings = next
                }
                preferences.scopedVideoSettings.let { scoped ->
                    val next = scoped.mapValues { (_, t) -> t.media3?.fixed()?.let { t.copy(media3 = it) } ?: t }
                    if (next != scoped) preferences.scopedVideoSettings = next
                }
            }
        }
        return changed
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
