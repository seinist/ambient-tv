package com.ambient.tv.ui.common.shadertoy

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import java.io.File

/**
 * Presets of the Shadertoy visualizer: the shipped collection (from the Shadertoy module, or the
 * APK's own assets in builds that bundle it) and shaders downloaded from Shadertoy.com into the
 * app's storage. All functions block: call them from an IO worker.
 */
internal class ShadertoyRepository(context: Context) {
    private val appContext = context.applicationContext
    private val downloads = File(appContext.filesDir, "shadertoy")
    @Volatile private var downloadedCache: List<ShadertoyPreset>? = null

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

    private fun collection(root: Root): Pair<Root, List<ShadertoyBuiltIn>>? = runCatching {
        val entries = ShadertoyFormat.builtIns(root.read(PRESETS)?.decodeToString() ?: return null)
        require(entries.isNotEmpty() && entries.distinctBy { it.preset.key }.size == entries.size)
        root to entries
    }.onFailure { timber.log.Timber.w(it, "Shadertoy presets unreadable") }.getOrNull()

    // Probe the parsed index, not just its existence. A bad external index must not hide Full's copy.
    private val shipped by lazy {
        val module = com.ambient.tv.modules.SystemModule.SHADERTOY
        val external = runCatching {
            com.ambient.tv.modules.SystemModuleHost.loadSelected(module)?.assets
                ?.let { collection(ModuleRoot(File(it, ASSET_ROOT))) }
        }.getOrNull()
        val found = external ?: if (com.ambient.tv.modules.SystemModuleAvailability.bundled(module))
            collection(AssetRoot()) else null
        com.ambient.tv.modules.SystemModuleAvailability.reportProbe(
            module, external = external != null, success = found != null)
        found
    }

    private val root: Root? get() = shipped?.first
    fun builtIns(): List<ShadertoyBuiltIn> = shipped?.second.orEmpty()

    fun downloaded(): List<ShadertoyPreset> = downloadedCache ?: synchronized(this) {
        downloadedCache ?: (downloads.listFiles()?.filter { it.isDirectory && ShadertoyFormat.isShadertoyId(it.name) }
            ?.mapNotNull { directory ->
                runCatching { ShadertoyFormat.apiShader(File(directory, SHADER).readText()) }
                    .onFailure { timber.log.Timber.w(it, "Downloaded shader %s unreadable", directory.name) }
                    .getOrNull()
                    ?.preset?.takeIf { it.shadertoyId == directory.name }
            }
            ?.sortedBy { it.name.lowercase() }
            .orEmpty()).also { downloadedCache = it }
    }

    /** The program of [key], or null when the preset is gone or unreadable. */
    fun spec(key: String): ShadertoyProgramSpec? {
        if (key.startsWith(ShadertoyPreset.BUILT_IN_PREFIX)) {
            val entry = builtIns().firstOrNull { it.preset.key == key } ?: return null
            val code = runCatching { root?.read(entry.shader)?.decodeToString() }.getOrNull() ?: return null
            return ShadertoyFormat.builtInSpec(entry, code)
        }
        val id = downloaded().firstOrNull { it.key == key }?.shadertoyId ?: return null
        return runCatching { ShadertoyFormat.apiShader(File(File(downloads, id), SHADER).readText()) }
            .getOrNull()?.takeIf { it.preset.key == key }?.spec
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
    fun save(shader: ShadertoyApiShader, json: String, readMedia: (String) -> ByteArray) {
        val id = checkNotNull(shader.preset.shadertoyId)
        check(ShadertoyFormat.isShadertoyId(id))
        downloads.mkdirs()
        val partial = java.nio.file.Files.createTempDirectory(downloads.toPath(), ".$id-").toFile()
        try {
            shader.media.forEach { path ->
                val name = checkNotNull(ShadertoyFormat.mediaFileName(path))
                File(partial, name).writeBytes(readMedia(path))
            }
            File(partial, SHADER).writeText(json)
            synchronized(storageLock) {
                val target = File(downloads, id)
                val old = File(downloads, ".$id.old")
                old.deleteRecursively()
                if (target.exists() && !target.renameTo(old)) error("Cannot replace $id")
                if (!partial.renameTo(target)) {
                    old.renameTo(target)
                    error("Cannot store $id")
                }
                old.deleteRecursively()
            }
        } finally {
            partial.deleteRecursively()
            invalidate()
        }
    }

    fun delete(shadertoyId: String) {
        if (!ShadertoyFormat.isShadertoyId(shadertoyId)) return
        synchronized(storageLock) { File(downloads, shadertoyId).deleteRecursively() }
        invalidate()
    }

    private fun invalidate() {
        synchronized(this) { downloadedCache = null }
    }

    companion object {
        private val storageLock = Any()
        const val ASSET_ROOT = "visualizer/shadertoy"
        private const val PRESETS = "presets.json"
        private const val SHADER = "shader.json"
        private const val MAX_FILE_BYTES = 8L * 1024 * 1024
        private const val MAX_TEXTURE = 2048
    }
}
