package com.ambient.tv.romm

import com.ambient.tv.games.GameBios

/** A supplied canonical filename is stronger than a hash alias: distinct regional
 * BIOS names can legitimately refer to byte-identical dumps. */
internal fun rommFirmwareName(serverName: String, md5: String?, bios: List<GameBios>): String {
    bios.firstOrNull { it.file.equals(serverName, ignoreCase = true) }?.let { return it.file }
    if (md5 == null) return serverName
    val names = bios.asSequence().filter { it.md5.equals(md5, ignoreCase = true) }
        .map { it.file }.distinct().take(2).toList()
    return names.singleOrNull() ?: serverName
}
