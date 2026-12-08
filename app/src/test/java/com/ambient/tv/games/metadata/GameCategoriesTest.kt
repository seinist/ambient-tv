package com.ambient.tv.games.metadata

import com.ambient.tv.games.library.GameRomDatReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GameCategoriesTest {
    @Test fun providerGenresInSeveralLanguagesMapToOneCategory() {
        mapOf(
            "Platform" to GameCategory.PLATFORM, "Action > Platform" to GameCategory.PLATFORM,
            "Jump'n'run" to GameCategory.PLATFORM, "Role-playing (RPG)" to GameCategory.RPG,
            "Action RPG" to GameCategory.RPG, "Rollenspiel" to GameCategory.RPG,
            "Shoot'em Up" to GameCategory.SHOOTER, "Beat'em Up" to GameCategory.FIGHTING,
            "Fighting" to GameCategory.FIGHTING, "Racing, Driving" to GameCategory.RACING,
            "Rennspiel" to GameCategory.RACING, "Sports with Animals" to GameCategory.SPORTS,
            "Hunting and Fishing" to GameCategory.SPORTS, "Puzzle" to GameCategory.PUZZLE,
            "Strategy" to GameCategory.STRATEGY, "Simulation" to GameCategory.SIMULATION,
            "Board" to GameCategory.PARTY, "Pinball" to GameCategory.PARTY, "Quiz" to GameCategory.PARTY,
            "Music" to GameCategory.MUSIC, "Educational" to GameCategory.EDUCATIONAL,
            "Adventure" to GameCategory.ADVENTURE, "Point-and-click" to GameCategory.ADVENTURE,
            "Action" to GameCategory.ACTION, "Arcade" to GameCategory.ACTION,
        ).forEach { (genre, category) -> assertEquals(genre, category, GameCategories.of(genre)) }
    }

    @Test fun firstMappingGenreWinsAndUnknownGenresAreOther() {
        assertEquals(GameCategory.RPG, GameCategories.primary(listOf("Compilation", "Role-playing (RPG)", "Action")))
        assertEquals(GameCategory.OTHER, GameCategories.primary(listOf("Compilation")))
        assertNull(GameCategories.primary(emptyList()))
        assertEquals("rpg", gameCategoryKey(GameCategories.join(listOf("RPG")), "Sports"))
        assertEquals("sports", gameCategoryKey(null, "Sports"))
        assertNull(gameCategoryKey(null, null))
        assertEquals(listOf("A", "B"), GameCategories.split(GameCategories.join(listOf(" A ", "B", "A"))))
    }

    @Test fun regionCodesAreCapitalised() {
        assertEquals("EU", gameRegionLabel("eu"))
        assertEquals("WOR", gameRegionLabel(" wor "))
        assertEquals("Europe", gameRegionLabel("Europe"))
        assertEquals("USA, Europe", gameRegionLabel("USA, Europe"))
        assertNull(gameRegionLabel(" "))
    }

    @Test fun libretroMetadataDatsYieldOneValuePerRom() {
        val dat = """
            clrmamepro ( name "Nintendo - Super Nintendo Entertainment System" )
            game (
            	comment "'96 Zenkoku Koukou Soccer Senshuken (Japan)"
            	genre "Sports"
            	rom ( crc 05fbb855 )
            )
            game (
            	comment "Disc Game (Europe)"
            	genre "Role-playing (RPG)"
            )
            game ( comment "No value" rom ( crc 11111111 ) )
        """.trimIndent()
        val facts = mutableListOf<GameRomDatReader.Fact>()
        assertEquals(2, GameRomDatReader.parseFacts(dat.byteInputStream(), "genre") { facts += it })
        assertEquals(GameRomDatReader.Fact("05FBB855", "'96 Zenkoku Koukou Soccer Senshuken (Japan)", "Sports"), facts[0])
        assertEquals(GameRomDatReader.Fact(null, "Disc Game (Europe)", "Role-playing (RPG)"), facts[1])
        val users = mutableListOf<GameRomDatReader.Fact>()
        GameRomDatReader.parseFacts("game ( comment \"A\" users 2 rom ( crc 05FBB855 ) )".byteInputStream(), "users") { users += it }
        assertEquals("2", users.single().value)
    }

    @Test fun factFilesFollowTheNameCatalogs() {
        val snes = GameNameDatabases.factFiles("snes")
        assertEquals(listOf("metadat/genre/Nintendo - Super Nintendo Entertainment System.dat"), snes["genre"])
        assertEquals(GameNameDatabases.factFields.map { it.first }.toSet(), snes.keys)
        assertEquals(emptyMap<String, List<String>>(), GameNameDatabases.factFiles("doom"))
    }
}
