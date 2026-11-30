package com.ambient.tv.games.metadata

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.FileTime
import java.util.PriorityQueue

/** One process-local owner for the preview cache. Network transfers never hold the cache lock. */
internal class GameArtworkPreviewCache(
    root: File,
    private val maxImageBytes: Long,
    private val ttlMillis: Long = 24L * 60 * 60 * 1000,
    private val maxEntries: Int = 48,
    private val maxBytes: Long = 32L * 1024 * 1024,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val root = root.absoluteFile.toPath()
    private val digestName = Regex("[a-f0-9]{64}")
    private val imageName = Regex("[a-f0-9]{64}\\.image")
    private val stageName = Regex("preview-stage-[0-9]+")
    private val legacyStageName = Regex("preview-[0-9]+\\.tmp")
    private val transferPartName = Regex("\\.artwork-[0-9]+\\.part")
    internal data class Directory(val path: Path, val key: Any?, val created: FileTime)
    internal class Stage internal constructor(
        internal val root: Directory, internal val owner: Directory, internal val directory: Directory,
    ) {
        val file: File get() = directory.path.resolve("payload").toFile()
    }
    private data class Entry(val owner: Directory, val path: Path, val attrs: BasicFileAttributes)
    private val active = mutableSetOf<Stage>()
    private val invalid = mutableSetOf<Stage>()

    init { require(maxEntries > 0 && maxBytes > 0 && maxImageBytes > 0 && ttlMillis > 0) }

    private fun attributes(path: Path): BasicFileAttributes? = try {
        Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
    } catch (_: java.nio.file.NoSuchFileException) { null }

    private fun directory(path: Path): Directory? {
        val attrs = attributes(path) ?: return null
        if (!attrs.isDirectory) return null
        return Directory(path, attrs.fileKey(), attrs.creationTime())
    }

    private fun same(directory: Directory): Boolean {
        val current = directory(directory.path) ?: return false
        // Some Android filesystems report mtime as creationTime; child creation changes mtime.
        return if (directory.key != null || current.key != null) directory.key == current.key
        else directory.created == current.created
    }

    private fun ensureDirectory(path: Path): Directory {
        if (attributes(path) == null) {
            try { Files.createDirectory(path) } catch (_: java.nio.file.FileAlreadyExistsException) { }
        }
        return directory(path) ?: throw IOException("Unsafe preview directory")
    }

    private fun ownerPath(owner: String): Path {
        require(digestName.matches(owner))
        return root.resolve(owner)
    }

    private fun imagePath(owner: Directory, key: String): Path {
        require(digestName.matches(key))
        return owner.path.resolve("$key.image")
    }

    private fun valid(attrs: BasicFileAttributes, time: Long): Boolean {
        val modified = attrs.lastModifiedTime().toMillis()
        return attrs.isRegularFile && attrs.size() in 1..minOf(maxImageBytes, maxBytes) &&
            modified <= time && time - modified in 0 until ttlMillis
    }

    @Synchronized
    fun get(owner: String, key: String): File? {
        val path = ownerPath(owner)
        val rootIdentity = directory(root) ?: return null
        val ownerIdentity = directory(path) ?: return null
        val image = imagePath(ownerIdentity, key)
        val attrs = attributes(image) ?: return null
        return image.toFile().takeIf { valid(attrs, now()) && same(rootIdentity) && same(ownerIdentity) }
    }

    @Synchronized
    fun begin(owner: String): Stage {
        val path = ownerPath(owner)
        val rootIdentity = ensureDirectory(root)
        val ownerIdentity = ensureDirectory(path)
        if (!same(rootIdentity) || !same(ownerIdentity)) throw IOException("Preview directory changed")
        val stagePath = Files.createTempDirectory(path, "preview-stage-")
        val stageIdentity = directory(stagePath) ?: throw IOException("Preview stage changed")
        return Stage(rootIdentity, ownerIdentity, stageIdentity).also { active.add(it) }
    }

    private fun owned(stage: Stage): Boolean =
        same(stage.root) && same(stage.owner) && same(stage.directory)

    private fun live(stage: Stage): Boolean = stage in active && stage !in invalid && owned(stage)

    /** Validate and publish only a live stage. The caller checks its current ROM ticket here. */
    @Synchronized
    fun publish(stage: Stage, key: String, validate: (File) -> Unit, checkActive: () -> Boolean): File? {
        if (!live(stage) || !checkActive() || !live(stage)) return null
        val path = stage.file.toPath()
        val before = attributes(path) ?: throw IOException("Missing preview payload")
        if (!before.isRegularFile || before.size() !in 1..minOf(maxImageBytes, maxBytes))
            throw IOException("Invalid preview payload")
        validate(stage.file)
        if (!live(stage) || !checkActive() || !live(stage)) return null
        val after = attributes(path) ?: throw IOException("Missing preview payload")
        if (!sameFile(before, after)) throw IOException("Preview payload changed during validation")
        val output = imagePath(stage.owner, key)
        val previous = attributes(output)
        if (previous != null && !previous.isRegularFile) throw IOException("Unsafe preview target")
        // Refresh the timestamp only for the newly downloaded, validated payload.
        Files.getFileAttributeView(path, BasicFileAttributeView::class.java, NOFOLLOW_LINKS)
            .setTimes(FileTime.fromMillis(now()), null, null)
        val sealed = attributes(path) ?: throw IOException("Missing preview payload")
        if (!sealed.isRegularFile || sealed.size() != before.size() || sealed.fileKey() != before.fileKey())
            throw IOException("Preview payload changed during validation")
        if (!live(stage) || !checkActive() || !live(stage)) return null
        val final = attributes(path) ?: throw IOException("Missing preview payload")
        if (!sameFile(sealed, final)) throw IOException("Preview payload changed before publication")
        val target = attributes(output)
        if (target != null && !target.isRegularFile) throw IOException("Unsafe preview target")
        Files.move(path, output, ATOMIC_MOVE, REPLACE_EXISTING)
        trim(stage.root, output)
        return output.toFile()
    }

    private fun sameFile(a: BasicFileAttributes, b: BasicFileAttributes): Boolean =
        a.isRegularFile && b.isRegularFile && a.size() == b.size() &&
            a.fileKey() == b.fileKey() && a.lastModifiedTime() == b.lastModifiedTime() &&
            a.creationTime() == b.creationTime()

    @Synchronized
    fun discard(stage: Stage) {
        if (!active.remove(stage)) return
        val removed = invalid.remove(stage)
        if (!owned(stage)) return
        cleanStage(stage.directory)
        if (removed && same(stage.root) && same(stage.owner)) deleteEmpty(stage.owner.path)
    }

    private fun deleteEmpty(path: Path) {
        try { Files.deleteIfExists(path) } catch (_: java.nio.file.DirectoryNotEmptyException) { }
    }

    private fun cleanStage(stage: Directory) {
        if (!same(stage)) return
        Files.newDirectoryStream(stage.path).use { entries ->
            for (path in entries) {
                if (!same(stage)) return
                val name = path.fileName.toString()
                if (name != "payload" && !transferPartName.matches(name)) continue
                val attrs = attributes(path) ?: continue
                // Never follow a link, and never recurse into unexpected directory entries.
                if (!attrs.isDirectory) Files.deleteIfExists(path)
            }
        }
        if (same(stage)) deleteEmpty(stage.path)
    }

    private fun deleteEntry(root: Directory, entry: Entry) {
        if (!same(root) || !same(entry.owner)) return
        val current = attributes(entry.path) ?: return
        if (sameFile(entry.attrs, current)) Files.deleteIfExists(entry.path)
    }

    /** Keep the protected new image first, then the newest bounded set of other images. */
    private fun trim(root: Directory, keep: Path?) {
        val time = now()
        val order = compareBy<Entry>({ it.attrs.lastModifiedTime() }, { it.path.toString() })
        val newest = PriorityQueue(order)
        val capacity = maxEntries - if (keep == null) 0 else 1
        var protected: Entry? = null
        forEachOwner(root) { owner ->
            Files.newDirectoryStream(owner.path).use { entries ->
                for (path in entries) {
                    if (!same(root) || !same(owner)) break
                    if (!imageName.matches(path.fileName.toString())) continue
                    val attrs = attributes(path) ?: continue
                    if (!attrs.isRegularFile) continue
                    val entry = Entry(owner, path, attrs)
                    if (path == keep) { protected = entry; continue }
                    if (!valid(attrs, time) || capacity == 0) deleteEntry(root, entry)
                    else {
                        newest.add(entry)
                        if (newest.size > capacity) deleteEntry(root, newest.remove())
                    }
                }
            }
        }
        var used = protected?.attrs?.size() ?: 0L
        for (entry in newest.sortedWith(order.reversed())) {
            if (entry.attrs.size() > maxBytes - used) deleteEntry(root, entry)
            else used += entry.attrs.size()
        }
    }

    private fun forEachOwner(root: Directory, action: (Directory) -> Unit) {
        if (!same(root)) return
        Files.newDirectoryStream(root.path).use { entries ->
            for (path in entries) {
                if (!same(root)) return
                if (!digestName.matches(path.fileName.toString())) continue
                directory(path)?.let(action)
            }
        }
    }

    @Synchronized
    fun removeOwner(owner: String) {
        val path = ownerPath(owner)
        val rootIdentity = directory(root) ?: return
        val ownerIdentity = directory(path) ?: return
        remove(rootIdentity, ownerIdentity)
    }

    /** Reconciliation also invalidates active stages, but never deletes an in-flight download. */
    @Synchronized
    fun reconcile(keepOwner: (String) -> Boolean) {
        val rootIdentity = directory(root) ?: return
        forEachOwner(rootIdentity) { owner ->
            if (!keepOwner(owner.path.fileName.toString())) remove(rootIdentity, owner)
            else {
                cleanOwner(rootIdentity, owner, removeImages = false)
                if (same(rootIdentity) && same(owner)) deleteEmpty(owner.path)
            }
        }
        trim(rootIdentity, null)
    }

    private fun remove(root: Directory, owner: Directory) {
        invalid.addAll(active.filter { it.owner.path == owner.path })
        cleanOwner(root, owner, removeImages = true)
        if (same(root) && same(owner)) deleteEmpty(owner.path)
    }

    private fun cleanOwner(root: Directory, owner: Directory, removeImages: Boolean) {
        if (!same(root) || !same(owner)) return
        val time = now()
        Files.newDirectoryStream(owner.path).use { entries ->
            for (path in entries) {
                if (!same(root) || !same(owner)) return
                val name = path.fileName.toString()
                if (imageName.matches(name)) {
                    val attrs = attributes(path) ?: continue
                    if (attrs.isRegularFile && (removeImages || !valid(attrs, time)))
                        deleteEntry(root, Entry(owner, path, attrs))
                } else if (legacyStageName.matches(name)) {
                    val attrs = attributes(path) ?: continue
                    if (attrs.isRegularFile) deleteEntry(root, Entry(owner, path, attrs))
                } else if (stageName.matches(name) && active.none { it.directory.path == path }) {
                    directory(path)?.let(::cleanStage)
                }
            }
        }
    }
}
