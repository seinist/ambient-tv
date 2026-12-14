package com.ambient.tv.games

import com.ambient.tv.data.files.FileEntry
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class GameDiscSourceSnapshotTest {
    @Test fun sourceIdentityAndKnownLengthMustRemainStable() {
        for (size in listOf(-1L, 0L, 1L, 4096L, 4L * 1024 * 1024 * 1024)) {
            val entry = FileEntry("nas", "disc/track.bin", "track.bin", false, size, 123L)
            val copied = if (size > 0) size else 4096L
            requireDiscSourceSnapshot(entry, entry, copied)
            for (changed in listOf(
                entry.copy(sourceId = "other"), entry.copy(path = "other/track.bin"),
                entry.copy(name = "other.bin"), entry.copy(directory = true),
                entry.copy(size = size + 1), entry.copy(modified = 124L),
            )) {
                assertThrows(IOException::class.java) { requireDiscSourceSnapshot(entry, changed, copied) }
            }
            assertThrows(IOException::class.java) { requireDiscSourceSnapshot(entry, entry, 0) }
            assertThrows(IOException::class.java) { requireDiscSourceSnapshot(entry, entry, -1) }
            if (size > 0) {
                assertThrows(IOException::class.java) { requireDiscSourceSnapshot(entry, entry, size + 1) }
                assertThrows(IOException::class.java) { requireDiscSourceSnapshot(entry, entry, size - 1) }
            }
        }
    }
}
