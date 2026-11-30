package com.ambient.tv.games.metadata

import java.io.ByteArrayInputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class GameGamelistReaderTest {
    @Test fun readsPortableTextAndImagePathsWithoutFollowingThem() = runBlocking {
        val records = mutableListOf<GameGamelistEntry>()
        val xml = """<gameList><game>
            <path>./nested/game.sfc</path><name>Game &amp; Friends</name>
            <desc><![CDATA[First line
            Second line]]></desc><releasedate>19940301T000000</releasedate>
            <genre>Action / Platform</genre><developer>Developer</developer><publisher>Publisher</publisher>
            <players>1-2</players><image>./images/cover.png</image><fanart>./images/bg.jpg</fanart>
            </game></gameList>"""
        val count = GameGamelistReader.parse(ByteArrayInputStream(xml.toByteArray())) { records += it }
        assertEquals(1, count)
        val entry = records.single()
        assertEquals("Game & Friends", entry.metadata.title)
        assertEquals(1994, entry.metadata.year)
        assertEquals(listOf("Action", "Platform"), entry.metadata.genres)
        assertEquals("./images/cover.png", entry.cover)
        assertEquals("./images/bg.jpg", entry.backdrop)
        assertTrue(entry.metadata.summary.contains("Second line"))
    }

    @Test fun rejectsDocumentTypesRatherThanResolvingExternalEntities() = runBlocking {
        val xml = """<!DOCTYPE gameList [<!ENTITY xxe SYSTEM "file:///private/secret">]>
            <gameList><game><path>game.sfc</path><name>&xxe;</name></game></gameList>"""
        var rejected = false
        try { GameGamelistReader.parse(ByteArrayInputStream(xml.toByteArray())) { fail("DTD entry must not be imported") } }
        catch (_: Exception) { rejected = true }
        assertTrue(rejected)
    }

    @Test fun boundedFieldsPreventUnboundedDescriptionAllocation() = runBlocking {
        val xml = "<gameList><game><path>game.sfc</path><desc>" + "x".repeat(16_001) + "</desc></game></gameList>"
        var rejected = false
        try { GameGamelistReader.parse(ByteArrayInputStream(xml.toByteArray())) {} }
        catch (_: Exception) { rejected = true }
        assertTrue(rejected)
    }

    @Test fun stalledAndInvalidReadsAreRejectedWithoutPublishingEntries() = runBlocking {
        for (invalid in listOf(0, -2, Int.MAX_VALUE)) {
            var reads = 0
            val stream = object : java.io.InputStream() {
                override fun read(): Int {
                    check(++reads <= 1) { "Parser retried an invalid read" }
                    // Encoding detection may use a single-byte read. Zero is a valid
                    // byte there, so inject an invalid negative result instead.
                    return if (invalid == 0) -2 else invalid
                }
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    check(++reads <= 1) { "Parser retried an invalid read" }
                    return invalid
                }
            }
            var rejected = false
            try { GameGamelistReader.parse(stream) { fail("Unexpected entry") } }
            catch (_: Exception) { rejected = true }
            assertTrue(rejected)
            assertEquals(1, reads)
        }
    }

    @Test fun cancellationAfterFirstEntryStopsBufferedParsing() = runBlocking {
        val xml = "<gameList>" + "<game><path>game.sfc</path></game>".repeat(3) + "</gameList>"
        var received = 0
        val child = kotlinx.coroutines.Job(kotlin.coroutines.coroutineContext[kotlinx.coroutines.Job])
        try {
            kotlinx.coroutines.withContext(child) {
                GameGamelistReader.parse(ByteArrayInputStream(xml.toByteArray())) {
                    received++
                    child.cancel()
                }
            }
            fail("Expected cancellation")
        } catch (_: kotlinx.coroutines.CancellationException) { }
        finally { child.cancel() }
        assertEquals(1, received)
    }

    @Test fun ambiguousReferenceFieldsNeverConcatenateIntoAnotherRomOrImage() = runBlocking {
        val records = mutableListOf<GameGamelistEntry>()
        val xml = """<gameList>
            <game><path>game</path><path>.sfc</path><name>Wrong duplicate</name></game>
            <game><path>game<ignored/>.sfc</path><name>Wrong mixed</name></game>
            <game><path>same.sfc</path><path>same.sfc</path></game>
            <game><path>valid.sfc</path><name>Valid</name>
              <image>images/</image><image>wrong.png</image><thumbnail>fallback.png</thumbnail>
              <fanart>images/<tag/>wrong.jpg</fanart><screenshot>fallback.jpg</screenshot></game>
            <game><path>good&amp;valid.sfc</path><image><![CDATA[images/]]>good.png</image>
              <fanart>good.jpg</fanart></game>
            </gameList>"""
        assertEquals(2, GameGamelistReader.parse(ByteArrayInputStream(xml.toByteArray())) { records += it })
        assertEquals(listOf("valid.sfc", "good&valid.sfc"), records.map { it.path })
        assertEquals("fallback.png", records[0].cover)
        assertEquals("fallback.jpg", records[0].backdrop)
        assertEquals("images/good.png", records[1].cover)
        assertEquals("good.jpg", records[1].backdrop)
    }
}
