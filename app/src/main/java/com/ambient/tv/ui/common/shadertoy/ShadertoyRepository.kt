package com.ambient.tv.ui.common.shadertoy

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import java.io.File

/**
 * Presets of the Shadertoy visualizer: the shipped collection (from the shaders module, or the
 * APK's own assets in builds that bundle it) and shaders downloaded from Shadertoy.com into the
 * app's storage. All functions block: call them from an IO worker.
 */
internal class ShadertoyRepository(context: Context) {
    private val appContext = context.applicationContext
    private val downloads = File(appContext.filesDir, "shadertoy")
    @Volatile private var builtInCache: List<ShadertoyBuiltIn>? = null
    @Volatile private var downloadedCache: List<ShadertoyApiShader>? = null

    private sealed interface Root {
        fun read(path: String): ByteArray?
    }

    private class ModuleRoot(private val directory: File) : Root {
        private val prefix = directory.canonicalPath + File.separator
        override fun read(path: String): ByteArray? {
            val file = File(directory, path)
            if (!file.canonicalPath.startsWith(prefix) || !file.isFile || file.length() !in 1..MAX_FILE_BYTES) return null
            return file.readBytes()
        }
    }

    private inner class AssetRoot : Root {
        override fun read(path: String): ByteArray? = runCatching {
            appContext.assets.open("$ASSET_ROOT/$path").use { input ->
                input.readBytes().takeIf { it.size in 1..MAX_FILE_BYTES }
            }
        }.getOrNull()
    }

    // The "shadertoy" system module (assets only), else the Full APK's own copy.
    private val root: Root? by lazy {
        val module = runCatching {
            com.ambient.tv.modules.SystemModuleHost.loadSelected(com.ambient.tv.modules.SystemModule.SHADERTOY)
        }.getOrNull()
        val external = module?.assets?.let { File(it, ASSET_ROOT) }?.takeIf { File(it, PRESETS).isFile }?.let(::ModuleRoot)
        val found = external ?: AssetRoot().takeIf {
            com.ambient.tv.modules.SystemModuleAvailability.bundled(com.ambient.tv.modules.SystemModule.SHADERTOY) &&
                it.read(PRESETS) != null
        }
        com.ambient.tv.modules.SystemModuleAvailability.reportProbe(
            com.ambient.tv.modules.SystemModule.SHADERTOY, external = external != null, success = found != null)
        found
    }

    /** The shipped presets; empty when neither the module nor the APK carries them. */
    fun builtIns(): List<ShadertoyBuiltIn> = builtInCache ?: run {
        val list = root?.read(PRESETS)?.let { bytes ->
            runCatching { ShadertoyFormat.builtIns(bytes.decodeToString()) }
                .onFailure { timber.log.Timber.w(it, "Shadertoy presets unreadable") }
                .getOrNull()
        }.orEmpty()
        builtInCache = list
        list
    }

    fun downloaded(): List<ShadertoyApiShader> = downloadedCache ?: synchronized(this) {
        downloadedCache ?: (downloads.listFiles()?.filter { it.isDirectory && ShadertoyFormat.isShadertoyId(it.name) }
            ?.mapNotNull { directory ->
                runCatching { ShadertoyFormat.apiShader(File(directory, SHADER).readText()) }
                    .onFailure { timber.log.Timber.w(it, "Downloaded shader %s unreadable", directory.name) }
                    .getOrNull()
                    ?.takeIf { it.preset.shadertoyId == directory.name }
            }
            ?.sortedBy { it.preset.name.lowercase() }
            .orEmpty()).also { downloadedCache = it }
    }

    fun isDownloaded(shadertoyId: String): Boolean = File(File(downloads, shadertoyId), SHADER).isFile

    /** The program of [key], or null when the preset is gone or unreadable. */
    fun spec(key: String): ShadertoyProgramSpec? {
        if (key.startsWith(ShadertoyPreset.BUILT_IN_PREFIX)) {
            val entry = builtIns().firstOrNull { it.preset.key == key } ?: return null
            val code = root?.read(entry.shader)?.decodeToString() ?: return null
            return ShadertoyFormat.builtInSpec(entry, code)
        }
        return downloaded().firstOrNull { it.preset.key == key }?.spec
    }

    /** Decodes one image input of [key]; Shadertoy's vertical flip is applied here. */
    fun image(key: String, input: ShadertoyInput.Image): Bitmap? {
        val bytes = if (key.startsWith(ShadertoyPreset.BUILT_IN_PREFIX)) {
            input.source.removePrefix("asset:").takeIf { input.source.startsWith("asset:") }?.let { root?.read(it) }
        } else {
            val id = key.removePrefix(ShadertoyPreset.DOWNLOADED_PREFIX)
            val name = ShadertoyFormat.mediaFileName(input.source) ?: return null
            File(File(downloads, id), name).takeIf { it.isFile && it.length() in 1..MAX_FILE_BYTES }?.readBytes()
        } ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (bounds.outWidth / sample > MAX_TEXTURE || bounds.outHeight / sample > MAX_TEXTURE) sample *= 2
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }) ?: return null
        if (!input.sampler.vflip) return bitmap
        val flipped = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, Matrix().apply { preScale(1f, -1f) }, false)
        if (flipped !== bitmap) bitmap.recycle()
        return flipped
    }

    /** Stores a downloaded shader with its images; replaces an older copy atomically. */
    fun save(shader: ShadertoyApiShader, json: String, media: Map<String, ByteArray>) {
        val id = checkNotNull(shader.preset.shadertoyId)
        check(ShadertoyFormat.isShadertoyId(id))
        downloads.mkdirs()
        val partial = File(downloads, ".$id.partial")
        partial.deleteRecursively()
        check(partial.mkdirs()) { "Cannot prepare shader storage" }
        try {
            media.forEach { (path, bytes) ->
                val name = checkNotNull(ShadertoyFormat.mediaFileName(path))
                File(partial, name).writeBytes(bytes)
            }
            File(partial, SHADER).writeText(json)
            val target = File(downloads, id)
            val old = File(downloads, ".$id.old")
            old.deleteRecursively()
            if (target.exists() && !target.renameTo(old)) error("Cannot replace $id")
            if (!partial.renameTo(target)) {
                old.renameTo(target)
                error("Cannot store $id")
            }
            old.deleteRecursively()
        } finally {
            partial.deleteRecursively()
            invalidate()
        }
    }

    fun delete(shadertoyId: String) {
        if (!ShadertoyFormat.isShadertoyId(shadertoyId)) return
        File(downloads, shadertoyId).deleteRecursively()
        invalidate()
    }

    private fun invalidate() {
        synchronized(this) { downloadedCache = null }
    }

    companion object {
        const val ASSET_ROOT = "visualizer/shadertoy"
        private const val PRESETS = "presets.json"
        private const val SHADER = "shader.json"
        private const val MAX_FILE_BYTES = 8L * 1024 * 1024
        private const val MAX_TEXTURE = 2048
    }
}
