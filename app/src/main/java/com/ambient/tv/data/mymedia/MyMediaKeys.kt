package com.ambient.tv.data.mymedia

/**
 * Ids of "My Media" (Meine Medien): `mymedia:<kind>:<row id>`. The row id is technical only; an
 * entry's lasting identity is its file (source id plus relative path), see [MyMediaDatabase].
 */
object MyMediaKeys {
    const val PREFIX = "mymedia:"

    enum class Kind(val key: String, val mediaType: String) {
        SECTION("section", "section"),
        MOVIE("movie", "movie"),
        SHOW("show", "show"),
        SEASON("season", "season"),
        EPISODE("episode", "episode"),
        SET("set", "collection"),
        PERSON("person", "person"),
        ARTIST("artist", "artist"),
        ALBUM("album", "album"),
        TRACK("track", "track"),
        GENRE("genre", "genre");

        companion object {
            fun of(key: String): Kind? = entries.firstOrNull { it.key == key }
        }
    }

    data class Parsed(val kind: Kind, val id: Long)

    fun owns(id: String): Boolean = id.startsWith(PREFIX)

    fun key(kind: Kind, id: Long): String = "$PREFIX${kind.key}:$id"

    fun section(libraryId: Long) = key(Kind.SECTION, libraryId)
    fun movie(id: Long) = key(Kind.MOVIE, id)
    fun show(id: Long) = key(Kind.SHOW, id)
    fun season(id: Long) = key(Kind.SEASON, id)
    fun episode(id: Long) = key(Kind.EPISODE, id)
    fun set(id: Long) = key(Kind.SET, id)
    fun person(id: Long) = key(Kind.PERSON, id)
    fun artist(id: Long) = key(Kind.ARTIST, id)
    fun album(id: Long) = key(Kind.ALBUM, id)
    fun track(id: Long) = key(Kind.TRACK, id)

    /** Null for a foreign or malformed id; never throws. */
    fun parse(id: String): Parsed? {
        if (!owns(id)) return null
        val parts = id.removePrefix(PREFIX).split(':')
        if (parts.size != 2) return null
        val kind = Kind.of(parts[0]) ?: return null
        val row = parts[1].toLongOrNull()?.takeIf { it > 0 } ?: return null
        return Parsed(kind, row)
    }

    fun require(id: String, vararg kinds: Kind): Parsed {
        val parsed = parse(id) ?: throw IllegalArgumentException("Not a My Media id")
        require(kinds.isEmpty() || parsed.kind in kinds) { "Unexpected My Media id kind ${parsed.kind}" }
        return parsed
    }
}
