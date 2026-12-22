package com.ambient.tv.games

import android.content.Context
import com.ambient.tv.BuildConfig
import com.ambient.tv.data.files.FileKeys
import com.ambient.tv.data.files.ManagedGameContentSource
import com.ambient.tv.data.files.resolveGameContentPath
import com.ambient.tv.games.library.GameLibraryRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile
import javax.inject.Inject
import javax.inject.Singleton

/** Explicit downloads only; no boot polling or untrusted HTML execution on the television. */
@Singleton
internal class GameContentInstaller @Inject constructor(
    @ApplicationContext private val context: Context,
    private val library: GameLibraryRepository,
    private val storage: GameStorage,
    private val cores: GameCoreManager,
) {
    private val transfer = Mutex()
    val operations = GameContentOperations(CoroutineScope(SupervisorJob() + Dispatchers.IO))

    fun startInstall(manifest: GameContentManifest, p: GameContentPackage): Boolean =
        operations.start(p.id, p.title, removing = false) { progress -> install(manifest, p.id, progress) }

    fun startRemoval(p: GameContentPackage): Boolean =
        operations.start(p.id, p.title, removing = true) { progress ->
            uninstall(p, progress)
        }

    private val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(45, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).build()
    // GitHub redirects the signed catalogue assets to its CDN. No credentials are attached.
    private val metadataHttp = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
    private val work get() = resolveGameContentPath(context.filesDir, "games/content-work")
    private val receipts get() = resolveGameContentPath(context.filesDir, "games/content-receipts")
    private val signedCache get() = resolveGameContentPath(context.filesDir, "games/content-catalogue")

    suspend fun catalogue(refresh: Boolean = false): GameContentManifest = withContext(Dispatchers.IO) {
        fun fallback(): GameContentManifest = context.assets.open("libretro-content.json").use { input ->
            GameContentPolicy.decode(input.readBytes())
        }
        fun authenticated(data: ByteArray, sig: ByteArray): GameContentManifest {
            require(verifyCoreChannelSignature(data, sig, BuildConfig.CORES_PUBLIC_KEY)) { "Content manifest signature invalid" }
            return GameContentPolicy.decode(data)
        }
        val manifest = resolveGameContentPath(context.filesDir, "games/content-catalogue/manifest.json")
        val signature = resolveGameContentPath(context.filesDir, "games/content-catalogue/manifest.sig")
        val bundled = fallback()
        val cached = if (manifest.isFile && signature.isFile && manifest.length() <= GameContentPolicy.MAX_MANIFEST && signature.length() <= 512)
            runCatching { authenticated(manifest.readBytes(), signature.readBytes()) }.getOrNull() else null
        if (refresh) {
            require(BuildConfig.CORES_REPO.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")) && BuildConfig.CORES_PUBLIC_KEY.isNotBlank()) {
                "Signed content channel unavailable"
            }
            val url = "https://github.com/${BuildConfig.CORES_REPO}/releases/download/game-content-index/"
            val bytes = try {
                awaitCoreMetadata(metadataHttp.newCall(Request.Builder().url(url + "manifest.json").build()), GameContentPolicy.MAX_MANIFEST, true)
            } catch (_: CoreIndexNotFoundException) {
                // No catalogue has been published apart from the app's own: that one is current.
                timber.log.Timber.i("No separate game content catalogue published; keeping revision %d", maxOf(bundled.revision, cached?.revision ?: 0L))
                return@withContext cached?.takeIf { it.revision >= bundled.revision } ?: bundled
            }
            val sig = awaitCoreMetadata(metadataHttp.newCall(Request.Builder().url(url + "manifest.sig").build()), 512, false)
            val result = authenticated(bytes, sig)
            require(result.revision >= maxOf(bundled.revision, cached?.revision ?: 0L)) { "Content manifest is older than the installed catalogue" }
            signedCache.mkdirs(); manifest.writeBytes(bytes); signature.writeBytes(sig)
            return@withContext result
        }
        cached?.takeIf { it.revision >= bundled.revision } ?: bundled
    }

    fun compatible(p: GameContentPackage): Boolean {
        val abi = cores.abi ?: return false
        return GameSystems.byId(p.system)?.cores.orEmpty().any { it.id in p.cores &&
            (it.supportedAbis.isEmpty() || abi in it.supportedAbis) }
    }

    fun installed(p: GameContentPackage): Boolean = runCatching {
        if (p.kind == "playable") {
            val base = ManagedGameContentSource.resolve(context, "${p.system}/${p.id}")
            val receipt = resolveGameContentPath(base.takeIf { it.isDirectory } ?: return false, ManagedGameContentSource.RECEIPT)
            receipt.isFile && receipt.length() in 1..8192 && receipt.readLines().getOrNull(1) == p.sha256 &&
                present(p, base)
        } else {
            val receipt = resolveGameContentPath(context.filesDir, "games/content-receipts/${p.id}")
            receipt.isFile && receipt.length() < 128 && receipt.readText() == p.sha256 &&
                present(p, storage.systemDirectory)
        }
    }.getOrDefault(false)

    private fun present(p: GameContentPackage, base: File) = p.files.all {
        val file = resolveGameContentPath(base, it.path)
        file.isFile && file.length() == it.bytes
    }

    suspend fun install(manifest: GameContentManifest, id: String, progress: (GameContentProgress) -> Unit) = transfer.withLock {
        withContext(Dispatchers.IO) {
            GameContentPolicy.validate(manifest)
            check(!com.ambient.tv.ui.gamepad.GameInputRouting.active) { "Close the running game before installing content" }
            cleanAbandonedStages()
            for (p in GameContentPolicy.ordered(manifest, id)) {
                currentCoroutineContext().ensureActive()
                require(compatible(p)) { "No compatible core ABI for ${p.title}" }
                progress(GameContentProgress(p.title, GameContentStage.CHECKING))
                if (!installed(p) || !intact(p)) installOne(p, progress)
                if (p.kind == "playable") {
                    val folder = library.ensureContentFolder(p.system)
                    progress(GameContentProgress(p.title, GameContentStage.INDEXING))
                    library.scan(folder.id)
                    val launchId = FileKeys.key(ManagedGameContentSource.ID, "${p.system}/${p.id}/${p.launch}")
                    check(library.folderGame(folder.id, launchId) != null) {
                        "Downloaded content was not indexed in the game library: ${p.title}"
                    }
                }
            }
        }
    }

    private suspend fun intact(p: GameContentPackage): Boolean {
        val coroutine = currentCoroutineContext()
        val base = if (p.kind == "playable") ManagedGameContentSource.resolve(context, "${p.system}/${p.id}") else storage.systemDirectory
        return p.files.all { member ->
            val file = resolveGameContentPath(base, member.path)
            file.isFile && file.length() == member.bytes && hashFile(file) { coroutine.ensureActive() } == member.sha256
        }
    }

    /** Interrupted staging directories are not games; discard only known transaction remnants. */
    private fun cleanAbandonedStages() {
        work.listFiles().orEmpty().filter {
            it.isDirectory && (it.name.startsWith("removed-") || runCatching { UUID.fromString(it.name).toString() == it.name }.getOrDefault(false))
        }.forEach { check(deleteGameCacheTree(it)) { "Cannot clean interrupted content transfer" } }
    }

    private suspend fun installOne(p: GameContentPackage, progress: (GameContentProgress) -> Unit) {
        work.mkdirs()
        require(work.usableSpace > p.bytes + p.files.sumOf { it.bytes } + 16 * 1024 * 1024L) { "Not enough storage" }
        val stage = File(work, UUID.randomUUID().toString()).also { check(it.mkdir()) }
        try {
            val archive = File(stage, "archive")
            progress(GameContentProgress(p.title, GameContentStage.DOWNLOADING, 0))
            awaitCoreHttpResponse(http.newCall(Request.Builder().url(p.url).build())) { response, checkActive ->
                if (response.code != 200 || response.header("Content-Range") != null)
                    throw IOException("Incomplete content download (HTTP ${response.code}): ${p.title}")
                val body = response.body
                require(body.contentLength() == -1L || body.contentLength() == p.bytes) { "Content size changed" }
                var lastPercent = -1
                body.byteStream().use { input -> copyChecked(input, archive, p.bytes, p.sha256, checkActive) { n ->
                    val percent = (n * 100 / p.bytes).toInt()
                    if (percent != lastPercent) { lastPercent = percent; progress(GameContentProgress(p.title, GameContentStage.DOWNLOADING, percent)) }
                } }
            }
            progress(GameContentProgress(p.title, GameContentStage.EXTRACTING))
            val output = File(stage, "payload")
            val paths = GameArchivePaths(output)
            val coroutine = currentCoroutineContext()
            if (p.archive == "raw") {
                val part = p.files.single()
                archive.inputStream().use { copyChecked(it, paths.file(part.path), part.bytes, part.sha256, { coroutine.ensureActive() }) }
            } else ZipFile(archive).use { zip ->
                val entries = zip.entries().asSequence().take(16385).toList()
                require(entries.size <= 16384 && entries.map { it.name }.distinct().size == entries.size) { "Invalid ZIP entries" }
                val byName = entries.associateBy { it.name }
                p.files.forEach { part ->
                    val entry = requireNotNull(byName[part.member]) { "Required content missing" }
                    require(!entry.isDirectory && entry.size == part.bytes)
                    zip.getInputStream(entry).use { copyChecked(it, paths.file(part.path), part.bytes, part.sha256, { coroutine.ensureActive() }) }
                }
            }
            coroutine.ensureActive()
            ManagedGameContentSource.storageLock.withLock {
                library.withContentStorageUpdate {
                    check(!com.ambient.tv.ui.gamepad.GameInputRouting.active) { "Close the running game before installing content" }
                    if (p.kind == "playable") publishGame(p, output) else publishSupport(p, output)
                }
            }
        } finally { deleteGameCacheTree(stage) }
    }

    private fun publishGame(p: GameContentPackage, output: File) {
        val target = ManagedGameContentSource.resolve(context, "${p.system}/${p.id}")
        require(target.parentFile?.let { it.isDirectory || it.mkdirs() } == true)
        // A package can be repaired/replaced, but the prior complete tree remains until publish.
        File(output, ManagedGameContentSource.RECEIPT).writeText("${p.launch}\n${p.sha256}\n${p.title.replace('\n', ' ')}\n")
        val previous = resolveGameContentPath(context.filesDir, "games/content-work/previous-${p.system}-${p.id}")
        if (previous.exists()) {
            if (!target.exists()) Files.move(previous.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
            else check(deleteGameCacheTree(previous))
        }
        if (target.exists()) Files.move(target.toPath(), previous.toPath(), StandardCopyOption.ATOMIC_MOVE)
        try { Files.move(output.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE) }
        catch (failure: Exception) {
            if (previous.exists()) Files.move(previous.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
            throw failure
        }
        deleteGameCacheTree(previous)
    }

    private fun publishSupport(p: GameContentPackage, output: File) {
        val base = storage.systemDirectory.canonicalFile
        val targets = p.files.map { member ->
            val target = resolveGameContentPath(base, member.path)
            require(!target.exists() || (target.isFile && target.length() == member.bytes && hashFile(target) == member.sha256)) { "Existing system file differs: ${member.path}" }
            File(output, member.path) to target
        }
        val added = mutableListOf<File>()
        try {
            targets.forEach { (from, target) ->
                if (!target.exists()) {
                    require(target.parentFile?.let { it.isDirectory || it.mkdirs() } == true)
                    Files.move(from.toPath(), target.toPath()) // never replace an existing BIOS or user resource
                    added += target
                }
            }
            receipts.mkdirs(); resolveGameContentPath(context.filesDir, "games/content-receipts/${p.id}").writeText(p.sha256)
        } catch (failure: Exception) { added.forEach { it.delete() }; throw failure }
    }

    suspend fun uninstall(p: GameContentPackage, progress: (GameContentProgress) -> Unit) = transfer.withLock {
        withContext(Dispatchers.IO) {
            require(p.kind == "playable") // shared system data may be owned by users or other cores
            cleanAbandonedStages()
            GameContentPolicy.validate(GameContentManifest(1, listOf(p.copy(dependencies = emptyList()))))
            ManagedGameContentSource.storageLock.withLock {
                library.withContentStorageUpdate {
                    check(!com.ambient.tv.ui.gamepad.GameInputRouting.active) { "Close the running game before removing content" }
                    val target = ManagedGameContentSource.resolve(context, "${p.system}/${p.id}")
                    // Remove an unpublished prior tree as well, so uninstall cannot resurrect it.
                    check(deleteGameCacheTree(resolveGameContentPath(context.filesDir, "games/content-work/previous-${p.system}-${p.id}")))
                    if (target.exists()) {
                        work.mkdirs(); val removed = File(work, "removed-${UUID.randomUUID()}")
                        Files.move(target.toPath(), removed.toPath(), StandardCopyOption.ATOMIC_MOVE)
                        deleteGameCacheTree(removed)
                    }
                }
            }
            progress(GameContentProgress(p.title, GameContentStage.INDEXING))
            val folder = library.ensureContentFolder(p.system)
            library.scan(folder.id)
            val launchId = FileKeys.key(ManagedGameContentSource.ID, "${p.system}/${p.id}/${p.launch}")
            check(library.folderGame(folder.id, launchId) == null) {
                "Removed content is still indexed in the game library: ${p.title}"
            }
        }
    }

    private fun copyChecked(input: InputStream, target: File, length: Long, expected: String,
                            active: () -> Unit, progress: (Long) -> Unit = {}) {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        target.outputStream().use { out ->
            while (true) {
                active(); val n = input.read(buffer)
                if (n < 0) break
                total += n; if (total > length) throw IOException("Content exceeds signed size")
                out.write(buffer, 0, n); digest.update(buffer, 0, n); progress(total)
            }
        }
        require(total == length && hex(digest.digest()) == expected) { "Content integrity verification failed" }
    }
    private fun hashFile(file: File, active: () -> Unit = {}): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input -> val buffer = ByteArray(65536); while (true) { active(); val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) } }
        return hex(digest.digest())
    }
    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it.toInt() and 255) }
}
