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
 * The guard performs load/compare/save under one file lock, including across app processes.
 */
internal class FileCoreIndexRevisionStore(private val directory: File) : CoreIndexRevisionStore {
    private val root = directory.toPath().toAbsolutePath().normalize()

    private fun path(profile: String): Path {
        require(profile in setOf("baseline", "optimized", "optimized-a57"))
        return root.resolve("$profile.bin")
    }

    override fun <T> withLock(profile: String, action: () -> T): T = synchronized(processLock) {
        path(profile) // Validate before constructing the lock path.
        // Keep the lock inode stable across atomic ledger replacement and absent-index checks.
        val lockPath = root.resolveSibling("${root.fileName}.$profile.lock")
        val existing = try {
            Files.readAttributes(lockPath, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        } catch (_: NoSuchFileException) { null }
        if (existing != null && !existing.isRegularFile) throw IOException("Invalid core index ledger lock")
        FileChannel.open(lockPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS).use { channel ->
            channel.lock().use { action() }
        }
    }

    private fun rootExists(): Boolean {
        val attributes = try {
            Files.readAttributes(root, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        } catch (_: NoSuchFileException) {
            return false
        }
        if (!attributes.isDirectory) throw IOException("Invalid core index ledger directory")
        return true
    }

    override fun load(profile: String): CoreIndexRevisionSnapshot? {
        val file = path(profile)
        if (!rootExists()) return null
        val attributes = try {
            Files.readAttributes(file, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        } catch (_: NoSuchFileException) {
            return null
        }
        if (!attributes.isRegularFile) throw IOException("Invalid core index ledger file")
        return FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS).use { channel ->
            val length = channel.size()
            if (length !in (DIGEST_BYTES + 1L)..MAX_BYTES) throw IOException("Invalid core index ledger size")
            val bytes = ByteArray(length.toInt())
            val buffer = ByteBuffer.wrap(bytes)
            while (buffer.hasRemaining()) {
                if (channel.read(buffer) <= 0) throw IOException("Incomplete core index ledger")
            }
            if (channel.read(ByteBuffer.allocate(1)) != -1 || channel.size() != length)
                throw IOException("Invalid core index ledger trailing bytes")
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

    override fun save(profile: String, snapshot: CoreIndexRevisionSnapshot) {
        val file = path(profile)
        validate(profile, snapshot)
        if (!rootExists()) {
            try { Files.createDirectory(root) } catch (_: FileAlreadyExistsException) { }
            if (!rootExists()) throw IOException("Cannot create core index ledger directory")
        }
        val existing = try {
            Files.readAttributes(file, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        } catch (_: NoSuchFileException) { null }
        if (existing != null && !existing.isRegularFile) throw IOException("Invalid core index ledger file")
        val stage = Files.createTempFile(root, "revision-", ".tmp")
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
            }
            Files.move(stage, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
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
        const val MAGIC = 0x41434931 // ACI1
        const val DIGEST_BYTES = 32
        const val MAX_TAGS = 4096
        const val MAX_BYTES = 1024L * 1024
    }
}
