package com.ambient.tv.romm

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException

/** An absence is evidence of deletion only in a complete, validated listing. */
internal object RommAssetListing {
    const val MAX_RECORDS = 16_384
    data class Page(val assets: List<RommAsset>, val total: Long? = null, val unpaged: Boolean = false)
    data class Snapshot(val assets: List<RommAsset>, val complete: Boolean)

    suspend fun collect(romId: Long, load: suspend (Int) -> Page): Snapshot {
        require(romId > 0)
        val context = currentCoroutineContext()
        val assets = ArrayList<RommAsset>()
        val ids = HashSet<Long>()
        var received = 0
        var expected: Long? = null
        var foreign = false
        while (true) {
            context.ensureActive()
            val page = load(received)
            context.ensureActive()
            if (page.assets.size > MAX_RECORDS - received ||
                page.total != null && page.total !in 0L..MAX_RECORDS.toLong())
                throw IOException("Asset listing exceeds limit")
            if (received != 0 && (page.unpaged || page.total == null || page.total != expected))
                throw IOException("Asset listing changed during pagination")
            if (page.unpaged && page.total != null && page.total != page.assets.size.toLong())
                throw IOException("Inconsistent unpaged asset listing")
            for (asset in page.assets) {
                context.ensureActive()
                if (asset.id <= 0 || !ids.add(asset.id) || asset.romId < 0 ||
                    asset.fileName.isBlank() || asset.sizeBytes < 0)
                    throw IOException("Invalid or repeated asset record")
                if (asset.romId == 0L || asset.romId == romId) assets.add(asset) else foreign = true
            }
            received += page.assets.size
            context.ensureActive()
            if (page.unpaged) return Snapshot(assets, !foreign)
            val total = page.total ?: return Snapshot(assets, false)
            expected = total
            if (received.toLong() > total || received.toLong() < total && page.assets.isEmpty())
                throw IOException("Incomplete or inconsistent asset listing")
            if (received.toLong() == total) return Snapshot(assets, !foreign)
        }
    }
}
