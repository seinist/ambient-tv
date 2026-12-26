package com.ambient.tv.data.browse

import android.app.Application
import android.content.Context
import com.ambient.tv.data.repository.PlexMediaCache
import com.ambient.tv.domain.model.LibrarySection
import com.ambient.tv.domain.model.MediaItem
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE, application = Application::class)
class BrowseDiskSelectiveRestoreTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val disk by lazy { BrowseDiskStore(context) }
    private val stamp = System.currentTimeMillis()

    @After fun closeDisk() = runBlocking {
        disk.closeForTest()
    }

    @Test fun exactReadsPreservePartsTombstonesAndScope() = runBlocking {
        seed(
            Entry("a", "row:0", "b", part = 1),
            Entry("a", "row:0", "a"),
            Entry("a", "row:1", "{}"),
            Entry("a", "row:2", "expired", stamp = stamp - 31L * 24 * 60 * 60 * 1000),
            Entry("b", "row:0", "other profile"),
        )
        val wanted = (0..256).mapTo(linkedSetOf()) { "row:$it" }
        assertEquals(mapOf("row:0" to "ab", "row:1" to "{}"), disk.readKeys("a", wanted))
    }

    @Test fun prefixAndLaterExactBatchReturnEachMultipartKeyOnce() = runBlocking {
        seed(
            Entry("a", "preview:x", "b", part = 1),
            Entry("a", "preview:x", "a"),
            Entry("a", "row:200", "late"),
        )
        // preview:x matches the first batch's prefix and is also in a later exact-key batch.
        val keys = (0..200).mapTo(linkedSetOf()) { "row:$it" } + "preview:x"
        assertEquals(mapOf("preview:x" to "ab", "row:200" to "late"),
            disk.readMatching("a", keys, listOf("preview:")))
    }

    @Test fun homeRestoreUsesPreviewOrOfflineFallbackAndFullReadKeepsFreshData() = runBlocking {
        val sections = listOf("small", "legacy").map { LibrarySection(it, it, "movie", null, null) }
        seed(
            Entry("a", "libraries", Json.encodeToString(BrowseSnapshot(sections = sections))),
            Entry("a", "preview:small|addedAt:desc|12", items("preview")),
            Entry("a", "section:small", items("full")),
            Entry("a", "section:legacy", items("fallback")),
            Entry("a", "children:series", items("episode")),
            Entry("a", "ondeck", items("old")),
            Entry("b", "ondeck", items("other profile")),
        )
        var active = "a"
        val cache = PlexMediaCache()
        cache.configurePersistence(disk) { active }

        cache.restoreLibraryHeaders()
        assertEquals(sections, cache.librarySections())
        assertNull(cache.onDeck())
        assertNull(cache.sectionPreview("small|addedAt:desc|12", Long.MAX_VALUE))
        assertNull(cache.sectionItems("legacy"))
        assertNull(cache.children("series", Long.MAX_VALUE))

        cache.restoreHome(previewLimit = 12)

        assertEquals("preview", cache.sectionPreview("small|addedAt:desc|12", Long.MAX_VALUE)?.single()?.ratingKey)
        assertEquals("preview", cache.mediaItem("preview")?.ratingKey)
        assertNull(cache.sectionItems("small"))
        assertEquals("fallback", cache.sectionItems("legacy")?.single()?.ratingKey)
        assertNull(cache.children("series", Long.MAX_VALUE))

        cache.setOnDeck(listOf(item("fresh")))
        cache.restore()
        assertEquals("fresh", cache.onDeck()?.single()?.ratingKey)
        assertEquals("episode", cache.children("series", Long.MAX_VALUE)?.single()?.ratingKey)
        assertEquals("full", cache.sectionItems("small")?.single()?.ratingKey)

        active = "b"
        cache.restoreHome(previewLimit = 12)
        assertEquals("other profile", cache.onDeck()?.single()?.ratingKey)
        assertNull(cache.mediaItem("preview"))
        assertTrue(cache.librarySections().orEmpty().isEmpty())
        assertNull(cache.children("series", Long.MAX_VALUE))
    }

    @Test fun homeRestoreDoesNotReadOversizedFallbackLibraryOrHistoricalHubs() = runBlocking {
        seed(
            Entry("a", "libraries", Json.encodeToString(BrowseSnapshot(sections =
                listOf(LibrarySection("legacy", "legacy", "movie", null, null))))),
            Entry("a", "ondeck", items("resume")),
            Entry("a", "section:legacy", items("huge") + " ".repeat(4_000)),
            Entry("a", "hubs:historical", items("huge") + " ".repeat(4_000)),
            Entry("a", "preview:legacy|addedAt:desc|24", items("preview")),
        )
        val cache = object : PlexMediaCache() { override val restoredSnapshotBytes = 2_000L }
        cache.configurePersistence(disk) { "a" }
        cache.restoreHome(previewLimit = 12)
        assertEquals("resume", cache.onDeck()?.single()?.ratingKey)
        assertEquals("preview", cache.sectionPreview("legacy|addedAt:desc|24", Long.MAX_VALUE)?.single()?.ratingKey)
        assertNull(cache.sectionItems("legacy"))
        assertNull(cache.mediaItem("huge"))
    }

    @Test fun fullRestoreReadsOnlyWhatFitsNewestFirst() = runBlocking {
        val hour = 60L * 60 * 1000
        seed(
            Entry("a", "libraries", Json.encodeToString(BrowseSnapshot(sections = emptyList())), stamp = stamp - 10 * hour),
            Entry("a", "section:new", items("new"), stamp = stamp),
            Entry("a", "section:huge", items("huge") + " ".repeat(4000), stamp = stamp - hour),
            Entry("a", "section:old", items("old"), stamp = stamp - 2 * hour),
            Entry("a", "item:single", items("single"), stamp = stamp - 3 * hour),
            Entry("a", "unknown:kind", items("unknown"), stamp = stamp),
        )
        val cache = object : PlexMediaCache() {
            override val restoredSnapshotBytes = 2_000L
        }
        cache.configurePersistence(disk) { "a" }
        assertEquals(6, disk.keyIndex("a").size)
        assertEquals("section:new", disk.keyIndex("a").first { it.key.startsWith("section:") }.key)

        cache.restore()
        assertTrue(cache.librarySections().orEmpty().isEmpty())
        assertEquals("new", cache.sectionItems("new")?.single()?.ratingKey)
        // Over the byte budget: not read back, an older smaller one still is.
        assertNull(cache.sectionItems("huge"))
        assertEquals("old", cache.sectionItems("old")?.single()?.ratingKey)
        assertEquals("single", cache.mediaItem("single")?.ratingKey)
        assertNull(cache.mediaItem("unknown"))
    }

    @Test fun restoredLibrariesStayWithinTheItemBudget() = runBlocking {
        seed(
            Entry("a", "section:new", items("new"), stamp = stamp),
            Entry("a", "section:old", items("old"), stamp = stamp - 60_000),
        )
        val cache = object : PlexMediaCache() {
            override val libraryItemBudget = 1
        }
        cache.configurePersistence(disk) { "a" }
        cache.restore()
        assertEquals("new", cache.sectionItems("new")?.single()?.ratingKey)
        // Past the budget: neither the list nor its titles are kept in memory.
        assertNull(cache.sectionItems("old"))
        assertNull(cache.mediaItem("old"))
    }

    @Test fun restoreSelectionKeepsPerKindCapsAndAlwaysTheHeaders() {
        val index = (0 until 40).map { BrowseKeyInfo("section:$it", stamp = 1_000L - it, bytes = 10) } +
            BrowseKeyInfo("libraries", 1, 50) + BrowseKeyInfo("ondeck", 2, 50)
        val chosen = com.ambient.tv.data.repository.selectRestoredSnapshots(index, byteBudget = 1_000)
        assertTrue(chosen.any { it.key == "libraries" } && chosen.any { it.key == "ondeck" })
        val sections = chosen.filter { it.key.startsWith("section:") }
        assertEquals(32, sections.size)
        assertEquals("section:0", sections.first().key)
        assertEquals(chosen.sortedByDescending { it.stamp }, chosen)
        // Headers have priority, but even headers must fit within the hard disk-byte budget.
        val tight = com.ambient.tv.data.repository.selectRestoredSnapshots(index, byteBudget = 60)
        assertEquals(setOf("section:0", "ondeck"), tight.mapTo(mutableSetOf()) { it.key })
        assertEquals(60L, tight.sumOf { it.bytes })
    }

    private data class Entry(
        val scope: String, val key: String, val payload: String,
        val part: Int = 0, val stamp: Long? = null,
    )

    private suspend fun seed(vararg entries: Entry) {
        disk.read("init") // Open and migrate the production schema before seeding rows.
        context.openOrCreateDatabase("browse-display-v1.db", Context.MODE_PRIVATE, null).use { database ->
            for (entry in entries) {
                database.execSQL("INSERT INTO entries(scope,key,part,payload,bytes,stamp) VALUES(?,?,?,?,?,?)",
                    arrayOf<Any>(entry.scope, entry.key, entry.part, entry.payload, entry.payload.toByteArray().size, entry.stamp ?: stamp))
            }
        }
    }

    private fun items(key: String) = Json.encodeToString(BrowseSnapshot(items = listOf(item(key))))

    private fun item(key: String) = MediaItem(
        ratingKey = key, title = key, type = "movie", index = null, thumbUrl = null, artUrl = null,
        year = null, summary = null, tagline = null, durationMs = null, viewOffsetMs = null,
        parentTitle = null, parentRatingKey = null, grandparentTitle = null, grandparentRatingKey = null,
        contentRating = null, rating = null, studio = null,
    )
}
