package com.ambient.tv.games.metadata

import com.ambient.tv.R
import java.util.Locale

/**
 * One small, fixed category list for browsing. Providers name genres differently and in
 * different languages ("Platform", "Plattformer", "Action > Platform", "Jump'n'run",
 * "Role-playing (RPG)", "Rollenspiel" ...); every genre string maps to one of these keys.
 * The first genre that maps decides a game's category; order here is the row order.
 */
enum class GameCategory(val key: String, val label: Int) {
    ACTION("action", R.string.game_category_action),
    PLATFORM("platform", R.string.game_category_platform),
    ADVENTURE("adventure", R.string.game_category_adventure),
    RPG("rpg", R.string.game_category_rpg),
    SHOOTER("shooter", R.string.game_category_shooter),
    FIGHTING("fighting", R.string.game_category_fighting),
    RACING("racing", R.string.game_category_racing),
    SPORTS("sports", R.string.game_category_sports),
    PUZZLE("puzzle", R.string.game_category_puzzle),
    STRATEGY("strategy", R.string.game_category_strategy),
    SIMULATION("simulation", R.string.game_category_simulation),
    PARTY("party", R.string.game_category_party),
    MUSIC("music", R.string.game_category_music),
    EDUCATIONAL("educational", R.string.game_category_educational),
    OTHER("other", R.string.game_category_other);

    companion object {
        fun byKey(key: String?): GameCategory? = entries.firstOrNull { it.key == key }
    }
}

object GameCategories {
    // Checked in this order on the lower-cased genre: specific words before broad ones
    // ("action rpg" is RPG, "shoot'em up" is a shooter, "beat'em up" fighting).
    private val rules: List<Pair<GameCategory, List<String>>> = listOf(
        GameCategory.RPG to listOf("rpg", "role", "rollenspiel", "jeu de rôle", "dungeon"),
        GameCategory.FIGHTING to listOf("fight", "beat'em", "beat 'em", "beat-em", "brawler", "kampf", "prügel", "combat", "wrestling", "boxing", "boxen"),
        GameCategory.SHOOTER to listOf("shoot", "shmup", "gun", "fps", "schieß", "schiess", "tir", "lightgun"),
        GameCategory.PLATFORM to listOf("platform", "plattform", "jump", "plate-forme", "plateforme"),
        GameCategory.RACING to listOf("racing", "race", "driving", "rennen", "renn", "course", "kart", "motor"),
        GameCategory.SPORTS to listOf("sport", "soccer", "football", "fußball", "fussball", "baseball", "basket",
            "golf", "tennis", "hockey", "skate", "snowboard", "ski", "hunting", "fishing", "angeln", "jagd", "bowling"),
        GameCategory.PUZZLE to listOf("puzzle", "puzzel", "rätsel", "logic", "logik", "réflexion", "match 3", "tetris"),
        GameCategory.STRATEGY to listOf("strateg", "tactic", "taktik", "tactique", "war", "rts", "4x", "turn-based", "rundenbasiert"),
        GameCategory.SIMULATION to listOf("simulat", "flight", "flug", "vol", "management", "life", "lebens", "pet", "farm", "build", "aufbau", "tycoon"),
        GameCategory.PARTY to listOf("party", "board", "brett", "card", "karte", "cartes", "casino", "gambling", "glücksspiel",
            "pinball", "flipper", "quiz", "trivia", "mahjong", "pachinko", "casual", "mini-game", "minigame", "plateau"),
        GameCategory.MUSIC to listOf("music", "musik", "musique", "rhythm", "rhythmus", "rythme", "dance", "tanz", "karaoke"),
        GameCategory.EDUCATIONAL to listOf("educat", "lern", "éducatif", "learning", "kids", "kinder"),
        GameCategory.ADVENTURE to listOf("adventure", "abenteuer", "aventure", "point", "visual novel", "text", "survival", "horror", "stealth"),
        GameCategory.ACTION to listOf("action", "arcade", "maze", "labyrinth", "hack", "run and gun", "shoot"),
    )

    fun of(genre: String): GameCategory? {
        val value = genre.trim().lowercase(Locale.ROOT)
        if (value.isEmpty()) return null
        // "Action > Platform" / "Action / RPG": the more specific last part decides first.
        val parts = value.split('>', '/', '|', ',', ';', '-').map(String::trim).filter(String::isNotEmpty).reversed() + value
        for (part in parts) {
            for ((category, words) in rules) if (words.any { part.contains(it) }) return category
        }
        return null
    }

    /** First mapping genre wins; games without any genre get no category (not OTHER). */
    fun primary(genres: List<String>): GameCategory? {
        if (genres.isEmpty()) return null
        return genres.firstNotNullOfOrNull(::of) ?: GameCategory.OTHER
    }

    /** Stored genres are joined with this separator (no genre contains it). */
    const val SEPARATOR = "\u001f"

    fun join(genres: List<String>): String? =
        genres.map { it.replace(SEPARATOR, " ").trim() }.filter(String::isNotEmpty).distinct().take(12)
            .joinToString(SEPARATOR).takeIf(String::isNotEmpty)

    fun split(value: String?): List<String> =
        value?.split(SEPARATOR)?.map(String::trim)?.filter(String::isNotEmpty).orEmpty()
}

/** Region codes are shown in capitals ("eu" → "EU"); spelled-out names stay as they are. */
fun gameRegionLabel(value: String?): String? {
    val trimmed = value?.trim()?.takeIf(String::isNotEmpty) ?: return null
    return if (trimmed.length <= 4 && trimmed.none(Char::isWhitespace)) trimmed.uppercase(Locale.ROOT) else trimmed
}

/** Category of a library row: provider/sidecar genres first, then the libretro DAT genre. */
internal fun gameCategoryKey(storedGenres: String?, datGenre: String?): String? =
    GameCategories.primary(GameCategories.split(storedGenres).ifEmpty { listOfNotNull(datGenre?.takeIf(String::isNotBlank)) })?.key

/** Fills fields the providers left empty from libretro's database; provider values win. */
internal fun GameMetadata.withDatFacts(facts: com.ambient.tv.games.library.GameDatFacts?): GameMetadata {
    if (facts == null) return this
    return copy(
        genres = genres.ifEmpty { listOfNotNull(facts.genre?.takeIf(String::isNotBlank)) },
        developer = developer.ifBlank { facts.developer.orEmpty() },
        publisher = publisher.ifBlank { facts.publisher.orEmpty() },
        players = players.ifBlank { facts.users?.toString().orEmpty() },
        year = year ?: facts.year,
    )
}
