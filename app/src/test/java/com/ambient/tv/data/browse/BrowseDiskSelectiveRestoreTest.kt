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
