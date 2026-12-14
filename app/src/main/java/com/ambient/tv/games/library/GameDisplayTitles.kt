package com.ambient.tv.games.library

import java.util.Locale

/** A display/search suggestion only: DAT titles and provider identities keep their exact tags. */
internal fun gameDisplayTitle(title: String): String = gameTitlePresentation(title).title

/** The removed tags remain available to distinguish editions in a list of metadata matches. */
internal fun gameTitleRegionLabel(title: String): String? = gameTitlePresentation(title).regionLabel

/** Language editions remain distinguishable after their locale tags leave the primary title. */
internal fun gameTitleLanguageLabel(title: String): String? = gameTitlePresentation(title).languageLabel

internal data class GameTitlePresentation(
    val title: String,
    val regionLabel: String? = null,
    val languageLabel: String? = null,
)
private data class GameTitleSuffix(
    val text: String,
    val regions: List<String> = emptyList(),
    val languages: List<String> = emptyList(),
) {
    val removable: Boolean get() = regions.isNotEmpty() || languages.isNotEmpty()
}

internal fun gameTitlePresentation(title: String): GameTitlePresentation {
    // The usual unannotated title needs no suffix lists, splitting or case folding.
    val last = title.indexOfLast { !it.isWhitespace() }
    if (last < 0 || (title[last] != ')' && title[last] != ']')) return GameTitlePresentation(title)
    // Walk the original string with an exclusive end offset. Copying the remaining
    // prefix on every annotation makes long imported metadata quadratic.
    var end = last + 1
    val suffixes = mutableListOf<GameTitleSuffix>()
    while (end > 0) {
        val opening = when (title[end - 1]) {
            ')' -> '('
            ']' -> '['
            else -> break
        }
        val start = title.lastIndexOf(opening, end - 2)
        if (start < 0) break
        val content = title.substring(start + 1, end - 1)
        // A nested or unmatched title annotation is not a simple ROM locale tag.
        if (content.any { it in "()[]" }) break
        val parts = content.split(',', '/', '+').map(String::trim)
        val regions = mutableListOf<String>()
        val languages = mutableListOf<String>()
        val recognized = parts.all { value ->
            when {
                value in gameTitleUppercaseRegions || value.lowercase(Locale.ROOT) in gameTitleRegionNames -> {
                    regions += value
                    true
                }
                else -> gameTitleLanguages[value.replace('_', '-').replace(' ', '-').lowercase(Locale.ROOT)]
                    ?.let { languages += it; true } ?: false
            }
        }
        // Unknown/mixed annotations stay whole: never drop one word from a real title.
        suffixes += if (recognized) GameTitleSuffix(title.substring(start, end), regions, languages)
            else GameTitleSuffix(title.substring(start, end))
        end = start
        while (end > 0 && title[end - 1].isWhitespace()) end--
    }
    if (suffixes.none { it.removable }) return GameTitlePresentation(title)
    val orderedSuffixes = suffixes.asReversed()
    val regions = orderedSuffixes.flatMap { it.regions }
        .distinctBy { it.lowercase(Locale.ROOT) }
    val languages = orderedSuffixes.flatMap { it.languages }.distinct()
    if (regions.isEmpty() && languages.isEmpty()) return GameTitlePresentation(title)
    val display = buildString {
        append(title, 0, end)
        orderedSuffixes.filterNot { it.removable }.forEach { suffix ->
            if (isNotEmpty()) append(' ')
            append(suffix.text)
        }
    }
    // Malformed entries consisting entirely of locale tags still need a visible title.
    if (display.isBlank()) return GameTitlePresentation(title)
    return GameTitlePresentation(display,
        regions.takeIf { it.isNotEmpty() }?.joinToString(", "),
        languages.takeIf { it.isNotEmpty() }?.joinToString(", "))
}

// No-Intro's documented language vocabulary, including regional/script variants. An arbitrary
// short word is not a language: for example a title's (II) must not disappear as an ISO code.
// https://wiki.no-intro.org/index.php?title=Naming_Convention
// Spaces also cover locale underscores already expanded by gameDisplayFileName.
private val gameTitleLanguages = listOf(
    "En", "Ja", "Fr", "De", "Es", "It", "Nl", "Pt", "Sv", "No", "Da", "Fi", "Zh", "Ko", "Pl", "Ru",
    "El", "Tr", "Cs", "Hu", "Ca", "Th", "Hr", "Hi", "Ar", "He", "Is", "Sl", "Ro", "Bg", "Uk", "Gd",
    "Sr", "Id", "Gl", "Vi", "Eo", "Sk", "Kw", "Nb", "Nn", "Eu", "Uz", "Fa", "Lt", "Tl", "Ms",
    "En-US", "En-GB", "Fr-FR", "Fr-CA", "Es-ES", "Es-XL", "Es-MX", "Pt-PT", "Pt-BR", "Zh-Hant", "Zh-Hans",
).associateBy { it.lowercase(Locale.ROOT) }

// Geography is kept separate from languages in metadata result labels. Eu (Basque) and Uk
// (Ukrainian) overlap region codes, so only uppercase EU/UK mean a region here.
private val gameTitleUppercaseRegions = setOf("EU", "UK")
private val gameTitleRegionNames = setOf(
    "usa", "us", "u.s.a.", "u.s.", "u", "united states", "united states of america", "north america",
    "europe", "eur", "e", "japan", "jpn", "jp", "j", "world", "worldwide", "ww", "w",
    "asia", "australia", "australasia", "oceania", "new zealand", "korea", "south korea",
    "china", "taiwan", "hong kong", "brazil", "canada", "mexico", "argentina", "chile", "peru",
    "south america", "latin america", "united kingdom", "u.k.", "great britain", "england",
    "germany", "france", "italy", "spain", "sweden", "switzerland", "netherlands", "holland",
    "finland", "norway", "denmark", "scandinavia", "portugal", "russia", "poland", "czech republic",
    "czechia", "hungary", "greece", "turkey", "middle east", "israel", "india", "south africa",
)
