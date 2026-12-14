package com.ambient.tv.games

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest

internal data class CoreIndexRevisionSnapshot(
    val tag: String,
    val created: String,
    val digest: String,
    val tags: Set<String>,
)

internal interface CoreIndexRevisionStore {
    fun load(profile: String): CoreIndexRevisionSnapshot?
    fun save(profile: String, snapshot: CoreIndexRevisionSnapshot)
    fun <T> withLock(profile: String, action: () -> T): T = action()
}

/**
 * App-private, non-backed-up high-water marks. One bounded ledger per channel and trust identity.
 * The sibling anchor is independent of the ledger directory. A missing or older primary must
 * never be treated as an unused channel while the anchor survives. Write primary first, then
 * anchor; a strictly forward primary is recoverable after interruption between the two renames.
 * Both copies use the existing ACI1 encoding. An intact old single-copy ledger is migrated on read.
 */
internal class FileCoreIndexRevisionStore(directory: File) : CoreIndexRevisionStore {
    private val root = directory.toPath().toAbsolutePath().normalize()

    private fun path(profile: String): Path {
        require(profile in setOf("baseline", "optimized", "optimized-a57"))
        return root.resolve("$profile.bin")
    }

    private fun anchorPath(profile: String): Path =
        root.resolveSibling("${root.fileName}.$profile.anchor")

    private fun attributes(path: Path): BasicFileAttributes? = try {
        Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
    } catch (_: NoSuchFileException) { null }

    private fun regular(path: Path): BasicFileAttributes? = attributes(path)?.also {
        if (!it.isRegularFile) throw IOException("Invalid core index ledger file: $path")
    }

    private fun sameIdentity(before: BasicFileAttributes, after: BasicFileAttributes): Boolean =
        before.fileKey() == null || before.fileKey() == after.fileKey()

    private fun sameFile(before: BasicFileAttributes?, after: BasicFileAttributes?): Boolean =
        if (before == null || after == null) before == null && after == null
        else sameIdentity(before, after) && before.size() == after.size() &&
            before.lastModifiedTime() == after.lastModifiedTime()

    private fun lockPath(profile: String): Path {
        path(profile)
        return root.resolveSibling("${root.fileName}.$profile.lock")
    }

    private fun checkLock(profile: String) {
        val path = lockPath(profile)
        val locked = heldLocks.get()?.get(path) ?: throw IOException("Core index ledger lock is not held")
        val current = regular(path) ?: throw IOException("Missing core index ledger lock")
        if (!sameIdentity(locked, current)) throw IOException("Core index ledger lock was replaced")
    }

    override fun <T> withLock(profile: String, action: () -> T): T = synchronized(processLock) {
        val lockPath = lockPath(profile)
        val held = heldLocks.get() ?: HashMap<Path, BasicFileAttributes>().also { heldLocks.set(it) }
        // Direct load/save and independently constructed stores can share a held lock on this
        // thread. Never reacquire an overlapping OS lock or trust a replaced lock pathname.
        if (lockPath in held) {
            checkLock(profile)
            val result = action()
            checkLock(profile)
            return@synchronized result
        }
        try {
            val existing = regular(lockPath)
            FileChannel.open(lockPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS).use { channel ->
                channel.lock().use {
                    val locked = regular(lockPath) ?: throw IOException("Missing core index ledger lock")
                    if (existing != null && !sameIdentity(existing, locked))
                        throw IOException("Core index ledger lock was replaced")
                    held[lockPath] = locked
                    try {
                        val result = action()
                        checkLock(profile)
                        result
                    } finally { held.remove(lockPath) }
                }
            }
        } finally {
            if (held.isEmpty()) heldLocks.remove()
        }
    }

    private fun directoryAttributes(path: Path): BasicFileAttributes? = attributes(path)?.also {
        if (!it.isDirectory) throw IOException("Invalid core index ledger directory: $path")
    }

    private fun requireSameDirectory(path: Path, before: BasicFileAttributes) {
        val after = directoryAttributes(path) ?: throw IOException("Missing core index ledger directory")
        if (!sameIdentity(before, after)) throw IOException("Core index ledger directory was replaced")
    }

    override fun load(profile: String): CoreIndexRevisionSnapshot? = withLock(profile) { loadLocked(profile) }

    // Each profile/trust copy has one staging name, protected by its stable OS lock.
    // Recovery can discard an interrupted, uncommitted stage without scanning the directory.
    private fun stagePath(file: Path): Path = file.resolveSibling(".${file.fileName}.revision.tmp")

    private fun cleanStage(profile: String, file: Path) {
        val parent = directoryAttributes(file.parent) ?: return
        val stage = stagePath(file)
        val stale = regular(stage) ?: return
        requireSameDirectory(file.parent, parent)
        if (!sameFile(stale, regular(stage))) throw IOException("Core index ledger stage changed during recovery")
        checkLock(profile)
        Files.delete(stage)
    }

    private fun loadLocked(profile: String): CoreIndexRevisionSnapshot? {
        val file = path(profile)
        val anchor = anchorPath(profile)
        cleanStage(profile, file)
        cleanStage(profile, anchor)
        val anchored = readSnapshot(profile, anchor)
        val parent = directoryAttributes(root)
        val current = if (parent == null) null else readSnapshot(profile, file).also {
            requireSameDirectory(root, parent)
        }
        if (current == null) {
            if (anchored != null) throw IOException("Previously verified core index ledger is missing")
            return null
        }
        if (anchored != current) {
            if (anchored != null) requireAdvance(anchored, current)
            // Legacy single-copy migration or recovery after the primary rename.
            writeSnapshot(profile, anchor, current)
        }
        requireSameDirectory(root, checkNotNull(parent))
        return current
    }

    private fun requireAdvance(previous: CoreIndexRevisionSnapshot, next: CoreIndexRevisionSnapshot) {
        if (checkNotNull(parseCoreIndexCreated(next.created)) <= checkNotNull(parseCoreIndexCreated(previous.created)) ||
            next.tag in previous.tags || next.tags.size <= previous.tags.size || !next.tags.containsAll(previous.tags))
            throw IOException("Core index ledger regressed or diverged from its anchor")
    }

    private fun readSnapshot(profile: String, file: Path): CoreIndexRevisionSnapshot? {
        val before = regular(file) ?: return null
        return FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS).use { channel ->
            val length = channel.size()
            if (length != before.size() || length !in (DIGEST_BYTES + 1L)..MAX_BYTES)
                throw IOException("Invalid core index ledger size")
            val bytes = ByteArray(length.toInt())
            val buffer = ByteBuffer.wrap(bytes)
            while (buffer.hasRemaining()) {
                if (channel.read(buffer) <= 0) throw IOException("Incomplete core index ledger")
            }
            if (channel.read(ByteBuffer.allocate(1)) != -1 || channel.size() != length || !sameFile(before, regular(file)))
                throw IOException("Core index ledger changed during read")
            val payloadSize = bytes.size - DIGEST_BYTES
            val digestEngine = MessageDigest.getInstance("SHA-256")
            digestEngine.update(bytes, 0, payloadSize)
            if (!MessageDigest.isEqual(digestEngine.digest(), bytes.copyOfRange(payloadSize, bytes.size)))
                throw IOException("Invalid core index ledger checksum")
            val input = DataInputStream(ByteArrayInputStream(bytes, 0, payloadSize))
            if (input.readInt() != MAGIC) throw IOException("Invalid core index ledger version")
            val tag = input.readUTF()
            val created = input.readUTF()
            val digest = input.readUTF()
            val count = input.readInt()
            if (count !in 1..MAX_TAGS) throw IOException("Invalid core index ledger count")
            val tags = LinkedHashSet<String>()
            repeat(count) {
                val value = input.readUTF()
                if (!validTag(profile, value) || !tags.add(value)) throw IOException("Invalid core index ledger tag history")
            }
            if (input.read() != -1) throw IOException("Invalid core index ledger payload")
            CoreIndexRevisionSnapshot(tag, created, digest, tags).also { validate(profile, it) }
        }
    }

    override fun save(profile: String, snapshot: CoreIndexRevisionSnapshot) = withLock(profile) {
        val file = path(profile)
        validate(profile, snapshot)
        val previous = loadLocked(profile)
        if (previous == snapshot) return@withLock
        if (previous != null) requireAdvance(previous, snapshot)
        if (directoryAttributes(root) == null) {
            try { Files.createDirectory(root) } catch (_: FileAlreadyExistsException) { }
            if (directoryAttributes(root) == null) throw IOException("Cannot create core index ledger directory")
        }
        writeSnapshot(profile, file, snapshot)
        writeSnapshot(profile, anchorPath(profile), snapshot)
    }

    private fun writeSnapshot(profile: String, file: Path, snapshot: CoreIndexRevisionSnapshot) {
        validate(profile, snapshot)
        val parent = file.parent
        val directory = directoryAttributes(parent) ?: throw IOException("Missing core index ledger parent")
        val existing = regular(file)
        cleanStage(profile, file)
        val stage = Files.createFile(stagePath(file))
        val stageIdentity = regular(stage) ?: throw IOException("Missing staged core index ledger")
        try {
            FileChannel.open(stage, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS).use { channel ->
                val payload = ByteArrayOutputStream()
                DataOutputStream(payload).use { output ->
                    output.writeInt(MAGIC)
                    output.writeUTF(snapshot.tag)
                    output.writeUTF(snapshot.created)
                    output.writeUTF(snapshot.digest)
                    output.writeInt(snapshot.tags.size)
                    for (tag in snapshot.tags) output.writeUTF(tag)
                }
                val bytes = payload.toByteArray()
                if (bytes.size.toLong() + DIGEST_BYTES > MAX_BYTES) throw IOException("Invalid core index ledger size")
                for (data in listOf(bytes, MessageDigest.getInstance("SHA-256").digest(bytes))) {
                    val buffer = ByteBuffer.wrap(data)
                    while (buffer.hasRemaining()) {
                        if (channel.write(buffer) <= 0) throw IOException("Incomplete core index ledger write")
                    }
                }
                channel.force(true)
                val written = regular(stage) ?: throw IOException("Missing staged core index ledger")
                if (!sameIdentity(stageIdentity, written) || channel.size() != written.size() ||
                    written.size() != bytes.size.toLong() + DIGEST_BYTES)
                    throw IOException("Core index ledger stage changed during write")
            }
            requireSameDirectory(parent, directory)
            if (!sameFile(existing, regular(file))) throw IOException("Core index ledger target changed during write")
            val written = regular(stage) ?: throw IOException("Missing staged core index ledger")
            if (!sameIdentity(stageIdentity, written) || readSnapshot(profile, stage) != snapshot ||
                !sameFile(written, regular(stage)))
                throw IOException("Core index ledger stage changed before publication")
            requireSameDirectory(parent, directory)
            if (!sameFile(existing, regular(file))) throw IOException("Core index ledger target changed during verification")
            checkLock(profile)
            Files.move(stage, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            // Do not unlink a replacement stage in an observably replaced directory.
            val remaining = attributes(stage)
            if (remaining != null && remaining.isRegularFile && sameIdentity(stageIdentity, remaining) &&
                directoryAttributes(parent)?.let { sameIdentity(directory, it) } == true)
                Files.deleteIfExists(stage)
        }
    }

    private fun validate(profile: String, snapshot: CoreIndexRevisionSnapshot) {
        if (!validTag(profile, snapshot.tag) ||
            snapshot.digest.length != 64 || snapshot.digest.any { it !in '0'..'9' && it !in 'a'..'f' } ||
            parseCoreIndexCreated(snapshot.created) == null ||
            snapshot.tags.size !in 1..MAX_TAGS || snapshot.tag !in snapshot.tags ||
            snapshot.tags.any { !validTag(profile, it) }) throw IOException("Invalid core index ledger contents")
    }

    private fun validTag(profile: String, tag: String): Boolean =
        validCoreReleaseTag(tag) && if (profile == "baseline") tag.startsWith("cores-")
        else tag.startsWith("core-experiments-$profile--")

    private companion object {
        val processLock = Any()
        val heldLocks = ThreadLocal<MutableMap<Path, BasicFileAttributes>>()
        const val MAGIC = 0x41434931 // ACI1
        const val DIGEST_BYTES = 32
        const val MAX_TAGS = 4096
        const val MAX_BYTES = 1024L * 1024
    }
}
