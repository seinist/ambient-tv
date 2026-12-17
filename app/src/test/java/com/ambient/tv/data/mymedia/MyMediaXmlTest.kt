package com.ambient.tv.data.mymedia

import com.ambient.tv.data.mymedia.kodi.KodiConfigReader
import com.ambient.tv.data.mymedia.kodi.KodiPaths
import com.ambient.tv.data.mymedia.scan.NfoReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** NFO files and Kodi's configuration files (plan section 6.2, reference part A). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = android.app.Application::class, manifest = Config.NONE)
class MyMediaXmlTest {
    @Test fun readsMovieNfoWithIdsRatingsAndWatchedState() {
        val nfo = NfoReader.parse("""
            <?xml version="1.0" encoding="UTF-8" standalone="yes" ?>
            <movie>
              <title>The Matrix</title><year>1999</year><plot>Neo.</plot>
              <uniqueid type="tmdb" default="true">603</uniqueid><uniqueid type="imdb">tt0133093</uniqueid>
              <ratings><rating name="themoviedb" max="10" default="true"><value>8.2</value><votes>25000</votes></rating></ratings>
              <genre>Action</genre><genre>Science Fiction</genre>
              <actor><name>Keanu Reeves</name><role>Neo</role><order>0</order></actor>
              <playcount>2</playcount><lastplayed>2024-01-02 20:00:00</lastplayed>
            </movie>
            https://www.themoviedb.org/movie/603
        """.trimIndent())
        val movie = nfo.first
        assertNotNull(movie)
        movie!!
        assertEquals("The Matrix", movie.title)
        assertEquals(1999, movie.year)
        assertEquals("603", nfo.ids["tmdb"])
        assertEquals("tt0133093", nfo.ids["imdb"])
        assertEquals(8.2, movie.rating ?: 0.0, 0.001)
        assertEquals(listOf("Action", "Science Fiction"), movie.genres)
        assertEquals("Keanu Reeves", movie.actors.single().name)
        assertEquals(2, movie.playCount)
    }

    @Test fun readsBareUrlNfo() {
        assertEquals("tt0133093", NfoReader.parse("https://www.imdb.com/title/tt0133093/").ids["imdb"])
    }

    @Test fun readsSeveralEpisodesFromOneFile() {
        val nfo = NfoReader.parse("""
            <episodedetails><title>One</title><season>1</season><episode>1</episode></episodedetails>
            <episodedetails><title>Two</title><season>1</season><episode>2</episode></episodedetails>
        """.trimIndent())
        assertEquals(listOf("One", "Two"), nfo.entries.map { it.title })
        assertEquals(listOf(1, 2), nfo.entries.map { it.episode })
    }

    @Test fun readsSourcesPasswordsAdvancedSettingsAndProfiles() {
        val sources = KodiConfigReader.sources("""
            <sources><video><default pathversion="1"/>
              <source><name>Movies</name><path pathversion="1">smb://nas/Movies/</path></source>
              <source><name>Both</name><path>multipath://smb%3a%2f%2fnas%2fA%2f/nfs%3a%2f%2fnas%2fB%2f/</path></source>
            </video><games><source><name>Roms</name><path>smb://nas/Roms/</path></source></games></sources>
        """.trimIndent())
        assertEquals(listOf("Movies", "Both"), sources.filter { it.section == "video" }.map { it.name })
        assertEquals("Roms", sources.single { it.section == "games" }.name)

        val passwords = KodiConfigReader.passwords("""
            <passwords><path><from pathversion="1">smb://nas/Movies</from><to pathversion="1">smb://WORK;kodi:se%23cret@nas/Movies/</to></path></passwords>
        """.trimIndent())
        val credentials = KodiConfigReader.credentialsFor(KodiPaths.parse("smb://NAS/Movies/Film/a.mkv")!!, passwords)
        assertEquals("kodi", credentials?.user)
        assertEquals("se#cret", credentials?.password)
        assertEquals("WORK", credentials?.domain)

        val advanced = KodiConfigReader.advanced("""
            <advancedsettings><videodatabase><type>mysql</type><host>db</host><user>kodi</user><pass>kodi</pass></videodatabase>
            <pathsubstitution><substitute><from>smb://old/</from><to>smb://new/</to></substitute></pathsubstitution></advancedsettings>
        """.trimIndent())
        assertTrue(advanced.video?.mysql == true)
        assertEquals(listOf("smb://old/" to "smb://new/"), advanced.substitutions)

        val profiles = KodiConfigReader.profiles("""
            <profiles><profile><id>0</id><name>Master user</name><directory>special://masterprofile/</directory></profile>
            <profile><id>1</id><name>Kids</name><directory pathversion="1">special://masterprofile/profiles/Kids/</directory><hasdatabases>true</hasdatabases></profile></profiles>
        """.trimIndent())
        assertEquals(listOf("Master user", "Kids"), profiles.map { it.name })
        assertEquals("profiles/Kids", profiles[1].userdataFolder)
    }
}
