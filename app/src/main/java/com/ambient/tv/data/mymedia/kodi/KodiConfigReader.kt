package com.ambient.tv.data.mymedia.kodi

import java.io.StringReader
import java.util.Locale
import org.xmlpull.v1.XmlPullParser

/**
 * Kodi's configuration files in a backup (reference Teil B §1–4): sources.xml, passwords.xml,
 * advancedsettings.xml and profiles.xml. Lenient: a broken file yields what was read before the
 * error. Credentials are only kept in memory and never logged.
 */
object KodiConfigReader {
    data class Source(val section: String, val name: String, val paths: List<String>)

    data class Credentials(val user: String?, val password: String?, val domain: String?)

    data class DatabaseSettings(val type: String?, val host: String?, val user: String?, val pass: String?, val name: String?) {
        /** MySQL is only used with type mysql and host, user and password all set (`Database.cpp:577-603`). */
        val mysql: Boolean get() = type.equals("mysql", ignoreCase = true) && !host.isNullOrBlank() && !user.isNullOrBlank() && !pass.isNullOrBlank()
    }

    data class AdvancedSettings(
        val substitutions: List<Pair<String, String>> = emptyList(),
        val video: DatabaseSettings? = null,
        val music: DatabaseSettings? = null,
        val imageRes: Int? = null,
        val fanartRes: Int? = null,
        val itemSeparator: String? = null,
    )

    data class Profile(val id: Int, val name: String, val directory: String, val hasDatabases: Boolean, val hasSources: Boolean) {
        val master: Boolean get() = id == 0
        /** Folder below userdata, e.g. "profiles/Kids"; empty for the master profile. */
        val userdataFolder: String get() = if (master) "" else directory.removePrefix("special://masterprofile/").trim('/')
    }

    fun sources(text: String, newParser: () -> XmlPullParser = { android.util.Xml.newPullParser() }): List<Source> {
        val out = mutableListOf<Source>()
        read(text, newParser) { parser ->
            var section: String? = null
            var name: String? = null
            var paths = mutableListOf<String>()
            var inSource = false
            loop(parser) { event ->
                when (event) {
                    XmlPullParser.START_TAG -> when (val tag = parser.name.lowercase(Locale.ROOT)) {
                        "video", "videos", "music", "pictures", "files", "programs", "myprograms", "games" ->
                            if (parser.depth == 2) section = if (tag == "videos") "video" else if (tag == "myprograms") "programs" else tag
                        "source", "bookmark" -> if (section != null) { inSource = true; name = null; paths = mutableListOf() }
                        "name" -> if (inSource) name = text(parser)
                        "path" -> if (inSource) text(parser)?.let { paths += it }
                    }
                    XmlPullParser.END_TAG -> when (parser.name.lowercase(Locale.ROOT)) {
                        "source", "bookmark" -> if (inSource) {
                            inSource = false
                            val s = section
                            if (s != null && paths.isNotEmpty()) out += Source(s, name ?: KodiPaths.parse(paths.first())?.display ?: KodiPaths.stripOptions(paths.first()), paths.filterNot { it.startsWith("stack://", true) })
                        }
                        "video", "videos", "music", "pictures", "files", "programs", "myprograms", "games" -> if (parser.depth == 2) section = null
                    }
                }
            }
        }
        return out
    }

    /** passwords.xml: lookup key (`protocol://host/share` or `protocol://host/`) → credentials. */
    fun passwords(text: String, newParser: () -> XmlPullParser = { android.util.Xml.newPullParser() }): Map<String, Credentials> {
        val out = linkedMapOf<String, Credentials>()
        read(text, newParser) { parser ->
            var from: String? = null
            var to: String? = null
            loop(parser) { event ->
                if (event == XmlPullParser.START_TAG) when (parser.name.lowercase(Locale.ROOT)) {
                    "path" -> { from = null; to = null }
                    "from" -> from = text(parser)
                    "to" -> to = text(parser)
                } else if (event == XmlPullParser.END_TAG && parser.name.equals("path", true)) {
                    val key = from?.let(KodiPaths::parse)
                    val target = to?.let(KodiPaths::parse)
                    if (key != null && target != null) {
                        val credentials = Credentials(target.user, target.password, target.domain)
                        out[key.passwordKey] = credentials
                        out.putIfAbsent(key.serverKey, credentials)
                    }
                }
            }
        }
        return out
    }

    /** Kodi's lookup (`PasswordManager::AuthenticateURL`): share first, then the whole server. */
    fun credentialsFor(url: KodiPaths.KodiUrl, passwords: Map<String, Credentials>): Credentials? =
        passwords[url.passwordKey] ?: passwords[url.serverKey]
            ?: if (url.user != null) Credentials(url.user, url.password, url.domain) else null

    fun advanced(text: String, newParser: () -> XmlPullParser = { android.util.Xml.newPullParser() }): AdvancedSettings {
        var result = AdvancedSettings()
        read(text, newParser) { parser ->
            val substitutions = mutableListOf<Pair<String, String>>()
            var from: String? = null
            var block: String? = null
            val fields = mutableMapOf<String, String>()
            var inVideoLibrary = false
            loop(parser) { event ->
                if (event == XmlPullParser.START_TAG) {
                    val tag = parser.name.lowercase(Locale.ROOT)
                    when {
                        parser.depth == 2 && tag in setOf("videodatabase", "musicdatabase") -> { block = tag; fields.clear() }
                        parser.depth == 2 && tag == "videolibrary" -> inVideoLibrary = true
                        block != null && parser.depth == 3 -> text(parser)?.let { fields[tag] = it }
                        tag == "from" -> from = text(parser)
                        tag == "to" -> { val f = from; text(parser)?.let { to -> if (f != null) substitutions += f to to }; from = null }
                        parser.depth == 2 && tag == "imageres" -> result = result.copy(imageRes = text(parser)?.toIntOrNull())
                        parser.depth == 2 && tag == "fanartres" -> result = result.copy(fanartRes = text(parser)?.toIntOrNull())
                        inVideoLibrary && tag == "itemseparator" -> result = result.copy(itemSeparator = text(parser))
                    }
                } else if (event == XmlPullParser.END_TAG) {
                    val tag = parser.name.lowercase(Locale.ROOT)
                    if (tag == block) {
                        val settings = DatabaseSettings(fields["type"], fields["host"], fields["user"], fields["pass"], fields["name"])
                        result = if (tag == "videodatabase") result.copy(video = settings) else result.copy(music = settings)
                        block = null
                    }
                    if (tag == "videolibrary" && parser.depth == 2) inVideoLibrary = false
                }
            }
            result = result.copy(substitutions = substitutions)
        }
        return result
    }

    fun profiles(text: String, newParser: () -> XmlPullParser = { android.util.Xml.newPullParser() }): List<Profile> {
        val out = mutableListOf<Profile>()
        read(text, newParser) { parser ->
            val fields = mutableMapOf<String, String>()
            var inProfile = false
            loop(parser) { event ->
                if (event == XmlPullParser.START_TAG) {
                    val tag = parser.name.lowercase(Locale.ROOT)
                    if (tag == "profile") { inProfile = true; fields.clear() }
                    else if (inProfile && parser.depth == 3) text(parser)?.let { fields[tag] = it }
                } else if (event == XmlPullParser.END_TAG && parser.name.equals("profile", true) && inProfile) {
                    inProfile = false
                    val id = fields["id"]?.toIntOrNull() ?: out.size
                    out += Profile(id, fields["name"] ?: "Profile $id", fields["directory"] ?: "",
                        hasDatabases = fields["hasdatabases"].equals("true", true), hasSources = fields["hassources"].equals("true", true))
                }
            }
        }
        return out
    }

    // ---- parsing helpers ---------------------------------------------------------------------------

    private fun read(text: String, newParser: () -> XmlPullParser, block: (XmlPullParser) -> Unit) {
        val _ = runCatching {
            val parser = newParser()
            val _ = runCatching { parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false) }
            parser.setInput(StringReader(text.removePrefix("﻿").replace(Regex("""<!DOCTYPE[^>]*>""", RegexOption.IGNORE_CASE), "")))
            block(parser)
        }
    }

    private inline fun loop(parser: XmlPullParser, handle: (Int) -> Unit) {
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            handle(parser.eventType)
            event = parser.next()
        }
    }

    /** Text of the current element; leaves the parser on its end tag (whose END event the loop then sees). */
    private fun text(parser: XmlPullParser): String? {
        val depth = parser.depth
        val out = StringBuilder()
        while (true) {
            val event = parser.next()
            if (event == XmlPullParser.END_DOCUMENT) break
            if (event == XmlPullParser.END_TAG && parser.depth == depth) break
            if (event == XmlPullParser.TEXT || event == XmlPullParser.CDSECT) out.append(parser.text)
        }
        return out.toString().trim().takeIf { it.isNotEmpty() }
    }
}
