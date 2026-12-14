package com.ambient.tv.data.l10n

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Translations of one UI language, already reduced to the texts of this app version: an entry
 * whose English source changed since the pack was built is left out, so English shows instead of
 * an outdated translation (scripts/lang_packs.py writes the source CRC next to every entry).
 */
class LanguagePack(
    val tag: String,
    /** Text catalog the pack was built from; equal to [LanguageSourceIndex.catalog] when current. */
    val catalog: String,
    val appVersion: String,
    val strings: Map<String, String>,
    val plurals: Map<String, Map<String, String>>,
    val arrays: Map<String, List<String>>,
    /** Translated entries dropped because their English text changed or no longer exists. */
    val outdated: Int,
) {
    val entries: Int get() = strings.size + plurals.size + arrays.size

    companion object {
        const val FORMAT = 1
        private val json = Json { ignoreUnknownKeys = true }

        /** Header fields only, for installs and status without filtering against an index. */
        data class Header(val tag: String, val catalog: String, val appVersion: String, val commit: String)

        fun header(payload: ByteArray): Header = header(parse(payload))

        private fun parse(payload: ByteArray): JsonObject =
            runCatching { json.parseToJsonElement(payload.decodeToString(throwOnInvalidSequence = true)) as JsonObject }
                .getOrElse { throw InvalidLanguagePack("Invalid language pack", it) }

        private fun header(root: JsonObject): Header {
            fun text(name: String) = (root[name] as? JsonPrimitive)?.takeIf { it.isString }?.content
            if ((root["format"] as? JsonPrimitive)?.intOrNull != FORMAT) throw InvalidLanguagePack("Unsupported language pack format")
            val tag = text("tag") ?: throw InvalidLanguagePack("Language pack without language")
            val catalog = text("catalog")?.takeIf { CATALOG.matches(it) } ?: throw InvalidLanguagePack("Language pack without catalog")
            return Header(tag, catalog, text("app_version").orEmpty(), text("commit").orEmpty())
        }

        /** Parses a verified pack.json and keeps only entries whose source CRC matches [index]. */
        fun fromPayload(payload: ByteArray, index: LanguageSourceIndex): LanguagePack {
            val root = parse(payload)
            val header = header(root)
            var outdated = 0
            fun <T> section(name: String, type: String, value: (JsonElement) -> T?): Map<String, T> {
                val node = root[name] as? JsonObject ?: return emptyMap()
                val result = HashMap<String, T>(node.size * 2)
                for ((key, entry) in node) {
                    val pair = entry as? JsonArray
                    val crc = (pair?.getOrNull(1) as? JsonPrimitive)?.content
                    val text = pair?.getOrNull(0)?.let(value)
                    if (pair?.size != 2 || crc == null || text == null) throw InvalidLanguagePack("Invalid language pack entry $type/$key")
                    if (index.crc("$type/$key") == crc) result[key] = text else outdated++
                }
                return result
            }
            fun string(element: JsonElement): String? = (element as? JsonPrimitive)?.takeIf { it.isString }?.content
            val strings = section("strings", "string", ::string)
            val plurals = section("plurals", "plurals") { element ->
                (element as? JsonObject)?.mapValues { (quantity, text) ->
                    if (quantity !in QUANTITIES) return@section null
                    string(text) ?: return@section null
                }?.takeIf { it.isNotEmpty() }
            }
            val arrays = section("arrays", "string-array") { element ->
                (element as? JsonArray)?.map { string(it) ?: return@section null }
            }
            return LanguagePack(header.tag, header.catalog, header.appVersion, strings, plurals, arrays, outdated)
        }

        // --- Compiled cache: loading at Activity/Application attach must not parse JSON. ---

        private const val CACHE_MAGIC = 0x414C5031 // "ALP1"

        fun write(pack: LanguagePack, indexCatalog: String, out: DataOutputStream) {
            out.writeInt(CACHE_MAGIC)
            out.writeUTF(indexCatalog)
            out.writeUTF(pack.tag); out.writeUTF(pack.catalog); out.writeUTF(pack.appVersion)
            out.writeInt(pack.outdated)
            out.writeInt(pack.strings.size)
            for ((name, text) in pack.strings) { out.writeUTF(name); writeText(out, text) }
            out.writeInt(pack.plurals.size)
            for ((name, items) in pack.plurals) {
                out.writeUTF(name); out.writeInt(items.size)
                for ((quantity, text) in items) { out.writeUTF(quantity); writeText(out, text) }
            }
            out.writeInt(pack.arrays.size)
            for ((name, items) in pack.arrays) {
                out.writeUTF(name); out.writeInt(items.size)
                for (text in items) writeText(out, text)
            }
        }

        /** Null when the cache was compiled for another text catalog (app update) or is damaged. */
        fun read(input: DataInputStream, indexCatalog: String): LanguagePack? {
            if (input.readInt() != CACHE_MAGIC || input.readUTF() != indexCatalog) return null
            val tag = input.readUTF(); val catalog = input.readUTF(); val appVersion = input.readUTF()
            val outdated = input.readInt()
            fun count() = input.readInt().also { if (it !in 0..MAX_ENTRIES) throw IOException("Damaged language cache") }
            val strings = HashMap<String, String>()
            repeat(count()) { strings[input.readUTF()] = readText(input) }
            val plurals = HashMap<String, Map<String, String>>()
            repeat(count()) {
                val name = input.readUTF()
                plurals[name] = buildMap { repeat(count()) { put(input.readUTF(), readText(input)) } }
            }
            val arrays = HashMap<String, List<String>>()
            repeat(count()) {
                val name = input.readUTF()
                arrays[name] = List(count()) { readText(input) }
            }
            return LanguagePack(tag, catalog, appVersion, strings, plurals, arrays, outdated)
        }

        // writeUTF is limited to 64 KiB of modified UTF-8; long help texts may exceed it.
        private fun writeText(out: DataOutputStream, text: String) {
            val bytes = text.toByteArray(Charsets.UTF_8)
            out.writeInt(bytes.size); out.write(bytes)
        }

        private fun readText(input: DataInputStream): String {
            val size = input.readInt()
            if (size !in 0..MAX_TEXT_BYTES) throw IOException("Damaged language cache")
            return ByteArray(size).also(input::readFully).toString(Charsets.UTF_8)
        }

        private const val MAX_ENTRIES = 200_000
        private const val MAX_TEXT_BYTES = 1 shl 20
        private val CATALOG = Regex("[0-9a-f]{12}")
        private val QUANTITIES = setOf("zero", "one", "two", "few", "many", "other")
    }
}

/**
 * English source index the APK ships (generated by `lang_packs.py index`): one CRC per
 * translatable text. [catalog] names the GitHub release with packs for exactly these texts.
 */
class LanguageSourceIndex(val catalog: String, private val crcs: Map<String, String>) {
    fun crc(key: String): String? = crcs[key]
    val size: Int get() = crcs.size

    companion object {
        const val ASSET = "l10n/source-index.txt"
        private const val HEADER = "ambient-tv-language-source-index"

        fun parse(text: String): LanguageSourceIndex {
            val lines = text.lineSequence().iterator()
            val catalog = catalog(if (lines.hasNext()) lines.next() else "")
            val crcs = HashMap<String, String>(8192)
            for (line in lines) {
                if (line.isEmpty()) continue
                val tab = line.indexOf('\t')
                if (tab <= 0) throw IOException("Invalid language source index")
                crcs[line.substring(0, tab)] = line.substring(tab + 1)
            }
            return LanguageSourceIndex(catalog, crcs)
        }

        fun catalog(headerLine: String): String {
            val parts = headerLine.split('\t')
            if (parts.size != 3 || parts[0] != HEADER || parts[1] != LanguagePack.FORMAT.toString())
                throw IOException("Invalid language source index")
            return parts[2]
        }
    }
}
