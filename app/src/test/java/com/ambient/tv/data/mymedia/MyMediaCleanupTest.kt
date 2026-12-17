package com.ambient.tv.data.mymedia

import com.ambient.tv.data.files.FileEntry
import com.ambient.tv.data.files.FileListing
import com.ambient.tv.data.mymedia.maintenance.LibraryCleaner
import com.ambient.tv.data.mymedia.scan.MyMediaScanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MyMediaCleanupTest {
    @Test fun genericExtrasRequireACompleteSingleTitleFolder() {
        val movie = FileEntry("usb", "films/A.mkv", "A.mkv", false)
        val trailer = FileEntry("usb", "films/trailer.mp4", "trailer.mp4", false)
        val other = FileEntry("usb", "films/B.mkv", "B.mkv", false)
        val folder = MyMediaRepository.TitleFolder("usb", "films", movieFiles = mapOf(movie.path to movie.name))
        val single = FileListing(listOf(movie, trailer), more = false)
        assertTrue(folder.dedicated(single))
        assertFalse(folder.dedicated(single.copy(more = true)))
        assertFalse(folder.dedicated(single.copy(entries = single.entries + other)))
        assertFalse(folder.dedicated(single.copy(entries = listOf(trailer))))
        assertFalse(folder.copy(root = true).dedicated(single))
    }

    @Test fun incompleteDirectoryNeverConfirmsDeletion() {
        val file = FileEntry("usb", "primary:Media/2025:film.mkv", "film.mkv", false)
        assertNull(LibraryCleaner.completePaths(FileListing(listOf(file), more = true)))
        assertEquals(setOf(file.path), LibraryCleaner.completePaths(FileListing(listOf(file), more = false)))
    }

    @Test fun partialRootCoversBothRelativeAndSafChildren() {
        assertTrue(MyMediaScanner.isBelow("", "A/Film.mkv"))
        assertTrue(MyMediaScanner.isBelow("primary:", "primary:A/Film.mkv"))
    }
}
