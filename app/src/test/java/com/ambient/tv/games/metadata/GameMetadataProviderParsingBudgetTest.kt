package com.ambient.tv.games.metadata

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test

class GameMetadataProviderParsingBudgetTest {
    private val query = GameMetadataQuery("gb", "Tetris", "Tetris.gb", language = "de", region = "eu")
    private fun screenGame(id: Int, platform: Int = 9, media: String = "") =
        """{"id":"$id","systeme":{"id":"$platform"},"nom":"Game $id","medias":[$media]}"""
    private fun gamesDbGame(id: Int, platform: Int = 4) =
        """{"id":$id,"platform":$platform,"game_title":"Game $id"}"""
    private fun screen(rows: List<String>, artwork: GameArtworkKind? = null) =
        parseScreenScraper(Json.parseToJsonElement("""{"response":{"jeux":[${rows.joinToString(",")}]}}""").jsonObject,
            query, setOf(9), false, artwork)
    private fun gamesDb(rows: List<String>) =
        parseTheGamesDb(Json.parseToJsonElement("""{"data":{"games":[${rows.joinToString(",")}]}}""").jsonObject,
            null, query, setOf("4"), emptyMap(), emptyMap(), emptyMap(), false)

    @Test fun bothProvidersFindValidRecordsAfterWrongPlatformsAndDeduplicateValidIds() {
        val screenWrong = (1..80).map { screenGame(it, 99) }
        val gamesDbWrong = (1..80).map { gamesDbGame(it, 99) }
        val expected = (1..24).map(Int::toString)
        assertEquals(expected, screen(screenWrong + (1..40).flatMap { listOf(screenGame(it), screenGame(it)) })
            .map { it.metadata.providerGameId })
        assertEquals(expected, gamesDb(gamesDbWrong + (1..40).flatMap { listOf(gamesDbGame(it), gamesDbGame(it)) })
            .map { it.metadata.providerGameId })
    }

    @Test fun bothProvidersStopAtIndependentRecordScanLimit() {
        val wrongScreen = (1..512).map { screenGame(it, 99) }
        val wrongDb = (1..512).map { gamesDbGame(it, 99) }
        assertTrue(screen(wrongScreen + screenGame(513)).isEmpty())
        assertTrue(gamesDb(wrongDb + gamesDbGame(513)).isEmpty())
        assertEquals("513", screen(wrongScreen.dropLast(1) + screenGame(513)).single().metadata.providerGameId)
        assertEquals("513", gamesDb(wrongDb.dropLast(1) + gamesDbGame(513)).single().metadata.providerGameId)
    }

    @Test fun malformedSlotsCannotBypassRecordOrMediaScanLimits() {
        val malformed = List(512) { "null" }
        assertTrue(screen(malformed + screenGame(42)).isEmpty())
        assertTrue(gamesDb(malformed + gamesDbGame(42)).isEmpty())
        assertEquals("42", screen(malformed.dropLast(1) + screenGame(42)).single().metadata.providerGameId)
        assertEquals("42", gamesDb(malformed.dropLast(1) + gamesDbGame(42)).single().metadata.providerGameId)
        val valid = """{"type":"box-2D","region":"eu","url":"https://media.screenscraper.fr/42.png"}"""
        assertTrue(screen(listOf(screenGame(42, media = (malformed + valid).joinToString(","))), GameArtworkKind.COVER).isEmpty())
        assertEquals("https://media.screenscraper.fr/42.png",
            screen(listOf(screenGame(42, media = (malformed.dropLast(1) + valid).joinToString(","))), GameArtworkKind.COVER).single().metadata.coverUrl)
    }

    @Test fun selectedImageRequestIdsAreExactlyParserIds() {
        val rows = (1..80).map { gamesDbGame(it, 99) } +
            (1..40).flatMap { listOf(gamesDbGame(it), gamesDbGame(it)) }
        val payload = Json.parseToJsonElement("""{"data":{"games":[${rows.joinToString(",")}]}}""").jsonObject
        val ids = selectTheGamesDbRecords(payload, setOf("4"), null).map { it.text("id") }
        assertEquals((1..24).map(Int::toString), ids)
        assertEquals(ids, gamesDb(rows).map { it.metadata.providerGameId })
    }

    @Test fun pinnedProviderIdNeverAcceptsAnotherGameAsExact() {
        val pinned = query.copy(providerGameId = "42")
        val screenPayload = Json.parseToJsonElement("""{"response":{"jeux":[${screenGame(1)},${screenGame(42)}]}}""").jsonObject
        val dbPayload = Json.parseToJsonElement("""{"data":{"games":[${gamesDbGame(1)},${gamesDbGame(42)}]}}""").jsonObject
        val screenResult = parseScreenScraper(screenPayload, pinned, setOf(9), true)
        val dbResult = parseTheGamesDb(dbPayload, null, pinned, setOf("4"), emptyMap(), emptyMap(), emptyMap(), true)
        assertEquals("42", screenResult.single().metadata.providerGameId)
        assertEquals("42", dbResult.single().metadata.providerGameId)
        assertTrue(screenResult.single().exactMatch)
        assertTrue(dbResult.single().exactMatch)
        val absent = pinned.copy(providerGameId = "99")
        assertTrue(parseScreenScraper(screenPayload, absent, setOf(9), true).isEmpty())
        assertTrue(selectTheGamesDbRecords(dbPayload, setOf("4"), "99").isEmpty())
        assertTrue(parseTheGamesDb(dbPayload, null, absent, setOf("4"), emptyMap(), emptyMap(), emptyMap(), true).isEmpty())
    }

    @Test fun duplicateArtworkAcrossGameIdsDoesNotStarveUniqueResults() {
        fun screenArt(prefix: String) = (1..20).joinToString(",") {
            """{"type":"box-2D","region":"eu","url":"https://media.screenscraper.fr/$prefix-$it.png"}"""
        }
        val screenResults = screen(listOf(screenGame(1, media = screenArt("shared")),
            screenGame(2, media = screenArt("shared")), screenGame(3, media = screenArt("unique"))), GameArtworkKind.COVER)
        val expected = List(20) { "1" } + List(10) { "3" }
        assertEquals(expected, screenResults.map { it.metadata.providerGameId })
        assertEquals(30, screenResults.map { it.metadata.coverUrl }.distinct().size)

        fun dbArt(prefix: String) = (1..20).joinToString(",") {
            """{"type":"boxart","side":"front","filename":"$prefix-$it.jpg"}"""
        }
        val rows = (1..3).map { gamesDbGame(it) }
        val payload = Json.parseToJsonElement("""{"data":{"games":[${rows.joinToString(",")}]}}""").jsonObject
        val images = Json.parseToJsonElement("""{"data":{"base_url":{"large":"https://cdn.thegamesdb.net/images/large/"},
            "images":{"1":[${dbArt("shared")}],"2":[${dbArt("shared")}],"3":[${dbArt("unique")}]}}}""").jsonObject
        val dbResults = parseTheGamesDb(payload, images, query, setOf("4"), emptyMap(), emptyMap(), emptyMap(),
            false, GameArtworkKind.COVER)
        assertEquals(expected, dbResults.map { it.metadata.providerGameId })
        assertEquals(30, dbResults.map { it.metadata.coverUrl }.distinct().size)
    }

    @Test fun artworkBudgetIsGlobalAndEmptyDuplicatesDoNotHideLaterArt() {
        fun art(id: Int, count: Int) = (1..count).joinToString(",") {
            """{"type":"box-2D","region":"eu","url":"https://media.screenscraper.fr/$id-$it.png"}"""
        }
        val records = listOf(screenGame(1), screenGame(1, media = art(1, 25)),
            screenGame(2, media = art(2, 20)), screenGame(3, media = art(3, 20)))
        val results = screen(records, GameArtworkKind.COVER)
        assertEquals(30, results.size)
        assertEquals(List(25) { "1" } + List(5) { "2" }, results.map { it.metadata.providerGameId })
        assertEquals(30, results.map { it.metadata.coverUrl }.distinct().size)
    }
}
