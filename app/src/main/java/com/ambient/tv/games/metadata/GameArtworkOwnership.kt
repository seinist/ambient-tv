package com.ambient.tv.games.metadata

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime

/** Permit aliases above the app root, but never links at or below an owned directory. */
internal fun artworkOwnedDirectory(root: File, child: File): Boolean =
    Files.isDirectory(root.toPath(), NOFOLLOW_LINKS) &&
        Files.isDirectory(child.toPath(), NOFOLLOW_LINKS) &&
        child.parentFile?.let { Files.isDirectory(it.toPath(), NOFOLLOW_LINKS) &&
            it.canonicalFile == root.canonicalFile } == true &&
        child.canonicalFile == File(root.canonicalFile, child.name)

internal fun artworkOwnedFile(directory: File, file: File): Boolean =
    Files.isDirectory(directory.toPath(), NOFOLLOW_LINKS) &&
        Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS) &&
        file.parentFile?.let { Files.isDirectory(it.toPath(), NOFOLLOW_LINKS) &&
            it.canonicalFile == directory.canonicalFile } == true &&
        file.canonicalFile == File(directory.canonicalFile, file.name)

/** Never accept a symbolic link as the final directory component, including dangling links. */
internal fun ensureArtworkDirectory(directory: File) {
    if (!Files.isDirectory(directory.toPath(), NOFOLLOW_LINKS)) {
        if (!directory.mkdir() && !Files.isDirectory(directory.toPath(), NOFOLLOW_LINKS)) {
            throw IOException("Cannot create safe artwork directory")
        }
    }
    if (!Files.isDirectory(directory.toPath(), NOFOLLOW_LINKS)) {
        throw IOException("Unsafe artwork directory")
    }
}

/** Detect observable replacement or mutation of a validated stage without rereading image bytes. */
internal data class ArtworkStageStamp(val bytes: Long, val modified: FileTime, val key: Any?)

internal fun artworkStageStamp(staging: File, file: File): ArtworkStageStamp {
    if (!artworkOwnedFile(staging, file)) throw IOException("Unsafe artwork stage")
    val attrs = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS)
    if (!attrs.isRegularFile) throw IOException("Unsafe artwork stage")
    return ArtworkStageStamp(attrs.size(), attrs.lastModifiedTime(), attrs.fileKey())
}
