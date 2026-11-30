package com.ambient.tv.games.metadata

/** SAF providers can expose multiple children with the same display name. Never let
 * listing order choose which document supplies metadata or artwork. */
internal fun <T> uniqueGameSidecarEntries(entries: Iterable<T>, nameOf: (T) -> String): Map<String, T> {
    val result = LinkedHashMap<String, T>()
    val ambiguous = HashSet<String>()
    for (entry in entries) {
        val name = nameOf(entry)
        if (name in ambiguous) continue
        if (result.containsKey(name)) {
            result.remove(name)
            ambiguous.add(name)
        } else {
            result[name] = entry
        }
    }
    return result
}
