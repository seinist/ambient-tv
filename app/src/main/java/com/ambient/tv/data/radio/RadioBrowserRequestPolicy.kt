package com.ambient.tv.data.radio

/** Same existing 25s foreground Radio load deadline, also enforced for direct consumers. */
internal const val RADIO_BROWSER_CALL_TIMEOUT_MS = 25_000L

/** Only explicitly known catalogue reads may be replayed. The click-counting GET and
 * unknown future routes are intentionally not included.
 */
internal fun radioBrowserReplayable(method: String, segments: List<String>): Boolean {
    if (method != "GET") return false
    return when {
        segments.size == 2 && segments[0] == "json" ->
            segments[1] == "countrycodes" || segments[1] == "languages" || segments[1] == "tags"
        segments.size == 3 && segments[0] == "json" && segments[1] == "stations" ->
            segments[2] == "search"
        segments.size == 4 && segments[0] == "json" && segments[1] == "stations" ->
            segments[2] == "topclick" || segments[2] == "byuuid"
        else -> false
    }
}
