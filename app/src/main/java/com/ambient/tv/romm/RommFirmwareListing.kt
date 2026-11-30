package com.ambient.tv.romm

import java.io.IOException

/** A firmware listing can authorize removals only when its completeness is established. */
internal object RommFirmwareListing {
    data class Page(val files: List<RommFirmware>, val total: Long? = null, val unpaged: Boolean = false)
    data class Snapshot(val files: List<RommFirmware>, val complete: Boolean)

    private const val MAX_RECORDS = 16_384
    private val MD5 = Regex("[0-9a-fA-F]{32}")

    suspend fun collect(platformId: Long, load: suspend (offset: Int) -> Page): Snapshot {
        val result = ArrayList<RommFirmware>()
        val ids = HashSet<Long>()
        var received = 0
        var expected: Long? = null
        while (true) {
            val page = load(received)
            if (page.files.size > MAX_RECORDS - received)
                throw IOException("Firmware listing exceeds limit")
            if (received != 0 && (page.unpaged || page.total == null || page.total != expected))
                throw IOException("Firmware listing changed during pagination")
            if (page.total != null && page.total !in 0L..MAX_RECORDS.toLong())
                throw IOException("Invalid firmware listing total")
            for (file in page.files) {
                if (file.id <= 0 || !ids.add(file.id) || file.platformId < 0 ||
                    file.fileName.isBlank() || file.sizeBytes < 0 || file.md5?.matches(MD5) == false)
                    throw IOException("Invalid or repeated firmware record")
                if (file.platformId == 0L || file.platformId == platformId) result.add(file)
            }
            received += page.files.size
            if (page.unpaged) return Snapshot(result, complete = true)
            val total = page.total ?: return Snapshot(result, complete = false)
            expected = total
            if (received.toLong() > total || received.toLong() < total && page.files.isEmpty())
                throw IOException("Incomplete or inconsistent firmware listing")
            if (received.toLong() == total) return Snapshot(result, complete = true)
        }
    }
}
