package com.ambient.tv.romm

import java.io.IOException
import java.util.Locale

/** Other platforms of this RomM server share the same core system directory. */
internal object RommFirmwareOwnership {
    private val MD5 = Regex("[0-9a-fA-F]{32}")

    /** Reject ambiguous claims before any download. When the server omits the checksum,
     * an existing owner's checksum must still constrain publication of the new bytes. */
    fun constraints(planned: Collection<Pair<String, String?>>, others: Collection<Map<String, String>>): Map<String, String> {
        // Only index names that this request could touch, then validate each
        // ownership claim once. Shared firmware across many platforms must
        // not create a retained list of all claims or repeat the same checks.
        val requested = planned.associateBy { it.first.lowercase(Locale.ROOT) }
        if (requested.size != planned.size) throw IOException("Ambiguous planned firmware names")
        val result = HashMap<String, String>()
        for (platform in others) for ((otherName, record) in platform) {
            val (name, expected) = requested[otherName.lowercase(Locale.ROOT)] ?: continue
            val digest = record.substringAfterLast(':', "")
            if (otherName != name || !digest.matches(MD5))
                throw IOException("Ambiguous shared firmware ownership: $name")
            val required = digest.lowercase(Locale.ROOT)
            val previous = result.putIfAbsent(name, required)
            if (previous != null && previous != required)
                throw IOException("Conflicting shared firmware ownership: $name")
            if (expected != null && !expected.equals(required, ignoreCase = true))
                throw IOException("Different firmware versions require the shared filename: $name")
        }
        return result
    }
}
