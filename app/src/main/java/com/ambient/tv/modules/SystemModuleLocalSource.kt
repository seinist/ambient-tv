package com.ambient.tv.modules

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * A catalog and its packages in a folder, as `scripts/package_system_modules.py` writes them:
 * `manifest.json`, `manifest.json.sig` and one ZIP per ABI. Used only by local test builds.
 * Nothing read here is trusted: the store authenticates the catalog and verifies the archive
 * exactly as for a download.
 */
internal class SystemModuleLocalSource(private val directory: File) {
    /** Null when the folder holds no catalog. */
    fun catalog(): SystemModuleStore.SignedCatalog? {
        val manifest = File(directory, "manifest.json")
        val signature = File(directory, "manifest.json.sig")
        if (!regular(manifest) || !regular(signature)) return null
        val bytes = read(manifest, SystemModuleChannel.MAX_MANIFEST_BYTES)
        // The tag only names what the signature check must then confirm.
        val tag = try {
            Json.parseToJsonElement(bytes.decodeToString()).jsonObject["tag"]?.jsonPrimitive?.takeIf { it.isString }?.content
        } catch (_: Exception) {
            null
        } ?: throw IOException("Local module catalog has no tag")
        return SystemModuleStore.SignedCatalog(tag, bytes, read(signature, 256))
    }

    /** [build] comes from the authenticated catalog; its asset name is a fixed pattern there. */
    fun open(build: SystemModuleBuild): InputStream {
        if (!Regex("[a-z0-9]+--[A-Za-z0-9_-]+--[a-z0-9-]+[.]zip").matches(build.asset))
            throw IOException("Invalid local module asset name")
        val file = File(directory, build.asset)
        if (!regular(file) || file.length() != build.size) throw IOException("Local module package missing or wrong size")
        return file.inputStream()
    }

    private fun regular(file: File) = Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)

    private fun read(file: File, max: Int): ByteArray {
        if (file.length() !in 1..max.toLong()) throw IOException("Local module metadata out of bounds")
        return file.inputStream().use { input ->
            // Bounded even if the file grows while it is read.
            val buffer = ByteArray(max + 1)
            var size = 0
            while (size < buffer.size) {
                val count = input.read(buffer, size, buffer.size - size)
                if (count < 0) break
                size += count
            }
            if (size !in 1..max) throw IOException("Local module metadata out of bounds")
            buffer.copyOf(size)
        }
    }
}
