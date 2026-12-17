package com.ambient.tv.data.mymedia.scan

import java.util.Locale

/**
 * What a library scan leaves out, after Kodi's default exclude lists (`AdvancedSettings.cpp`
 * master: `m_allExcludeFromScanRegExps`, `m_moviesExcludeFromScanRegExps`,
 * `m_tvshowExcludeFromScanRegExps`), its extras folders (`videolibrary.ignorevideoextras`,
 * `VideoFileItemClassify.cpp`) and the extras folders and suffixes of Plex and Jellyfin.
 * Every path is relative to the library root with '/' separators.
 */
object ExtrasFilter {
    enum class Kind { MOVIE, SHOW, MUSIC }

    private val CI = setOf(RegexOption.IGNORE_CASE)

    private val all = listOf(
        Regex("""[\\/].+\.ite[\\/]""", CI),
        Regex("""[\\/]\._""", CI),
        Regex("""\.DS_Store""", CI),
        Regex("""\.AppleDouble""", CI),
        Regex("""@eaDir""", CI),
        Regex("""[\\/]#recycle[\\/]""", CI),
        Regex("""[\\/]""" + Regex.escape("\$RECYCLE.BIN") + """[\\/]""", CI),
        Regex("""[\\/]lost\+found[\\/]""", CI),
    )

    // "sample" only with a separator on both sides, so "Sampler" stays.
    private val sample = Regex("""[!\-._ \\/]sample[\-._ \\/]""", CI)
    private val movieOnly = listOf(
        Regex("""[\\/](proof|subs)[\\/]""", CI),
    )

    /** Kodi's extras folder names plus the folders Plex and Jellyfin keep extras in. */
    private val extrasFolder = Regex(
        """^(extras|bonus[ ._-]*(dis[ck]|content|feature)s?|featurettes|trailers|behind the scenes|deleted scenes|""" +
            """interviews|shorts|samples|scenes|other|clips|backdrops|theme-music)$""",
        CI,
    )

    /** Plex's local extras suffixes: `Movie-featurette.mkv`. */
    private val extrasSuffix = Regex("""-(behindthescenes|deleted|featurette|interview|scene|short|trailer|other)\.[^./]+$""", CI)

    /** True when [relativePath] (a file) must not become a library entry. */
    fun excluded(relativePath: String, kind: Kind): Boolean {
        val full = "/" + relativePath.trimStart('/')
        if (all.any { it.containsMatchIn(full) }) return true
        if (kind == Kind.MUSIC) return false
        if (sample.containsMatchIn(full)) return true
        if (isTrailer(full.substringAfterLast('/'))) return true
        val folders = full.split('/').drop(1).dropLast(1)
        if (folders.any { extrasFolder.matches(it.trim()) }) return true
        if (kind == Kind.MOVIE) {
            if (movieOnly.any { it.containsMatchIn(full) }) return true
            if (extrasSuffix.containsMatchIn(full)) return true
        }
        return false
    }

    private fun isTrailer(name: String): Boolean {
        val stem = name.substringBeforeLast('.')
        return stem.equals("trailer", ignoreCase = true) || stem.endsWith("-trailer", ignoreCase = true)
    }

    /** In a shared folder only an exact file stem (or stack stem) identifies a trailer. */
    internal fun trailerFor(name: String, mainFiles: Collection<String>, dedicated: Boolean): Boolean {
        if (!isTrailer(name)) return false
        if (dedicated) return true
        val stem = name.substringBeforeLast('.').lowercase(Locale.ROOT)
        if (stem == "trailer") return false
        val base = stem.removeSuffix("-trailer")
        return base.isNotBlank() && mainFiles.any { file ->
            file.substringBeforeLast('.').equals(base, ignoreCase = true) ||
                FileNameParser.stack(file)?.title?.trimEnd(' ', '.', '_', '-')?.equals(base, ignoreCase = true) == true
        }
    }

    /** True when the scan should not descend into the folder [name] at all. */
    fun skipFolder(name: String, kind: Kind): Boolean {
        val lower = name.lowercase(Locale.ROOT)
        if (lower.startsWith('.') || lower == "@eadir" || lower == "#recycle" || lower == "\$recycle.bin" ||
            lower == "lost+found" || lower.endsWith(".ite") || lower == "system volume information") return true
        if (kind == Kind.MUSIC) return false
        if (extrasFolder.matches(name.trim())) return true
        return kind == Kind.MOVIE && lower == "proof"
    }
}

/**
 * When a library folder counts as present (plan section 8): the listing worked, the folder is
 * not empty, and not more than [MISSING_LIMIT] of the files known below it are gone. Otherwise a
 * scan changes nothing, so an empty share, changed rights or the wrong stick never wipe a library.
 */
object SourcePresenceRules {
    /** Share of the known files that may be missing before a scan stops marking anything. */
    const val MISSING_LIMIT = 0.25

    /** Up to this many known files are always allowed to go missing (small libraries). */
    const val ALWAYS_ALLOWED = 2

    enum class Verdict { PRESENT, EMPTY, TOO_MANY_MISSING }

    fun verdict(knownFiles: Int, missingFiles: Int, listedAnything: Boolean): Verdict = when {
        !listedAnything && knownFiles > 0 -> Verdict.EMPTY
        missingFiles <= ALWAYS_ALLOWED -> Verdict.PRESENT
        knownFiles > 0 && missingFiles.toDouble() / knownFiles > MISSING_LIMIT -> Verdict.TOO_MANY_MISSING
        else -> Verdict.PRESENT
    }
}
