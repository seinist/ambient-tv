package com.ambient.tv.ui.gamepad.retro

import org.junit.Assert.*
import org.junit.Test

class RetroTouchVariantPersistenceTest {
    @Test fun compoundVariantIdsSurviveSystemAndGameSettingsAndBackup() {
        for ((system, variants) in mapOf(
            "doom" to listOf("heretic-modern", "heretic-classic", "hexen-modern", "hexen-classic"),
            "quake" to listOf("classic-alt"),
            "n64" to listOf("retropad", "auto"),
        )) {
            for (variant in variants) {
                val game = "$system/ROM-ä"
                val systemConfig = RetroInputConfig(touchDefaultVariant = "retropad")
                    .withTouchVariant(system, variant = variant)
                assertEquals(variant, systemConfig.touchVariant(system, game))
                assertEquals(variant, systemConfig.encode()["touch_variant.$system"])
                assertEquals(systemConfig, RetroInputConfig.decode(systemConfig.encode()))
                val gameConfig = systemConfig.withTouchVariant(system, game, "auto")
                assertEquals("auto", gameConfig.touchVariant(system, game))
                assertEquals(variant, gameConfig.touchVariant(system, "other"))
                val overridden = gameConfig.withTouchVariant(system, game, variant)
                assertEquals(variant, overridden.touchVariant(system, game))
                assertEquals(overridden, RetroInputConfig.decode(overridden.encode()))
                assertEquals(systemConfig, overridden.withTouchVariant(system, game, ""))
                assertEquals("retropad", systemConfig.withTouchVariant(system, variant = "").touchVariant(system))
            }
        }
    }

    @Test fun gameKeysRemainLosslessAndMalformedAliasesCannotOverrideAnotherGame() {
        val empty = RetroInputConfig()
        val key = "rom/ä/🎮"
        val config = empty.withTouchVariant("doom", key, "heretic-modern")
        assertEquals(config, RetroInputConfig.decode(config.encode()))
        val malformed = "rom/" + 0xd800.toChar()
        assertEquals(empty, empty.withTouchVariant("doom", malformed, "classic"))
        assertEquals(empty, RetroInputConfig.decode(empty.copy(
            touchGameVariants = mapOf(malformed to "classic")).encode()))
        val valid = empty.withTouchVariant("doom", "f", "classic")
        val stored = valid.encode() + mapOf(
            "touch_game_variant.Zh" to "modern",
            "touch_game_variant.Zg==" to "modern",
            "touch_game_variant._w" to "modern")
        assertEquals(valid, RetroInputConfig.decode(stored))
        val maxKey = "界".repeat(512)
        val max = empty.withTouchVariant("doom", maxKey, "hexen-classic")
        assertEquals(max, RetroInputConfig.decode(max.encode()))
        assertEquals(empty, empty.withTouchVariant("doom", maxKey + "x", "classic"))
    }

    @Test fun invalidIdsAreRejectedByAllThreePersistencePaths() {
        val key = "test/game"
        val token = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(key.toByteArray())
        for (invalid in listOf("UPPER", "with space", "slash/id", "a.b", "a:b", "a\\b",
            "x\n", "a".repeat(25), "ä")) {
            val empty = RetroInputConfig()
            assertEquals(empty, empty.withTouchVariant("doom", variant = invalid))
            assertEquals(empty, empty.withTouchVariant("doom", key, invalid))
            val raw = empty.copy(touchVariants = mapOf("doom" to invalid),
                touchGameVariants = mapOf(key to invalid))
            assertFalse(raw.encode().containsKey("touch_variant.doom"))
            assertFalse(raw.encode().containsKey("touch_game_variant.$token"))
            assertEquals(empty, RetroInputConfig.decode(mapOf(
                "touch_variant.doom" to invalid, "touch_game_variant.$token" to invalid)))
        }
    }
}
