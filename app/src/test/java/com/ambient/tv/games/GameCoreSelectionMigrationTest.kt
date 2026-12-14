package com.ambient.tv.games

import org.junit.Assert.*
import org.junit.Test

class GameCoreSelectionMigrationTest {
    private val replacements = GameCoreSource.entries.associate { it.key to it.publicReplacement().key }

    @Test fun allLegacySourcesMigrateAcrossGlobalSystemAndGameScopes() {
        for (source in GameCoreSource.entries) {
            val value = source.key
            val replacement = source.publicReplacement().key
            val input = linkedMapOf(
                "core_source" to value,
                "syscoresource.doom" to value,
                "gamecoresource.game" to value,
                "syscoreexact.doom" to "1",
                "gamecoreexact.game" to "1",
                "syscore.doom" to "prboom",
                "gamecore.game" to "prboom",
                "core.prboom.core_option" to value,
                "game.game.prboom.core_option" to value,
            )
            val before = input.toMap()
            val actual = migrateGameCoreSourceSelections(input, replacements)
            assertEquals(replacement, actual["core_source"])
            assertEquals(replacement, actual["syscoresource.doom"])
            assertEquals(replacement, actual["gamecoresource.game"])
            assertEquals("1".takeIf { value == replacement }, actual["syscoreexact.doom"])
            assertEquals("1".takeIf { value == replacement }, actual["gamecoreexact.game"])
            assertEquals("prboom", actual["syscore.doom"])
            assertEquals("prboom", actual["gamecore.game"])
            assertEquals(value, actual["core.prboom.core_option"])
            assertEquals(value, actual["game.game.prboom.core_option"])
            assertEquals(before, input)
            assertSame(actual, migrateGameCoreSourceSelections(actual, replacements))
            assertEquals(actual, GameSettingsState(input).migrateCoreSource().values)
        }
    }

    @Test fun largeLibraryMigrationPreservesUnknownAndIndependentChoices() {
        val legacy = GameCoreSource.entries.filter { it.publicReplacement() != it }
        val values = buildMap {
            put("core_source", "future-profile")
            put("syscoresource.doom", "auto")
            put("syscoreexact.doom", "1")
            repeat(10_000) { index ->
                val source = legacy[index % legacy.size]
                put("gamecoresource.game$index", source.key)
                put("gamecoreexact.game$index", "1")
                put("gamecore.game$index", "prboom")
                put("shader.game.game$index", "crt")
            }
        }
        val migrated = migrateGameCoreSourceSelections(values, replacements)
        assertEquals("future-profile", migrated["core_source"])
        assertEquals("auto", migrated["syscoresource.doom"])
        assertEquals("1", migrated["syscoreexact.doom"])
        repeat(10_000) { index ->
            assertEquals(legacy[index % legacy.size].publicReplacement().key, migrated["gamecoresource.game$index"])
            assertFalse(migrated.containsKey("gamecoreexact.game$index"))
            assertEquals("prboom", migrated["gamecore.game$index"])
            assertEquals("crt", migrated["shader.game.game$index"])
            assertEquals("1", values["gamecoreexact.game$index"])
        }
        assertEquals(values.size - 10_000, migrated.size)
        assertSame(migrated, migrateGameCoreSourceSelections(migrated, replacements))
    }

    @Test fun scopedUpdatesMatchReferenceAndReuseUnchangedMap() {
        val random = kotlin.random.Random(594)
        repeat(2000) {
            val values = (0 until 40).associate { "key$it" to "value${random.nextInt(8)}" }
            val changes = (0 until 8).associate { "key${random.nextInt(48)}" to
                if (random.nextBoolean()) null else "value${random.nextInt(8)}" }
            val expected = values.toMutableMap()
            changes.forEach { (key, value) -> if (value == null) expected.remove(key) else expected[key] = value }
            val actual = updateGameCoreSelection(values, changes)
            assertEquals(expected, actual)
            assertSame(actual, updateGameCoreSelection(actual, changes))
            if (expected == values) assertSame(values, actual)
        }
    }

    @Test fun flagContractRejectsUnknownLegacyOrMissingSelections() {
        val public = setOf("ambient", "experiment-optimized", "experiment-optimized-a57", "buildbot")
        for (marker in listOf(null, "0", "1", "true")) {
            for (core in listOf(false, true)) {
                for (source in listOf(null, "auto", "experiment-o3", "unknown") + public) {
                    assertEquals(marker == "1" && core && source in public,
                        isExactCoreSelection(marker, core, source, public))
                    assertEquals(marker == "1" && source == "auto",
                        isExplicitAutomaticCoreSelection(marker, source, "auto"))
                }
            }
        }
    }
}
