package com.ambient.tv.data.mymedia.kodi

import java.util.Locale

/**
 * Kodi's path and URL forms (reference Teil B §5): `scheme://[domain;][user[:pass]@]host[:port]/path`,
 * local Android paths, `stack://`, `multipath://`, `special://`. Pure Kotlin.
 *
 * The path part of smb, nfs and local paths is stored raw by Kodi and is never URL-decoded here;
 * only user, password and domain are (CURL rules, `URL.cpp:466-469`).
 */
object KodiPaths {
    data class KodiUrl(
        val scheme: String,
        val host: String,
        val port: Int?,
        /** Path after the host, without a leading slash; raw (not decoded). */
        val path: String,
        val user: String? = null,
        val password: String? = null,
        val domain: String? = null,
    ) {
        /** First path segment: the SMB share. */
        val share: String get() = path.substringBefore('/')
        val afterShare: String get() = path.substringAfter('/', "")
        /** Lookup key of passwords.xml: `protocol://lowercase-host/share` (sftp: server only). */
        val passwordKey: String get() = if (scheme == "sftp") serverKey else serverKey + share
        val defaultPort: Int? get() = when (scheme) {
            "smb" -> 445
            "nfs" -> 2049
            "dav" -> 80
            "davs" -> 443
            "sftp" -> 22
            else -> null
        }
        val serverKey: String get() = "$scheme://${host.lowercase(Locale.ROOT)}${port?.takeIf { it != defaultPort }?.let { ":$it" }.orEmpty()}/"
        /** The URL without credentials and options, for display and logs. */
        val display: String get() = "$scheme://$host${port?.let { ":$it" }.orEmpty()}/$path"
    }

    /** Schemes whose files Ambient can reach through a Files source. */
    val FILE_SCHEMES = setOf("smb", "nfs", "dav", "davs", "sftp")

    /** Never library files: add-ons, UPnP, archives, discs, virtual nodes. */
    val UNSUPPORTED_SCHEMES = setOf("plugin", "upnp", "rar", "zip", "archive", "apk", "xbt", "udf", "iso9660", "bluray",
        "videodb", "musicdb", "library", "sources", "pvr", "http", "https", "ftp", "ftps", "addons", "image")

    fun safeRelative(path: String): Boolean = path.isNotBlank() && !path.startsWith('/') &&
        '\\' !in path && path.none { it.code < 32 } && path.split('/').none { it == "." || it == ".." }

    /** Removes Kodi's protocol options (`|user-agent=…`). */
    fun stripOptions(path: String): String = path.substringBefore('|')

    fun scheme(path: String): String? = Regex("^([a-zA-Z][a-zA-Z0-9+.-]*)://").find(path)?.groupValues?.get(1)?.lowercase(Locale.ROOT)

    fun isLocal(path: String): Boolean = scheme(path) == null && (path.startsWith("/") || Regex("^[A-Za-z]:[\\\\/]").containsMatchIn(path))

    /** Parses `scheme://…`; null for local paths and malformed URLs. */
    fun parse(raw: String): KodiUrl? {
        val text = stripOptions(raw)
        val scheme = scheme(text) ?: return null
        var rest = text.substringAfter("://")
        val slash = rest.indexOf('/').let { if (it < 0) rest.length else it }
        var authority = rest.substring(0, slash)
        rest = rest.substring(slash).trimStart('/')
        var user: String? = null; var password: String? = null; var domain: String? = null
        val at = authority.lastIndexOf('@')
        if (at >= 0) {
            var credentials = authority.substring(0, at)
            authority = authority.substring(at + 1)
            if (scheme == "smb" && ';' in credentials) {
                domain = decode(credentials.substringBefore(';'))
                credentials = credentials.substringAfter(';')
            }
            user = decode(credentials.substringBefore(':')).takeIf(String::isNotEmpty)
            password = if (':' in credentials) decode(credentials.substringAfter(':')) else null
        }
        var port: Int? = null
        if (!authority.startsWith('[') && authority.count { it == ':' } == 1) {
            port = authority.substringAfter(':').toIntOrNull()
            authority = authority.substringBefore(':')
        }
        // Remaining query parts of http-like schemes are not part of a file path.
        if (scheme in setOf("http", "https", "dav", "davs")) rest = rest.substringBefore('?')
        return KodiUrl(scheme, authority, port, rest.trimEnd('/'), user, password, domain)
    }

    /** RFC 1738-style decoding Kodi uses for credentials and multipath members; never for smb/nfs paths. */
    fun decode(text: String): String {
        if ('%' !in text) return text
        val bytes = java.io.ByteArrayOutputStream()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '%' && i + 2 < text.length + 0 && i + 2 <= text.lastIndex) {
                val value = text.substring(i + 1, i + 3).toIntOrNull(16)
                if (value != null) { bytes.write(value); i += 3; continue }
            }
            bytes.write(c.toString().toByteArray(Charsets.UTF_8))
            i++
        }
        return String(bytes.toByteArray(), Charsets.UTF_8)
    }

    /** `stack://p1 , p2 , …`: members split on " , ", doubled commas undone (`StackDirectory.cpp`). */
    fun stackParts(path: String): List<String> {
        if (!path.startsWith("stack://", ignoreCase = true)) return listOf(path)
        val body = path.substring("stack://".length)
        val parts = mutableListOf<String>()
        val current = StringBuilder()
        var i = 0
        while (i < body.length) {
            if (body.startsWith(" , ", i)) { parts += current.toString(); current.clear(); i += 3; continue }
            if (body.startsWith(",,", i)) { current.append(','); i += 2; continue }
            current.append(body[i]); i++
        }
        if (current.isNotEmpty()) parts += current.toString()
        return parts.map(String::trim).filter(String::isNotEmpty)
    }

    /** `multipath://enc(p1)/enc(p2)/`: every member decoded (`MultiPathDirectory.cpp:112-129`). */
    fun multipathMembers(path: String): List<String> {
        if (!path.startsWith("multipath://", ignoreCase = true)) return listOf(path)
        return path.substring("multipath://".length).trimEnd('/').split('/').filter(String::isNotEmpty).map(::decode)
    }

    /**
     * Kodi's `URIUtils::SubstitutePath`: the first rule whose `from` is a case-sensitive prefix
     * (a trailing slash ignored) wins. Database paths are stored before substitution.
     */
    fun substitute(path: String, rules: List<Pair<String, String>>): String {
        for ((from, to) in rules) {
            val base = from.trimEnd('/', '\\')
            if (base.isEmpty()) continue
            if (path == base || path.startsWith("$base/") || path.startsWith("$base\\")) {
                val rest = path.substring(base.length).trimStart('/', '\\')
                return if (rest.isEmpty()) to else to.trimEnd('/', '\\') + "/" + rest
            }
        }
        return path
    }

    /** Full path of a `files` row (`CVideoDatabase::ConstructPath`). */
    fun construct(strPath: String, strFilename: String): String = when {
        strFilename.startsWith("stack://", ignoreCase = true) -> strFilename
        scheme(strFilename) != null -> strFilename // archives in 19–21, plugin items
        scheme(strPath) == "plugin" -> strFilename
        else -> strPath.trimEnd('/', '\\').let { if (it.isEmpty()) strFilename else "$it/$strFilename" }
    }

    /**
     * Android storage path → SAF volume and path: `/storage/emulated/0/x` → ("primary", "x"),
     * `/storage/XXXX-XXXX/x` → ("XXXX-XXXX", "x"). Null for anything else.
     */
    fun androidVolume(path: String): Pair<String, String>? {
        val normalized = path.replace('\\', '/').let {
            when {
                it.startsWith("/sdcard/") || it == "/sdcard" -> "/storage/emulated/0" + it.removePrefix("/sdcard")
                it.startsWith("/mnt/sdcard") -> "/storage/emulated/0" + it.removePrefix("/mnt/sdcard")
                it.startsWith("/storage/self/primary") -> "/storage/emulated/0" + it.removePrefix("/storage/self/primary")
                else -> it
            }
        }
        if (normalized.startsWith("/storage/emulated/0")) return "primary" to normalized.removePrefix("/storage/emulated/0").trim('/')
        val match = Regex("^/storage/([^/]+)(/.*)?$").find(normalized) ?: return null
        val volume = match.groupValues[1]
        if (volume == "emulated" || volume == "self") return null
        return volume to match.groupValues[2].trim('/')
    }

    /** True for a "special://" path; [specialRelative] gives what follows `special://home/`. */
    fun specialRelative(path: String): String? {
        val lower = path.lowercase(Locale.ROOT)
        return when {
            lower.startsWith("special://home/") -> path.substring("special://home/".length)
            lower.startsWith("special://masterprofile/") -> "userdata/" + path.substring("special://masterprofile/".length)
            lower.startsWith("special://userdata/") -> "userdata/" + path.substring("special://userdata/".length)
            lower.startsWith("special://profile/") -> "userdata/" + path.substring("special://profile/".length)
            lower.startsWith("special://database/") -> "userdata/Database/" + path.substring("special://database/".length)
            lower.startsWith("special://thumbnails/") -> "userdata/Thumbnails/" + path.substring("special://thumbnails/".length)
            lower.startsWith("special://savegames/") -> "userdata/Savestates/" + path.substring("special://savegames/".length)
            else -> null
        }
    }
}

/**
 * CRC-32/MPEG-2 (poly 0x04C11DB7, MSB first, init 0xFFFFFFFF, no reflection, no final XOR), which
 * Kodi's `Crc32` computes: texture cache names and Kodi 22 game folders.
 */
object KodiCrc {
    private val table = IntArray(256) { index ->
        var crc = index shl 24
        repeat(8) { crc = if (crc and 0x80000000.toInt() != 0) (crc shl 1) xor 0x04C11DB7 else crc shl 1 }
        crc
    }

    fun compute(bytes: ByteArray): Int {
        var crc = -1
        for (b in bytes) crc = (crc shl 8) xor table[((crc ushr 24) xor (b.toInt() and 0xFF)) and 0xFF]
        return crc
    }

    /** Kodi's `Crc32::ComputeFromLowerCase`. */
    fun lowerCase(text: String): Int = compute(text.lowercase(Locale.ROOT).toByteArray(Charsets.UTF_8))

    fun hex(crc: Int): String = "%08x".format(Locale.ROOT, crc)

    /**
     * Texture cache key of an `art.url`: an `image://` URL with no type and no options unwraps to
     * its decoded inner path; anything else is its own key (`ImageFileURL.cpp` ToCacheKey).
     */
    fun cacheKey(url: String): String {
        if (!url.startsWith("image://")) return url
        val inner = url.removePrefix("image://")
        val hostPart = inner.substringBefore('/')
        // A type ("video@", "music@", "video_poster@") or options ("?…") keep the full URL.
        if ('@' in hostPart || '?' in inner) return url
        return KodiPaths.decode(hostPart)
    }

    /** Cache file name without extension: `<first hex>/<8 hex>`. */
    fun cacheName(url: String): String {
        val hex = hex(lowerCase(cacheKey(url)))
        return hex.substring(0, 1) + "/" + hex
    }
}
