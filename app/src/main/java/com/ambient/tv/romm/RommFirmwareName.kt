package com.ambient.tv.romm

import com.ambient.tv.games.GameBios

/** A supplied canonical filename is stronger than a hash alias: distinct regional
 * BIOS names can legitimately refer to byte-identical dumps. */
internal fun rommFirmwareName(serverName: String, md5: String?, bios: List<GameBios>): String {
    // RomM firmware is kept as plain names in the platform's own directory; firmware a core
    // reads from a subfolder of the shared system directory is not renamed into a path.
    val plain = bios.filter { '/' !in it.file }
    plain.firstOrNull { it.file.equals(serverName, ignoreCase = true) }?.let { return it.file }
    if (md5 == null) return serverName
    val names = plain.asSequence().filter { it.md5.equals(md5, ignoreCase = true) }
        .map { it.file }.distinct().take(2).toList()
    return names.singleOrNull() ?: serverName
}
