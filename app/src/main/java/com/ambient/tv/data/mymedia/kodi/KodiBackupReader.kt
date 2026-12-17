package com.ambient.tv.data.mymedia.kodi

import com.ambient.tv.data.files.FileAccess
import com.ambient.tv.data.files.FileEntry
import com.ambient.tv.data.files.FileSource
import com.ambient.tv.data.files.SeekableMedia
import com.ambient.tv.data.mymedia.scan.MyMediaScanner
import java.io.File
import java.io.InputStream
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * One Kodi backup as the importer sees it (plan section 11.2 step 1, reference Teil B §0): the
 * backup add-on's folder or ZIP, or a raw copy of `.kodi`/`userdata`. Everything is addressed by
 * its place below Kodi's home folder ("userdata/Database/MyVideos131.db", "saves/…"); the
 * backup's own layout is resolved through the add-on's manifest `xbmcbackup.val`.
 *
 * Nothing is ever written to the backup. Databases are copied into the app's cache and only those
 * copies are opened.
 */
sealed class KodiBackup {
    enum class Form { ADDON_FOLDER, ADDON_ZIP, RAW }

    abstract val form: Form
    abstract val label: String
    /** Kodi build string from the manifest; null for raw copies. */
    abstract val kodiBuild: String?

    /** Home-relative folder ("userdata/Database/") → where it is in the backup. Longest prefix wins. */
    internal abstract val mappings: List<Pair<String, String>>

    /** Whether anything of [homePrefix] ("userdata/Thumbnails/") is in the backup. */
    abstract fun contains(homePrefix: String): Boolean

    /** Copies the files [wanted] picks (by home-relative path) into [target], keeping that path. */
    abstract suspend fun extract(target: File, wanted: (String) -> Boolean, maxBytes: Long = Long.MAX_VALUE): List<String>

    /** Streams the files [wanted] picks; [handle] gets each one's home-relative path and content. */
    abstract suspend fun read(wanted: (String) -> Boolean, maxBytes: Int, handle: suspend (String, ByteArray) -> Unit)

    /** One file by its home-relative path ("userdata/Thumbnails/a/abcdef12.jpg"); null when absent. */
    abstract suspend fun readOne(homePath: String, maxBytes: Int): ByteArray?

    /** [relative] below [target]; a name that would lead outside it ("..", a manifest's odd path) is refused. */
    protected fun inside(target: File, relative: String): File {
        val base = target.canonicalFile
        val file = File(base, relative).canonicalFile
        require(file.path.startsWith(base.path + File.separator)) { "Path outside the backup folder" }
        return file
    }

    /** Releases an open archive; folders hold nothing open. */
    open fun close() = Unit

    protected fun home(backupRelative: String): String? {
        val lower = backupRelative.lowercase(Locale.ROOT)
        val match = mappings.filter { (_, folder) -> folder.isEmpty() || lower.startsWith(folder.lowercase(Locale.ROOT).trimEnd('/') + "/") || lower == folder.lowercase(Locale.ROOT).trimEnd('/') }
            .maxByOrNull { it.second.length } ?: return null
        val rest = if (match.second.isEmpty()) backupRelative else backupRelative.substring(match.second.trimEnd('/').length).trimStart('/')
        return match.first.trimEnd('/').let { if (it.isEmpty()) rest else "$it/$rest" }
    }

    /** The backup add-on's folder or a raw copy, on any Files source. */
    class Folder(
        private val access: FileAccess,
        private val source: FileSource,
        private val root: String,
        override val form: Form,
        override val label: String,
        override val kodiBuild: String?,
        override val mappings: List<Pair<String, String>>,
    ) : KodiBackup() {
        private val folders = mutableSetOf<String>()
        override fun contains(homePrefix: String) = homePrefix.trimEnd('/').lowercase(Locale.ROOT) in folders

        override suspend fun extract(target: File, wanted: (String) -> Boolean, maxBytes: Long): List<String> {
            val out = mutableListOf<String>()
            walk { home, entry ->
                if (!wanted(home)) return@walk
                require(entry.size <= maxBytes) { "File too large: ${entry.name}" }
                val file = inside(target, home).apply { parentFile?.mkdirs() }
                copy(entry.path, file, maxBytes)
                out += home
            }
            return out
        }

        override suspend fun read(wanted: (String) -> Boolean, maxBytes: Int, handle: suspend (String, ByteArray) -> Unit) {
            walk { home, entry ->
                if (!wanted(home) || entry.size > maxBytes) return@walk
                val bytes = try { access.readBytes(source, entry.path, maxBytes) } catch (error: CancellationException) { throw error } catch (_: Exception) { return@walk }
                handle(home, bytes)
            }
        }

        /** Reads one file by its home-relative path without listing its folder; null when absent. */
        override suspend fun readOne(homePath: String, maxBytes: Int): ByteArray? {
            if (!KodiPaths.safeRelative(homePath)) return null
            val (home, folder) = mappings.filter { (home, _) -> homePath.lowercase(Locale.ROOT).startsWith(home.lowercase(Locale.ROOT)) }
                .maxByOrNull { it.first.length } ?: return null
            val relative = homePath.substring(home.length).trimStart('/')
            val base = if (folder.isEmpty()) root else resolveFolder(folder) ?: return null
            return try { access.readBytes(source, MyMediaScanner.join(base, relative), maxBytes) }
                catch (error: CancellationException) { throw error } catch (_: Exception) { null }
        }

        /** Walks the mapped folders; folder names below them are compared without regard to case. */
        private suspend fun walk(visit: suspend (String, FileEntry) -> Unit) {
            val seen = mutableSetOf<String>()
            for ((home, folder) in mappings.sortedBy { it.second.length }) {
                val start = if (folder.isEmpty()) root else resolveFolder(folder) ?: continue
                if (!seen.add(start)) continue
                val queue = ArrayDeque<Pair<String, String>>()
                queue += start to home.trimEnd('/')
                while (queue.isNotEmpty()) {
                    currentCoroutineContext().ensureActive()
                    val (path, homePath) = queue.removeFirst()
                    folders += homePath.lowercase(Locale.ROOT)
                    val listing = try { access.list(source, path, 50_000) { true } } catch (error: CancellationException) { throw error } catch (_: Exception) { continue }
                    for (entry in listing.entries) {
                        val childHome = if (homePath.isEmpty()) entry.name else "$homePath/${entry.name}"
                        if (entry.directory) {
                            // A deeper mapping owns its own folder (avoid visiting it twice).
                            if (mappings.any { it.second.isNotEmpty() && it.second.length > folder.length && resolvedEquals(it.second, entry.path) }) continue
                            if (wantedPrefix(childHome)) queue += entry.path to childHome
                        } else visit(childHome, entry)
                    }
                }
            }
        }

        /** Only folders that can hold something the importer reads. */
        private fun wantedPrefix(home: String): Boolean {
            val lower = home.lowercase(Locale.ROOT)
            return INTERESTING.any { lower.startsWith(it) || it.startsWith("$lower/") }
        }

        private val resolved = HashMap<String, String?>()

        private fun resolvedEquals(folder: String, path: String): Boolean = resolved[folder] == path

        private suspend fun resolveFolder(folder: String): String? = resolved.getOrPut(folder) {
            var current = root
            for (segment in folder.trim('/').split('/').filter(String::isNotEmpty)) {
                val listing = try { access.list(source, current, 5_000) { false } } catch (error: CancellationException) { throw error } catch (_: Exception) { return@getOrPut null }
                current = listing.entries.firstOrNull { it.directory && it.name.equals(segment, ignoreCase = true) }?.path ?: return@getOrPut null
            }
            current
        }

        private suspend fun copy(path: String, target: File, maxBytes: Long) = runInterruptible(Dispatchers.IO) {
            access.open(source, path).use { media ->
                val input = media.asStream()
                target.outputStream().use { output ->
                    val buffer = ByteArray(256 * 1024)
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= maxBytes) { "Kodi file too large" }
                        output.write(buffer, 0, count)
                    }
                    require(media.size < 0 || total == media.size) { "Incomplete Kodi file" }
                }
            }
        }
    }

    /**
     * The backup add-on's ZIP (DEFLATE/ZIP64, `<stamp>/…` entries). Its central directory is read
     * from the end of the file, so single entries (thumbnails) are read without a copy of the archive.
     */
    class Zip(
        private val zip: SeekableZip,
        override val label: String,
        override val kodiBuild: String?,
        override val mappings: List<Pair<String, String>>,
    ) : KodiBackup() {
        override val form = Form.ADDON_ZIP
        override fun contains(homePrefix: String) = entries.keys.any { it.startsWith(homePrefix, ignoreCase = true) }

        /** Home-relative path → entry. */
        private val entries: Map<String, SeekableZip.Entry> by lazy {
            zip.entries.mapNotNull { entry ->
                val inner = entry.name.replace('\\', '/').substringAfter('/', "")
                if (inner.isEmpty() || entry.name.endsWith("/") || ".." in inner.split('/')) return@mapNotNull null
                home(inner)?.let { it.lowercase(Locale.ROOT) to entry }
            }.toMap()
        }

        override suspend fun extract(target: File, wanted: (String) -> Boolean, maxBytes: Long): List<String> {
            val out = mutableListOf<String>()
            for ((home, entry) in entries) {
                currentCoroutineContext().ensureActive()
                val original = originalHome(entry) ?: home
                if (!wanted(original)) continue
                require(entry.size <= maxBytes) { "File too large: ${entry.name}" }
                val file = inside(target, original).apply { parentFile?.mkdirs() }
                runInterruptible(Dispatchers.IO) { zip.open(entry).use { input -> file.outputStream().use { input.copyTo(it, 256 * 1024) } } }
                out += original
            }
            return out
        }

        override suspend fun read(wanted: (String) -> Boolean, maxBytes: Int, handle: suspend (String, ByteArray) -> Unit) {
            for ((home, entry) in entries) {
                currentCoroutineContext().ensureActive()
                val original = originalHome(entry) ?: home
                if (!wanted(original) || entry.size > maxBytes) continue
                val bytes = runCatching { runInterruptible(Dispatchers.IO) { zip.open(entry).use { it.readBytes() } } }.getOrNull() ?: continue
                handle(original, bytes)
            }
        }

        /** Reads one file by its home-relative path; null when the archive does not have it. */
        override suspend fun readOne(homePath: String, maxBytes: Int): ByteArray? {
            val entry = entries[homePath.lowercase(Locale.ROOT)] ?: return null
            if (entry.size > maxBytes) return null
            return runCatching { runInterruptible(Dispatchers.IO) { zip.open(entry).use { it.readBytes() } } }.getOrNull()
        }

        private fun originalHome(entry: SeekableZip.Entry): String? = home(entry.name.replace('\\', '/').substringAfter('/', ""))

        override fun close() = zip.close()
    }

    companion object {
        /** Folders below Kodi's home the importer ever reads. */
        internal val INTERESTING = listOf(
            "userdata/database", "userdata/thumbnails", "userdata/profiles", "userdata/savestates", "userdata/games",
            "userdata/addon_data/game.libretro", "saves", "userdata/sources.xml", "userdata/passwords.xml",
            "userdata/advancedsettings.xml", "userdata/profiles.xml",
        )

        /** Default folders of the add-on's simple mode (manifest missing or unreadable). */
        val ADDON_DEFAULT = listOf(
            "userdata/Database/" to "database/",
            "userdata/Thumbnails/" to "thumbnails/",
            "userdata/profiles/" to "profiles/",
            "userdata/Savestates/" to "game_saves/",
            "userdata/addon_data/" to "addon_data/",
            "userdata/" to "config/",
        )

        /** Mappings from the manifest's `directories` (`name` → `special://…` path). */
        fun manifestMappings(text: String): Pair<List<Pair<String, String>>, String?> = runCatching {
            val root = Json.parseToJsonElement(text).jsonObject
            val build = root["xbmc_version"]?.jsonPrimitive?.content
            val dirs = root["directories"]?.jsonArray.orEmpty().mapNotNull { element ->
                val o = element.jsonObject
                val name = o["name"]?.jsonPrimitive?.content ?: return@mapNotNull null
                val special = o["path"]?.jsonPrimitive?.content ?: return@mapNotNull null
                val home = KodiPaths.specialRelative(special.trimEnd('/') + "/") ?: return@mapNotNull null
                if (!KodiPaths.safeRelative(name.trim('/')) || (home.isNotEmpty() && !KodiPaths.safeRelative(home))) return@mapNotNull null
                home to name.trim('/') + "/"
            }
            (dirs.ifEmpty { ADDON_DEFAULT }) to build
        }.getOrDefault(ADDON_DEFAULT to null)

        /** A raw copy rooted at `.kodi` (contains userdata/) or at `userdata` itself. */
        fun rawMappings(rootIsUserdata: Boolean): List<Pair<String, String>> =
            if (rootIsUserdata) listOf("userdata/" to "") else listOf("" to "")

        fun isZipName(name: String): Boolean = Regex("^[0-9]{12}.*\\.zip$", RegexOption.IGNORE_CASE).matches(name)
        fun isStampName(name: String): Boolean = Regex("^[0-9]{12}.*$").matches(name)
    }
}

/** A [SeekableMedia] as a sequential stream. */
internal fun SeekableMedia.asStream(): InputStream = object : InputStream() {
    private var position = 0L
    private val scratch = ByteArray(256 * 1024)
    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) <= 0) -1 else one[0].toInt() and 0xFF
    }
    override fun read(target: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (size in 0..position) return -1
        val count = this@asStream.read(position, scratch, minOf(length, scratch.size))
        if (count <= 0) return -1
        System.arraycopy(scratch, 0, target, offset, count)
        position += count
        return count
    }
    override fun close() = Unit
}
