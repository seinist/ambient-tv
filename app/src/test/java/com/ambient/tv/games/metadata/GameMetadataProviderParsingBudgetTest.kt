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
