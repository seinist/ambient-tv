package com.ambient.tv.ui.common.projectm

import android.content.res.AssetManager
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipFile

/**
 * Where projectM's presets and textures are read from: the APK's assets, or the preset pack of
 * a verified projectM engine package. Paths are relative to "projectm/" (index.txt,
 * presets/..., textures/..., textures-version.txt) in both.
 */
internal interface ProjectMAssetSource {
    fun open(path: String): InputStream
    /** Copies everything below [path] into [target], keeping the relative layout. */
    fun copyTree(path: String, target: File)
}

/** The APK's assets, read exactly as before. */
internal class ApkProjectMAssets(private val assets: AssetManager) : ProjectMAssetSource {
    override fun open(path: String): InputStream = assets.open("projectm/$path")

    override fun copyTree(path: String, target: File) = copyAssetTree("projectm/$path", target)

    private fun copyAssetTree(assetPath: String, target: File) {
        val children = assets.list(assetPath).orEmpty()
        if (children.isEmpty()) {
            target.parentFile?.mkdirs()
            assets.open(assetPath).use { input -> target.outputStream().use(input::copyTo) }
            return
        }
        target.mkdirs()
        children.forEach { name -> copyAssetTree("$assetPath/$name", File(target, name)) }
    }
}

/**
 * One ZIP inside the engine package (assets/projectm/pack.zip). Preset names contain characters
 * a package path may not, so they travel inside this file and are never used as file names,
 * except textures, whose names are checked before they are written.
 */
internal class PackProjectMAssets(private val pack: File) : ProjectMAssetSource {
    override fun open(path: String): InputStream = ZipFile(pack).use { zip ->
        val entry = zip.getEntry(path)?.takeIf { !it.isDirectory } ?: throw IOException("Missing in preset pack: $path")
        if (entry.size !in 0..MAX_ENTRY_BYTES) throw IOException("Preset pack entry out of bounds")
        ByteArrayInputStream(zip.getInputStream(entry).use { it.readBytes() })
    }

    override fun copyTree(path: String, target: File) {
        val prefix = "$path/"
        val root = target.canonicalFile
        ZipFile(pack).use { zip ->
            for (entry in zip.entries()) {
                if (entry.isDirectory || !entry.name.startsWith(prefix)) continue
                val relative = entry.name.removePrefix(prefix)
                if (!safeRelativePath(relative) || entry.size !in 0..MAX_ENTRY_BYTES)
                    throw IOException("Unsafe preset pack entry")
                val file = File(root, relative).canonicalFile
                if (!file.path.startsWith(root.path + File.separator)) throw IOException("Unsafe preset pack entry")
                file.parentFile?.mkdirs()
                zip.getInputStream(entry).use { input -> file.outputStream().use(input::copyTo) }
            }
        }
    }

    internal companion object {
        const val MAX_ENTRY_BYTES = 64L * 1024 * 1024

        /** No absolute paths, no "..", no empty or hidden-dot segments, no backslashes. */
        fun safeRelativePath(path: String): Boolean =
            path.isNotEmpty() && '\\' !in path && !path.startsWith("/") &&
                path.split('/').all { it.isNotEmpty() && it != "." && it != ".." && '\u0000' !in it }
    }
}
