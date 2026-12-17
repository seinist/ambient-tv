package com.ambient.tv.data.mymedia

import com.ambient.tv.data.files.FileEntry
import com.ambient.tv.data.files.FileListing
import com.ambient.tv.data.mymedia.maintenance.LibraryCleaner
import com.ambient.tv.data.mymedia.scan.MyMediaScanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MyMediaCleanupTest {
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
