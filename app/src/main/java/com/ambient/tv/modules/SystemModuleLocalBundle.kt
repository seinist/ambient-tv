package com.ambient.tv.modules

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * A module bundle from `./build.sh modular-local` (ambient-tv-modules-<module>-<abi>-<label>.zip):
 * the module's signed local catalog (manifest.json, manifest.json.sig) plus its packages for one ABI.
 * Nothing in it is trusted before [SystemModuleTrust] authenticated the catalog; every
 * package is then checked against its signed size and SHA-256 while it is staged.
 */
internal class SystemModuleLocalBundle private constructor(
    private val zip: ZipFile,
    val tag: String,
    val manifestBytes: ByteArray,
    val signature: ByteArray,
    val manifest: SystemModuleManifest,
) : AutoCloseable {
    /** The packages of this bundle that a host with [supported] modules can use. */
    fun modules(supported: Collection<SystemModule>): List<SystemModule> =
        manifest.modules.mapNotNull { SystemModule.fromId(it.module) }.distinct().filter { it in supported }

    /** Opens a package only if the bundle actually carries it (an ABI bundle holds one ABI). */
    fun open(build: SystemModuleBuild): InputStream {
        val entry = zip.getEntry(build.asset)?.takeIf { !it.isDirectory }
            ?: throw SystemModuleTrustException("Bundle does not contain ${build.asset}")
        if (entry.size != -1L && entry.size != build.size)
            throw SystemModuleTrustException("Bundle package size differs from the signed catalog")
        return zip.getInputStream(entry)
    }

    override fun close() = zip.close()

    companion object {
        const val MAX_BUNDLE_BYTES = 2L * 1024 * 1024 * 1024
        private const val MAX_ENTRIES = 256
        private val packageName = Regex("[a-z]+--[a-z0-9_-]+--[a-z0-9-]+[.]zip")

        /** Reads and authenticates the catalog; the caller closes the result. */
        fun open(file: File, trust: SystemModuleTrust): SystemModuleLocalBundle {
            if (!file.isFile || file.length() !in 1..MAX_BUNDLE_BYTES)
                throw SystemModuleTrustException("Not a module bundle")
            val zip = try { ZipFile(file) } catch (error: java.util.zip.ZipException) {
                throw SystemModuleTrustException("Not a module bundle: ${error.message}")
            }
            try {
                val entries = zip.entries().toList()
                val names = entries.map(ZipEntry::getName)
                if (entries.size > MAX_ENTRIES || names.size != names.toSet().size ||
                    names.any { it != "manifest.json" && it != "manifest.json.sig" && !packageName.matches(it) })
                    throw SystemModuleTrustException("Unexpected entries in module bundle")
                val manifest = read(zip, "manifest.json", SystemModuleChannel.MAX_MANIFEST_BYTES)
                val signature = read(zip, "manifest.json.sig", SystemModuleChannel.MAX_LOCAL_SIGNATURE_BYTES)
                val tag = tagOf(manifest)
                if (!SystemModuleChannel.isLocalTag(tag))
                    throw SystemModuleTrustException("Not a local module catalog")
                val authenticated = trust.authenticate(manifest, signature, tag)
                return SystemModuleLocalBundle(zip, tag, manifest, signature, authenticated)
            } catch (error: Throwable) {
                zip.close()
                throw error
            }
        }

        private fun read(zip: ZipFile, name: String, limit: Int): ByteArray {
            val entry = zip.getEntry(name) ?: throw SystemModuleTrustException("Module bundle lacks $name")
            if (entry.size > limit) throw SystemModuleTrustException("$name exceeds bounds")
            zip.getInputStream(entry).use { input ->
                val bytes = ByteArray(limit + 1)
                var count = 0
                while (count < bytes.size) {
                    val n = input.read(bytes, count, bytes.size - count)
                    if (n == -1) break
                    count += n
                }
                if (count !in 1..limit) throw SystemModuleTrustException("$name exceeds bounds")
                return bytes.copyOf(count)
            }
        }

        /** The signed manifest names its tag; it is only a lookup key until authentication. */
        private fun tagOf(manifest: ByteArray): String = try {
            val root = kotlinx.serialization.json.Json.parseToJsonElement(manifest.decodeToString(throwOnInvalidSequence = true))
            (root as kotlinx.serialization.json.JsonObject).getValue("tag").let {
                (it as kotlinx.serialization.json.JsonPrimitive).also { tag -> check(tag.isString) }.content
            }
        } catch (error: Exception) {
            if (error is IOException) throw error
            throw SystemModuleTrustException("Invalid module bundle catalog")
        }
    }
}

/** Outcome of one module from a bundle, for the settings dialog. */
internal data class SystemModuleLocalResult(val module: SystemModule, val build: SystemModuleBuild?, val failed: Boolean)
