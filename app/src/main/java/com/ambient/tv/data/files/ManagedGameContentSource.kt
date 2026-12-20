package com.ambient.tv.data.files

import android.content.Context
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.nio.ByteBuffer
import java.nio.file.Files

/** Internal, read-only source. Never part of user FileSource preferences or media browsing. */
internal object ManagedGameContentSource {
    const val ID = "ambient-game-content"
    private const val KIND = "managed-game-content"
    const val RECEIPT = ".ambient-launch"
    val storageLock = kotlinx.coroutines.sync.Mutex()
    val source = FileSource(id = ID, name = "Libretro", kind = KIND, showInFiles = false)
    fun owns(source: FileSource) = source == this.source
    fun root(context: Context): File = File(context.filesDir, "games/content")
    fun resolve(context: Context, path: String): File {
        require(path.length <= 4096 && FilePaths.relative(path) == path)
        val root = root(context).absoluteFile
        val file = File(root, path).absoluteFile
        if (root.canonicalFile != root || file.canonicalFile != file || !(file == root || file.path.startsWith(root.path + File.separator)))
            throw FileNotFoundException("Unsafe managed content path")
        return file
    }
    fun stat(context: Context, path: String): FileEntry {
        val file = resolve(context, path)
        if (!file.exists()) throw FileNotFoundException(path)
        return FileEntry(ID, path, file.name, file.isDirectory, file.length(), file.lastModified(), FilePaths.mime(file.name))
    }
    fun list(context: Context, path: String, limit: Int, accept: (FileEntry) -> Boolean): FileListing {
        val folder = resolve(context, path)
        val entries = mutableListOf<FileEntry>()
        for (file in folder.listFiles() ?: throw FileNotFoundException(path)) {
            if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
            if (file.name.startsWith(".") || Files.isSymbolicLink(file.toPath())) continue
            val entry = stat(context, FilePaths.child(path, file.name))
            if (!entry.directory && !accept(entry)) continue
            if (entries.size >= limit) return FileListing(entries, true)
            entries += entry
        }
        return FileListing(entries.sortedWith(compareBy<FileEntry> { !it.directory }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }), false)
    }
    fun open(context: Context, path: String): SeekableMedia {
        val file = resolve(context, path)
        if (!file.isFile || file.name.startsWith(".")) throw FileNotFoundException(path)
        val stream = FileInputStream(file)
        val channel = stream.channel
        return object : SeekableMedia {
            override val size = channel.size()
            override fun read(position: Long, buffer: ByteArray, count: Int): Int = channel.read(ByteBuffer.wrap(buffer, 0, count), position)
            override fun close() = stream.close()
        }
    }
    /** Scan only declared launch entries; companion ROMs/levels are still available to the engine. */
    fun launchPaths(context: Context, system: String): Map<String, String?> = buildMap {
        val dir = resolve(context, system)
        for (folder in dir.listFiles().orEmpty()) {
            if (!folder.isDirectory || folder.name.startsWith(".") || Files.isSymbolicLink(folder.toPath())) continue
            val receipt = File(folder, RECEIPT)
            if (!receipt.isFile || receipt.length() !in 1..8192 || Files.isSymbolicLink(receipt.toPath())) continue
            val lines = receipt.readLines()
            val launch = lines.firstOrNull() ?: continue
            val path = "$system/${folder.name}/$launch"
            if (runCatching { resolve(context, path).isFile }.getOrDefault(false)) put(path, lines.getOrNull(2)?.takeIf { it.isNotBlank() && it.length <= 160 })
        }
    }
}
