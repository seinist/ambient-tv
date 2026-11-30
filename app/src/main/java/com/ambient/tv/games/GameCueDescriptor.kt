package com.ambient.tv.games

import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.ByteBuffer

/** A malformed FILE directive must not disappear from the launch dependency graph. */
internal fun parseCueTrackNames(text: String): List<String> {
    val names = ArrayList<String>()
    for (line in text.removePrefix("\uFEFF").lineSequence()) {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
        val trimmed = line.trim()
        val keyword = trimmed.takeWhile { !it.isWhitespace() }
        if (!keyword.equals("FILE", ignoreCase = true)) continue
        val rest = trimmed.drop(keyword.length).trim()
        val name: String
        val type: String
        if (rest.startsWith('"')) {
            val end = rest.indexOf('"', 1)
            if (end < 0 || end + 1 >= rest.length || !rest[end + 1].isWhitespace())
                throw IOException("Malformed quoted CUE FILE directive")
            name = rest.substring(1, end)
            type = rest.substring(end + 1).trim()
        } else {
            val separator = rest.indexOfLast { it.isWhitespace() }
            if (separator <= 0) throw IOException("Missing CUE filename or file type")
            name = rest.substring(0, separator).trimEnd()
            type = rest.substring(separator + 1)
        }
        if (name.isBlank() || '"' in name || name.any { it.code < 32 || it.code == 127 } ||
            type.isBlank() || type.any { it.isWhitespace() || it == '"' || it.code < 32 || it.code == 127 })
            throw IOException("Malformed CUE FILE directive")
        names.add(name)
        if (names.size > GameDiscCompanionTraversal.MAX_FILES) throw IOException("Too many CUE references")
    }
    if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
    if (names.isEmpty()) throw IOException("Missing CUE FILE directive")
    return names
}

/** Read exactly the bounded descriptor snapshot, without silent UTF-8 replacement. */
internal fun readDiscDescriptorText(file: File): String {
    fun checkInterrupted() {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
    }
    checkInterrupted()
    val size = file.length()
    checkInterrupted()
    if (size !in 1L..GameDiscCompanionTraversal.MAX_DESCRIPTOR_BYTES.toLong())
        throw IOException("Invalid disc descriptor size: ${file.name}")
    val bytes = ByteArray(size.toInt())
    DataInputStream(file.inputStream().buffered()).use { input ->
        input.readFully(bytes)
        checkInterrupted()
        val extra = input.read()
        checkInterrupted()
        if (extra != -1) throw IOException("Disc descriptor changed while reading")
    }
    checkInterrupted()
    val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
    checkInterrupted()
    if ('\u0000' in text) throw IOException("NUL in disc descriptor")
    val observedSize = file.length()
    checkInterrupted()
    if (observedSize != size) throw IOException("Disc descriptor changed while reading")
    return text
}
