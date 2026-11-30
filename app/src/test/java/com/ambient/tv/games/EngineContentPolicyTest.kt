package com.ambient.tv.games

import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class EngineContentPolicyTest {
    @Test fun onlyDedicatedQuakeRootsAreAllowed() {
        assertNull(engineContentRoot("quake", "ROMs"))
        assertNull(engineContentRoot("quake2", "Downloads"))
        assertEquals("id1", engineContentRoot("quake", "Quake"))
        assertEquals("hipnotic", engineContentRoot("quake", "HIPNOTIC"))
        assertEquals("baseq2", engineContentRoot("quake2", "Quake II"))
        assertTrue(engineContentDirectoryAllowed("quake", "maps"))
        assertFalse(engineContentDirectoryAllowed("quake", "Nintendo DS"))
        assertFalse(engineContentDirectoryAllowed("doom", "textures"))
        assertTrue(engineContentFileAllowed("quake", "pak0.pak"))
        assertTrue(engineContentFileAllowed("quake2", "tris.md2"))
        assertFalse(engineContentFileAllowed("quake", "game.nds"))
        assertFalse(engineContentFileAllowed("quake", "game.dll"))
    }

    @Test fun nestedQuakeAssetsRemainInsideApprovedRoots() {
        for (system in listOf("quake", "quake2")) {
            for ((root, nested) in listOf("sound" to "weapons", "players" to "male",
                "textures" to "e1m1", "maps" to "mission")) {
                assertTrue(engineContentDirectoryAllowed(system, root, 0))
                assertFalse(engineContentDirectoryAllowed(system, nested, 0))
                assertTrue(engineContentDirectoryAllowed(system, nested, 1))
                // collect() must still visit an over-depth child so it can reject the tree.
                assertTrue(engineContentDirectoryAllowed(system, nested, 8))
            }
            assertFalse(engineContentDirectoryAllowed(system, "ROMs", 0))
            assertFalse(engineContentFileAllowed(system, "unrelated.nds"))
            assertFalse(engineContentFileAllowed(system, "game.dll"))
        }
        assertFalse(engineContentDirectoryAllowed("doom", "weapons", 1))
        assertFalse(engineContentDirectoryAllowed("unknown", "maps", 0))
        assertFalse(engineContentDirectoryAllowed("unknown", "weapons", 1))
    }

    @Test fun aChangingSourceCannotCompleteItsCacheManifest() {
        requireEngineContentSize(100, 100)
        requireEngineContentSize(0, 0)
        for (size in listOf(99L, 101L, -1L)) {
            try {
                requireEngineContentSize(100, size)
                fail("accepted inconsistent size: $size")
            } catch (_: IOException) { }
        }
    }
}
