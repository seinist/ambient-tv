package com.ambient.tv.games

import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import java.net.URI

@Serializable
internal data class GameContentManifest(val schema: Int, val packages: List<GameContentPackage>, val revision: Long = 1)

@Serializable
internal data class GameContentPackage(
    val id: String, val title: String, val system: String, val cores: List<String>,
    val kind: String, val url: String, val sha256: String, val bytes: Long,
    val license: String, val licenseUrl: String, val archive: String,
    val files: List<GameContentMember>, val launch: String? = null, val dependencies: List<String> = emptyList(),
)

@Serializable
internal data class GameContentMember(val member: String, val path: String, val bytes: Long, val sha256: String)

internal object GameContentPolicy {
    val json = Json { ignoreUnknownKeys = false }
    const val MAX_MANIFEST = 8 * 1024 * 1024L
    const val MAX_ARCHIVE = 512 * 1024 * 1024L
    const val MAX_EXPANDED = 2L * 1024 * 1024 * 1024
    private val digest = Regex("[a-f0-9]{64}")
    private val identifier = Regex("[a-z0-9][a-z0-9-]{0,79}")
    fun source(url: String): Boolean = runCatching {
        val uri = URI(url)
        uri.scheme == "https" && uri.host == "buildbot.libretro.com" && uri.port == -1 && uri.userInfo == null &&
            uri.query == null && uri.fragment == null && uri.path.split('/').none { it == "." || it == ".." || '\\' in it } &&
            (uri.path.startsWith("/assets/cores/") || uri.path.startsWith("/assets/system/")) && !uri.path.endsWith('/')
    }.getOrDefault(false)

    fun decode(bytes: ByteArray): GameContentManifest {
        require(bytes.size.toLong() in 1..MAX_MANIFEST)
        return json.decodeFromString<GameContentManifest>(bytes.decodeToString()).also(::validate)
    }

    fun validate(manifest: GameContentManifest) {
        require(manifest.schema == 1 && manifest.revision > 0 && manifest.packages.size <= 4096)
        val byId = manifest.packages.associateBy { it.id }
        require(byId.size == manifest.packages.size)
        manifest.packages.forEach { p ->
            require(identifier.matches(p.id) && p.title.isNotBlank() && p.title.length <= 160 && p.title.none(Char::isISOControl))
            val system = requireNotNull(GameSystems.byId(p.system))
            require(p.cores.isNotEmpty() && p.cores.distinct().size == p.cores.size && p.cores.all { id -> system.cores.any { it.id == id } })
            require(p.kind in setOf("playable", "support") && source(p.url) && digest.matches(p.sha256) && p.bytes in 1..MAX_ARCHIVE)
            require(p.license.isNotBlank() && p.license.length <= 300 && URI(p.licenseUrl).let { it.scheme == "https" && !it.host.isNullOrBlank() && it.userInfo == null })
            require(p.archive in setOf("zip", "raw") && p.files.isNotEmpty() && p.files.size <= 4096)
            require(p.files.sumOf { it.bytes.coerceIn(0, MAX_EXPANDED + 1) } <= MAX_EXPANDED)
            val sourcePaths = GameArchivePathIndex(); val targets = GameArchivePathIndex()
            p.files.forEach { f ->
                require(sourcePaths.add(f.member) == f.member && targets.add(f.path) == f.path)
                require(f.bytes in 0..MAX_EXPANDED && digest.matches(f.sha256) && f.path.split('/').none { it.startsWith('.') })
                val extension = GameSystems.extension(f.path)
                require(extension !in setOf("so", "dll", "apk", "dex", "sh", "bat", "cmd", "com") &&
                    (extension != "exe" || (p.system == "cavestory" && f.path.substringAfterLast('/').equals("Doukutsu.exe", true))))
            }
            if (p.archive == "raw") require(p.files.size == 1 && p.files.single().bytes == p.bytes && p.files.single().sha256 == p.sha256)
            if (p.kind == "playable") {
                val launch = requireNotNull(p.launch)
                require(p.files.any { it.path == launch } && GameSystems.acceptsFile(system, launch.substringAfterLast('/')))
            } else require(p.launch == null)
            require(p.dependencies.distinct().size == p.dependencies.size && p.dependencies.all { it in byId && it != p.id })
        }
        // Bound recursion and reject cycles before presenting any trusted offer.
        manifest.packages.forEach { ordered(manifest, it.id) }
    }

    fun ordered(manifest: GameContentManifest, id: String): List<GameContentPackage> {
        val byId = manifest.packages.associateBy { it.id }
        val visiting = hashSetOf<String>(); val complete = hashSetOf<String>(); val order = mutableListOf<GameContentPackage>()
        fun visit(key: String) {
            if (key in complete) return
            require(visiting.size < 32 && visiting.add(key)) { "Invalid content dependencies" }
            val p = requireNotNull(byId[key]); p.dependencies.forEach(::visit)
            visiting.remove(key); complete += key; order += p
        }
        visit(id)
        return order
    }
}
