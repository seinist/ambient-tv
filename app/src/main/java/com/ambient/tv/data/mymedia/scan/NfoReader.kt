package com.ambient.tv.data.mymedia.scan

import java.io.StringReader
import java.util.Locale
import org.xmlpull.v1.XmlPullParser

/**
 * Kodi/Jellyfin/Plex-style NFO files: `<movie>`, `<tvshow>` and one or more `<episodedetails>`
 * (several in one file for a multi-episode file), optionally followed by a URL; or only a URL
 * (TMDB, IMDb, TheTVDB), which then only names the title's id. Reads at most [MAX_BYTES].
 */
object NfoReader {
    const val MAX_BYTES = 512 * 1024

    enum class Kind { MOVIE, SHOW, EPISODE }

    data class Actor(val name: String, val role: String?, val order: Int?, val thumb: String?)

    data class Art(val kind: String, val url: String, val preview: String? = null, val season: Int? = null)

    data class Nfo(
        val kind: Kind,
        val title: String? = null,
        val originalTitle: String? = null,
        val sortTitle: String? = null,
        val year: Int? = null,
        val premiered: String? = null,
        val plot: String? = null,
        val outline: String? = null,
        val tagline: String? = null,
        val runtimeMinutes: Int? = null,
        val contentRating: String? = null,
        val studios: List<String> = emptyList(),
        val countries: List<String> = emptyList(),
        val genres: List<String> = emptyList(),
        val tags: List<String> = emptyList(),
        val setName: String? = null,
        val setOverview: String? = null,
        val directors: List<String> = emptyList(),
        val writers: List<String> = emptyList(),
        val actors: List<Actor> = emptyList(),
        val ids: Map<String, String> = emptyMap(),
        val rating: Double? = null,
        val votes: Int? = null,
        val userRating: Int? = null,
        val art: List<Art> = emptyList(),
        val playCount: Int? = null,
        val lastPlayed: String? = null,
        val resumeSeconds: Double? = null,
        val totalSeconds: Double? = null,
        val dateAdded: String? = null,
        val status: String? = null,
        val season: Int? = null,
        val episode: Int? = null,
        val displaySeason: Int? = null,
        val displayEpisode: Int? = null,
        val aired: String? = null,
        val trailer: String? = null,
        val namedSeasons: Map<Int, String> = emptyMap(),
    ) {
        /** Enough to show the entry without a scraper: a title, or an id a scraper can follow. */
        val identifies: Boolean get() = !title.isNullOrBlank() || ids.isNotEmpty()
    }

    data class Result(val entries: List<Nfo>, val urlIds: Map<String, String>) {
        val first: Nfo? get() = entries.firstOrNull()
        /** The ids of the first entry, or of a bare URL. */
        val ids: Map<String, String> get() = urlIds + (first?.ids ?: emptyMap())
    }

    private val urlPatterns = listOf(
        Regex("""themoviedb\.org/(movie|tv)/([0-9]+)""", RegexOption.IGNORE_CASE) to "tmdb",
        Regex("""imdb\.[a-z.]+/title/(tt[0-9]{5,10})""", RegexOption.IGNORE_CASE) to "imdb",
        Regex("""thetvdb\.com/(?:\?tab=series&id=|series/|dereferrer/series/|.*[?&]id=)([0-9]+)""", RegexOption.IGNORE_CASE) to "tvdb",
    )

    /** Ids named by URLs in [text]: TMDB, IMDb, TheTVDB. */
    fun urlIds(text: String): Map<String, String> {
        val found = linkedMapOf<String, String>()
        for ((regex, provider) in urlPatterns) {
            val match = regex.find(text) ?: continue
            found.putIfAbsent(provider, match.groupValues.last().lowercase(Locale.ROOT))
        }
        return found
    }

    fun decode(bytes: ByteArray): String {
        val limited = if (bytes.size > MAX_BYTES) bytes.copyOf(MAX_BYTES) else bytes
        return when {
            limited.size >= 3 && limited[0] == 0xEF.toByte() && limited[1] == 0xBB.toByte() && limited[2] == 0xBF.toByte() ->
                String(limited, 3, limited.size - 3, Charsets.UTF_8)
            limited.size >= 2 && limited[0] == 0xFF.toByte() && limited[1] == 0xFE.toByte() -> String(limited, 2, limited.size - 2, Charsets.UTF_16LE)
            limited.size >= 2 && limited[0] == 0xFE.toByte() && limited[1] == 0xFF.toByte() -> String(limited, 2, limited.size - 2, Charsets.UTF_16BE)
            else -> String(limited, Charsets.UTF_8)
        }
    }

    /** Never throws: a broken file yields what could be read before the error, plus any URL ids. */
    fun parse(text: String, newParser: () -> XmlPullParser = { android.util.Xml.newPullParser() }): Result {
        val trimmed = text.take(MAX_BYTES)
        val urls = urlIds(trimmed)
        if ('<' !in trimmed) return Result(emptyList(), urls)
        // Several roots (multi-episode files) and trailing URLs: wrap everything in one element.
        val body = trimmed.replace(Regex("""<\?xml[^>]*\?>"""), "").replace(Regex("""<!DOCTYPE[^>]*>""", RegexOption.IGNORE_CASE), "")
        val entries = mutableListOf<Nfo>()
        val _ = runCatching {
            val parser = newParser()
            val _ = runCatching { parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false) }
            parser.setInput(StringReader("<nfo-root>$body</nfo-root>"))
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG && parser.depth == 2) {
                    val kind = when (parser.name.lowercase(Locale.ROOT)) {
                        "movie" -> Kind.MOVIE
                        "tvshow" -> Kind.SHOW
                        "episodedetails" -> Kind.EPISODE
                        else -> null
                    }
                    if (kind != null) entries += readEntry(parser, kind) else skip(parser)
                }
                event = parser.next()
            }
        }
        return Result(entries, urls)
    }

    private class Builder(val kind: Kind) {
        val text = mutableMapOf<String, String>()
        val studios = mutableListOf<String>(); val countries = mutableListOf<String>(); val genres = mutableListOf<String>()
        val tags = mutableListOf<String>(); val directors = mutableListOf<String>(); val writers = mutableListOf<String>()
        val actors = mutableListOf<Actor>(); val ids = linkedMapOf<String, String>(); val art = mutableListOf<Art>()
        val namedSeasons = mutableMapOf<Int, String>()
        var defaultId: Pair<String, String>? = null
        var setName: String? = null; var setOverview: String? = null
        var rating: Double? = null; var votes: Int? = null; var defaultRatingSeen = false
        var resume: Double? = null; var total: Double? = null
    }

    private fun readEntry(parser: XmlPullParser, kind: Kind): Nfo {
        val b = Builder(kind)
        val depth = parser.depth
        while (true) {
            val event = parser.next()
            if (event == XmlPullParser.END_DOCUMENT) break
            if (event == XmlPullParser.END_TAG && parser.depth == depth) break
            if (event != XmlPullParser.START_TAG || parser.depth != depth + 1) continue
            when (val name = parser.name.lowercase(Locale.ROOT)) {
                "studio" -> readText(parser)?.let(b.studios::add)
                "country" -> readText(parser)?.let(b.countries::add)
                "genre" -> readText(parser)?.let { g -> b.genres += g.split(" / ").map(String::trim).filter(String::isNotEmpty) }
                "tag" -> readText(parser)?.let(b.tags::add)
                "director" -> readText(parser)?.let(b.directors::add)
                "credits", "writer" -> readText(parser)?.let(b.writers::add)
                "actor" -> readActor(parser)?.let(b.actors::add)
                "uniqueid" -> {
                    val type = parser.getAttributeValue(null, "type")?.lowercase(Locale.ROOT)?.ifBlank { null } ?: "unknown"
                    val isDefault = parser.getAttributeValue(null, "default") == "true"
                    readText(parser)?.let { value -> addId(b, type, value); if (isDefault) b.defaultId = type to value }
                }
                "id", "imdbid", "imdb_id" -> readText(parser)?.let { value ->
                    if (value.startsWith("tt", ignoreCase = true)) addId(b, "imdb", value)
                    else if (name == "id" && value.all(Char::isDigit)) addId(b, if (kind == Kind.MOVIE) "tmdb" else "tvdb", value)
                }
                "tmdbid" -> readText(parser)?.let { addId(b, "tmdb", it) }
                "tvdbid" -> readText(parser)?.let { addId(b, "tvdb", it) }
                "set" -> readSet(parser, b)
                "ratings" -> readRatings(parser, b)
                "rating" -> readText(parser)?.replace(',', '.')?.toDoubleOrNull()?.let { if (!b.defaultRatingSeen) b.rating = it }
                "votes" -> readText(parser)?.filter(Char::isDigit)?.toIntOrNull()?.let { if (!b.defaultRatingSeen) b.votes = it }
                "thumb" -> {
                    val aspect = parser.getAttributeValue(null, "aspect")?.lowercase(Locale.ROOT)
                    val preview = parser.getAttributeValue(null, "preview")
                    val season = parser.getAttributeValue(null, "season")?.toIntOrNull()
                    val type = parser.getAttributeValue(null, "type")
                    readText(parser)?.takeIf(::isRemote)?.let { url ->
                        b.art += Art(kind = when {
                            type == "season" -> "season-${aspect ?: "poster"}"
                            aspect != null -> aspect
                            kind == Kind.EPISODE -> "thumb"
                            else -> "poster"
                        }, url = url, preview = preview?.takeIf(::isRemote), season = season)
                    }
                }
                "fanart" -> readFanart(parser, b)
                "resume" -> readResume(parser, b)
                "namedseason" -> {
                    val number = parser.getAttributeValue(null, "number")?.toIntOrNull()
                    readText(parser)?.let { if (number != null) b.namedSeasons[number] = it }
                }
                else -> if (name in TEXT_FIELDS) readText(parser)?.let { b.text.putIfAbsent(name, it) } else skip(parser)
            }
        }
        return build(b)
    }

    private val TEXT_FIELDS = setOf(
        "title", "originaltitle", "sorttitle", "year", "premiered", "releasedate", "plot", "outline", "tagline",
        "runtime", "mpaa", "certification", "userrating", "playcount", "lastplayed", "dateadded", "status",
        "season", "episode", "displayseason", "displayepisode", "aired", "trailer", "watched",
    )

    private fun addId(b: Builder, type: String, value: String) {
        val clean = value.trim()
        if (clean.isEmpty() || clean.length > 40) return
        val provider = when (type) {
            "imdb" -> "imdb"; "tmdb", "themoviedb" -> "tmdb"; "tvdb", "thetvdb" -> "tvdb"
            else -> return
        }
        val normalized = if (provider == "imdb") clean.lowercase(Locale.ROOT) else clean
        if (provider == "imdb" && !normalized.matches(Regex("tt[0-9]{5,10}"))) return
        if (provider != "imdb" && !normalized.matches(Regex("[0-9]{1,10}"))) return
        b.ids.putIfAbsent(provider, normalized)
    }

    private fun build(b: Builder): Nfo {
        fun t(key: String) = b.text[key]?.trim()?.takeIf(String::isNotEmpty)
        val premiered = t("premiered") ?: t("releasedate")
        val year = t("year")?.take(4)?.toIntOrNull()?.takeIf { it in 1870..2200 } ?: premiered?.take(4)?.toIntOrNull()
        val playCount = t("playcount")?.toIntOrNull() ?: if (t("watched").equals("true", ignoreCase = true)) 1 else null
        return Nfo(
            kind = b.kind, title = t("title"), originalTitle = t("originaltitle"), sortTitle = t("sorttitle"),
            year = year, premiered = premiered, plot = t("plot"), outline = t("outline"), tagline = t("tagline"),
            runtimeMinutes = t("runtime")?.takeWhile(Char::isDigit)?.toIntOrNull()?.takeIf { it in 1..2000 },
            contentRating = (t("mpaa") ?: t("certification"))?.removePrefix("Rated ")?.take(40),
            studios = b.studios.distinct(), countries = b.countries.distinct(), genres = b.genres.distinct(), tags = b.tags.distinct(),
            setName = b.setName, setOverview = b.setOverview, directors = b.directors.distinct(), writers = b.writers.distinct(),
            actors = b.actors.distinctBy { it.name to it.role }, ids = b.ids, rating = b.rating?.takeIf { it in 0.0..10.0 },
            votes = b.votes, userRating = t("userrating")?.toDoubleOrNull()?.toInt()?.takeIf { it in 0..10 },
            art = b.art, playCount = playCount, lastPlayed = t("lastplayed"), resumeSeconds = b.resume, totalSeconds = b.total,
            dateAdded = t("dateadded"), status = t("status"), season = t("season")?.toIntOrNull(), episode = t("episode")?.toIntOrNull(),
            displaySeason = t("displayseason")?.toIntOrNull()?.takeIf { it >= 0 }, displayEpisode = t("displayepisode")?.toIntOrNull()?.takeIf { it >= 0 },
            aired = t("aired"), trailer = t("trailer")?.takeIf(::isRemote), namedSeasons = b.namedSeasons,
        )
    }

    private fun readActor(parser: XmlPullParser): Actor? {
        val depth = parser.depth
        var name: String? = null; var role: String? = null; var order: Int? = null; var thumb: String? = null
        while (true) {
            val event = parser.next()
            if (event == XmlPullParser.END_DOCUMENT || (event == XmlPullParser.END_TAG && parser.depth == depth)) break
            if (event != XmlPullParser.START_TAG) continue
            when (parser.name.lowercase(Locale.ROOT)) {
                "name" -> name = readText(parser)
                "role" -> role = readText(parser)
                "order", "sortorder" -> order = readText(parser)?.toIntOrNull()
                "thumb" -> thumb = readText(parser)?.takeIf(::isRemote)
                else -> skip(parser)
            }
        }
        return name?.let { Actor(it, role, order, thumb) }
    }

    private fun readSet(parser: XmlPullParser, b: Builder) {
        val depth = parser.depth
        var sawChild = false
        val buffer = StringBuilder()
        while (true) {
            val event = parser.next()
            if (event == XmlPullParser.END_DOCUMENT || (event == XmlPullParser.END_TAG && parser.depth == depth)) break
            when (event) {
                XmlPullParser.TEXT -> if (!sawChild) buffer.append(parser.text)
                XmlPullParser.START_TAG -> {
                    sawChild = true
                    when (parser.name.lowercase(Locale.ROOT)) {
                        "name" -> b.setName = readText(parser)
                        "overview" -> b.setOverview = readText(parser)
                        else -> skip(parser)
                    }
                }
            }
        }
        if (!sawChild) buffer.toString().trim().takeIf(String::isNotEmpty)?.let { b.setName = it }
    }

    private fun readRatings(parser: XmlPullParser, b: Builder) {
        val depth = parser.depth
        while (true) {
            val event = parser.next()
            if (event == XmlPullParser.END_DOCUMENT || (event == XmlPullParser.END_TAG && parser.depth == depth)) break
            if (event != XmlPullParser.START_TAG || parser.name.lowercase(Locale.ROOT) != "rating") continue
            val isDefault = parser.getAttributeValue(null, "default") == "true"
            val max = parser.getAttributeValue(null, "max")?.toDoubleOrNull()?.takeIf { it > 0 } ?: 10.0
            val ratingDepth = parser.depth
            var value: Double? = null; var votes: Int? = null
            while (true) {
                val inner = parser.next()
                if (inner == XmlPullParser.END_DOCUMENT || (inner == XmlPullParser.END_TAG && parser.depth == ratingDepth)) break
                if (inner != XmlPullParser.START_TAG) continue
                when (parser.name.lowercase(Locale.ROOT)) {
                    "value" -> value = readText(parser)?.replace(',', '.')?.toDoubleOrNull()?.let { it * 10.0 / max }
                    "votes" -> votes = readText(parser)?.filter(Char::isDigit)?.toIntOrNull()
                    else -> skip(parser)
                }
            }
            if (value != null && (isDefault || b.rating == null)) {
                b.rating = value; b.votes = votes
                if (isDefault) b.defaultRatingSeen = true
            }
        }
    }

    private fun readFanart(parser: XmlPullParser, b: Builder) {
        val base = parser.getAttributeValue(null, "url").orEmpty()
        val depth = parser.depth
        while (true) {
            val event = parser.next()
            if (event == XmlPullParser.END_DOCUMENT || (event == XmlPullParser.END_TAG && parser.depth == depth)) break
            if (event != XmlPullParser.START_TAG) continue
            if (parser.name.lowercase(Locale.ROOT) != "thumb") { skip(parser); continue }
            val preview = parser.getAttributeValue(null, "preview")
            readText(parser)?.let { relative ->
                val url = if (isRemote(relative)) relative else base + relative
                if (isRemote(url)) b.art += Art("fanart", url, preview?.let { if (isRemote(it)) it else base + it }?.takeIf(::isRemote))
            }
        }
    }

    private fun readResume(parser: XmlPullParser, b: Builder) {
        val depth = parser.depth
        while (true) {
            val event = parser.next()
            if (event == XmlPullParser.END_DOCUMENT || (event == XmlPullParser.END_TAG && parser.depth == depth)) break
            if (event != XmlPullParser.START_TAG) continue
            when (parser.name.lowercase(Locale.ROOT)) {
                "position" -> b.resume = readText(parser)?.toDoubleOrNull()
                "total" -> b.total = readText(parser)?.toDoubleOrNull()
                else -> skip(parser)
            }
        }
    }

    /** Text content of the current element, children's text included; leaves the parser on its end tag. */
    private fun readText(parser: XmlPullParser): String? {
        val depth = parser.depth
        val out = StringBuilder()
        while (true) {
            val event = parser.next()
            if (event == XmlPullParser.END_DOCUMENT || (event == XmlPullParser.END_TAG && parser.depth == depth)) break
            if (event == XmlPullParser.TEXT || event == XmlPullParser.CDSECT) out.append(parser.text)
        }
        return out.toString().trim().takeIf { it.isNotEmpty() }?.take(20_000)
    }

    private fun skip(parser: XmlPullParser) {
        if (parser.eventType != XmlPullParser.START_TAG) return
        val depth = parser.depth
        while (true) {
            val event = parser.next()
            if (event == XmlPullParser.END_DOCUMENT || (event == XmlPullParser.END_TAG && parser.depth == depth)) return
        }
    }

    private fun isRemote(url: String): Boolean = url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)
}
