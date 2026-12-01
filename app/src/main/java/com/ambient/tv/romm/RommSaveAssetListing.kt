package com.ambient.tv.romm

import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** An incomplete list may describe existing assets but must never authorize absence-based deletion. */
internal object RommSaveAssetListing {
    data class Page(val assets: List<RommAsset>, val total: Long? = null, val unpaged: Boolean = false)
    data class Snapshot(val assets: List<RommAsset>, val complete: Boolean)
    const val MAX_RECORDS = 16_384

    enum class Retirement { UNCONFIRMED, ABSENT, MATCHED }

    /** The last mirrored remote ID is not a deletion token for a changed server record. */
    fun retirement(complete: Boolean, byId: Map<Long, RommAsset>, known: RommMirrorEntry): Retirement {
        if (!complete) return Retirement.UNCONFIRMED
        val remote = byId[known.serverId] ?: return Retirement.ABSENT
        return if (remote.fileName == known.fileName && remote.updatedAt == known.updatedAt)
            Retirement.MATCHED else Retirement.UNCONFIRMED
    }

    suspend fun collect(romId: Long, load: suspend (Int) -> Page): Snapshot {
        val context = currentCoroutineContext()
        val assets = ArrayList<RommAsset>()
        val ids = HashSet<Long>()
        var received = 0
        var expected: Long? = null
        var retainedChars = 0L
        while (true) {
            context.ensureActive()
            val page = load(received)
            context.ensureActive()
            if (page.assets.size > MAX_RECORDS - received ||
                page.total != null && page.total !in 0L..MAX_RECORDS.toLong())
                throw IOException("Save asset listing exceeds limit")
            if (received != 0 && (page.unpaged || page.total == null || page.total != expected))
                throw IOException("Save asset listing changed during pagination")
            for (asset in page.assets) {
                context.ensureActive()
                if (asset.id <= 0 || !ids.add(asset.id) || asset.romId < 0 ||
                    asset.fileName.isBlank() || asset.fileName.length > 4096 || asset.sizeBytes < 0)
                    throw IOException("Invalid or repeated save asset")
                val fields = listOf(asset.fileName, asset.downloadPath, asset.emulator, asset.updatedAt, asset.screenshot?.downloadPath)
                if (fields.any { it != null && it.length > 4096 }) throw IOException("Oversized save asset field")
                if (asset.romId == 0L || asset.romId == romId) {
                    retainedChars += fields.sumOf { it?.length?.toLong() ?: 0L }
                    if (retainedChars > 8L * 1024 * 1024) throw IOException("Save asset inventory exceeds retained budget")
                    assets.add(asset)
                }
            }
            received += page.assets.size
            context.ensureActive()
            if (page.unpaged) {
                if (page.total != null && page.total != received.toLong())
                    throw IOException("Inconsistent unpaged save asset listing")
                return Snapshot(assets, true)
            }
            val total = page.total ?: return Snapshot(assets, false)
            expected = total
            if (received.toLong() > total || received.toLong() < total && page.assets.isEmpty())
                throw IOException("Incomplete save asset listing")
            if (received.toLong() == total) return Snapshot(assets, true)
        }
    }
}
