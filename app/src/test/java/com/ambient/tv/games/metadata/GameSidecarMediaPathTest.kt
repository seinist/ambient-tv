package com.ambient.tv.games.metadata

import org.junit.Assert.*
import org.junit.Test

class GameSidecarMediaPathTest {
    @Test fun networkMediaRequiresTheExactFolderBoundary() {
        assertEquals("EU/Game.sfc", gameSidecarMediaPath("Games/SNES/EU/Game.sfc", "Games/SNES", "Game.sfc", false))
        assertEquals("EU/Game.sfc", gameSidecarMediaPath("Games/SNES/EU/Game.sfc", "Games/SNES/", "Game.sfc", false))
        assertEquals("EU/Game.sfc", gameSidecarMediaPath("EU/Game.sfc", "", "Game.sfc", false))
        for (path in listOf("Games/SNES2/Game.sfc", "Games/OTHER/Game.sfc",
            "Game.sfc", "Games/SNES/../Game.sfc", "Games/SNES//../Game.sfc")) {
            assertNull(path, gameSidecarMediaPath(path, "Games/SNES", "Game.sfc", false))
        }
    }

    @Test fun safOpaqueIdsUseOnlyTheActualBareFilename() {
        assertEquals("EU/Game.sfc", gameSidecarMediaPath("primary:Games/EU/Game.sfc", "primary:Games", "Game.sfc", true))
        assertEquals("Game.sfc", gameSidecarMediaPath("opaque:123", "opaque:root", "Game.sfc", true))
        assertEquals("Game.sfc", gameSidecarMediaPath("opaque:123", "", "Game.sfc", true))
        assertEquals("Game.sfc", gameSidecarMediaPath("root/123", "root", "Game.sfc", true))
        for (name in listOf("../Game.sfc", "other/Game.sfc", "C:/Game.sfc", "")) {
            assertNull(name, gameSidecarMediaPath("opaque:123", "opaque:root", name, true))
        }
    }

    @Test fun removesOnlyTheFilenameExtensionNotDotsInDirectories() {
        assertEquals("EU.v1/Game", gameSidecarMediaStem("EU.v1/Game.sfc"))
        assertEquals("EU.v1/Game", gameSidecarMediaStem("EU.v1/Game"))
        assertEquals("EU.v1/Game.rev2", gameSidecarMediaStem("EU.v1/Game.rev2.sfc"))
        assertEquals("Game", gameSidecarMediaStem("Game.sfc"))
    }
}
