package com.ambient.tv.data.mymedia.scan

import java.util.Locale

/**
 * Titles, years, ids and episode numbers from file and folder names, after Kodi's default
 * rules (`AdvancedSettings.cpp` master: `cleandatetime`, `cleanstrings`, `tvshowmatching`,
 * `tvmultipartmatching`, `moviestacking`, the filename attribute pairs) and `CUtil::CleanString`.
 * All patterns are compiled case-insensitively like Kodi's, except the year pattern, which Kodi
 * compiles case-sensitively. Pure Kotlin: no Android, no I/O.
 */
object FileNameParser {
    data class Title(val title: String, val year: Int?)

    data class MovieGuess(val title: String, val year: Int?, val ids: Map<String, String>)

    /**
     * [season] is null when the name carries no season (Kodi's "default season"); the caller then
     * takes the season folder's number or 1. [aired] is set for date-numbered episodes
     * (yyyy-MM-dd). [special] marks `foo.special.ext`, Kodi's season 0 by title.
     */
    data class EpisodeGuess(
        val season: Int?,
        val episode: Int,
        val episodeEnd: Int? = null,
        val aired: String? = null,
        val special: Boolean = false,
        val specialTitle: String? = null,
    )

    /** A movie split into files: [key] groups the parts of one folder, [part] orders them. */
    data class StackPart(val key: String, val part: Int, val title: String)

    private val CI = setOf(RegexOption.IGNORE_CASE)

    // `m_videoFilenameAttributePairsRegExp`: {tmdb=603}, [imdbid-tt0133093], {tvdb-121361}
    private val attributePairs = Regex("""[\[{]\s*(\w+)\s*[=\-]([^\]}]+)[\]}]""", CI)

    // `m_videoCleanDateTimeRegExp`, case-sensitive in Kodi.
    private val cleanDateTime = Regex("""(.*[^ _,.()\[\]\-])[ _.()\[\]\-]+(19[0-9][0-9]|20[0-9][0-9])([ _,.()\[\]\-]|[^0-9]$)?""")

    // `m_videoCleanStringRegExps`, in Kodi's order.
    private val cleanStrings = listOf(
        Regex(
            "[ _,.()\\[\\]\\-](10bit|480p|480i|576p|576i|720p|720i|1080p|1080i|2160p|3d|aac|ac3|" +
                "aka|atmos|avi|bd5|bdrip|bdremux|bluray|brrip|cam|cd[1-9]|custom|dc|ddp|divx|divx5|" +
                "dolbydigital|dolbyvision|dsr|dsrip|dts|dts-hdma|dts-hra|dts-x|dv|dvd|dvd5|dvd9|dvdivx|" +
                "dvdrip|dvdscr|dvdscreener|extended|fragment|fs|h264|h265|hdr|hdr10|hevc|hddvd|hdrip|" +
                "hdtv|hdtvrip|hrhd|hrhdtv|internal|limited|multisubs|nfofix|ntsc|ogg|ogm|pal|pdtv|proper|" +
                "r3|r5|read.nfo|remastered|remux|repack|rerip|retail|screener|se|svcd|tc|telecine|" +
                "telesync|truehd|ts|uhd|unrated|ws|x264|x265|xvid|xvidvd|xxx|web-dl|webrip|www.www|" +
                "\\[.*\\])([ _,.()\\[\\]\\-]|$)",
            CI,
        ),
        Regex("""(\[.*\])""", CI),
    )

    private const val EP = """([0-9]+(?:(?:[a-i]|\.[1-9])(?![0-9]))?)"""

    private enum class Kind { NUMBER, DATE_YMD, DATE_MDY, SPECIAL }

    private class EpisodeRule(val regex: Regex, val kind: Kind, val folderDate: Boolean = false, val greedy: Boolean = false)

    // `m_tvshowEnumRegExps` (master), in order.
    private val episodeRules = listOf(
        EpisodeRule(Regex("""s([0-9]+)[ ._x-]*e$EP([^\\/]*)$""", CI), Kind.NUMBER),
        EpisodeRule(Regex("""[._ -]?()e(?:p[ ._-]?)?$EP([^\\/]*)$""", CI), Kind.NUMBER),
        EpisodeRule(Regex("""([0-9]{4})[.-]([0-9]{2})[.-]([0-9]{2})(?=[^\\/]*$)""", CI), Kind.DATE_YMD),
        EpisodeRule(Regex("""([0-9]{2})[.-]([0-9]{2})[.-]([0-9]{4})(?=[^\\/]*$)""", CI), Kind.DATE_MDY),
        EpisodeRule(Regex("""[\\/._ \[(-]([0-9]+)x$EP([^\\/]*)$""", CI), Kind.NUMBER),
        EpisodeRule(Regex("""[\\/._ -]p(?:ar)?t[_. -]()([ivx]+|[0-9]+)([._ -][^\\/]*)$""", CI), Kind.NUMBER),
        EpisodeRule(Regex("""[\\/]([^\\/]+)\.special\.[a-z0-9]+$""", CI), Kind.SPECIAL),
        EpisodeRule(Regex("""([0-9]{4})[.-]([0-9]{2})[.-]([0-9]{2})""", CI), Kind.DATE_YMD, folderDate = true),
        EpisodeRule(Regex("""([0-9]{2})[.-]([0-9]{2})[.-]([0-9]{4})""", CI), Kind.DATE_MDY, folderDate = true),
        EpisodeRule(Regex("""[\\/._ -]([0-9]+)([0-9][0-9](?:(?:[a-i]|\.[1-9])(?![0-9]))?)([._ -][^\\/]*)$""", CI), Kind.NUMBER, greedy = true),
    )

    // `m_tvshowMultiPartEnumRegExp`: E02, _E02, -E02, x02 or -02 after an episode.
    private val multiPart = Regex("""^([-_]?e|x|-)([0-9]{1,3})(?![0-9])(.*)""", CI)

    // `m_videoStackStrings` (master). Exactly four groups: title, part, rest, extension.
    private val stackRules = listOf(
        Regex("""(.*?)([ _.-]*(?:cd|dvd|p(?:(?:ar)?t)|dis[ck]|file)[ _.-]*[0-9]+)(.*?)(\.[^.]+)$""", CI),
        Regex("""(.*?)([ _.-]*(?:cd|dvd|p(?:(?:ar)?t)|dis[ck])[ _.-]*[a-h])(.*?)(\.[^.]+)$""", CI),
        Regex("""^(.+)((?:[ ._-]|(?<=\)))[a-h])()(\.[^.]+)$""", CI),
    )

    private val seasonFolder = Regex("""^(?:season|staffel|saison|temporada|stagione|seizoen|sezon|s)[ ._-]*([0-9]{1,4})$""", CI)
    private val specialsFolder = Regex("""^(?:specials?|extras? season|season[ ._-]*0+|staffel[ ._-]*0+)$""", CI)

    /** `{tmdb-603}`, `[imdbid-tt0133093]`, `{tvdb=121361}` → provider to id; unknown keys are ignored. */
    fun ids(name: String): Map<String, String> {
        val found = linkedMapOf<String, String>()
        attributePairs.findAll(name).forEach { match ->
            val key = match.groupValues[1].lowercase(Locale.ROOT).removeSuffix("id")
            val value = match.groupValues[2].trim()
            when (key) {
                "tmdb" -> value.takeIf { it.matches(Regex("[0-9]{1,10}")) }?.let { found.putIfAbsent("tmdb", it) }
                "imdb" -> value.lowercase(Locale.ROOT).takeIf { it.matches(Regex("tt[0-9]{5,10}")) }?.let { found.putIfAbsent("imdb", it) }
                "tvdb" -> value.takeIf { it.matches(Regex("[0-9]{1,10}")) }?.let { found.putIfAbsent("tvdb", it) }
            }
        }
        return found
    }

    /** Kodi's `CUtil::CleanString`: [isFile] removes the extension first. */
    fun cleanTitle(name: String, isFile: Boolean = true): Title {
        var text = attributePairs.replace(name, "")
        var year: Int? = null
        cleanDateTime.find(text)?.let { match ->
            text = match.groupValues[1]
            year = match.groupValues[2].toIntOrNull()
        }
        if (isFile) text = removeExtension(text)
        for (regex in cleanStrings) {
            val match = regex.find(text) ?: continue
            if (match.range.first > 0) text = text.substring(0, match.range.first)
        }
        val hasSpace = ' ' in text
        val cleaned = StringBuilder(text.length)
        var initialDots = true
        for (c in text) {
            if (c != '.') initialDots = false
            cleaned.append(if (c == '_' || (!hasSpace && !initialDots && c == '.')) ' ' else c)
        }
        return Title(cleaned.toString().trim().replace(Regex("\\s{2,}"), " "), year)
    }

    /**
     * A movie's title, year and ids from its file name. A generic file name (`movie.mkv`,
     * `VIDEO_TS.IFO`, `index.bdmv`) takes the folder's name instead, as Kodi does with "use folder
     * names" for one movie per folder. [stacked] is the part when the folder holds more than one
     * part of this file (Kodi only stacks then); its title is the name without the part token.
     */
    fun movie(fileName: String, folderName: String?, stacked: StackPart? = null): MovieGuess {
        val fileIds = ids(fileName)
        val ids = fileIds + ids(folderName.orEmpty()).filterKeys { it !in fileIds }
        val base = removeExtension(fileName)
        val fromFile = if (stacked != null) cleanTitle(stacked.title + extension(fileName)) else cleanTitle(fileName)
        val generic = base.lowercase(Locale.ROOT) in GENERIC_MOVIE_NAMES || fromFile.title.isBlank()
        val title = if (generic && !folderName.isNullOrBlank()) cleanTitle(folderName, isFile = false) else fromFile
        return MovieGuess(title.title.ifBlank { base }, title.year ?: fromFile.year, ids)
    }

    /** The show's title and year from its folder name. */
    fun show(folderName: String): MovieGuess = cleanTitle(folderName, isFile = false).let { MovieGuess(it.title.ifBlank { folderName }, it.year, ids(folderName)) }

    /**
     * Episode numbers of [path], relative to the library root with '/' separators. The rules are
     * tried in Kodi's order on "/" + [path]; the greedy last rule skips a four-digit year so that
     * `Show 2019.mkv` is not taken for season 20, episode 19.
     */
    fun episode(path: String): EpisodeGuess? {
        val full = "/" + path.trimStart('/')
        val fileName = full.substringAfterLast('/')
        for (rule in episodeRules) {
            val match = rule.regex.find(full) ?: continue
            when (rule.kind) {
                Kind.SPECIAL -> return EpisodeGuess(season = 0, episode = 0, special = true,
                    specialTitle = cleanTitle(match.groupValues[1], isFile = false).title)
                Kind.DATE_YMD, Kind.DATE_MDY -> {
                    // A date only in a folder name counts when the file has no number of its own.
                    if (rule.folderDate && match.range.first >= full.length - fileName.length) continue
                    val (y, m, d) = if (rule.kind == Kind.DATE_YMD) Triple(match.groupValues[1], match.groupValues[2], match.groupValues[3])
                        else Triple(match.groupValues[3], match.groupValues[1], match.groupValues[2])
                    val month = m.toInt(); val day = d.toInt()
                    if (month !in 1..12 || day !in 1..31) continue
                    return EpisodeGuess(season = null, episode = 0, aired = "%s-%02d-%02d".format(Locale.ROOT, y, month, day))
                }
                Kind.NUMBER -> {
                    val seasonText = match.groupValues[1]
                    val episodeText = match.groupValues[2]
                    if (rule.greedy && looksLikeYear(seasonText + episodeText.take(2))) continue
                    val season = seasonText.takeIf { it.isNotEmpty() }?.toIntOrNull()
                    val episode = episodeNumber(episodeText) ?: continue
                    if (season != null && season > 9999) continue
                    var rest = match.groupValues.getOrNull(3).orEmpty()
                    var end: Int? = null
                    while (true) {
                        val next = multiPart.find(rest) ?: break
                        val value = next.groupValues[2].toIntOrNull() ?: break
                        if (value <= (end ?: episode)) break
                        end = value
                        rest = next.groupValues[3]
                    }
                    return EpisodeGuess(season = season, episode = episode, episodeEnd = end)
                }
            }
        }
        return null
    }

    /** Season number of a folder name: "Season 2", "Staffel 02", "S3"; "Specials" → 0; else null. */
    fun seasonOfFolder(name: String): Int? {
        if (specialsFolder.matches(name.trim())) return 0
        return seasonFolder.matchEntire(name.trim())?.groupValues?.get(1)?.toIntOrNull()
    }

    /** The stacking part of a file name, or null for a single file. */
    fun stack(fileName: String): StackPart? {
        for (regex in stackRules) {
            val match = regex.find(fileName) ?: continue
            val token = match.groupValues[2].trim(' ', '_', '.', '-')
            val digits = token.takeLastWhile(Char::isDigit)
            val part = when {
                digits.isNotEmpty() -> digits.toIntOrNull() ?: continue
                token.isNotEmpty() && token.last().lowercaseChar() in 'a'..'h' -> token.last().lowercaseChar() - 'a' + 1
                else -> continue
            }
            val key = (match.groupValues[1] + "\u0000" + match.groupValues[3] + "\u0000" + match.groupValues[4]).lowercase(Locale.ROOT)
            return StackPart(key, part, match.groupValues[1])
        }
        return null
    }

    fun removeExtension(name: String): String {
        val dot = name.lastIndexOf('.')
        return if (dot > 0 && name.length - dot <= 6 && name.substring(dot + 1).all { it.isLetterOrDigit() }) name.substring(0, dot) else name
    }

    fun extension(name: String): String {
        val dot = name.lastIndexOf('.')
        return if (dot > 0 && name.length - dot <= 6) name.substring(dot) else ""
    }

    /** A title for comparisons: lower case, accents and punctuation folded, articles kept. */
    fun normalize(text: String): String {
        val decomposed = java.text.Normalizer.normalize(text.lowercase(Locale.ROOT)
            .replace("ß", "ss").replace("æ", "ae").replace("ø", "o").replace("œ", "oe").replace("&", " and "),
            java.text.Normalizer.Form.NFD)
        val out = StringBuilder(decomposed.length)
        var space = false
        for (c in decomposed) {
            when {
                Character.getType(c) == Character.NON_SPACING_MARK.toInt() -> Unit
                c.isLetterOrDigit() -> { out.append(c); space = false }
                !space && out.isNotEmpty() -> { out.append(' '); space = true }
            }
        }
        return out.toString().trim()
    }

    private fun looksLikeYear(text: String): Boolean = text.length == 4 && text.toIntOrNull()?.let { it in 1900..2099 } == true

    private fun episodeNumber(text: String): Int? {
        if (text.isEmpty()) return null
        if (text.all { it.lowercaseChar() in "ivx" }) return romanToInt(text.lowercase(Locale.ROOT))
        return text.takeWhile(Char::isDigit).toIntOrNull()
    }

    private fun romanToInt(text: String): Int? {
        val values = mapOf('i' to 1, 'v' to 5, 'x' to 10)
        var total = 0
        for (i in text.indices) {
            val value = values[text[i]] ?: return null
            val next = text.getOrNull(i + 1)?.let(values::get) ?: 0
            total += if (value < next) -value else value
        }
        return total.takeIf { it > 0 }
    }

    private val GENERIC_MOVIE_NAMES = setOf("movie", "video_ts", "index", "film", "main", "feature")
}
