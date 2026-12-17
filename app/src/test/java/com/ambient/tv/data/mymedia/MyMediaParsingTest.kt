package com.ambient.tv.data.mymedia

import com.ambient.tv.data.mymedia.scan.ExtrasFilter
import com.ambient.tv.data.mymedia.scan.FileNameParser
import com.ambient.tv.data.mymedia.scan.SourcePresenceRules
import com.ambient.tv.data.mymedia.scrape.MatchScoring
import com.ambient.tv.data.mymedia.scrape.MusicBrainzLookup
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** File-name recognition, extras, offline protection and match scoring (plan sections 6 and 10). */
class MyMediaParsingTest {
    private val parser = FileNameParser

    @Test fun cleansMovieTitlesLikeKodi() {
        assertEquals(FileNameParser.Title("The Matrix", 1999), parser.cleanTitle("The.Matrix.1999.1080p.BluRay.x264.mkv"))
        assertEquals(FileNameParser.Title("Der Herr der Ringe - Die Gefährten", 2001), parser.cleanTitle("Der Herr der Ringe - Die Gefährten (2001).mkv"))
        assertEquals(FileNameParser.Title("Blade Runner 2049", 2017), parser.cleanTitle("Blade_Runner_2049_(2017)_[imdbid-tt1856101].mkv"))
        assertEquals(FileNameParser.Title("Up", null), parser.cleanTitle("Up.mkv"))
    }

    @Test fun readsIdsFromNames() {
        assertEquals(mapOf("tmdb" to "603", "imdb" to "tt0133093"), parser.ids("The Matrix (1999) {tmdb-603} [imdbid-tt0133093]"))
        assertEquals(mapOf("tmdb" to "27205"), parser.movie("Inception.mkv", "Inception (2010) {tmdb-27205}").ids)
    }

    @Test fun genericFileNamesUseTheFolder() {
        assertEquals(FileNameParser.MovieGuess("Inception", 2010, emptyMap()), parser.movie("movie.mkv", "Inception (2010)"))
        assertEquals("Wall-E", parser.movie("Wall-E (2008).mkv", "Movies").title)
    }

    @Test fun recognizesEpisodes() {
        assertEquals(FileNameParser.EpisodeGuess(1, 2), parser.episode("Breaking Bad/Season 1/Breaking.Bad.S01E02.720p.mkv"))
        assertEquals(FileNameParser.EpisodeGuess(1, 1, 2), parser.episode("Show/S01/Show.S01E01E02.mkv"))
        assertEquals(FileNameParser.EpisodeGuess(2, 5, 6), parser.episode("Show/Show - S02E05-E06 - Title.mkv"))
        assertEquals(FileNameParser.EpisodeGuess(1, 2), parser.episode("Show/Show 1x02 Title.mkv"))
        assertEquals(FileNameParser.EpisodeGuess(null, 5), parser.episode("Show/Season 3/E05 - Title.mkv"))
        assertEquals(FileNameParser.EpisodeGuess(null, 0, aired = "2023-11-05"), parser.episode("Daily/Daily.Show.2023.11.05.mkv"))
        assertEquals(FileNameParser.EpisodeGuess(1, 3), parser.episode("Show/Show.103.mkv"))
        assertNull("a year is no episode number", parser.episode("Show/Show 2019.mkv"))
        assertEquals(FileNameParser.EpisodeGuess(null, 2), parser.episode("Mini/Mini.Part.II.mkv"))
        assertEquals(true, parser.episode("Show/Specials/show.special.mkv")?.special)
    }

    @Test fun seasonFolders() {
        assertEquals(2, parser.seasonOfFolder("Staffel 02"))
        assertEquals(3, parser.seasonOfFolder("S3"))
        assertEquals(0, parser.seasonOfFolder("Specials"))
    }

    @Test fun stacksPartsOfOneMovie() {
        assertEquals(1, parser.stack("Movie (2001) cd1.avi")?.part)
        assertEquals(2, parser.stack("Movie - part2.mkv")?.part)
        assertEquals(parser.stack("Movie cd1.avi")?.key, parser.stack("Movie cd2.avi")?.key)
        assertEquals(1, parser.stack("Movie a.avi")?.part)
    }

    @Test fun trailersBelongOnlyToTheirTitleInSharedDirectories() {
        val files = listOf("Up.mkv")
        assertTrue(ExtrasFilter.trailerFor("UP-Trailer.mp4", files, dedicated = false))
        assertFalse(ExtrasFilter.trailerFor("Upgrade-trailer.mp4", files, dedicated = false))
        assertFalse(ExtrasFilter.trailerFor("trailer.mkv", files, dedicated = false))
        assertTrue(ExtrasFilter.trailerFor("trailer.mkv", files, dedicated = true))
        assertTrue(ExtrasFilter.excluded("Movie/trailer.mkv", ExtrasFilter.Kind.MOVIE))
        assertTrue(ExtrasFilter.excluded("Show/Show-trailer.mp4", ExtrasFilter.Kind.SHOW))
        assertFalse(ExtrasFilter.excluded("Movie/Truck-Trailers.mkv", ExtrasFilter.Kind.MOVIE))
    }

    @Test fun leavesOutExtrasButNotLookalikes() {
        assertTrue(ExtrasFilter.excluded("Movie/Sample/x.mkv", ExtrasFilter.Kind.MOVIE))
        assertFalse(ExtrasFilter.excluded("Sampler (2010)/Sampler.mkv", ExtrasFilter.Kind.MOVIE))
        assertTrue(ExtrasFilter.excluded("Movie/Movie-trailer.mkv", ExtrasFilter.Kind.MOVIE))
        assertTrue(ExtrasFilter.excluded("Movie/Extras/Making of.mkv", ExtrasFilter.Kind.MOVIE))
        assertTrue(ExtrasFilter.excluded("Movie/Bonus Disc/a.mkv", ExtrasFilter.Kind.SHOW))
        assertTrue(ExtrasFilter.excluded("Movie/@eaDir/a.mkv", ExtrasFilter.Kind.SHOW))
    }

    @Test fun normalizesForSearch() {
        assertEquals("amelie and co strasse", parser.normalize("Amélie & Co.: Straße"))
    }

    @Test fun scanNeverRemovesWhenTooMuchIsMissing() {
        assertEquals(SourcePresenceRules.Verdict.TOO_MANY_MISSING, SourcePresenceRules.verdict(100, 30, true))
        assertEquals(SourcePresenceRules.Verdict.PRESENT, SourcePresenceRules.verdict(100, 10, true))
        assertEquals(SourcePresenceRules.Verdict.EMPTY, SourcePresenceRules.verdict(10, 10, false))
    }

    @Test fun scoresMatches() {
        val matrix = MatchScoring.Candidate("603", listOf("The Matrix"), 1999)
        val reloaded = MatchScoring.Candidate("604", listOf("The Matrix Reloaded"), 2003)
        assertTrue(MatchScoring.score("Matrix", 1999, matrix) >= 85)
        assertTrue(MatchScoring.score("The Matrix", 2003, matrix) < MatchScoring.score("The Matrix", 1999, matrix))
        assertEquals("603", MatchScoring.best("The Matrix", 1999, listOf(reloaded, matrix))?.first?.id)
        assertNull(MatchScoring.best("x", null, emptyList()))
    }

    @Test fun musicBrainzTakesOnlyClearAlbumHits() {
        val answer = kotlinx.serialization.json.Json.parseToJsonElement("""{"release-groups":[
            {"id":"rg-live","score":100,"title":"OK Computer (Live)","first-release-date":"1998","artist-credit":[{"name":"Radiohead"}]},
            {"id":"rg-1","score":100,"title":"OK Computer","first-release-date":"1997-05-21","artist-credit":[{"name":"Radiohead","joinphrase":""}]},
            {"id":"rg-cover","score":95,"title":"OK Computer","first-release-date":"2006","artist-credit":[{"name":"Easy Star All-Stars"}]}
        ]}""").jsonObject
        val hits = MusicBrainzLookup.parse(answer)
        assertEquals(listOf("rg-live", "rg-1", "rg-cover"), hits.map { it.id })
        assertEquals(1997, hits[1].year)
        val album = MusicBrainzLookup.Album(1, "OK Computer", "Radiohead", null, compilation = false, hasCover = false)
        assertEquals("rg-1", MusicBrainzLookup.best(album, hits)?.id)
        assertNull(MusicBrainzLookup.best(album.copy(artist = "Muse"), hits))
        assertNull(MusicBrainzLookup.best(album, hits.map { it.copy(score = 80) }))
        assertEquals("a \\\"b\\\" \\\\ c", MusicBrainzLookup.escape("a \"b\" \\ c"))
    }
}
