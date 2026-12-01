package com.ambient.tv.games.metadata

import com.ambient.tv.games.library.LibraryGame
import org.junit.Assert.*
import org.junit.Test

class GameMetadataPolicyTest {
    private fun game() = LibraryGame(
        fileId = "rom", folderId = "folder", sourceId = "nas", path = "Games/Original.sfc",
        filename = "Original (Europe).sfc", systemId = "snes", title = "My nickname",
        internalTitle = "SHORT ROM LABEL", size = 4096, modified = 12, favorite = false, lastPlayed = 0,
        customTitle = "My nickname", verifiedTitle = "Original (Europe)",
    )

    @Test fun obsoleteAutomaticPakTitlesCanBeRepairedOfflineWithoutOverwritingManualChoices() {
        val rom = game().copy(systemId = "quake2", filename = "pak0.pak.zip", path = "Games/baseq2/pak0.pak.zip",
            internalTitle = null, verifiedTitle = null, customTitle = null)
        val old = GameMetadata(title = "pak0", provider = GameMetadataProviderIds.LIBRETRO,
            canonicalTitle = "pak0", providerGameId = "Quake II|pak0")
        assertEquals("Quake II", correctedEngineMetadataTitle(rom, old))
        assertEquals("Quake II", correctedEngineMetadataTitle(rom, old.copy(title = "pak0.pak")))
        assertNull(correctedEngineMetadataTitle(rom, old.copy(title = "Quake II (USA)")))
        assertNull(correctedEngineMetadataTitle(rom, old.copy(matchLocked = true)))
        assertNull(correctedEngineMetadataTitle(rom, old.copy(lockedFields = setOf("title"))))
        assertNull(correctedEngineMetadataTitle(rom, old.copy(provider = GameMetadataProviderIds.SCREENSCRAPER)))
        assertNull(correctedEngineMetadataTitle(rom.copy(customTitle = "Mine"), old))
        assertNull(correctedEngineMetadataTitle(rom.copy(path = "Games/unknown/pak0.pak.zip"), old))
        val query = gameMetadataQuery(rom.copy(metadataTitle = "pak0"), old, "en", "eu", null,
            provider = GameMetadataProviderIds.LIBRETRO)
        assertEquals("Quake II", query.title)
        assertNull(query.providerGameId)
    }

    @Test fun quakeContentRootsSupplyUsefulTitlesWithoutClaimingAnExactEdition() {
        val rom = game().copy(systemId = "quake", filename = "pak0.pak", path = "Games/quake/hipnotic/pak0.pak",
            internalTitle = null, verifiedTitle = null, customTitle = null, metadataTitle = "pak0")
        val title = "Quake Mission Pack 1: Scourge of Armagon"
        val old = GameMetadata(provider = GameMetadataProviderIds.LIBRETRO,
            canonicalTitle = "pak0", providerGameId = "Quake|pak0")
        val query = gameMetadataQuery(rom, old, "en", "eu", null, provider = GameMetadataProviderIds.LIBRETRO)
        assertEquals(title, query.title)
        assertNull(query.canonicalTitle)
        assertNull(query.providerGameId)
        assertEquals(old.providerGameId, gameMetadataQuery(rom, old.copy(matchLocked = true), "en", "eu", null,
            provider = GameMetadataProviderIds.LIBRETRO).providerGameId)
        assertEquals("Quake II", gameFilenameLookupTitle("quake2", "pak0.pak.zip", "Games/baseq2/pak0.pak.zip"))
        assertEquals("Quake", gameFilenameLookupTitle("quake", "PAK0.PAK", "Games/id1/PAK0.PAK"))
        assertEquals("pak0", gameFilenameLookupTitle("quake", "pak0.pak", "Games/unknown/pak0.pak"))
        assertEquals("Custom Mod", gameFilenameLookupTitle("quake", "Custom Mod.pak", "Games/id1/Custom Mod.pak"))
    }

    @Test fun catalogFallbackUsesExactReleaseNamesAndDoesNotGuessDifferentGames() {
        val titles = listOf("Ridge Racer (Europe)", "Ridge Racer (USA)", "Ridge Racer 2 (Europe)")
        assertEquals(titles.take(2), matchingGameCatalogTitles("Ridge Racer", titles))
        assertEquals(listOf(titles.first()), matchingGameCatalogTitles("Ridge Racer (Europe)", titles))
        assertTrue(matchingGameCatalogTitles("Ridge", titles).isEmpty())
        assertTrue(matchingGameCatalogTitles("Ridge Racer (Japan)", titles).isEmpty())
        assertEquals("Mario Kart DS (Europe)", gameCatalogFilename("nds", "0123 - Mario Kart DS (Europe).nds"))
        assertEquals("1942 - Joint Strike", gameCatalogFilename("psp", "1942 - Joint Strike.iso"))
    }

    @Test fun releaseAnnotationsBeforeAndAfterTitleAreSearchOnly() {
        for (system in listOf("snes", "nds", "psp", "n64", "psx", "saturn", "gba", "c64")) {
            val name = gameCatalogFilename(system, "[Release] (Europe) Ridge Racer [!] (Rev 1).zip")
            assertEquals("Ridge Racer", gameMetadataSearchName(name))
            assertEquals(listOf("Ridge Racer (Europe)"), matchingGameCatalogTitles(name,
                listOf("Ridge Racer (Europe)", "Ridge Racer (USA)", "Ridge Racer 2 (Europe)")))
        }
        assertEquals("Game (Part II) - Adventure", gameMetadataSearchName("Game (Part II) - Adventure (USA)"))
        assertEquals("[!]", gameMetadataSearchName("[!]"))
        assertEquals("Game (The Lost Levels)", gameMetadataCatalogBase("Game (The Lost Levels) (Europe) (Rev 1)"))
        assertEquals(listOf("Ridge Racer (Europe) (Rev 1)"), matchingGameCatalogTitles(
            "[Release] (Europe) Ridge Racer [!]", listOf("Ridge Racer (Europe) (Rev 1)", "Ridge Racer (USA)")))
        assertEquals(listOf("Game (Part II)"), matchingGameCatalogTitles("Game (Part II)",
            listOf("Game (Part I)", "Game (Part II)")))
    }

    @Test fun localCatalogNamesDoNotDependOnArtworkOrClaimChecksumVerification() {
        val rom = game().copy(customTitle = null, verifiedTitle = null)
        val european = "Original (Europe)"
        val american = "Original (USA)"
        val metadata = catalogDisplayMetadata(rom, null, listOf(european))!!
        assertEquals(european, metadata.title)
        assertEquals(european, metadata.canonicalTitle)
        assertEquals("", metadata.providerGameId)
        assertFalse(metadata.matchLocked)
        val shared = catalogDisplayMetadata(rom, null, listOf(european, american))!!
        assertEquals("Original", shared.title)
        assertEquals("", shared.canonicalTitle)
        assertNull(catalogDisplayMetadata(rom, null, listOf(european, "Different Game")))
        assertNull(catalogDisplayMetadata(game(), null, listOf(european)))
        assertNull(catalogDisplayMetadata(rom, metadata.copy(matchLocked = true), listOf(american)))
        assertNull(catalogDisplayMetadata(rom, metadata.copy(lockedFields = setOf("title")), listOf(american)))
        val internalTitle = requireNotNull(rom.internalTitle)
        val guessed = GameMetadata(title = internalTitle, provider = "libretro", canonicalTitle = internalTitle)
        val corrected = catalogDisplayMetadata(rom, guessed, listOf(european))!!
        assertEquals(european, corrected.title)
        assertEquals(guessed.canonicalTitle, corrected.canonicalTitle)
    }

    @Test fun numberedDsNamesAreCleanForAutomaticLookupEvenAfterLeadingReleaseTags() {
        val rom = game().copy(systemId = "nds", filename = "[Release] 0123 - Mario Kart DS (Europe) [!].nds",
            title = "Mario Kart DS", verifiedTitle = null, customTitle = null,
            metadataTitle = "0123 - Mario Kart DS (Europe)")
        val old = GameMetadata(provider = GameMetadataProviderIds.LIBRETRO,
            canonicalTitle = "0123 - Mario Kart DS (Europe)", providerGameId = "Nintendo - Nintendo DS|0123 - Mario Kart DS (Europe)")
        val query = gameMetadataQuery(rom, old, "de", "eu", "0123ABCD", provider = GameMetadataProviderIds.LIBRETRO)
        assertEquals("Mario Kart DS", query.title)
        assertNull(query.providerGameId)
        assertNull(query.canonicalTitle)
        assertEquals("0123ABCD", query.crc32)
        assertEquals("Mario Kart DS", gameMetadataLookupTitle("nds", "[Release] 0123 - Mario Kart DS (Europe)", true))
        assertEquals("1942 - Joint Strike", gameMetadataLookupTitle("psp", "1942 - Joint Strike (USA)", true))
        assertEquals(old.providerGameId, gameMetadataQuery(rom, old.copy(matchLocked = true), "de", "eu", null,
            provider = GameMetadataProviderIds.LIBRETRO).providerGameId)
    }

    @Test fun genericPrimaryEnginePacksNeverDeferExactIdentityProbing() {
        for (system in listOf("quake", "quake2")) {
            for (file in listOf("pak0.pak", "PAK0.PAK.ZIP", "pak0.pak.7z", "pak0.pak.GZ", "folder\\pak0.pak.rar")) {
                assertTrue(file, isEnginePrimaryPack(system, file))
                assertFalse(file, hasDescriptiveGameFilename(system, file))
            }
            assertFalse(isEnginePrimaryPack(system, "pak1.pak"))
            assertFalse(isEnginePrimaryPack(system, "pak0.pak.txt"))
            assertTrue(hasDescriptiveGameFilename(system, "The Offering.pak"))
        }
        assertFalse(isEnginePrimaryPack("snes", "pak0.pak"))
    }

    @Test fun descriptiveFilenameIsPreferredAndOpaqueNamesStillNeedProbing() {
        assertEquals("Mario Kart DS", gameFilenameLookupTitle("nds", "0123 - Mario Kart DS (Europe).nds"))
        assertTrue(hasDescriptiveGameFilename("nds", "0123 - Mario Kart DS (Europe).nds"))
        assertTrue(hasDescriptiveGameFilename("psp", "1942 - Joint Strike.iso"))
        for (name in listOf("0123.nds", "ABCD1234.nds", "game_001.nds", "unknown.nds", "DEADBEEF.nds")) {
            assertFalse(name, hasDescriptiveGameFilename("nds", name))
        }
        val rom = game().copy(customTitle = null, verifiedTitle = null, metadataTitle = null)
        assertEquals("Original", gameMetadataQuery(rom, null, "en", "eu", null).title)
        assertEquals("SHORT ROM LABEL", gameMetadataQuery(rom, null, "en", "eu", null, preferInternal = true).title)
    }

    @Test fun nameOnlyLookupRequiresOneCompleteMatchingTitle() {
        val query = GameMetadataQuery("nds", "Mario Kart DS", "Mario Kart DS (Europe).nds")
        val exact = GameMetadataCandidate(GameMetadata(title = "Mario Kart DS", providerGameId = "1"))
        val different = GameMetadataCandidate(GameMetadata(title = "Mario Kart DS 2", providerGameId = "2"))
        val american = GameMetadataCandidate(GameMetadata(title = "Mario Kart DS (USA)", providerGameId = "3"))
        assertEquals(exact, uniqueGameNameCandidate(query, listOf(exact, different, american)))
        assertNull(uniqueGameNameCandidate(query, listOf(different, american)))
        assertNull(uniqueGameNameCandidate(query, listOf(exact, exact.copy(metadata = exact.metadata.copy(providerGameId = "4")))))
    }

    @Test fun filenameLookupPreservesMeaningfulParentheticalTitlesAndRejectsStaleCachedMatches() {
        val rom = game().copy(customTitle = null, verifiedTitle = null, metadataTitle = null,
            filename = "Game (The Lost Levels) (Europe).sfc")
        val query = gameMetadataQuery(rom, null, "en", "eu", null)
        assertEquals("Game (The Lost Levels)", query.title)
        assertFalse(gameMetadataMatchesQueryIdentity(GameMetadata(title = "Game (Other Levels)"), query))
        assertTrue(gameMetadataMatchesQueryIdentity(GameMetadata(title = "Game (The Lost Levels) (Europe)"), query))
        assertNull(uniqueGameNameCandidate(query, listOf(GameMetadataCandidate(
            GameMetadata(title = "Game (Other Levels)", providerGameId = "42")))))
    }

    @Test fun manualRenameNeverBecomesAutomaticSearchOrCoverIdentity() {
        val query = gameMetadataQuery(game(), null, "de", "eu", "0123ABCD")
        assertEquals("Original", query.title)
        assertEquals("Original (Europe)", query.canonicalTitle)
        assertEquals("0123ABCD", query.crc32)
        assertFalse(query.title.contains("nickname"))
    }

    @Test fun explicitRematchSearchDoesNotReuseOldHashOrPinnedGameId() {
        val old = GameMetadata(provider = "screenscraper", providerGameId = "123",
            canonicalTitle = "Original", matchLocked = true)
        val query = gameMetadataQuery(game(), old, "de", "eu", "0123ABCD", "Different game")
        assertEquals("Different game", query.title)
        assertNull(query.crc32)
        assertNull(query.canonicalTitle)
        assertNull(query.providerGameId)
    }

    @Test fun refreshKeepsProviderIdentityWhileUserMayRename() {
        val old = GameMetadata(title = "Edited", providerGameId = "42", canonicalTitle = "Database name")
        val query = gameMetadataQuery(game(), old, "en", "us", null)
        assertEquals("42", query.providerGameId)
        assertEquals("Database name", query.title)
    }

    @Test fun switchingProvidersDoesNotReuseTheirUnrelatedGameIds() {
        val old = GameMetadata(provider = GameMetadataProviderIds.THEGAMESDB, providerGameId = "42",
            canonicalTitle = "A provider display name")
        val query = gameMetadataQuery(game(), old, "en", "eu", null,
            provider = GameMetadataProviderIds.LIBRETRO)
        assertEquals("Original (Europe)", query.canonicalTitle)
        assertNull(query.providerGameId)
    }

    @Test fun loadedDatIdentityReplacesAnEarlierAutomaticLibretroGuess() {
        val old = GameMetadata(provider = GameMetadataProviderIds.LIBRETRO,
            providerGameId = "Nintendo - Super Nintendo Entertainment System|SHORT ROM LABEL",
            canonicalTitle = "SHORT ROM LABEL")
        val query = gameMetadataQuery(game(), old, "en", "eu", null,
            provider = GameMetadataProviderIds.LIBRETRO)
        assertEquals("Original (Europe)", query.canonicalTitle)
        assertNull(query.providerGameId)
        val pinned = gameMetadataQuery(game(), old.copy(matchLocked = true), "en", "eu", null,
            provider = GameMetadataProviderIds.LIBRETRO)
        assertEquals(old.canonicalTitle, pinned.canonicalTitle)
        assertEquals(old.providerGameId, pinned.providerGameId)
    }

    @Test fun lookupMissFingerprintChangesForRegionLanguageFileAndIdentity() {
        val game = game()
        val query = gameMetadataQuery(game, null, "de", "eu", null)
        val key = gameMetadataFingerprint(game, query)
        assertNotEquals(key, gameMetadataFingerprint(game, query.copy(language = "en")))
        assertNotEquals(key, gameMetadataFingerprint(game, query.copy(region = "jp")))
        assertNotEquals(key, gameMetadataFingerprint(game.copy(modified = 13), query))
        assertNotEquals(key, gameMetadataFingerprint(game, query.copy(providerGameId = "5")))
        assertNotEquals(key, gameMetadataFingerprint(game.copy(datVersion = 2), query))
        assertNotEquals(key, gameMetadataFingerprint(game.copy(verifiedTitle = "Original (USA)"), query))
    }

    @Test fun lockedFieldsAndIndependentArtworkSurviveRematch() {
        val old = GameMetadata(title = "My title", summary = "My text", year = 1991,
            provider = "screenscraper", coverUrl = "https://cdn.thegamesdb.net/selected.jpg",
            artworkProviders = mapOf("cover" to "thegamesdb"), artworkSources = mapOf("cover" to "https://thegamesdb.net/1"),
            lockedFields = setOf("title", "summary", "cover"))
        val next = GameMetadata(title = "Remote", summary = "Remote summary", year = 1992,
            provider = "libretro", coverUrl = "https://thumbnails.libretro.com/other.png", backdropUrl = "https://example.com/bg.png")
        val result = preserveGameMetadataLocks(old, next)
        assertEquals("My title", result.title)
        assertEquals("My text", result.summary)
        assertEquals(1992, result.year)
        assertEquals(old.coverUrl, result.coverUrl)
        assertEquals("thegamesdb", result.artworkProviders["cover"])
        assertEquals(next.backdropUrl, result.backdropUrl)
    }

    @Test fun choosingOneArtworkKeepsOtherFieldsAndProvenance() {
        val metadata = GameMetadata(title = "Game", provider = "screenscraper", providerGameId = "1",
            coverUrl = "https://example.com/cover.png", backdropUrl = "https://example.com/bg.png")
        val changed = metadata.withArtwork(GameArtworkKind.COVER, "https://cdn.thegamesdb.net/cover.png",
            "thegamesdb", "https://thegamesdb.net/game.php?id=2")
        assertEquals(metadata.title, changed.title)
        assertEquals(metadata.providerGameId, changed.providerGameId)
        assertEquals(metadata.backdropUrl, changed.backdropUrl)
        assertEquals("thegamesdb", changed.artworkProviders["cover"])
    }

    @Test fun sidecarPathsRejectOutsideFoldersUrlsAndTraversal() {
        assertEquals("images/Cover.png", gameSidecarRelativePath("./images/Cover.png"))
        assertEquals("images/Cover.png", gameSidecarRelativePath(".\\images\\Cover.png"))
        for (bad in listOf("../cover.png", "images/../../cover.png", "/private/cover.png",
                "file:///private/cover.png", "https://example.com/cover.png", "C:\\cover.png", "")) {
            assertNull(bad, gameSidecarRelativePath(bad))
        }
    }

    @Test fun localImportFillsMissingFieldsAndRetainsCuratedMetadata() {
        val existing = GameMetadata(title = "My name", summary = "", provider = "screenscraper", providerGameId = "123",
            canonicalTitle = "Original", matchLocked = true, lockedFields = setOf("title"))
        val imported = GameMetadata(title = "Sidecar title", summary = "Local description", year = 1993,
            provider = "local", canonicalTitle = "Sidecar title")
        val merged = mergeLocalFields(existing, imported)
        assertEquals("My name", merged.title)
        assertEquals("Local description", merged.summary)
        assertEquals("123", merged.providerGameId)
        assertEquals("Original", merged.canonicalTitle)
        assertTrue(merged.matchLocked)
        assertTrue("summary" in merged.lockedFields)
    }

    @Test fun localSidecarDoesNotImportForeignIdentityOrLockInvalidFields() {
        val existing = GameMetadata(title = "Provider", language = "ja", provider = "screenscraper",
            providerGameId = "42", canonicalTitle = "", matchLocked = true,
            coverUrl = "https://example.com/cover.png", artworkProviders = mapOf("cover" to "libretro"))
        val incoming = GameMetadata(title = "Curated", year = 9999, genres = listOf(" "),
            language = "de", provider = "local", providerGameId = "foreign", canonicalTitle = "Wrong",
            coverUrl = "https://example.com/wrong.png", lockedFields = setOf("backdrop"))
        val merged = mergeLocalFields(existing, incoming)
        assertEquals("Curated", merged.title)
        assertEquals("ja", merged.language)
        assertEquals("screenscraper", merged.provider)
        assertEquals("42", merged.providerGameId)
        assertEquals("", merged.canonicalTitle)
        assertTrue(merged.matchLocked)
        assertEquals(existing.coverUrl, merged.coverUrl)
        assertEquals(existing.artworkProviders, merged.artworkProviders)
        assertEquals(setOf("title"), merged.lockedFields)
        val new = mergeLocalFields(null, incoming)
        assertEquals("local", new.provider)
        assertEquals("", new.providerGameId)
        assertEquals("Wrong", new.canonicalTitle)
        assertNull(new.coverUrl)
        assertEquals(setOf("title"), new.lockedFields)
    }

    @Test fun curatedLocalSidecarReplacesUnlockedOnlineFieldsButNotLockedBlanks() {
        val existing = GameMetadata(title = "Online name", summary = "Online summary", year = 1990,
            developer = "", publisher = "Online publisher", lockedFields = setOf("developer"),
            provider = "screenscraper", providerGameId = "123")
        val imported = GameMetadata(title = "Curated name", summary = "Curated summary", year = 1991,
            developer = "Local developer", publisher = "", provider = "local")
        val merged = mergeLocalFields(existing, imported)
        assertEquals("Curated name", merged.title)
        assertEquals("Curated summary", merged.summary)
        assertEquals(1991, merged.year)
        assertEquals("", merged.developer)
        assertEquals("Online publisher", merged.publisher)
        assertTrue(merged.lockedFields.containsAll(setOf("title", "summary", "year", "developer")))
        assertFalse("publisher" in merged.lockedFields)
        assertEquals("123", merged.providerGameId)
    }

    @Test fun digestKeepsExistingSha256IdentityForUnicodeAndConcurrentWorkers() {
        val values = listOf("", "abc", "Pokémon", "日本語", "🎮", "title\u0000region\u0000crc32") +
            (0..127).map { "ROM-$it-" + "x".repeat(it * 3) }
        val executor = java.util.concurrent.Executors.newFixedThreadPool(4)
        try {
            val tasks = values.map { value ->
                java.util.concurrent.Callable {
                    val expected = java.security.MessageDigest.getInstance("SHA-256")
                        .digest(value.toByteArray(Charsets.UTF_8))
                        .joinToString("") { "%02x".format(it) }
                    assertEquals(expected, gameMetadataDigest(value))
                }
            }
            executor.invokeAll(tasks).forEach { it.get() }
        } finally {
            executor.shutdownNow()
        }
    }

    @Test fun combinedLocaleMatchingRetainsStrictCatalogAndPermissiveProviderRules() {
        val query = GameMetadataQuery("nds", "Game", "Game (Europe) (En).nds")
        val matching = GameMetadataCandidate(GameMetadata(title = "Game (Europe) (En)", providerGameId = "1"))
        val wrongRegion = GameMetadataCandidate(GameMetadata(title = "Game (USA) (En)", providerGameId = "2"))
        val wrongLanguage = GameMetadataCandidate(GameMetadata(title = "Game (Europe) (Fr)", providerGameId = "3"))
        val unknownLocale = GameMetadataCandidate(GameMetadata(title = "Game", providerGameId = "4"))
        val unrelated = GameMetadataCandidate(GameMetadata(title = "Game 2 (Europe) (En)", providerGameId = "5"))
        assertEquals(matching, uniqueGameNameCandidate(query, listOf(wrongRegion, matching, wrongLanguage, unrelated)))
        assertEquals(unknownLocale, uniqueGameNameCandidate(query, listOf(wrongRegion, unknownLocale, wrongLanguage)))
        assertNull(uniqueGameNameCandidate(query, listOf(matching, unknownLocale)))
        assertEquals(listOf("Game (Europe) (En) (Rev 1)"), matchingGameCatalogTitles(
            "Game (Europe) (En)", listOf("Game (Europe) (En) (Rev 1)", "Game", "Game (Europe) (Fr)", "Game (USA) (En)")))
    }
}
