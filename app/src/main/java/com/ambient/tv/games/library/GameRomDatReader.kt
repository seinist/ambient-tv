package com.ambient.tv.games.library

import com.ambient.tv.util.runBestEffort
import java.io.BufferedReader
import java.io.PushbackReader
import java.nio.charset.CodingErrorAction
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.InterruptedIOException
import java.io.Reader
import java.util.Locale
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory

/**
 * No-Intro/Redump DAT files: names and checksums only, no game data. Reads the XML form and the
 * clrmamepro text form RetroArch's libretro-database uses.
 */
object GameRomDatReader {
    data class Entry(val crc32: String, val title: String)
    private const val MAX_XML_BYTES = 32L * 1024 * 1024
    private const val MAX_ENTRIES = 150_000
    private const val MAX_DEPTH = 64

    /**
     * Stream entries; the caller owns the InputStream and a transaction. No DTD/DOCTYPES,
     * remote entities, massive in-memory DOM or ROM bytes are accepted.
     */
    fun parse(input: InputStream, receive: (Entry) -> Unit): Int = parse(input, keyBySetName = false, receive)

    /**
     * [keyBySetName]: an arcade catalog, whose ROM entries are whole sets ("sf2.zip"); the key is
     * the set name ([com.ambient.tv.games.metadata.GameNameDatabases.setKey]), not the packer-specific CRC.
     */
    fun parse(input: InputStream, keyBySetName: Boolean, receive: (Entry) -> Unit): Int {
        val limited = GameDatInput(input, MAX_XML_BYTES)
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val reader = PushbackReader(BufferedReader(InputStreamReader(limited, decoder)), 1)
        // Inspect decoded characters, not arbitrary EF/BB/BF bytes. Strip the leading
        // UTF-8 BOM; the same strict decoder feeds both parsers.
        var first = reader.read()
        if (first == 0xFEFF) first = reader.read()
        while (first >= 0 && first.toChar().isWhitespace()) {
            checkDatInterrupted()
            first = reader.read()
        }
        checkDatInterrupted()
        if (first < 0) return 0
        reader.unread(first)
        return if (first == '<'.code) parseXml(reader, keyBySetName, receive)
            else parseClrMamePro(reader, keyBySetName, receive)
    }

    private fun setKey(romName: String?): String? = romName?.trim()
        ?.takeIf { it.substringAfterLast('.', "").lowercase(Locale.ROOT) in SET_ARCHIVES && '/' !in it && '\\' !in it }
        ?.let(com.ambient.tv.games.metadata.GameNameDatabases::setKey)

    private fun parseXml(input: Reader, keyBySetName: Boolean, receive: (Entry) -> Unit): Int {
        val factory = XmlPullParserFactory.newInstance()
        factory.isNamespaceAware = false
        val parser = factory.newPullParser()
        runBestEffort { parser.setFeature("http://xmlpull.org/v1/doc/features.html#process-docdecl", false) }
        parser.setInput(input)
        var name: String? = null
        var gameDepth = 0
        var count = 0
        while (true) {
            checkDatInterrupted()
            val event = parser.nextToken()
            checkDatInterrupted()
            if (event == XmlPullParser.END_DOCUMENT) break
            if (event == XmlPullParser.DOCDECL) throw IOException("DTD is not allowed in DAT")
            if (parser.depth > MAX_DEPTH) throw IOException("DAT nesting exceeds limit")
            if (event == XmlPullParser.END_TAG && parser.depth == gameDepth) {
                name = null
                gameDepth = 0
            }
            if (event != XmlPullParser.START_TAG) continue
            when (parser.name) {
                "game", "machine" -> {
                    // A record is either the document root or a direct child of its catalog root.
                    // Nested extension elements must not change the active record.
                    if (gameDepth == 0 && parser.depth <= 2) {
                        gameDepth = parser.depth
                        name = parser.getAttributeValue(null, "name")?.trim()
                    }
                }
                "rom" -> {
                    if (gameDepth == 0 || parser.depth != gameDepth + 1) continue
                    val crc = if (keyBySetName) setKey(parser.getAttributeValue(null, "name")) ?: continue
                        else parser.getAttributeValue(null, "crc")?.trim()?.uppercase(Locale.ROOT) ?: continue
                    if (!keyBySetName && !crc.matches(CRC)) continue
                    val title = name?.takeIf { it.isNotBlank() }
                        ?: parser.getAttributeValue(null, "name")?.substringBeforeLast('.')?.trim()
                        ?: continue
                    if (!validTitle(title)) continue
                    if (++count > MAX_ENTRIES) throw IOException("DAT contains too many entries")
                    receive(Entry(crc, title))
                    checkDatInterrupted()
                }
            }
        }
        return count
    }

    private fun validTitle(title: String) = title.isNotBlank() && title.length <= 160 && title.none { it.isISOControl() }

    /**
     * `game ( name "…" rom ( name "….gba" size 1 crc ABCD1234 ) )`. Unknown blocks and keys are
     * skipped; each rom of a game gives one entry under the game's name.
     */
    private fun parseClrMamePro(reader: Reader, keyBySetName: Boolean, receive: (Entry) -> Unit): Int {
        val tokens = ClrMameProTokens(reader)
        val blocks = ArrayDeque<String>()
        var gameName: String? = null
        var romName: String? = null
        var romCrc: String? = null
        data class PendingRom(val crc: String, val fallbackTitle: String?)
        val pendingRoms = ArrayList<PendingRom>()
        var count = 0
        fun mergeField(previous: String?, value: String): String {
            if (previous != null && previous != value) throw IOException("Conflicting DAT field")
            return value
        }
        fun open(block: String) {
            if (blocks.size >= MAX_DEPTH) throw IOException("DAT nesting exceeds limit")
            blocks.addLast(block)
        }
        var token = tokens.next()
        while (token != null) {
            when (token) {
                ClrMameProTokens.OPEN -> { open(""); token = tokens.next() }
                ClrMameProTokens.CLOSE -> {
                    val closed = blocks.removeLastOrNull() ?: throw IOException("Unexpected closing parenthesis in DAT")
                    if (closed == "rom" && blocks.lastOrNull() in GAME_BLOCKS) {
                        val crc = if (keyBySetName) setKey(romName) else romCrc?.takeIf { it.matches(CRC) }
                        if (crc != null) {
                            if (pendingRoms.size >= MAX_ENTRIES) throw IOException("DAT record contains too many ROMs")
                            val fallback = romName?.substringBeforeLast('.')?.trim()?.takeIf(::validTitle)
                            pendingRoms.add(PendingRom(crc, fallback))
                        }
                        romName = null
                        romCrc = null
                    } else if (closed in GAME_BLOCKS) {
                        // CMP fields can appear in any order. Resolve every ROM against the
                        // final game name, and never publish an incomplete game record.
                        val name = gameName?.takeIf(String::isNotBlank)
                        if (name == null || validTitle(name)) {
                            for (rom in pendingRoms) {
                                checkDatInterrupted()
                                val title = name ?: rom.fallbackTitle ?: continue
                                if (++count > MAX_ENTRIES) throw IOException("DAT contains too many entries")
                                receive(Entry(rom.crc, title))
                                checkDatInterrupted()
                            }
                        }
                        pendingRoms.clear()
                        gameName = null
                    }
                    token = tokens.next()
                }
                else -> {
                    val key = token.text.lowercase(Locale.ROOT)
                    val next = tokens.next()
                    val scope = blocks.lastOrNull()
                    val identityField = !token.quoted && when (scope) {
                        in GAME_BLOCKS -> key == "name"
                        "rom" -> key == "name" || key == "crc"
                        else -> false
                    }
                    if (identityField && (next == null || next == ClrMameProTokens.OPEN || next == ClrMameProTokens.CLOSE))
                        throw IOException("Missing DAT identity field value")
                    // EOF immediately after a new record keyword is also truncation,
                    // even though the opening parenthesis was never received.
                    if (blocks.isEmpty() && !token.quoted && key in TOP_LEVEL_BLOCKS &&
                        next != ClrMameProTokens.OPEN) throw IOException("Truncated DAT record")
                    token = when {
                        next == ClrMameProTokens.OPEN -> {
                            // Only top-level games and their direct ROM children are records.
                            // Unknown/nested blocks get an inert scope, even if named game or rom.
                            val block = when {
                                token.quoted -> ""
                                blocks.isEmpty() && key in GAME_BLOCKS -> key
                                blocks.lastOrNull() in GAME_BLOCKS && key == "rom" -> key
                                else -> ""
                            }
                            open(block)
                            if (block in GAME_BLOCKS) gameName = null
                            if (block == "rom") { romName = null; romCrc = null }
                            tokens.next()
                        }
                        next == null || next == ClrMameProTokens.CLOSE || token.quoted -> next
                        else -> {
                            when (blocks.lastOrNull()) {
                                in GAME_BLOCKS -> if (key == "name") gameName = mergeField(gameName, next.text.trim())
                                "rom" -> when (key) {
                                    "name" -> romName = mergeField(romName, next.text.trim())
                                    "crc" -> romCrc = mergeField(romCrc, next.text.trim().uppercase(Locale.ROOT))
                                }
                            }
                            tokens.next()
                        }
                    }
                }
            }
        }
        if (blocks.isNotEmpty()) throw IOException("Truncated DAT block")
        return count
    }

    /** One record of a libretro metadata DAT (metadat/genre, developer, ...): a value per ROM. */
    data class Fact(val crc32: String?, val title: String?, val value: String)

    /**
     * libretro's per-field metadata DATs (clrmamepro): `game ( comment "Title" genre "Sports"
     * rom ( crc 05FBB855 ) )`. [field] is the value key (genre, developer, users, ...).
     * Bounded like [parse]; records without a value or identity are skipped.
     */
    fun parseFacts(input: InputStream, field: String, receive: (Fact) -> Unit): Int {
        val limited = GameDatInput(input, MAX_XML_BYTES)
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPLACE)
            .onUnmappableCharacter(CodingErrorAction.REPLACE)
        val tokens = ClrMameProTokens(BufferedReader(InputStreamReader(limited, decoder)))
        val wanted = field.lowercase(Locale.ROOT)
        val blocks = ArrayDeque<String>()
        var title: String? = null
        var value: String? = null
        val crcs = ArrayList<String>()
        var count = 0
        var token = tokens.next()
        while (token != null) {
            when (token) {
                ClrMameProTokens.OPEN -> { blocks.addLast(""); token = tokens.next() }
                ClrMameProTokens.CLOSE -> {
                    val closed = blocks.removeLastOrNull() ?: throw IOException("Unexpected closing parenthesis in DAT")
                    if (closed in GAME_BLOCKS && blocks.isEmpty()) {
                        val v = value?.trim()?.takeIf { it.isNotEmpty() && it.length <= 256 }
                        val t = title?.trim()?.takeIf(::validTitle)
                        if (v != null) {
                            if (crcs.isEmpty() && t != null) { receive(Fact(null, t, v)); count++ }
                            for (crc in crcs.distinct()) {
                                if (++count > MAX_ENTRIES) throw IOException("DAT contains too many entries")
                                receive(Fact(crc, t, v))
                            }
                        }
                        title = null; value = null; crcs.clear()
                    }
                    token = tokens.next()
                }
                else -> {
                    val key = token.text.lowercase(Locale.ROOT)
                    val next = tokens.next()
                    if (next == ClrMameProTokens.OPEN) {
                        if (blocks.size > MAX_DEPTH) throw IOException("DAT nesting too deep")
                        blocks.addLast(when {
                            token.quoted -> ""
                            blocks.isEmpty() && key in GAME_BLOCKS -> key
                            blocks.lastOrNull() in GAME_BLOCKS && key == "rom" -> "rom"
                            else -> ""
                        })
                        token = tokens.next()
                    } else if (next == null || next == ClrMameProTokens.CLOSE || token.quoted) {
                        token = next
                    } else {
                        when (blocks.lastOrNull()) {
                            in GAME_BLOCKS -> when (key) {
                                "comment", "name" -> if (title == null || key == "comment") title = next.text
                                wanted -> value = next.text
                            }
                            "rom" -> if (key == "crc") next.text.trim().uppercase(Locale.ROOT)
                                .takeIf { it.matches(CRC) }?.let(crcs::add)
                        }
                        token = tokens.next()
                    }
                }
            }
        }
        return count
    }

    private val GAME_BLOCKS = setOf("game", "machine")
    private val TOP_LEVEL_BLOCKS = GAME_BLOCKS + setOf("clrmamepro", "header")
    private val CRC = Regex("[0-9A-F]{8}")
    private val SET_ARCHIVES = setOf("zip", "7z")
}

/** Words, quoted strings and parentheses of a clrmamepro DAT; tokens are bounded in length. */
private class ClrMameProTokens(private val reader: Reader) {
    class Token(val text: String, val quoted: Boolean = false)
    private var pending = -2
    private val chars = CharArray(4096)
    private var position = 0
    private var available = 0

    private fun read(): Int {
        if (pending != -2) return pending.also { pending = -2 }
        if (position == available) {
            checkDatInterrupted()
            val count = reader.read(chars, 0, chars.size)
            checkDatInterrupted()
            if (count == -1) return -1
            if (count !in 1..chars.size) throw IOException("DAT reader returned an invalid read length")
            available = count
            position = 0
        }
        return chars[position++].code
    }

    fun next(): Token? {
        checkDatInterrupted()
        var value = read()
        while (value >= 0 && (value.toChar().isWhitespace() || value == 0xFEFF)) value = read()
        if (value < 0) return null
        return when (val char = value.toChar()) {
            '(' -> OPEN
            ')' -> CLOSE
            '"' -> {
                val text = StringBuilder()
                while (true) {
                    val next = read()
                    if (next < 0) throw IOException("Unterminated quoted DAT value")
                    if (next == '"'.code) break
                    if (text.length >= MAX_TOKEN) throw IOException("DAT value too long")
                    text.append(next.toChar())
                }
                Token(text.toString(), quoted = true)
            }
            else -> {
                val text = StringBuilder().append(char)
                while (true) {
                    val next = read()
                    if (next < 0) break
                    val c = next.toChar()
                    if (c.isWhitespace() || c == '(' || c == ')' || c == '"') { pending = next; break }
                    if (text.length >= MAX_TOKEN) throw IOException("DAT value too long")
                    text.append(c)
                }
                Token(text.toString())
            }
        }
    }

    companion object {
        val OPEN = Token("(")
        val CLOSE = Token(")")
        private const val MAX_TOKEN = 4096
    }
}

/** Bound actual upstream reads, not merely the bytes subsequently accepted by the parser. */
internal class GameDatInput(private val source: InputStream, private val limit: Long) : InputStream() {
    private var total = 0L
    private var failed = false

    init { require(limit >= 0) }

    private fun checkReadable() {
        checkDatInterrupted()
        if (failed) throw IOException("DAT input budget exceeded or invalid")
    }

    private fun reject(message: String): Nothing {
        failed = true
        throw IOException(message)
    }

    override fun read(): Int {
        checkReadable()
        // A throwing or interrupted upstream read may already have consumed bytes.
        // Do not allow a retry to evade the budget with an unknown source position.
        failed = true
        val value = source.read()
        checkDatInterrupted()
        if (value !in -1..255) reject("DAT input returned an invalid byte")
        if (value >= 0) {
            if (total == limit) reject("DAT exceeds size limit")
            total++
        }
        failed = false
        return value
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (off < 0 || len < 0 || off > b.size - len) throw IndexOutOfBoundsException()
        checkReadable()
        if (len == 0) return 0
        val remaining = limit - total
        // Avoid overflow even when a caller supplies Long.MAX_VALUE as the budget.
        val requested = if (remaining >= len.toLong()) len else remaining.toInt() + 1
        failed = true
        val count = source.read(b, off, requested)
        checkDatInterrupted()
        if (count < -1 || count > requested || count == 0)
            reject("DAT input returned an invalid read length")
        if (count > 0) {
            if (count.toLong() > remaining) reject("DAT exceeds size limit")
            total += count
        }
        failed = false
        return count
    }

    override fun close() = source.close()
}

private fun checkDatInterrupted() {
    if (Thread.currentThread().isInterrupted) throw InterruptedIOException("DAT import interrupted")
}
