package com.ambient.tv.games.metadata

import com.ambient.tv.games.library.LibraryGame
import com.ambient.tv.games.library.gameDatSearchKey
import com.ambient.tv.games.library.gameDisplayTitle
import com.ambient.tv.games.library.gameTitlePresentation
import java.security.MessageDigest
import java.util.Locale

// Immutable compiled patterns shared across all library scan and metadata workers.
private val OPAQUE_GAME_NAME = Regex("""(?i)(?:[A-Z]{2,6}[-_ ]?\d{3,}(?:[. _-]\d+)?|[0-9a-f]{8,}|(?:rom|game|dump|unknown|untitled|disc|disk|track|opaque|file)(?:[ _-]*\d*)?)""")
private val LOCALE_TAGS = Regex("""\([^()\[\]]*\)|\[[^()\[\]]*\]""")
private const val DIGEST_HEX = "0123456789abcdef"

/** A user rename is presentation, never a request to identify a different ROM. */
internal fun gameMetadataQuery(
    game: LibraryGame,
    existing: GameMetadata?,
    language: String,
    region: String,
    crc32: String?,
    searchText: String? = null,
    provider: String? = null,
    preferInternal: Boolean = false,
): GameMetadataQuery {
    val explicit = searchText?.trim()?.takeIf(String::isNotEmpty)
    val filename = gameCatalogFilename(game.systemId, game.filename, game.path)
    fun oldEngineGuess(value: String): Boolean = isObsoleteEngineTitle(game, value)
    val matched = existing?.takeIf { provider == null || it.provider == provider }
        ?.takeUnless { preferInternal && !it.matchLocked && game.verifiedTitle.isNullOrBlank() &&
            (it.provider == GameMetadataProviderIds.LIBRETRO || it.providerGameId.isBlank()) }
        // Old automatic Libretro guesses can contain scene numbering in both title and image ID.
        // Never discard an explicit match or an actual remote provider ID.
        ?.takeUnless { it.provider == GameMetadataProviderIds.LIBRETRO && !it.matchLocked &&
            (stripGameReleaseNumber(game.systemId, it.canonicalTitle) != it.canonicalTitle ||
                oldEngineGuess(it.canonicalTitle) || oldEngineGuess(it.providerGameId.substringAfter('|', ""))) }
    // Newly loaded DAT names are the identity used by Libretro thumbnails. An earlier
    // guessed title or another provider's display name must not hide that correction.
    val verified = game.verifiedTitle?.takeIf(String::isNotBlank)
    val canonical = verified?.takeIf { provider == GameMetadataProviderIds.LIBRETRO && matched?.matchLocked != true }
        ?: matched?.canonicalTitle?.takeIf(String::isNotBlank)
        ?: verified
        ?: game.metadataTitle?.takeIf(String::isNotBlank)
            ?.takeUnless { preferInternal && matched == null || stripGameReleaseNumber(game.systemId, it) != it || oldEngineGuess(it) }
    val fallback = game.internalTitle?.takeIf { preferInternal && it.isNotBlank() } ?: filename
    return GameMetadataQuery(
        systemId = game.systemId,
        title = explicit ?: gameMetadataLookupTitle(game.systemId, canonical ?: fallback, canonical = true),
        filename = game.filename,
        size = game.size,
        crc32 = if (explicit == null) crc32 else null,
        language = language,
        region = region,
        canonicalTitle = if (explicit == null) canonical else null,
        providerGameId = if (explicit == null &&
            !(provider == GameMetadataProviderIds.LIBRETRO && matched?.matchLocked != true && verified != null))
            matched?.providerGameId?.takeIf(String::isNotBlank) else null,
    )
}

/** DS scene numbering is not part of a game title, even after leading release tags. */
private fun stripGameReleaseNumber(systemId: String, value: String): String {
    if (systemId != "nds") return value
    return GameMetadataTitleEdges.stripDsNumber(value)
}

/** Shared search suggestion; retain genuine subtitles in authoritative catalog names. */
internal fun gameMetadataLookupTitle(systemId: String, value: String, canonical: Boolean): String {
    val numbered = stripGameReleaseNumber(systemId, value.trim())
    val clean = GameMetadataTitleEdges.stripLeading(numbered).trim().ifBlank { numbered }
    return if (canonical) gameMetadataCatalogBase(clean) else gameMetadataSearchName(clean)
}

/** A primary engine pack has an opaque basename, even in a recognized game root. */
internal fun isEnginePrimaryPack(systemId: String, filename: String): Boolean {
    if (systemId !in setOf("quake", "quake2", "quake3", "doom3")) return false
    val basename = filename.substringAfterLast('/').substringAfterLast('\\').lowercase(Locale.ROOT)
    val extension = basename.substringAfterLast('.', "")
    val pack = if (extension in com.ambient.tv.games.GameSystems.archiveExtensions)
        basename.substringBeforeLast('.') else basename
    return when (systemId) {
        "doom3" -> pack in setOf("pak000.pk4", "demo00.pk4")
        "quake3" -> pack == "pak0.pk3"
        else -> pack == "pak0.pak"
    }
}

/**
 * Engine games whose launch file has a fixed name: Wolfenstein 3D's map file (the extension names
 * the game) and Cave Story's executable. A checksum match in the DAT still gives the edition.
 */
private fun engineFileTitle(systemId: String, filename: String): String? {
    val basename = filename.substringAfterLast('/').substringAfterLast('\\').lowercase(Locale.ROOT)
    return when (systemId) {
        "wolf3d" -> if (!basename.startsWith("gamemaps.")) null else when (basename.substringAfterLast('.')) {
            "wl6" -> "Wolfenstein 3D"
            "wl1" -> "Wolfenstein 3D (Shareware)"
            "sod" -> "Spear of Destiny"
            "sdm" -> "Spear of Destiny (Demo)"
            "n3d" -> "Super 3-D Noah's Ark"
            else -> null
        }
        "cavestory" -> if (basename == "doukutsu.exe") "Cave Story" else null
        // Title levels: only Tomb Raider's own extensions name the game; Tomb Raider II and III
        // share title.tr2 (and the PlayStation games title.psx), so their game folder names them.
        "tombraider" -> when (basename) {
            "title.phd" -> "Tomb Raider"
            "title.sat" -> "Tomb Raider"
            else -> null
        }
        "flashback" -> when (basename) {
            "level1.map" -> "Flashback"
            "demo_uk.aba" -> "Flashback (Demo)"
            else -> null
        }
        "cannonball" -> if (basename == "epr-10187.88") "OutRun" else null
        "mrboom" -> if (basename == "mrboom.desktop") "Mr. Boom" else null
        else -> null
    }
}

/** Remove known DS release numbering, not genuine numeric names on other platforms. */
internal fun gameCatalogFilename(systemId: String, filename: String, sourcePath: String? = null): String {
    engineFileTitle(systemId, filename)?.let { return it }
    // Quake engines use the same pak0 filename for different games and mission packs.
    // A recognized content root is a title hint, never a checksum-verified edition.
    if (isEnginePrimaryPack(systemId, filename) && sourcePath != null) {
        val parent = sourcePath.replace('\\', '/').substringBeforeLast('/', "").substringAfterLast('/')
            .lowercase(Locale.ROOT)
        val title = when (systemId) {
            "quake" -> when (parent) {
                "id1", "quake", "quake1", "quake 1" -> "Quake"
                "hipnotic" -> "Quake Mission Pack 1: Scourge of Armagon"
                "rogue" -> "Quake Mission Pack 2: Dissolution of Eternity"
                "dopa" -> "Quake Mission Pack 3: Dimension of the Past"
                "quoth" -> "Quoth"
                else -> null
            }
            "doom3" -> when (parent) {
                "d3xp" -> "Doom 3: Resurrection of Evil"
                "base", "doom3", "doom 3" -> if (filename.lowercase(Locale.ROOT).startsWith("demo00")) "Doom 3 (Demo)" else "Doom 3"
                else -> null
            }
            "quake3" -> when (parent) {
                "baseq3", "quake3", "quake 3", "quake iii", "quake iii arena" -> "Quake III Arena"
                "missionpack" -> "Quake III: Team Arena"
                else -> null
            }
            "quake2" -> when (parent) {
                "baseq2", "quake2", "quake 2", "quake ii" -> "Quake II"
                "rogue" -> "Quake II Mission Pack: Ground Zero"
                "xatrix" -> "Quake II Mission Pack: The Reckoning"
                "zaero" -> "Zaero"
                else -> null
            }
            else -> null
        }
        if (title != null) return title
    }
    // Tomb Raider II and III (and the PlayStation games) share their title level's name: the game
    // folder above DATA/ names the game.
    if (systemId == "tombraider" && sourcePath != null) {
        val folders = sourcePath.replace('\\', '/').split('/').dropLast(1)
        if (folders.size >= 2 && folders.last().equals("data", ignoreCase = true))
            folders[folders.size - 2].trim().takeIf { it.isNotEmpty() && it.length <= 128 }?.let { return it }
    }
    val stem = filename.substringAfterLast('/').substringBeforeLast('.')
    return stripGameReleaseNumber(systemId, stem).replace('_', ' ').trim()
}

/** Only a generic old filename guess is replaceable; never infer an edition from a PAK root. */
internal fun isObsoleteEngineTitle(game: LibraryGame, value: String): Boolean {
    if (!isEnginePrimaryPack(game.systemId, game.filename)) return false
    val raw = gameCatalogFilename(game.systemId, game.filename)
    val hinted = gameCatalogFilename(game.systemId, game.filename, game.path)
    if (hinted == raw) return false
    val normalized = gameDatSearchKey(value)
    return normalized.isNotBlank() && normalized in setOf(gameDatSearchKey(raw), "pak0", "pak0pak", "pak0pk3", "pak000", "pak000pk4", "demo00", "demo00pk4")
}

/** Upgrade an unlocked automatic display title while keeping the old artwork identity
 * for the next provider refresh. A user's manual choice remains authoritative. */
internal fun correctedEngineMetadataTitle(game: LibraryGame, metadata: GameMetadata): String? =
    if (game.customTitle == null && metadata.provider == GameMetadataProviderIds.LIBRETRO &&
        !metadata.matchLocked && "title" !in metadata.lockedFields && isObsoleteEngineTitle(game, metadata.title))
        game.verifiedTitle?.takeIf(String::isNotBlank) ?: gameCatalogFilename(game.systemId, game.filename, game.path)
    else null

/** The same provisional display title is available without opening any ROM. */
internal fun gameFilenameLookupTitle(systemId: String, filename: String, sourcePath: String? = null): String {
    val name = gameCatalogFilename(systemId, filename, sourcePath)
    return gameMetadataLookupTitle(systemId, name, canonical = true).ifBlank { name }.ifBlank { filename }
}

/** Opaque serials, numeric IDs and placeholder names still merit immediate identification. */
internal fun hasDescriptiveGameFilename(systemId: String, filename: String): Boolean {
    // Do not defer the only opportunity to distinguish base/mission/demo editions
    // using a bounded local CRC just because the generic basename has three letters.
    if (isEnginePrimaryPack(systemId, filename)) return false
    val title = gameFilenameLookupTitle(systemId, filename)
    if (title.count(Char::isLetter) < 3) return false
    if (title.matches(OPAQUE_GAME_NAME)) return false
    return true
}

/** A unique complete name match is sufficient for metadata, not proof of ROM checksum identity. */
internal fun uniqueGameNameCandidate(query: GameMetadataQuery, candidates: List<GameMetadataCandidate>): GameMetadataCandidate? {
    if (query.providerGameId != null || candidates.any { it.exactMatch }) return null
    val expected = gameDatSearchKey(gameMetadataCatalogBase(query.title))
    if (expected.isBlank()) return null
    val requested = gameTitlePresentation(gameSearchLocaleTags(query.filename))
    val requestedRegion = requested.regionLabel?.let(::gameDatSearchKey)
    val requestedLanguage = requested.languageLabel?.let(::gameDatSearchKey)
    return candidates.filter { candidate ->
        val title = candidate.metadata.canonicalTitle.ifBlank { candidate.metadata.title }
        if (gameDatSearchKey(gameMetadataCatalogBase(title)) != expected) return@filter false
        if (requestedRegion == null && requestedLanguage == null) return@filter true
        val locale = gameTitlePresentation(gameSearchLocaleTags(title))
        (requestedRegion == null || locale.regionLabel == null ||
            requestedRegion == gameDatSearchKey(locale.regionLabel)) &&
            (requestedLanguage == null || locale.languageLabel == null ||
                requestedLanguage == gameDatSearchKey(locale.languageLabel))
    }.filter { it.metadata.providerGameId.isNotBlank() }.distinctBy { it.metadata.providerGameId }.singleOrNull()
}

/** Search-only fallback: strip edge release annotations without altering the ROM, DAT name
 * or pinned provider identity. Preserve parentheses inside the actual title. */
internal fun gameMetadataSearchName(value: String): String = GameMetadataTitleEdges.searchName(value)

/** Retain locale information even for tags before the name. */
private fun gameSearchLocaleTags(value: String): String {
    val tags = LOCALE_TAGS.findAll(value)
        .joinToString(" ") { it.value }
    return "ROM $tags"
}

/** Filename/catalog agreement is not a checksum match. Restrict fallback to exact normalized
 * names, preserving explicit region/language tags and never selecting a partial title. */
internal fun matchingGameCatalogTitles(hint: String, candidates: List<String>): List<String> {
    val exact = gameDatSearchKey(hint)
    if (exact.isEmpty()) return emptyList()
    val full = candidates.filter { gameDatSearchKey(it) == exact }.distinct()
    if (full.isNotEmpty()) return full
    val base = gameDatSearchKey(gameDisplayTitle(hint))
    val requested = gameTitlePresentation(gameSearchLocaleTags(hint))
    val region = requested.regionLabel?.let(::gameDatSearchKey)
    val language = requested.languageLabel?.let(::gameDatSearchKey)
    val compatible = if (region == null && language == null) candidates.distinct() else candidates.filter {
        val locale = gameTitlePresentation(gameSearchLocaleTags(it))
        (region == null || locale.regionLabel?.let(::gameDatSearchKey) == region) &&
            (language == null || locale.languageLabel?.let(::gameDatSearchKey) == language)
    }.distinct()
    val normal = compatible.filter { gameDatSearchKey(gameDisplayTitle(it)) == base }
    if (normal.isNotEmpty()) return normal
    val technicalBase = gameDatSearchKey(gameMetadataCatalogBase(hint))
    val technicalMatches = compatible.filter { gameDatSearchKey(gameMetadataCatalogBase(it)) == technicalBase }
    if (technicalMatches.isNotEmpty()) return technicalMatches
    val clean = gameDatSearchKey(gameMetadataSearchName(hint))
    if (clean.isBlank()) return emptyList()
    // Prefer a real catalog title over another annotated guess. Do not equate different
    // meaningful parenthetical subtitles merely because their stripped stems coincide.
    return compatible.filter { gameDatSearchKey(gameMetadataCatalogBase(it)) == clean }
}

/** Shared offline matching policy for scanner, DAT import and individual enrichment. */
internal fun localGameCatalogMatches(game: LibraryGame, previous: GameMetadata?,
    search: (String, String) -> List<String>): List<String> {
    game.verifiedTitle?.takeIf(String::isNotBlank)?.let { return listOf(it) }
    if (previous?.matchLocked == true) return emptyList()
    val filename = gameCatalogFilename(game.systemId, game.filename, game.path)
    val hints = listOfNotNull(filename.takeIf(String::isNotBlank),
        game.internalTitle?.takeIf(String::isNotBlank)).distinct()
    return hints.firstNotNullOfOrNull { hint ->
        val queries = listOf(hint, gameDisplayTitle(hint),
            gameMetadataCatalogBase(hint), gameMetadataSearchName(hint)).distinct()
        val titles = queries.flatMap { search(game.systemId, it) }.distinct()
        matchingGameCatalogTitles(hint, titles).takeIf { it.isNotEmpty() }
    }.orEmpty()
}

/** Multiple regional editions can establish one display name without claiming a CRC match
 * or inventing a provider image namespace. Different game titles require manual selection. */
internal fun catalogDisplayMetadata(game: LibraryGame, previous: GameMetadata?, titles: List<String>): GameMetadata? {
    if (!game.verifiedTitle.isNullOrBlank() || !game.customTitle.isNullOrBlank() ||
        previous?.matchLocked == true || previous?.lockedFields?.contains("title") == true) return null
    val canonical = titles.map(String::trim).filter(String::isNotBlank).distinct()
    val display = canonical.map(::gameDisplayTitle).distinct().singleOrNull() ?: return null
    if (previous != null && previous.title.isNotBlank()) {
        // Do not replace a real provider or curated sidecar title. Repair only an earlier
        // automatic Libretro guess that used the ROM header or raw filename as its label.
        val guessed = listOfNotNull(game.internalTitle, gameCatalogFilename(game.systemId, game.filename, game.path),
            gameCatalogFilename(game.systemId, game.filename),
            game.filename.substringAfterLast('/').substringBeforeLast('.'))
            .map(::gameDatSearchKey)
        if (previous.provider != GameMetadataProviderIds.LIBRETRO ||
            gameDatSearchKey(previous.title) !in guessed) return null
    }
    val title = canonical.singleOrNull() ?: display
    if (previous?.title == title) return null
    return previous?.copy(title = title) ?: GameMetadata(title = title,
        canonicalTitle = canonical.singleOrNull().orEmpty(), provider = GameMetadataProviderIds.LIBRETRO)
}

/** Includes file version and locale so a previous miss cannot suppress a new ROM/region. */
internal fun gameMetadataFingerprint(game: LibraryGame, query: GameMetadataQuery): String =
    gameMetadataTupleDigest("rom-query:v1", game.fileId, game.sourceId, game.path, game.size.toString(),
        game.modified.toString(), query.systemId, game.datVersion.toString(), game.verifiedTitle,
        game.internalTitle, query.size.toString(), query.title, query.filename, query.crc32, query.serial,
        query.language, query.region, query.canonicalTitle, query.providerGameId)

internal fun gameMetadataDigest(value: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
    val encoded = CharArray(digest.size * 2)
    for (i in digest.indices) {
        val byte = digest[i].toInt() and 0xff
        encoded[i * 2] = DIGEST_HEX[byte ushr 4]
        encoded[i * 2 + 1] = DIGEST_HEX[byte and 0x0f]
    }
    return String(encoded)
}

/** Invalidate previous lookup misses after changing search normalization for all providers. */
internal fun gameMetadataLookupFingerprint(provider: String, fingerprint: String): String =
    gameMetadataTupleDigest("rom-search:v9", provider, fingerprint)

/** A cached success for a query is usable only while its saved identity still answers it. */
internal fun gameMetadataMatchesQueryIdentity(metadata: GameMetadata, query: GameMetadataQuery): Boolean =
    if (!query.providerGameId.isNullOrBlank()) metadata.providerGameId == query.providerGameId &&
        (query.canonicalTitle.isNullOrBlank() || metadata.canonicalTitle == query.canonicalTitle)
    else if (!query.canonicalTitle.isNullOrBlank()) metadata.canonicalTitle == query.canonicalTitle
    else gameDatSearchKey(gameMetadataCatalogBase(metadata.canonicalTitle.ifBlank { metadata.title })) ==
        gameDatSearchKey(gameMetadataCatalogBase(query.title))

/** An image for a guessed filename must never overrule the ROM's checksum-verified name. */
internal fun automaticLibretroCandidates(
    candidates: List<GameMetadataCandidate>, verifiedTitle: String?, matchLocked: Boolean,
): List<GameMetadataCandidate> =
    if (!matchLocked && !verifiedTitle.isNullOrBlank()) candidates.filter { it.catalogMatch }
    else candidates

/** A catalog-only Libretro choice can acquire a proven image namespace on a later refresh. */
internal fun sameGameMetadataMatch(previous: GameMetadata, incoming: GameMetadata): Boolean =
    previous.provider == incoming.provider &&
        if (previous.provider == GameMetadataProviderIds.LIBRETRO && previous.providerGameId.isBlank())
            previous.canonicalTitle.isNotBlank() && previous.canonicalTitle == incoming.canonicalTitle
        else previous.providerGameId == incoming.providerGameId

/** The same field locks apply to a manual rematch and to background updates. */
internal fun preserveGameMetadataLocks(existing: GameMetadata?, incoming: GameMetadata): GameMetadata {
    if (existing == null) return incoming.bounded()
    val locks = existing.lockedFields
    fun keep(field: String) = field in locks
    val artProviders = incoming.artworkProviders.toMutableMap()
    val artSources = incoming.artworkSources.toMutableMap()
    for (kind in GameArtworkKind.entries) {
        if (!keep(gameArtworkLock(kind))) continue
        existing.artworkProviders[kind.key]?.let { artProviders[kind.key] = it }
            ?: artProviders.remove(kind.key)
        existing.artworkSources[kind.key]?.let { artSources[kind.key] = it }
            ?: artSources.remove(kind.key)
    }
    return incoming.copy(
        title = if (keep("title")) existing.title else incoming.title,
        summary = if (keep("summary")) existing.summary else incoming.summary,
        year = if (keep("year")) existing.year else incoming.year,
        genres = if (keep("genres")) existing.genres else incoming.genres,
        developer = if (keep("developer")) existing.developer else incoming.developer,
        publisher = if (keep("publisher")) existing.publisher else incoming.publisher,
        players = if (keep("players")) existing.players else incoming.players,
        region = if (keep("region")) existing.region else incoming.region,
        coverUrl = if (keep("cover")) existing.coverUrl else incoming.coverUrl,
        backdropUrl = if (keep("backdrop")) existing.backdropUrl else incoming.backdropUrl,
        titleScreenUrl = if (keep("title_screen")) existing.titleScreenUrl else incoming.titleScreenUrl,
        artworkProviders = artProviders, artworkSources = artSources,
        lockedFields = locks,
    ).bounded()
}

internal fun gameArtworkLock(kind: GameArtworkKind): String = when (kind) {
    GameArtworkKind.COVER -> "cover"
    GameArtworkKind.BACKDROP -> "backdrop"
    GameArtworkKind.TITLE -> "title_screen"
}

internal fun GameMetadata.withArtwork(
    kind: GameArtworkKind, reference: String?, providerId: String?, source: String?,
): GameMetadata {
    val changed = when (kind) {
        GameArtworkKind.COVER -> copy(coverUrl = reference)
        GameArtworkKind.BACKDROP -> copy(backdropUrl = reference)
        GameArtworkKind.TITLE -> copy(titleScreenUrl = reference)
    }
    return changed.copy(
        artworkProviders = if (providerId == null) artworkProviders - kind.key
            else artworkProviders + (kind.key to providerId),
        artworkSources = if (source == null) artworkSources - kind.key else artworkSources + (kind.key to source),
    )
}
