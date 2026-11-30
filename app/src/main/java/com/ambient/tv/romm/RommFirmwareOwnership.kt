package com.ambient.tv.romm

import java.io.IOException
import java.util.Locale

/** Other platforms of this RomM server share the same core system directory. */
internal object RommFirmwareOwnership {
    private val MD5 = Regex("[0-9a-fA-F]{32}")

    /** Reject ambiguous claims before any download. When the server omits the checksum,
     * an existing owner's checksum must still constrain publication of the new bytes. */
    fun constraints(planned: Collection<Pair<String, String?>>, others: Collection<Map<String, String>>): Map<String, String> {
        val owners = HashMap<String, MutableList<Pair<String, String>>>()
        for (platform in others) for ((name, record) in platform) {
            owners.getOrPut(name.lowercase(Locale.ROOT)) { mutableListOf() }.add(name to record.substringAfterLast(':', ""))
        }
        val result = HashMap<String, String>()
        for ((name, expected) in planned) {
            val claims = owners[name.lowercase(Locale.ROOT)] ?: continue
            val hashes = claims.map { (otherName, digest) ->
                if (otherName != name || !digest.matches(MD5))
                    throw IOException("Ambiguous shared firmware ownership: $name")
                digest.lowercase(Locale.ROOT)
            }.distinct()
            val required = hashes.singleOrNull()
                ?: throw IOException("Conflicting shared firmware ownership: $name")
            if (expected != null && !expected.equals(required, ignoreCase = true))
                throw IOException("Different firmware versions require the shared filename: $name")
            result[name] = required
        }
        return result
    }
}
