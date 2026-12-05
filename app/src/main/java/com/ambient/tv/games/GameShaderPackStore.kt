package com.ambient.tv.games

import android.content.Context
import com.ambient.tv.BuildConfig
import com.ambient.tv.ui.games.GameUpscaleShaderSources
import com.ambient.tv.games.RetroShaderConfig as ShaderConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.Serializable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipInputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Signed, opt-in GLSL ES 100 shader packs. No downloaded .so, scripts or arbitrary shader
 * repositories. V2 additionally permits a bounded RetroArch program and a fixed-size resolve. The app's embedded core-channel P-256 key is the
 * trust anchor. All bytes are bounded *before* metadata or shader text is admitted.
 */
@Serializable
data class GameShaderPackManifest(
    val version: Int = 1,
    val id: String,
    val title: String,
    val presets: List<GameShaderPackPreset>,
)

@Serializable
data class GameShaderPackPreset(
    val id: String,
    val title: String,
    val category: String,
    val sha256: String,
    val license: String,
    val sourceUrl: String,
    val sourceFormat: String = "fragment",
    val scale: Int = 1,
    val inputLinear: Boolean = false,
    val resolveLinear: Boolean = false,
    val nativePasses: List<GameShaderNativePass> = emptyList(),
    val nativeGraphs: Map<String, GameShaderNativeGraph> = emptyMap(),
    val nativeOnly: Boolean = false,
    val glesPasses: List<GameShaderGlesPass> = emptyList(),
)

@Serializable
data class GameShaderGlesPass(val sha256: String, val scale: Int, val linear: Boolean, val floatFramebuffer: Boolean)

@Serializable
data class GameShaderNativePass(val sha256: String, val scale: Int, val linear: Boolean)

/** Stable external selection syntax: pack-id/preset-id, never a filesystem path. */
data class InstalledGameShaderPreset(
    val selection: String,
    val title: String,
    val category: String,
    val license: String,
    val packTitle: String,
    val nativeOnly: Boolean = false,
    val nativeTransfers: Set<String> = emptySet(),
    val guidedTransfers: Set<String> = emptySet(),
)

data class GameShaderPackRevision(
    val id: String,
    val title: String,
    val version: Int,
    val digest: String,
    val presetCount: Int,
)

data class GameShaderPackInstallation(
    val content: GameShaderPackRevision,
    val installedAt: Long,
    val bytes: Long,
)

internal data class VerifiedGameShaderPack(
    val manifest: GameShaderPackManifest,
    val manifestBytes: ByteArray,
    val signature: ByteArray,
    val shaderSources: Map<String, ByteArray>,
)

internal object GameShaderPackArchive {
    const val MAX_ARCHIVE_BYTES = 512 * 1024
    const val MAX_UNCOMPRESSED_BYTES = 256 * 1024
    const val MAX_ADVANCED_ARCHIVE_BYTES = 8 * 1024 * 1024
    private const val MAX_ADVANCED_UNCOMPRESSED_BYTES = 16 * 1024 * 1024
    private const val MAX_ADVANCED_MANIFEST_BYTES = 256 * 1024
    private const val MAX_SHADER_BYTES = 16 * 1024
    private const val MAX_ENTRIES = 1024
    private val idPattern = Regex("[a-z0-9][a-z0-9_-]{0,39}")
    private val hashPattern = Regex("[0-9a-f]{64}")
    private val categories = setOf("scaling", "crt", "handheld", "signal", "effects")
    private val json = Json { ignoreUnknownKeys = false }

    fun validId(id: String) = idPattern.matches(id)

    fun verify(input: InputStream, publicKey: String): VerifiedGameShaderPack {
        if (publicKey.isBlank()) throw IOException("Shader signing public key is not configured")
        val entries = LinkedHashMap<String, ByteArray>()
        var total = 0
        var extractedBytes = 0
        ZipInputStream(BudgetInputStream(input, MAX_ADVANCED_ARCHIVE_BYTES)).use { archive ->
            while (true) {
                val entry = archive.nextEntry ?: break
                if (entry.isDirectory || ++total > MAX_ENTRIES) throw IOException("Invalid shader archive entries")
                val name = entry.name
                val allowed = name == "manifest.json" || name == "manifest.sig" ||
                    Regex("shaders/[a-z0-9][a-z0-9_-]{0,39}\\.frag").matches(name) ||
                    Regex("slang/[a-z0-9][a-z0-9_-]{0,39}-[01]\\.slang").matches(name) ||
                    Regex("graph/[a-z0-9][a-z0-9_-]{0,39}-(sdr|pq|hlg|scrgb)-(1[0-5]|[0-9])\\.slang").matches(name) ||
                    Regex("graph/[a-z0-9][a-z0-9_-]{0,39}-(sdr|pq|hlg|scrgb)-lut[0-3]\\.png").matches(name) ||
                    Regex("gles/[a-z0-9][a-z0-9_-]{0,39}-[0-6]\\.glsl").matches(name)
                if (!allowed || entries.containsKey(name)) throw IOException("Unsafe or duplicate shader file")
                val maxSize = when {
                    name == "manifest.json" -> MAX_ADVANCED_MANIFEST_BYTES
                    name == "manifest.sig" -> 512
                    name.startsWith("graph/") && name.endsWith(".png") -> GameShaderGraphPolicy.MAX_TEXTURE_BYTES
                    name.startsWith("graph/") -> GameShaderGraphPolicy.MAX_SOURCE_BYTES
                    else -> MAX_SHADER_BYTES
                }
                val bytes = readBounded(archive, maxSize)
                extractedBytes += bytes.size
                if (extractedBytes > MAX_ADVANCED_UNCOMPRESSED_BYTES) throw IOException("Shader content too large")
                entries[name] = bytes
                archive.closeEntry()
            }
        }
        val raw = entries["manifest.json"] ?: throw IOException("Shader manifest missing")
        val sig = entries["manifest.sig"] ?: throw IOException("Shader signature missing")
        if (!GameCoreChannel.verify(raw, sig, publicKey)) throw IOException("Invalid shader manifest signature")
        val manifest = runCatching { json.decodeFromString<GameShaderPackManifest>(raw.decodeToString()) }
            .getOrElse { throw IOException("Malformed shader manifest", it) }
        if (manifest.version !in 1..4 || !validId(manifest.id) || manifest.title.length !in 1..100 ||
            manifest.presets.isEmpty() || manifest.presets.size > if (manifest.version == 4) 64 else 32)
            throw IOException("Unsupported shader pack metadata")
        if (manifest.version < 4 && (extractedBytes > MAX_UNCOMPRESSED_BYTES ||
                raw.size > 32 * 1024 || entries.size > 80))
            throw IOException("Legacy shader pack exceeds size limit")
        val seen = HashSet<String>()
        val needed = HashSet<String>()
        var uncompressed = raw.size + sig.size
        for (preset in manifest.presets) {
            if (!validId(preset.id) || !seen.add(preset.id) || preset.title.length !in 1..100 ||
                preset.category !in categories || !hashPattern.matches(preset.sha256) ||
                preset.license.length !in 2..90 || preset.sourceUrl.length !in 1..400 ||
                !preset.sourceUrl.startsWith("https://") || !validFormat(manifest.version, preset))
                throw IOException("Invalid shader preset entry")
            val path = "shaders/" + preset.id + ".frag"
            needed.add(path)
            val bytes = entries[path] ?: throw IOException("Missing signed shader source")
            if (digest(bytes) != preset.sha256) throw IOException("Shader source checksum mismatch")
            if (!validSource(preset, bytes)) throw IOException("Unsupported GLSL program")
            uncompressed += bytes.size
            preset.nativePasses.forEachIndexed { index, pass ->
                val nativePath = nativeFile(preset.id, index)
                needed.add(nativePath)
                val native = entries[nativePath] ?: throw IOException("Missing signed Slang source")
                if (digest(native) != pass.sha256 || !validNativeSource(native)) throw IOException("Invalid Slang source")
                uncompressed += native.size
            }
            preset.glesPasses.forEachIndexed { index, pass ->
                val path = glesFile(preset.id, index)
                if (!needed.add(path)) throw IOException("Duplicate GLES pass")
                val data = entries[path] ?: throw IOException("Missing signed GLES pass")
                if (!validGlesSource(data, pass.sha256)) throw IOException("Invalid GLES pass")
                uncompressed += data.size
            }
            for ((transfer, graph) in preset.nativeGraphs) {
                val graphEntries = graphEntries(preset.id, transfer, graph)
                var graphBytes = 0
                for ((name, hash) in graphEntries) {
                    if (!needed.add(name)) throw IOException("Duplicate graph resource")
                    val data = entries[name] ?: throw IOException("Missing signed graph resource")
                    if (!validGraphResource(name, hash, data)) throw IOException("Invalid graph resource")
                    graphBytes += data.size
                }
                if (graphBytes > GameShaderGraphPolicy.MAX_GRAPH_BYTES) throw IOException("Shader graph too large")
                uncompressed += graphBytes
            }
            if (uncompressed > MAX_ADVANCED_UNCOMPRESSED_BYTES) throw IOException("Shader content too large")
        }
        if (entries.keys != needed + setOf("manifest.json", "manifest.sig"))
            throw IOException("Unexpected shader archive file")
        return VerifiedGameShaderPack(manifest, raw, sig, needed.associateWith { entries.getValue(it) })
    }

    /** V1 remains byte-compatible; the new contract permits only a single
     * reviewed RetroArch program, normalized input and an optional 2x/3x resolve.
     * No arbitrary chain, includes, textures, or filesystem references. */
    fun nativeFile(id: String, index: Int) = "slang/$id-$index.slang"
    fun glesFile(id: String, index: Int) = "gles/$id-$index.glsl"

    fun validGlesSource(bytes: ByteArray, expected: String): Boolean {
        if (bytes.size !in 1..MAX_SHADER_BYTES || digest(bytes) != expected) return false
        val source = bytes.decodeToString()
        return source.contains("VERTEX") && source.contains("FRAGMENT") &&
            source.contains("void main") && source.contains("VertexCoord") && source.contains("TexCoord") &&
            !Regex("(?m)^\\s*#\\s*(include|extension|version)\\b").containsMatchIn(source)
    }

    private fun validGlesPasses(version: Int, preset: GameShaderPackPreset): Boolean {
        val passes = preset.glesPasses
        if (passes.isEmpty()) return true
        // Exact bounded legacy chains, including ScaleFX metric targets and normalized source.
        return version == 4 && !preset.nativeOnly && preset.sourceFormat == "fragment" &&
            preset.category == "scaling" && passes.size in 2..7 &&
            passes.all { hashPattern.matches(it.sha256) && it.scale in 1..3 } &&
            passes.first().scale == 1 && !passes.first().floatFramebuffer &&
            passes.last().scale == 1 && !passes.last().floatFramebuffer &&
            passes.count { it.floatFramebuffer } <= 2
    }

    fun graphEntries(id: String, transfer: String, graph: GameShaderNativeGraph): List<Pair<String, String>> =
        graph.passes.mapIndexed { i, p -> GameShaderGraphPolicy.sourceFile(id, transfer, i) to p.sha256 } +
            graph.textures.mapIndexed { i, t -> GameShaderGraphPolicy.textureFile(id, transfer, i) to t.sha256 }

    fun validGraphResource(name: String, expected: String, bytes: ByteArray): Boolean =
        digest(bytes) == expected && if (name.endsWith(".png")) GameShaderGraphPolicy.validTexture(bytes)
        else GameShaderGraphPolicy.validSource(bytes)

    private fun validGraphs(version: Int, preset: GameShaderPackPreset): Boolean {
        if (preset.nativeGraphs.isEmpty()) return !preset.nativeOnly
        return version == 4 && preset.nativeGraphs.size <= 4 &&
            preset.nativeGraphs.all { (transfer, graph) ->
                transfer in GameShaderGraphPolicy.transfers && GameShaderGraphPolicy.valid(graph) &&
                    (transfer != "sdr" || graph.method == "direct")
            } && (!preset.nativeOnly || preset.sourceFormat == "fragment")
    }

    fun validNativeSource(bytes: ByteArray): Boolean {
        if (bytes.size !in 1..MAX_SHADER_BYTES) return false
        val source = bytes.decodeToString()
        return source.startsWith("#version 450") &&
            source.split("#pragma stage vertex").size == 2 &&
            source.split("#pragma stage fragment").size == 2 &&
            source.indexOf("#pragma stage vertex") < source.indexOf("#pragma stage fragment") &&
            !Regex("(?m)^\\s*#\\s*(include|extension|reference)\\b").containsMatchIn(source) &&
            !Regex("(?m)^\\s*#\\s*pragma\\s+format\\b").containsMatchIn(source) &&
            !GameShaderGraphPolicy.referencesHistory(source)
    }

    private fun validNativePasses(version: Int, preset: GameShaderPackPreset): Boolean {
        val passes = preset.nativePasses
        if (passes.isEmpty()) return true
        if (version !in 3..4 || preset.sourceFormat != "retroarch-glsl" || passes.size !in 1..2 ||
            passes.any { !hashPattern.matches(it.sha256) || it.scale !in 1..3 }) return false
        // Single viewport pass, or one fixed 2x/3x source pass then viewport resolve.
        return if (passes.size == 1) passes[0].scale == 1 && preset.scale == 1
        else passes[0].scale == preset.scale && preset.scale in 2..3 && passes[1].scale == 1
    }

    fun validFormat(version: Int, preset: GameShaderPackPreset): Boolean = validNativePasses(version, preset) && validGraphs(version, preset) && validGlesPasses(version, preset) && when (preset.sourceFormat) {
        "fragment" -> preset.scale == 1 && !preset.inputLinear && !preset.resolveLinear
        "retroarch-glsl" -> version in 2..4 && preset.category == "scaling" &&
            preset.scale in 1..3 && (preset.scale > 1 || !preset.resolveLinear)
        else -> false
    }

    fun validSource(preset: GameShaderPackPreset, bytes: ByteArray): Boolean {
        if (bytes.size !in 1..MAX_SHADER_BYTES) return false
        val source = bytes.decodeToString()
        if (source.isBlank() || !source.contains("void main") ||
            Regex("(?m)^\\s*#\\s*(include|extension|version)\\b").containsMatchIn(source)) return false
        return when (preset.sourceFormat) {
            "fragment" -> source.contains("sampler2D texture") && source.contains("varying")
            "retroarch-glsl" -> source.contains("VERTEX") && source.contains("FRAGMENT") &&
                Regex("sampler2D\\s+Texture\\b").containsMatchIn(source) &&
                source.contains("VertexCoord") && source.contains("TexCoord")
            else -> false
        }
    }

    fun digest(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun readBounded(input: InputStream, max: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) return out.toByteArray()
            if (n == 0) continue
            if (out.size() + n > max) throw IOException("Oversized shader entry")
            out.write(buffer, 0, n)
        }
    }

    private class BudgetInputStream(input: InputStream, private val max: Int) : FilterInputStream(input) {
        private var used = 0
        override fun read(): Int {
            if (used >= max) throw IOException("Shader archive exceeds size limit")
            val c = super.read()
            if (c >= 0) used++
            return c
        }
        override fun read(dst: ByteArray, off: Int, len: Int): Int {
            if (used >= max) throw IOException("Shader archive exceeds size limit")
            val n = super.read(dst, off, minOf(len, max - used))
            if (n > 0) used += n
            return n
        }
    }
}

@Singleton
class GameShaderPackStore @Inject constructor(@ApplicationContext private val context: Context) {
    // Recovery happens once per process, under the store's synchronized API.
    // Never promote uncommitted incoming data, even when its signature is valid.
    private val directory: File by lazy {
        File(context.noBackupFilesDir, "games/shader-packs").also(::recoverInterruptedInstalls)
    }
    private val key: String get() = BuildConfig.CORES_PUBLIC_KEY
    private val json = Json { ignoreUnknownKeys = false }
    // Process-lifetime immutable snapshots: native parsing can outlive a UI choice,
    // removal or update. Bound the total and never delete a live native dependency.
    private val nativeSnapshots: File by lazy {
        File(context.noBackupFilesDir, "games/shader-pack-native-snapshots").apply {
            deleteRecursively()
            check(mkdirs())
        }
    }
    // A single V4 pack can contain 64 presets x 4 transfers. Retain the
    // immutable closures across live renderer switches, within a hard disk
    // byte limit as well as a directory limit. Never evict a live snapshot.
    private var nativeSnapshotBytes = 0L
    private var nativeSnapshotCount = 0

    private fun reserveSnapshot(bytes: Long) {
        check(bytes > 0 && nativeSnapshotCount < 512 &&
            bytes <= 128L * 1024 * 1024 - nativeSnapshotBytes)
    }

    private fun recordSnapshot(bytes: Long) {
        nativeSnapshotBytes += bytes
        nativeSnapshotCount++
    }

    val available: Boolean get() = key.isNotBlank()
    private val changes = MutableStateFlow(0L)
    val revision = changes.asStateFlow()

    private fun previous(root: File, id: String) = File(root, ".previous-pack-$id")
    private fun removed(root: File, id: String) = File(root, ".removed-pack-$id")

    // A removed directory is never a recovery candidate. Reclaim it before
    // admitting another install so failed cleanup cannot grow the disk budget.
    private fun reclaimRemoved(root: File): Boolean {
        val retired = root.listFiles()?.filter { it.name.startsWith(".removed-pack-") }
            ?: return !root.exists()
        return retired.all { it.deleteRecursively() }
    }

    private fun recoverPrevious(root: File, id: String): Boolean {
        val backup = previous(root, id)
        if (!backup.exists()) return true
        val target = File(root, id)
        // If publication already happened, keep the fully authenticated new
        // version. Otherwise restore only a fully authenticated old version.
        if (validateInstalled(target, id) != null) return backup.deleteRecursively()
        if (validateInstalled(backup, id) == null) return backup.deleteRecursively()
        if (target.exists() && !target.deleteRecursively()) return false
        return backup.renameTo(target)
    }

    private fun recoverInterruptedInstalls(root: File) {
        // A build without the publisher key cannot distinguish corrupted data
        // from a valid previous installation. It must not delete either.
        if (!available || !root.isDirectory) return
        reclaimRemoved(root)
        root.listFiles().orEmpty().filter { it.name.startsWith(".previous-pack-") }.forEach { backup ->
            val id = backup.name.removePrefix(".previous-pack-")
            if (GameShaderPackArchive.validId(id)) recoverPrevious(root, id)
        }
        // Older versions used an anonymous backup directory. Recover it only
        // if its signed catalog identifies the missing target unambiguously.
        root.listFiles().orEmpty().filter {
            it.name.startsWith(".previous-") && !it.name.startsWith(".previous-pack-")
        }.sortedByDescending { it.lastModified() }.forEach { backup ->
            val id = runCatching {
                val file = File(backup, "manifest.json")
                check(file.length() in 1..262144)
                json.decodeFromString<GameShaderPackManifest>(file.readText()).id
            }.getOrNull()
            if (id == null || !GameShaderPackArchive.validId(id) ||
                validateInstalled(backup, id) == null) {
                backup.deleteRecursively()
            } else {
                val target = File(root, id)
                if (validateInstalled(target, id) != null) backup.deleteRecursively()
                else if (!target.exists() || target.deleteRecursively()) backup.renameTo(target)
            }
        }
        root.listFiles().orEmpty().filter { it.name.startsWith(".incoming-") }
            .forEach { it.deleteRecursively() }
    }

    /** Fully validate the archive, then install with recoverable publication.
     * An invalid pack never replaces a valid one. */
    @Synchronized
    fun install(input: InputStream): GameShaderPackManifest = installChecked(input, null)

    /** Explicit offline import: only the complete published package format is accepted. */
    @Synchronized
    fun installLocal(input: InputStream): GameShaderPackManifest =
        installChecked(input, null, requireComplete = true)

    /** Check the advertised signed manifest before any modification of installed files. */
    @Synchronized
    fun installChecked(input: InputStream, expected: GameShaderPackRevision?, requireComplete: Boolean = false): GameShaderPackManifest {
        val verified = GameShaderPackArchive.verify(input, key)
        val actual = revisionOf(verified.manifest, verified.manifestBytes)
        if (requireComplete && (actual.id != "ambient-extras" || actual.version != 4))
            throw IOException("Only the complete Ambient TV shader package is supported")
        if (expected != null && actual != expected) throw IOException("Shader release changed during download")
        if ((expected != null || requireComplete) && installation(actual.id)?.content == actual) return verified.manifest
        directory.mkdirs()
        if (!reclaimRemoved(directory)) throw IOException("Cannot reclaim removed shader pack")
        val id = verified.manifest.id
        val target = File(directory, id)
        if (!recoverPrevious(directory, id)) throw IOException("Cannot recover previous shader pack")
        // Installed packs must have a hard disk/count budget, independent of archive limits.
        if (!target.exists() && directory.listFiles().orEmpty().count {
                it.isDirectory && GameShaderPackArchive.validId(it.name)
            } >= 8) throw IOException("Installed shader pack limit reached")
        val staging = File(directory, ".incoming-" + UUID.randomUUID().toString())
        if (!staging.mkdir()) throw IOException("Cannot prepare shader pack")
        try {
            File(staging, "manifest.json").writeBytes(verified.manifestBytes)
            File(staging, "manifest.sig").writeBytes(verified.signature)
            verified.shaderSources.forEach { (path, bytes) ->
                File(staging, path.substringAfterLast('/')).writeBytes(bytes)
            }
            // A local/backup-corrupted pack cannot become the active shader.
            validateInstalled(staging, id) ?: throw IOException("Shader pack validation failed")
            val backup = previous(directory, id)
            val hadOld = target.exists()
            if (hadOld && !target.renameTo(backup)) throw IOException("Cannot retain previous shader pack")
            if (!staging.renameTo(target)) {
                if (hadOld && !backup.renameTo(target)) {
                    // Preserve the signed backup for the next recovery attempt.
                    throw IOException("Cannot finish shader pack install; previous version retained for recovery")
                }
                throw IOException("Cannot finish shader pack install")
            }
            if (hadOld) backup.deleteRecursively()
            changes.value += 1
            return verified.manifest
        } finally {
            staging.deleteRecursively()
        }
    }

    @Synchronized
    fun remove(packId: String): Boolean {
        if (!GameShaderPackArchive.validId(packId)) return false
        // A retired legacy backup can remain after an unsuccessful recovery.
        // Do not allow an explicit removal to resurrect it on next launch.
        for (old in directory.listFiles().orEmpty().filter {
            it.name.startsWith(".previous-") && !it.name.startsWith(".previous-pack-")
        }) {
            val id = runCatching {
                val file = File(old, "manifest.json")
                check(file.length() in 1..262144)
                json.decodeFromString<GameShaderPackManifest>(file.readText()).id
            }.getOrNull()
            if (id == packId && !old.deleteRecursively()) return false
        }
        // Delete a retired backup first, so an interrupted removal cannot
        // silently resurrect an explicitly removed pack on the next launch.
        val backup = previous(directory, packId)
        if (backup.exists() && !backup.deleteRecursively()) return false
        val target = File(directory, packId)
        if (!target.isDirectory) return false
        val retired = removed(directory, packId)
        if (retired.exists() && !retired.deleteRecursively()) return false
        // Commit removal by a same-directory rename, not a partial recursive
        // delete of the published pack. Readers see either the old directory
        // or no pack; even process death during cleanup cannot resurrect it.
        if (!target.renameTo(retired)) return false
        changes.value += 1
        // Native snapshots are independent immutable closures. Cleanup is
        // best effort; remaining bytes block subsequent installs until reclaimed.
        retired.deleteRecursively()
        return true
    }

    private fun revisionOf(manifest: GameShaderPackManifest, raw: ByteArray) =
        GameShaderPackRevision(manifest.id, manifest.title, manifest.version,
            GameShaderPackArchive.digest(raw), manifest.presets.size)

    /** Authenticate the exact manifest used by the archive, without fetching shader bytes. */
    fun remoteRevision(raw: ByteArray, signature: ByteArray): GameShaderPackRevision {
        if (raw.size !in 1..262144 || signature.size !in 1..512 ||
            !GameCoreChannel.verify(raw, signature, key)) throw IOException("Invalid shader manifest signature")
        val manifest = runCatching { json.decodeFromString<GameShaderPackManifest>(raw.decodeToString()) }
            .getOrElse { throw IOException("Malformed shader manifest", it) }
        if (manifest.version !in 1..4 || !GameShaderPackArchive.validId(manifest.id) ||
            manifest.presets.isEmpty() || manifest.presets.size > (if (manifest.version == 4) 64 else 32))
            throw IOException("Unsupported shader pack metadata")
        return revisionOf(manifest, raw)
    }

    @Synchronized
    fun installedManifest(packId: String): GameShaderPackManifest? =
        if (GameShaderPackArchive.validId(packId)) validateInstalled(File(directory, packId), packId) else null

    @Synchronized
    fun installation(packId: String): GameShaderPackInstallation? {
        if (!GameShaderPackArchive.validId(packId)) return null
        val folder = File(directory, packId)
        val manifest = validateInstalled(folder, packId) ?: return null
        val raw = File(folder, "manifest.json")
        return GameShaderPackInstallation(revisionOf(manifest, raw.readBytes()),
            raw.lastModified(), folder.listFiles().orEmpty().filter { it.isFile }.sumOf { it.length() })
    }

    /** Small, lazily verified installed catalog; no HTTP traffic when opening a game. */
    @Synchronized
    fun installed(): List<InstalledGameShaderPreset> =
        directory.listFiles().orEmpty().filter { it.isDirectory && GameShaderPackArchive.validId(it.name) }
            .take(8)
            .flatMap { folder ->
                val manifest = validateInstalled(folder) ?: return@flatMap emptyList()
                manifest.presets.map { p ->
                    InstalledGameShaderPreset(manifest.id + "/" + p.id, p.title, p.category, p.license, manifest.title,
                        p.nativeOnly, p.nativeGraphs.keys + (if (p.nativePasses.isNotEmpty()) setOf("sdr") else emptySet()),
                        p.nativeGraphs.filterValues { it.method == "hdr-guided" }.keys)
                }
            }

    @Synchronized
    fun config(selection: String?): ShaderConfig.Custom? {
        if (selection == null) return null
        val split = selection.split('/')
        if (split.size != 2 || split.any { !GameShaderPackArchive.validId(it) }) return null
        val folder = File(directory, split[0])
        // Verify the signed catalog, then only the selected GLES chain.
        // Reading every HDR/neural closure at each switch is unnecessary.
        val manifest = readInstalledManifest(folder) ?: return null
        val preset = manifest.presets.firstOrNull { it.id == split[1] } ?: return null
        val sourceFile = File(folder, preset.id + ".frag")
        val bytes = runCatching {
            check(sourceFile.isFile && sourceFile.length() in 1..16384)
            sourceFile.readBytes()
        }.getOrNull() ?: return null
        if (bytes.size > 16 * 1024 || GameShaderPackArchive.digest(bytes) != preset.sha256) return null
        if (!GameShaderPackArchive.validSource(preset, bytes)) return null
        if (preset.glesPasses.isNotEmpty()) return runCatching {
            ShaderConfig.Custom(preset.glesPasses.mapIndexed { i, pass ->
                val file = File(folder, GameShaderPackArchive.glesFile(preset.id, i).substringAfterLast('/'))
                check(file.isFile && file.length() in 1..16384)
                val data = file.readBytes()
                check(GameShaderPackArchive.validGlesSource(data, pass.sha256))
                val source = data.decodeToString()
                ShaderConfig.Custom.ShaderPass(
                    vertex = "#version 100\n#define VERTEX\n$source",
                    fragment = "#version 100\n#define FRAGMENT\n$source",
                    linear = pass.linear, scale = pass.scale.toFloat(), floatFramebuffer = pass.floatFramebuffer,
                )
            })
        }.getOrNull()
        if (preset.sourceFormat == "fragment") return ShaderConfig.Custom(listOf(
            ShaderConfig.Custom.ShaderPass(vertex = VERTEX, fragment = bytes.decodeToString(), linear = false),
        ))
        fun pass(source: String, scale: Float = 1f, linear: Boolean = false) =
            ShaderConfig.Custom.ShaderPass(
                vertex = "#version 100\n#define VERTEX\n$source",
                fragment = "#version 100\n#define FRAGMENT\n$source",
                linear = linear, scale = scale,
            )
        // Exactly the same padded/flipped core-image normalization as built-ins.
        // linear describes OUTPUT sampling, not the current pass's input.
        return ShaderConfig.Custom(buildList {
            add(pass(GameUpscaleShaderSources.STOCK, linear = preset.inputLinear))
            add(pass(bytes.decodeToString(), preset.scale.toFloat(), preset.resolveLinear))
            if (preset.scale > 1) add(pass(GameUpscaleShaderSources.STOCK))
        })
    }

    /** Capture the GLES configuration and authenticated revision together. An
     * install/remove cannot interleave with either half of this resolution. */
    @Synchronized
    fun resolve(selection: String?): Pair<ShaderConfig.Custom, String>? {
        val config = config(selection) ?: return null
        val id = checkNotNull(selection).substringBefore('/')
        return runCatching {
            val file = File(File(directory, id), "manifest.json")
            check(file.length() in 1..262144)
            config to GameShaderPackArchive.digest(file.readBytes())
        }.getOrNull()
    }

    /** Materialize only the selected, verified transfer closure. No downloaded preset or external path
     * is accepted: the filename, shader paths, dimensions and sampling are generated here. */
    @Synchronized
    fun prepareNative(selection: String, expectedManifest: String, transfer: String = "sdr"): String? = runCatching {
        val split = selection.split('/')
        if (split.size != 2 || split.any { !GameShaderPackArchive.validId(it) }) return@runCatching null
        val folder = File(directory, split[0])
        val manifest = readInstalledManifest(folder) ?: return@runCatching null
        val preset = manifest.presets.firstOrNull { it.id == split[1] } ?: return@runCatching null
        val graph = preset.nativeGraphs[transfer]
        if (graph == null && (transfer != "sdr" || preset.nativePasses.isEmpty())) return@runCatching null
        val manifestFile = File(folder, "manifest.json")
        check(manifestFile.length() in 1..262144)
        val revision = GameShaderPackArchive.digest(manifestFile.readBytes())
        if (revision != expectedManifest) return@runCatching null
        if (graph != null) return@runCatching prepareGraph(folder, preset.id, transfer, revision, graph)
        val identity = revision + "-" + preset.id
        val root = nativeSnapshots
        val target = File(root, identity)
        val filename = "external-scale" + preset.nativePasses[0].scale + ".slangp"
        val output = File(target, filename)
        val sources = preset.nativePasses.mapIndexed { index, pass ->
            val file = File(folder, GameShaderPackArchive.nativeFile(preset.id, index).substringAfterLast('/'))
            check(file.isFile && file.length() in 1..16384)
            val bytes = file.readBytes()
            check(GameShaderPackArchive.validNativeSource(bytes) && GameShaderPackArchive.digest(bytes) == pass.sha256)
            bytes
        }
        val descriptor = buildString {
            appendLine("shaders = " + sources.size)
            preset.nativePasses.forEachIndexed { index, pass ->
                appendLine("shader$index = pass$index.slang")
                appendLine("filter_linear$index = " + pass.linear)
                appendLine("scale_type$index = " + if (pass.scale > 1) "source" else "viewport")
                appendLine("scale$index = " + pass.scale + ".0")
                appendLine("wrap_mode$index = clamp_to_edge")
            }
        }
        if (target.exists()) {
            check(output.isFile && output.length() == descriptor.toByteArray().size.toLong() &&
                output.readText() == descriptor)
            sources.forEachIndexed { i, bytes ->
                val path = File(target, "pass$i.slang")
                check(path.isFile && path.length() == bytes.size.toLong() &&
                    MessageDigest.isEqual(path.readBytes(), bytes))
            }
        } else {
            val bytes = sources.sumOf { it.size.toLong() } + descriptor.toByteArray().size
            reserveSnapshot(bytes)
            val staging = File(root, ".incoming-" + UUID.randomUUID())
            check(staging.mkdir())
            try {
                sources.forEachIndexed { i, bytes -> File(staging, "pass$i.slang").writeBytes(bytes) }
                File(staging, filename).writeText(descriptor)
                check(staging.renameTo(target))
                recordSnapshot(bytes)
            } finally { staging.deleteRecursively() }
        }
        output.absolutePath
    }.getOrNull()

    private fun prepareGraph(folder: File, id: String, transfer: String, revision: String, graph: GameShaderNativeGraph): String {
        val root = nativeSnapshots
        val target = File(root, "$revision-$id-$transfer")
        val name = "external-graph-$transfer.slangp"
        val output = File(target, name)
        val descriptor = GameShaderGraphPolicy.descriptor(graph).toByteArray()
        val files = LinkedHashMap<String, ByteArray>()
        files[name] = descriptor
        GameShaderPackArchive.graphEntries(id, transfer, graph).forEachIndexed { index, (path, hash) ->
            val file = File(folder, path.substringAfterLast('/'))
            val max = if (path.endsWith(".png")) GameShaderGraphPolicy.MAX_TEXTURE_BYTES else GameShaderGraphPolicy.MAX_SOURCE_BYTES
            check(file.isFile && file.length() in 1..max.toLong())
            val bytes = file.readBytes()
            check(GameShaderPackArchive.validGraphResource(path, hash, bytes))
            files[if (index < graph.passes.size) "pass$index.slang" else "lut" + (index - graph.passes.size) + ".png"] = bytes
        }
        check(files.values.sumOf { it.size.toLong() } <= GameShaderGraphPolicy.MAX_GRAPH_BYTES.toLong() + 16 * 1024)
        if (target.exists()) {
            files.forEach { (filename, bytes) ->
                val path = File(target, filename)
                check(path.isFile && path.length() == bytes.size.toLong() &&
                    MessageDigest.isEqual(path.readBytes(), bytes))
            }
        } else {
            val bytes = files.values.sumOf { it.size.toLong() }
            reserveSnapshot(bytes)
            val staging = File(root, ".incoming-" + UUID.randomUUID())
            check(staging.mkdir())
            try {
                files.forEach { (filename, data) -> File(staging, filename).writeBytes(data) }
                check(staging.renameTo(target))
                recordSnapshot(bytes)
            } finally { staging.deleteRecursively() }
        }
        return output.absolutePath
    }

    private fun readInstalledManifest(folder: File, expectedId: String = folder.name): GameShaderPackManifest? = runCatching {
        if (!folder.isDirectory) return@runCatching null
        val manifestFile = File(folder, "manifest.json")
        val signatureFile = File(folder, "manifest.sig")
        if (manifestFile.length() !in 1..262144 || signatureFile.length() !in 1..512)
            return@runCatching null
        val raw = manifestFile.readBytes()
        val sig = signatureFile.readBytes()
        if (!GameCoreChannel.verify(raw, sig, key)) return@runCatching null
        val manifest = json.decodeFromString<GameShaderPackManifest>(raw.decodeToString())
        if (manifest.version !in 1..4 || manifest.id != expectedId ||
            manifest.presets.isEmpty() || manifest.presets.size > if (manifest.version == 4) 64 else 32) return@runCatching null
        if (manifest.presets.map { it.id }.toSet().size != manifest.presets.size || manifest.presets.any {
            !GameShaderPackArchive.validId(it.id) || !it.sha256.matches(Regex("[0-9a-f]{64}")) ||
                !GameShaderPackArchive.validFormat(manifest.version, it)
        }) return@runCatching null
        manifest
    }.getOrNull()

    // Full validation remains mandatory at installation and catalog inspection.
    // Resolution verifies individual content hashes again, before handing any
    // selected source to the renderer or immutable native snapshot.
    private fun validateInstalled(folder: File, expectedId: String = folder.name): GameShaderPackManifest? = runCatching {
        val manifest = readInstalledManifest(folder, expectedId) ?: return@runCatching null
        if (manifest.presets.any {
                File(folder, it.id + ".frag").let { source ->
                    !source.isFile || source.length() !in 1..16384 ||
                        source.readBytes().let { bytes -> GameShaderPackArchive.digest(bytes) != it.sha256 ||
                            !GameShaderPackArchive.validSource(it, bytes) }
                }
        }) return@runCatching null
        if (manifest.presets.any { preset -> preset.nativePasses.withIndex().any { (index, pass) ->
            val source = File(folder, GameShaderPackArchive.nativeFile(preset.id, index).substringAfterLast('/'))
            !source.isFile || source.length() !in 1..16384 ||
                source.readBytes().let { bytes -> GameShaderPackArchive.digest(bytes) != pass.sha256 ||
                    !GameShaderPackArchive.validNativeSource(bytes) }
        } }) return@runCatching null
        for (preset in manifest.presets) for ((i, pass) in preset.glesPasses.withIndex()) {
            val file = File(folder, GameShaderPackArchive.glesFile(preset.id, i).substringAfterLast('/'))
            if (!file.isFile || file.length() !in 1..16384 ||
                !GameShaderPackArchive.validGlesSource(file.readBytes(), pass.sha256)) return@runCatching null
        }
        for (preset in manifest.presets) for ((transfer, graph) in preset.nativeGraphs) {
            var graphBytes = 0L
            for ((name, hash) in GameShaderPackArchive.graphEntries(preset.id, transfer, graph)) {
                val file = File(folder, name.substringAfterLast('/'))
                val max = if (name.endsWith(".png")) GameShaderGraphPolicy.MAX_TEXTURE_BYTES else GameShaderGraphPolicy.MAX_SOURCE_BYTES
                if (!file.isFile || file.length() !in 1..max.toLong() ||
                    !GameShaderPackArchive.validGraphResource(name, hash, file.readBytes())) return@runCatching null
                graphBytes += file.length()
            }
            if (graphBytes > GameShaderGraphPolicy.MAX_GRAPH_BYTES) return@runCatching null
        }
        manifest
    }.getOrNull()

    companion object {
        private const val VERTEX = """
            attribute vec4 vPosition;
            attribute vec2 vCoordinate;
            varying highp vec2 coords;
            void main() {
                coords = vCoordinate;
                gl_Position = vPosition;
            }
        """
    }
}
