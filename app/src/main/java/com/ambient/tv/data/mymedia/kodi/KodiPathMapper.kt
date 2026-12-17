package com.ambient.tv.data.mymedia.kodi

import com.ambient.tv.data.files.FileKinds
import com.ambient.tv.data.files.FileSource
import com.ambient.tv.data.mymedia.scan.MyMediaScanner
import java.net.InetAddress
import java.util.Locale

/**
 * Kodi path roots → Ambient's Files sources (plan section 11.2 step 3, reference Teil B §5):
 * SMB by host and share, NFS by export prefix, WebDAV and SFTP by host and base path, Android
 * storage by the SAF volume id (`/storage/<fsUuid>` ↔ tree root `<fsUuid>:`). Path substitution
 * is applied first, as Kodi does. A host name and an address count as the same server when they
 * resolve to the same address.
 */
class KodiPathMapper(
    private val sources: List<FileSource>,
    private val substitutions: List<Pair<String, String>>,
    /** Addresses of a host name; injectable for tests. */
    private val resolve: (String) -> Set<String> = ::addresses,
) {
    /** A Kodi path's place in a Files source: [path] in the source's own form (SAF document id or relative path). */
    data class Target(val sourceId: String, val path: String)

    /** Why a root cannot be imported. */
    enum class Unsupported { PLUGIN, UPNP, ARCHIVE, DISC, WEB, SPECIAL, UNKNOWN }

    /** A Files source that would serve [url], for "Create" in the wizard (passwords only after consent). */
    data class SourceSuggestion(val kind: String, val host: String, val port: Int, val share: String, val rootPath: String,
                                val username: String, val domain: String, val secure: Boolean, val name: String)

    private val resolved = HashMap<String, Set<String>>()

    fun unsupported(raw: String): Unsupported? {
        val path = KodiPaths.substitute(KodiPaths.stripOptions(raw), substitutions)
        val scheme = KodiPaths.scheme(KodiPaths.stripOptions(path)) ?: return if (KodiPaths.isLocal(path) && KodiPaths.androidVolume(path) != null) null
            else if (KodiPaths.isLocal(path)) Unsupported.UNKNOWN else Unsupported.UNKNOWN
        return when (scheme) {
            "smb", "nfs", "dav", "davs", "sftp" -> null
            "plugin" -> Unsupported.PLUGIN
            "upnp" -> Unsupported.UPNP
            "rar", "zip", "archive", "apk", "xbt" -> Unsupported.ARCHIVE
            "bluray", "udf", "iso9660" -> Unsupported.DISC
            "http", "https", "ftp", "ftps" -> Unsupported.WEB
            "special" -> Unsupported.SPECIAL
            else -> Unsupported.UNKNOWN
        }
    }

    /** The source and path of [kodiPath]; null when no source serves it. */
    fun map(kodiPath: String): Target? {
        val path = KodiPaths.substitute(KodiPaths.stripOptions(kodiPath), substitutions).replace('\\', '/')
        val url = KodiPaths.parse(path)
        if (url == null) {
            val (volume, rest) = KodiPaths.androidVolume(path) ?: return null
            return sources.filter { it.kind == FileKinds.LOCAL }.firstNotNullOfOrNull { source ->
                val root = treeRoot(source) ?: return@firstNotNullOfOrNull null
                val rootVolume = root.substringBefore(':')
                val rootPath = root.substringAfter(':', "").trim('/')
                if (!rootVolume.equals(volume, ignoreCase = true)) return@firstNotNullOfOrNull null
                val restTrimmed = rest.trim('/')
                if (rootPath.isNotEmpty() && restTrimmed != rootPath && !restTrimmed.startsWith("$rootPath/")) return@firstNotNullOfOrNull null
                Target(source.id, "$rootVolume:$restTrimmed")
            }
        }
        if (url.path.isNotEmpty() && !KodiPaths.safeRelative(url.path)) return null
        val endpoints = sources.filter { it.port == (url.port ?: url.defaultPort) }
        return when (url.scheme) {
            "smb" -> endpoints.filter { it.kind == FileKinds.SMB && sameHost(it.host, url.host) && it.share.equals(url.share, ignoreCase = true) }
                .firstNotNullOfOrNull { source -> below(source.rootPath, url.afterShare)?.let { Target(source.id, it) } }
            "nfs" -> endpoints.filter { it.kind == FileKinds.NFS && sameHost(it.host, url.host) }.sortedByDescending { it.share.length }
                .firstNotNullOfOrNull { source -> below(source.share.trim('/'), url.path)?.let { Target(source.id, it) } }
            "dav", "davs" -> endpoints.filter { it.kind == FileKinds.WEBDAV && sameHost(it.host, url.host) && it.secure == (url.scheme == "davs") }
                .sortedByDescending { it.share.length }
                .firstNotNullOfOrNull { source -> below(source.share.trim('/'), url.path)?.let { Target(source.id, it) } }
            "sftp" -> endpoints.filter { it.kind == FileKinds.SFTP && sameHost(it.host, url.host) }.sortedByDescending { it.share.length }
                .firstNotNullOfOrNull { source -> below(source.share.trim('/'), url.path)?.let { Target(source.id, it) } }
            else -> null
        }
    }

    /** A file below a mapped root: the root's target plus the rest of the path. */
    fun mapBelow(rootKodiPath: String, rootTarget: Target, fileKodiPath: String): Target? {
        val root = normalize(rootKodiPath)
        val file = normalize(fileKodiPath)
        if (!file.startsWith(root)) return null
        val rest = file.substring(root.length).trim('/')
        if (rest.isNotEmpty() && !KodiPaths.safeRelative(rest)) return null
        return Target(rootTarget.sourceId, MyMediaScanner.join(rootTarget.path, rest))
    }

    /** Settings for a new source that serves [kodiPath]; credentials come from passwords.xml only after consent. */
    fun suggest(kodiPath: String, name: String, credentials: KodiConfigReader.Credentials?): SourceSuggestion? {
        val url = KodiPaths.parse(KodiPaths.substitute(KodiPaths.stripOptions(kodiPath), substitutions)) ?: return null
        val user = credentials?.user ?: url.user.orEmpty()
        val domain = credentials?.domain ?: url.domain.orEmpty()
        return when (url.scheme) {
            "smb" -> SourceSuggestion(FileKinds.SMB, url.host, url.port ?: 445, url.share, "", user, domain, false, name)
            "nfs" -> SourceSuggestion(FileKinds.NFS, url.host, url.port ?: 2049, "/" + url.path.trim('/'), "", "", "", false, name)
            "dav", "davs" -> SourceSuggestion(FileKinds.WEBDAV, url.host, url.port ?: FileKinds.defaultPort(FileKinds.WEBDAV, url.scheme == "davs"),
                "/" + url.path.trim('/'), "", user, "", url.scheme == "davs", name)
            "sftp" -> SourceSuggestion(FileKinds.SFTP, url.host, url.port ?: 22, "/" + url.path.trim('/'), "", user, "", false, name)
            else -> null
        }
    }

    private fun below(base: String, path: String): String? {
        val b = base.trim('/'); val p = path.trim('/')
        return when {
            b.isEmpty() -> p
            p.equals(b, ignoreCase = true) -> ""
            p.lowercase(Locale.ROOT).startsWith(b.lowercase(Locale.ROOT) + "/") -> p.substring(b.length + 1)
            else -> null
        }
    }

    private fun normalize(path: String): String =
        KodiPaths.substitute(KodiPaths.stripOptions(path), substitutions).replace('\\', '/').let { p ->
            // Credentials are not part of the path identity.
            KodiPaths.parse(p)?.let { it.serverKey + it.path } ?: p
        }.trimEnd('/') + "/"

    private fun sameHost(a: String, b: String): Boolean {
        if (a.equals(b, ignoreCase = true)) return true
        val left = resolved.getOrPut(a.lowercase(Locale.ROOT)) { runCatching { resolve(a) }.getOrDefault(emptySet()) }
        val right = resolved.getOrPut(b.lowercase(Locale.ROOT)) { runCatching { resolve(b) }.getOrDefault(emptySet()) }
        return left.isNotEmpty() && left.intersect(right).isNotEmpty()
    }

    companion object {
        /** SAF tree root document id of a USB/local source ("1234-ABCD:" or "primary:Movies"). */
        fun treeRoot(source: FileSource): String? = runCatching {
            val raw = java.net.URI(source.treeUri).rawPath.substringAfter("/tree/").substringBefore('/')
            java.net.URLDecoder.decode(raw, "UTF-8")
        }.getOrNull()

        private fun addresses(host: String): Set<String> = InetAddress.getAllByName(host).map { it.hostAddress.orEmpty() }.filter(String::isNotEmpty).toSet()
    }
}
