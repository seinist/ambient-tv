package com.ambient.tv.games.metadata

import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private val providerGameIdPattern = Regex("[0-9]{1,12}")
private const val MAX_PROVIDER_RECORDS = 512
private const val MAX_MEDIA_RECORDS = 512

/** Preserve provider record order; malformed slots also count against the scan budget. */
private fun JsonObject.recordSlots(key: String): Sequence<JsonElement> = when (val value = this[key]) {
    is JsonArray -> value.asSequence()
    is JsonObject -> if (value["id"] != null) sequenceOf(value) else value.values.asSequence()
    else -> emptySequence()
}
private fun JsonObject.mediaRecords(key: String): List<JsonObject> =
    recordSlots(key).take(MAX_MEDIA_RECORDS).filterIsInstance<JsonObject>().toList()
private fun providerResultLimit(kind: GameArtworkKind?) =
    if (kind == null) GameMetadataProviders.MAX_MATCHES else GameMetadataProviders.MAX_ARTWORK_CHOICES

/** ScreenScraper returns regional text records and media URLs; never retain its credential query. */
internal fun parseScreenScraper(
    payload: JsonObject,
    query: GameMetadataQuery,
    platforms: Set<Int>,
    exact: Boolean,
    artworkKind: GameArtworkKind? = null,
): List<GameMetadataCandidate> {
    val response = payload.obj("response").takeIf { it.isNotEmpty() } ?: payload
    val records = response.recordSlots("jeux") + response.recordSlots("jeu")
    if (response["jeux"] !is JsonArray && response["jeu"] !is JsonObject && !records.take(MAX_PROVIDER_RECORDS).any { it is JsonObject }) {
        throw GameMetadataProviderException(GameMetadataFailure.INVALID_RESPONSE)
    }
    val seen = HashSet<String>()
    val seenArtwork = HashSet<String>()
    fun excluded(kind: GameArtworkKind): Set<String> = if (artworkKind == kind) seenArtwork else emptySet()
    val pinned = query.providerGameId?.takeIf { it.matches(providerGameIdPattern) }
    return boundedGameMetadataResults(records, MAX_PROVIDER_RECORDS, providerResultLimit(artworkKind)) gameLoop@{ slot ->
        val game = slot as? JsonObject ?: return@gameLoop emptyList()
        val id = game.text("id").takeIf { it.matches(providerGameIdPattern) } ?: return@gameLoop emptyList()
        if (pinned != null && id != pinned) return@gameLoop emptyList()
        val platform = game.obj("systeme").text("id").toIntOrNull()
        if (platform == null || platform !in platforms) return@gameLoop emptyList()
        if (game.text("notgame") in setOf("true", "1")) return@gameLoop emptyList()
        val title = regionalText(game["noms"], query.region, listOf("wor", "us", "ss"), "region")
            .ifBlank { game.text("nom") }.takeIf(String::isNotBlank) ?: return@gameLoop emptyList()
        // Invalid duplicates must not hide a later valid record of the same identity.
        if (id in seen) return@gameLoop emptyList()
        val summary = regionalText(game["synopsis"], query.language, listOf("en"), "langue")
        val release = regionalText(game["dates"], query.region, listOf("wor", "us", "jp"), "region")
        val genres = when (val raw = game["genres"]) {
            is JsonArray -> raw.take(100).mapNotNull { genre ->
                val data = genre as? JsonObject ?: return@mapNotNull null
                regionalText(data["noms"], query.language, listOf("en"), "langue")
                    .ifBlank { data.text("text") }.takeIf(String::isNotBlank)
            }
            is JsonObject -> (raw["genres_" + query.language] ?: raw["genres_en"]).let { entries ->
                (entries as? JsonArray).orEmpty().mapNotNull { it.scalarText().takeIf(String::isNotBlank) }
            }
            else -> emptyList()
        }
        val media = game.mediaRecords("medias")
        fun imageChoices(vararg kinds: String, excluding: Set<String>): List<String> = buildList {
            for (kind in kinds) {
                val candidates = media.filter { it.text("type") == kind }
                for (entry in orderedGameArtworkEntries(candidates, query.region) { it.text("region") }) {
                    if (size >= GameMetadataProviders.MAX_ARTWORK_CHOICES) return@buildList
                    sanitizedGameArtworkUrl(GameMetadataProviderIds.SCREENSCRAPER, entry.text("url"))?.let { if (it !in excluding && it !in this) add(it) }
                }
            }
        }.distinct().take(GameMetadataProviders.MAX_ARTWORK_CHOICES)
        val coverChoices = imageChoices("box-2D", "box-3D", excluding = excluded(GameArtworkKind.COVER))
        val backdropChoices = imageChoices("fanart", "ss", excluding = excluded(GameArtworkKind.BACKDROP))
        val titleChoices = imageChoices("sstitle", excluding = excluded(GameArtworkKind.TITLE))
        val metadata = GameMetadata(
            title = title, summary = summary, year = release.take(4).toIntOrNull(), genres = genres,
            developer = game.text("developpeur"), publisher = game.text("editeur"), players = game.text("joueurs"),
            region = query.region, language = query.language, provider = GameMetadataProviderIds.SCREENSCRAPER,
            providerGameId = id, canonicalTitle = title,
            coverUrl = coverChoices.firstOrNull(), backdropUrl = backdropChoices.firstOrNull(), titleScreenUrl = titleChoices.firstOrNull(),
            sourceUrl = "https://www.screenscraper.fr/gameinfos.php?gameid=" + id,
        ).bounded()
        val candidates = if (artworkKind == null) listOf(GameMetadataCandidate(metadata, exactMatch = exact))
        else artworkCandidates(metadata, artworkKind, when (artworkKind) {
            GameArtworkKind.COVER -> coverChoices
            GameArtworkKind.BACKDROP -> backdropChoices
            GameArtworkKind.TITLE -> titleChoices
        }.filter(seenArtwork::add), exact)
        if (candidates.isNotEmpty()) seen.add(id)
        candidates
    }
}

private fun regionalText(raw: JsonElement?, preferred: String, fallback: List<String>, key: String): String {
    val order = (listOf(preferred) + fallback).distinct()
    if (raw is JsonArray) {
        val records = raw.mapNotNull { it as? JsonObject }
        for (region in order) {
            records.firstNotNullOfOrNull { record ->
                if (record.text(key) == region) record.scalarText().takeIf(String::isNotBlank) else null
            }?.let { return it }
        }
        return records.firstNotNullOfOrNull { it.scalarText().takeIf(String::isNotBlank) }.orEmpty()
    }
    if (raw is JsonObject) {
        for (region in order) {
            raw.entries.firstNotNullOfOrNull { (name, value) ->
                if (name == region || name.endsWith("_" + region)) value.scalarText().takeIf(String::isNotBlank) else null
            }?.let { return it }
        }
        return raw.values.firstNotNullOfOrNull { it.scalarText().takeIf(String::isNotBlank) }.orEmpty()
    }
    return raw.scalarText()
}

/**
 * The HTTP image request and parser must select exactly the same valid, distinct game IDs.
 * Cap the batch at MAX_MATCHES even for artwork: one response can contain several images per ID.
 */
internal fun selectTheGamesDbRecords(payload: JsonObject, platforms: Set<String>, providerGameId: String?): List<JsonObject> {
    val data = payload.obj("data")
    if (data["games"] !is JsonArray && data["games"] !is JsonObject)
        throw GameMetadataProviderException(GameMetadataFailure.INVALID_RESPONSE)
    val pinned = providerGameId?.takeIf { it.matches(providerGameIdPattern) }
    val seen = HashSet<String>()
    return boundedGameMetadataResults(data.recordSlots("games"), MAX_PROVIDER_RECORDS, GameMetadataProviders.MAX_MATCHES) record@{ slot ->
        val game = slot as? JsonObject ?: return@record emptyList()
        val id = game.text("id").takeIf { it.matches(providerGameIdPattern) } ?: return@record emptyList()
        if (pinned != null && id != pinned || game.text("platform") !in platforms ||
            game.text("game_title").isBlank() || !seen.add(id)) return@record emptyList()
        listOf(game)
    }
}

/** Resolves provider IDs and image paths; pagination links (which contain API keys) are ignored. */
internal fun parseTheGamesDb(
    payload: JsonObject,
    images: JsonObject?,
    query: GameMetadataQuery,
    platforms: Set<String>,
    genres: Map<String, String>,
    developers: Map<String, String>,
    publishers: Map<String, String>,
    exact: Boolean,
    artworkKind: GameArtworkKind? = null,
): List<GameMetadataCandidate> {
    val games = selectTheGamesDbRecords(payload, platforms, query.providerGameId)
    val included = payload.obj("include").obj("boxart")
    val imageData = images?.obj("data")
    fun imageBase(container: JsonObject): String? = container.obj("base_url").let { base ->
        listOf("large", "medium", "original").firstNotNullOfOrNull { base.text(it).takeIf(String::isNotBlank) }
    }
    val remoteBase = imageData?.let(::imageBase)?.toHttpUrlOrNull()
    val includedBase = imageBase(included)?.toHttpUrlOrNull()
    val seenArtwork = HashSet<String>()
    fun excluded(kind: GameArtworkKind): Set<String> = if (artworkKind == kind) seenArtwork else emptySet()
    return boundedGameMetadataResults(games.asSequence(), games.size, providerResultLimit(artworkKind)) { game ->
        val id = game.text("id")
        val title = game.text("game_title")
        fun names(key: String, lookup: Map<String, String>): List<String> =
            (game[key] as? JsonArray).orEmpty().mapNotNull { value ->
                val text = value.scalarText()
                lookup[text] ?: text.takeIf { it.isNotBlank() && it.toLongOrNull() == null }
            }.distinct()
        val allImages = imageData?.obj("images")?.mediaRecords(id).orEmpty()
        val includedImages = included.obj("data").mediaRecords(id)
        val sources = listOf(allImages to remoteBase, includedImages to includedBase)
        fun imageChoices(kinds: List<String>, front: Boolean = false, excluding: Set<String>): List<String> = buildList {
            for (kind in kinds) {
                for ((entries, base) in sources) {
                    if (base == null) continue
                    for (entry in entries) {
                        if (entry.text("type") != kind || (front && entry.text("side").ifBlank { "front" } != "front")) continue
                        if (size >= GameMetadataProviders.MAX_ARTWORK_CHOICES) return@buildList
                        val file = entry.text("filename")
                        if (file.isBlank() || file.startsWith('/') || file.split('/').any { it == ".." }) continue
                        val url = base.resolve(file)?.toString()
                        sanitizedGameArtworkUrl(GameMetadataProviderIds.THEGAMESDB, url)?.let { if (it !in excluding && it !in this) add(it) }
                    }
                }
            }
        }.distinct().take(GameMetadataProviders.MAX_ARTWORK_CHOICES)
        val coverChoices = imageChoices(listOf("boxart"), front = true, excluding = excluded(GameArtworkKind.COVER))
        val backdropChoices = imageChoices(listOf("fanart", "screenshot"), excluding = excluded(GameArtworkKind.BACKDROP))
        val titleChoices = imageChoices(listOf("titlescreen"), excluding = excluded(GameArtworkKind.TITLE))
        val metadata = GameMetadata(
            title = title, canonicalTitle = title, summary = game.text("overview"),
            year = game.text("release_date").take(4).toIntOrNull(), genres = names("genres", genres),
            developer = names("developers", developers).joinToString(", "),
            publisher = names("publishers", publishers).joinToString(", "), players = game.text("players"),
            region = query.region, language = "en", provider = GameMetadataProviderIds.THEGAMESDB,
            providerGameId = id, coverUrl = coverChoices.firstOrNull(),
            backdropUrl = backdropChoices.firstOrNull(), titleScreenUrl = titleChoices.firstOrNull(),
            sourceUrl = "https://thegamesdb.net/game.php?id=" + id,
        ).bounded()
        val candidates = if (artworkKind == null) listOf(GameMetadataCandidate(metadata, exactMatch = exact))
        else artworkCandidates(metadata, artworkKind, when (artworkKind) {
            GameArtworkKind.COVER -> coverChoices
            GameArtworkKind.BACKDROP -> backdropChoices
            GameArtworkKind.TITLE -> titleChoices
        }.filter(seenArtwork::add), exact)
        candidates
    }
}

private fun artworkCandidates(metadata: GameMetadata, kind: GameArtworkKind, references: List<String>, exact: Boolean) =
    references.map { reference -> GameMetadataCandidate(when (kind) {
        GameArtworkKind.COVER -> metadata.copy(coverUrl = reference)
        GameArtworkKind.BACKDROP -> metadata.copy(backdropUrl = reference)
        GameArtworkKind.TITLE -> metadata.copy(titleScreenUrl = reference)
    }, exactMatch = exact) }
