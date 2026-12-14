package com.ambient.tv.games

import com.ambient.tv.data.files.FileEntry
import java.io.IOException

/** Check an observed source snapshot before publishing a freshly staged disc graph.
 * A nonpositive listing size may mean unknown on SAF; it never permits an empty copy.
 * This is not an atomic remote snapshot and cannot detect same-size, same-mtime edits.
 */
internal fun requireDiscSourceSnapshot(expected: FileEntry, actual: FileEntry, copiedBytes: Long) {
    if (expected.directory || actual.directory || expected.sourceId != actual.sourceId ||
        expected.path != actual.path || expected.name != actual.name ||
        expected.size != actual.size || expected.modified != actual.modified ||
        copiedBytes <= 0L || (expected.size > 0L && copiedBytes != expected.size))
        throw IOException("Disc content changed while copying; rescan the source")
}

/** Versioned, order-independent identity of the complete source graph. The original
 * root stamp remains visible so a changed descriptor never probes obsolete references.
 * Length-framed UTF-16 fields avoid delimiter/encoding aliases, including opaque SAF IDs. */
internal fun discSourceStampPrefix(rootStamp: String): String = "$rootStamp:sources-v2:"

internal fun discSourceStamp(
    rootStamp: String, entries: List<Pair<String, FileEntry>>, checkActive: () -> Unit = {},
): String {
    checkActive()
    require(entries.size in 1..512)
    val digest = java.security.MessageDigest.getInstance("SHA-256")
    val output = java.io.DataOutputStream(object : java.io.OutputStream() {
        override fun write(value: Int) = digest.update(value.toByte())
        override fun write(bytes: ByteArray, offset: Int, length: Int) = digest.update(bytes, offset, length)
    })
    fun field(value: String) {
        output.writeInt(value.length)
        output.writeChars(value)
    }
    output.writeInt(entries.size)
    val paths = hashSetOf<String>()
    for ((relative, entry) in entries.sortedBy { it.first }) {
        checkActive()
        require(!entry.directory && paths.add(relative))
        field(relative)
        field(entry.sourceId)
        field(entry.path)
        field(entry.name)
        output.writeLong(entry.size)
        output.writeLong(entry.modified)
    }
    checkActive()
    return discSourceStampPrefix(rootStamp) + digest.digest().joinToString("") {
        "%02x".format(java.util.Locale.ROOT, it)
    }
}

/** Unknown lengths/timestamps cannot prove a cached remote graph is still current. */
internal fun discSourceCanReuse(entry: FileEntry, cachedBytes: Long): Boolean =
    !entry.directory && entry.size > 0L && entry.modified > 0L && entry.size == cachedBytes
