package com.ambient.tv.romm

import com.ambient.tv.games.validGameStateSlotId
import java.io.IOException

internal const val MAX_ROMM_SAVE_MIRROR_BYTES = 16 * 1024 * 1024

/** A corrupt mirror is not an empty mirror: its entries can authorize remote deletion. */
internal fun validateRommSaveMirror(mirror: RommMirror, checkActive: () -> Unit = {}) {
    checkActive()
    if (mirror.states.size > RommSaveAssetListing.MAX_RECORDS)
        throw IOException("Save mirror exceeds record limit")
    val ids = HashSet<Long>()
    fun validate(entry: RommMirrorEntry) {
        checkActive()
        if (entry.serverId <= 0 || entry.fileName.isBlank() || entry.fileName.length > 4096 ||
            entry.updatedAt.length > 4096 || entry.local.isBlank() || entry.local.length > 4096)
            throw IOException("Invalid save mirror record")
    }
    for ((id, entry) in mirror.states) {
        if (!validGameStateSlotId(id) || !ids.add(entry.serverId))
            throw IOException("Invalid or repeated state mirror identity")
        validate(entry)
    }
    mirror.sram?.let(::validate)
    checkActive()
}
