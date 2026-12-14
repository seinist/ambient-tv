package com.ambient.tv.games.metadata

import com.ambient.tv.games.library.gameDisplayTitle

private val TECHNICAL_RELEASE_TAG = Regex("""(?i)^(?:rev(?:ision)?[ ._-]*[\w.-]+|v(?:er(?:sion)?)?[ ._-]*\d[\w.-]*|(?:disc|disk|side|tape|part)[ ._-]*[0-9]+(?:\s+of\s+\d+)?|beta(?:\s+\d+)?|proto(?:type)?(?:\s+\d+)?|demo|sample|unl|pirate|hack|[!]|[abhot]\d+)$""")

/** Strip technical suffixes after the display parser has removed locale suffixes.
 * The remaining flat suffix chain contains no locale tags: removing a technical tag cannot
 * expose another locale past a malformed bracket or ordinary title text. Retain the last
 * nonblank title, even when a malformed catalog entry consists entirely of annotations.
 */
internal fun gameMetadataCatalogBase(value: String): String {
    val display = gameDisplayTitle(value).trim()
    if (display.isEmpty()) return value.trim()
    var end = display.length
    while (end > 0) {
        val open = when (display[end - 1]) { ')' -> '('; ']' -> '['; else -> break }
        var start = end - 2
        while (start >= 0 && display[start] !in "()[]") start--
        if (start < 0 || display[start] != open) break
        val tag = display.substring(start + 1, end - 1).trim()
        if (!TECHNICAL_RELEASE_TAG.matches(tag)) break
        var next = start
        while (next > 0 && display[next - 1].isWhitespace()) next--
        if (next == 0) break
        end = next
    }
    return display.substring(0, end)
}
