package com.ambient.tv.ui.player

import android.content.Context
import com.ambient.tv.data.local.Media3ImageOptions
import com.ambient.tv.data.local.MpvImageOptions
import com.ambient.tv.data.local.VideoImageCatalog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import timber.log.Timber
import java.security.MessageDigest
import java.util.UUID

/** Crash recovery is a runtime override, never a writer of user video profiles. */
internal object PlaybackProcessingGuard {
    private const val PREFS = "playback_processing_guard"
    private const val MAX_AGE_MS = 24 * 60 * 60 * 1000L
    private val process = UUID.randomUUID().toString()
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

    internal data class Recovery(val backend: String, val media: String, val fields: Map<String, String>,
        val at: Long, val stalled: Boolean) {
        fun matches(backend: String, media: String, requested: Map<String, String>): Boolean =
            this.backend == backend && this.media.isNotEmpty() && this.media == media && fields == requested
        val names: String get() = fields.entries.joinToString(", ") { (field, value) -> displayName(field, value) }
    }

    private data class Armed(val owner: Session, val record: Recovery)
    private var armed: Armed? = null
    private var pending: Recovery? = null

    /** Each engine owns its marker. Releasing a retired engine cannot disarm its successor. */
    internal class Session(context: Context, private val backend: String) {
        private val context = context.applicationContext
        private val _status = MutableStateFlow<Recovery?>(null)
        val status = _status.asStateFlow()
        private var lastMedia = ""
        private var lastUrl: String? = null
        private var requested: Map<String, String> = emptyMap()

        @Synchronized private fun mediaKey(url: String?): String {
            if (lastUrl == url) return lastMedia
            lastUrl = url
            lastMedia = url?.takeIf { it.isNotBlank() }?.let {
                MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).joinToString("") { b -> "%02x".format(b.toInt() and 255) }
            }.orEmpty()
            return lastMedia
        }

        /** Apply only a matching, one-shot recovery; keep requested options untouched. */
        private fun bypass(url: String?, fields: Map<String, String>): Map<String, String> = synchronized(PlaybackProcessingGuard) {
            val media = mediaKey(url)
            if (requested != fields || _status.value?.media?.let { it != media } == true) _status.value = null
            requested = fields
            val candidate = pending
            if (_status.value == null && candidate != null && candidate.matches(backend, media, fields) &&
                System.currentTimeMillis() - candidate.at in 0..MAX_AGE_MS) {
                _status.value = candidate
                pending = null
                clearPending(context)
                announce(candidate, true)
            }
            _status.value?.fields.orEmpty()
        }

        fun mpvOptions(url: String?, options: MpvImageOptions): MpvImageOptions {
            // Treat configured shader choices as candidates before any native hook is installed.
            val fields = bypass(url, mpvHeavyFields(options, listOf("configured")))
            return if (fields.isEmpty()) options else json.decodeFromJsonElement(MpvImageOptions.serializer(),
                withoutFields(json.encodeToJsonElement(MpvImageOptions.serializer(), options).jsonObject,
                    json.encodeToJsonElement(MpvImageOptions.serializer(), MpvImageOptions()).jsonObject, fields))
        }

        fun media3Options(url: String?, options: Media3ImageOptions): Media3ImageOptions {
            val fields = bypass(url, if (options.enabled) media3HeavyFields(options) else emptyMap())
            return if (fields.isEmpty()) options else json.decodeFromJsonElement(Media3ImageOptions.serializer(),
                withoutFields(json.encodeToJsonElement(Media3ImageOptions.serializer(), options).jsonObject,
                    json.encodeToJsonElement(Media3ImageOptions.serializer(), Media3ImageOptions()).jsonObject, fields)).withProcessingFromChoices()
        }

        /** Record before applying native/effect work, not after it has already blocked. */
        fun arm(url: String?, fields: Map<String, String>): Boolean = synchronized(PlaybackProcessingGuard) {
            if (fields.isEmpty()) { disarm(); return@synchronized false }
            val media = mediaKey(url)
            val existing = armed
            if (existing?.owner === this && existing.record.media == media && existing.record.fields == fields) return@synchronized false
            val record = Recovery(backend, media, fields, System.currentTimeMillis(), false)
            armed = Armed(this, record)
            write(context, "", record, process)
            true
        }

        fun disarm() = synchronized(PlaybackProcessingGuard) {
            if (armed?.owner !== this) return@synchronized
            armed = null
            clearMarker(context)
        }

        fun stalled() = synchronized(PlaybackProcessingGuard) {
            val record = armed?.takeIf { it.owner === this }?.record ?: return@synchronized
            val recovery = record.copy(at = System.currentTimeMillis(), stalled = true)
            pending = recovery
            write(context, "pending_", recovery, process)
            armed = null
            clearMarker(context)
            announce(recovery, false)
        }

        /** Explicit retry; next options application uses the original configured values. */
        fun retry() = synchronized(PlaybackProcessingGuard) {
            val candidate = pending
            if (candidate?.matches(backend, lastMedia, requested) == true) {
                pending = null
                clearPending(context)
            }
            _status.value = null
        }
    }

    private fun withoutFields(current: JsonObject, defaults: JsonObject, fields: Map<String, String>): JsonObject =
        JsonObject(current.toMutableMap().apply {
            fields.forEach { (key, value) ->
                if ((get(key) as? JsonPrimitive)?.contentOrNull == value) defaults[key]?.let { put(key, it) }
            }
        })

    /** Old PID-only markers are diagnostic evidence, not proof of a crash or grounds for a bypass. */
    @Synchronized fun recoverAfterCrash(context: Context) {
        val prefs = prefs(context)
        pending = read(context, "pending_")?.takeIf { System.currentTimeMillis() - it.at in 0..MAX_AGE_MS }
        if (prefs.getString("process", null) == process) return
        val record = read(context, "")
        clearMarker(context)
        if (record != null && System.currentTimeMillis() - record.at in 0..MAX_AGE_MS) {
            val recovery = record.copy(at = System.currentTimeMillis())
            if (recovery.media.isNotEmpty()) {
                pending = recovery
                write(context, "pending_", recovery, process)
            }
            announce(recovery, false)
        }
    }

    private fun read(context: Context, prefix: String): Recovery? = runCatching {
        val prefs = prefs(context)
        val backend = prefs.getString(prefix + "backend", null) ?: return@runCatching null
        if (backend !in setOf("mpv", "media3")) return@runCatching null
        val raw = prefs.getString(prefix + "fields", null) ?: return@runCatching null
        val fields = json.parseToJsonElement(raw).jsonObject.mapNotNull { (key, value) ->
            value.jsonPrimitive.contentOrNull?.let { key to it }
        }.toMap()
        if (fields.isEmpty()) return@runCatching null
        Recovery(backend, prefs.getString(prefix + "media", "").orEmpty(), fields,
            prefs.getLong(prefix + "at", 0), prefs.getBoolean(prefix + "stalled", false))
    }.getOrNull()

    private fun write(context: Context, prefix: String, record: Recovery, processId: String) {
        if (!prefs(context).edit().putString(prefix + "backend", record.backend)
            .putString(prefix + "fields", JsonObject(record.fields.mapValues { JsonPrimitive(it.value) }).toString())
            .putString(prefix + "media", record.media).putLong(prefix + "at", record.at)
            .putBoolean(prefix + "stalled", record.stalled).putString(prefix + "process", processId).commit()) {
            Timber.w("Processing guard marker could not be saved")
        }
    }
    private fun clearMarker(context: Context) = clear(context, "")
    private fun clearPending(context: Context) = clear(context, "pending_")
    private fun clear(context: Context, prefix: String) {
        val editor = prefs(context).edit()
        listOf("backend", "fields", "media", "at", "stalled", "process", "pid").forEach { editor.remove(prefix + it) }
        editor.commit()
    }

    private fun announce(record: Recovery, bypassed: Boolean) {
        com.ambient.tv.notifications.AppNotifications.post(com.ambient.tv.notifications.AppNotice(
            key = "playback:processing-recovery",
            message = if (bypassed) com.ambient.tv.R.string.notice_processing_bypassed else
                com.ambient.tv.R.string.notice_processing_interrupted,
            args = listOf(record.names), kind = com.ambient.tv.notifications.NoticeKind.PLAYBACK,
        ))
    }

    private fun displayName(field: String, value: String): String = when (field) {
        "scaler" -> VideoImageCatalog.mpvScalers[value] ?: VideoImageCatalog.media3Scalers[value] ?: value
        "chromaScaler" -> VideoImageCatalog.chromaShaders[value] ?: value
        "downscaler" -> VideoImageCatalog.downscalers[value] ?: value
        "superResolution" -> "SSimSuperRes"
        else -> "$field $value"
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

internal fun postFilterWatchdogWarning(backend: String) {
    com.ambient.tv.notifications.AppNotifications.post(com.ambient.tv.notifications.AppNotice(
        key = "playback:filter-overload:$backend", message = com.ambient.tv.R.string.notice_filter_overload,
        args = listOf(backend), kind = com.ambient.tv.notifications.NoticeKind.PLAYBACK,
    ))
}
