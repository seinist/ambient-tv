package com.ambient.tv.games.metadata

import com.ambient.tv.util.runBestEffort
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory

data class GameGamelistEntry(
    val path: String,
    val metadata: GameMetadata,
    val cover: String?,
    val backdrop: String?,
)

/** Streaming EmulationStation/Batocera/ES-DE text import; XML cannot fetch other resources. */
object GameGamelistReader {
    const val MAX_BYTES = 8L * 1024 * 1024
    private val genreSeparator = Regex("\\s*[,;/|]\\s*")
    private val fields = setOf("path", "name", "desc", "releasedate", "genre", "developer", "publisher",
        "players", "region", "image", "thumbnail", "fanart", "screenshot")
    private val referenceFields = setOf("path", "image", "thumbnail", "fanart", "screenshot")

    suspend fun parse(input: InputStream, receive: suspend (GameGamelistEntry) -> Unit): Int {
        val parser = XmlPullParserFactory.newInstance().newPullParser()
        runBestEffort { parser.setFeature("http://xmlpull.org/v1/doc/features.html#process-docdecl", false) }
        val context = currentCoroutineContext()
        val guarded = GameGamelistInput(input, MAX_BYTES) { context.ensureActive() }
        guarded.ensureActive()
        try {
            parser.setInput(guarded, null)
        } catch (failure: Exception) {
            guarded.ensureActive()
            throw failure
        }
        var depth = 0
        var gameDepth = -1
        var field: String? = null
        val values = mutableMapOf<String, StringBuilder>()
        val ambiguousReferences = mutableSetOf<String>()
        var entries = 0
        while (true) {
            guarded.ensureActive()
            val event = try { parser.nextToken() } catch (failure: Exception) {
                guarded.ensureActive()
                throw failure
            }
            guarded.ensureActive()
            when (event) {
                XmlPullParser.END_DOCUMENT -> return entries
                XmlPullParser.DOCDECL -> throw IOException("DTD is not supported in game metadata XML")
                XmlPullParser.START_TAG -> {
                    if (++depth > 32) throw IOException("Game metadata XML is nested too deeply")
                    if (parser.name == "game" && gameDepth < 0) {
                        gameDepth = depth
                        values.clear()
                        ambiguousReferences.clear()
                    } else if (gameDepth >= 0 && depth == gameDepth + 1 && parser.name in fields) {
                        val name = parser.name
                        if (name in referenceFields && values.containsKey(name)) {
                            // Never concatenate distinct paths into a different valid ROM/image.
                            ambiguousReferences.add(name)
                            field = null
                        } else {
                            field = name
                            values.putIfAbsent(name, StringBuilder())
                        }
                    } else if (gameDepth >= 0 && depth > gameDepth + 1) {
                        field?.takeIf { it in referenceFields }?.let {
                            // Reference fields must be plain text, not partial mixed content.
                            ambiguousReferences.add(it)
                            field = null
                        }
                    }
                }
                XmlPullParser.TEXT, XmlPullParser.CDSECT, XmlPullParser.ENTITY_REF -> {
                    field?.takeIf { depth == gameDepth + 1 }?.let { name ->
                        val text = parser.text.orEmpty()
                        val out = values.getValue(name)
                        if (out.length + text.length > if (name == "desc") 16_000 else 4096)
                            throw IOException("Game metadata field is too long")
                        out.append(text)
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (depth == gameDepth && parser.name == "game") {
                        fun value(name: String) = if (name in ambiguousReferences) "" else values[name]?.toString()?.trim().orEmpty()
                        val path = value("path")
                        if (path.isNotBlank()) {
                            if (++entries > 50_000) throw IOException("Game metadata XML contains too many entries")
                            receive(GameGamelistEntry(path, GameMetadata(
                                title = value("name"), summary = value("desc"),
                                year = value("releasedate").take(4).toIntOrNull(),
                                genres = value("genre").split(genreSeparator).filter(String::isNotBlank),
                                developer = value("developer"), publisher = value("publisher"),
                                players = value("players"), region = value("region"), provider = "local",
                                canonicalTitle = value("name"),
                            ).bounded(), value("image").ifBlank { value("thumbnail") }.takeIf(String::isNotBlank),
                                value("fanart").ifBlank { value("screenshot") }.takeIf(String::isNotBlank)))
                            guarded.ensureActive()
                        }
                        gameDepth = -1
                        field = null
                    } else if (depth == gameDepth + 1) field = null
                    depth--
                }
            }
        }
    }
}

/** Media references are resolved below the selected folder, never by an arbitrary URL/path. */
internal fun gameSidecarRelativePath(path: String): String? {
    if (path.length > 4096) return null
    // Reject malformed Unicode before a filesystem/provider can replace it with an alias.
    var index = 0
    while (index < path.length) {
        val ch = path[index++]
        if (ch.isHighSurrogate()) {
            if (index == path.length || !path[index++].isLowSurrogate()) return null
        } else if (ch.isLowSurrogate()) return null
    }
    val normalized = path.trim().replace('\\', '/')
    if (normalized.isBlank() || normalized.startsWith('/') || ':' in normalized ||
        normalized.any { it.isISOControl() }) return null
    val parts = normalized.split('/').filter { it.isNotEmpty() && it != "." }
    if (parts.isEmpty() || parts.any { it == ".." }) return null
    return parts.joinToString("/")
}
