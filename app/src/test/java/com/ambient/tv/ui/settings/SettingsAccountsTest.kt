package com.ambient.tv.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsAccountsTest {

    @Test fun keyStatesFollowTheStoredAndBuiltInKeys() {
        val none = AccountKeyInputs()
        AccountService.entries.forEach {
            assertEquals(it.name, AccountKeyState.MISSING, accountServiceStatus(it, none).state)
            assertNull(it.name, accountServiceStatus(it, none).account)
        }
        assertEquals(AccountKeyState.BUILT_IN, accountServiceStatus(AccountService.TMDB, AccountKeyInputs(tmdbBuiltIn = true)).state)
        assertEquals(AccountKeyState.CONFIGURED, accountServiceStatus(AccountService.TMDB, AccountKeyInputs(tmdbKey = true)).state)
        assertEquals(AccountKeyState.CONFIGURED, accountServiceStatus(AccountService.FANART, AccountKeyInputs(fanartKey = true)).state)
        assertEquals(AccountKeyState.BUILT_IN, accountServiceStatus(AccountService.THEGAMESDB,
            AccountKeyInputs(theGamesDbKey = true, theGamesDbBuiltIn = true)).state)
    }

    @Test fun openSubtitlesNeedsTheKeyForItsAccount() {
        val signedIn = accountServiceStatus(AccountService.OPENSUBTITLES, AccountKeyInputs(openSubtitlesKey = true, openSubtitlesUser = "ana"))
        assertEquals(AccountKeyState.SIGNED_IN, signedIn.state)
        assertEquals("ana", signedIn.account)
        // A user name without any key cannot search: not set up, and no account shown.
        val userOnly = accountServiceStatus(AccountService.OPENSUBTITLES, AccountKeyInputs(openSubtitlesUser = "ana"))
        assertEquals(AccountKeyState.MISSING, userOnly.state)
        assertNull(userOnly.account)
        assertEquals(AccountKeyState.BUILT_IN,
            accountServiceStatus(AccountService.OPENSUBTITLES, AccountKeyInputs(openSubtitlesKey = true, openSubtitlesBuiltIn = true)).state)
        assertEquals(AccountKeyState.CONFIGURED, accountServiceStatus(AccountService.OPENSUBTITLES, AccountKeyInputs(openSubtitlesKey = true)).state)
    }

    @Test fun screenScraperTellsAMissingOwnAccountApart() {
        assertEquals(AccountKeyState.ACCOUNT_MISSING,
            accountServiceStatus(AccountService.SCREENSCRAPER, AccountKeyInputs(screenScraperDev = true)).state)
        val own = accountServiceStatus(AccountService.SCREENSCRAPER, AccountKeyInputs(screenScraperDev = true, screenScraperUser = "player"))
        assertEquals(AccountKeyState.SIGNED_IN, own.state)
        assertEquals("player", own.account)
        // Without the developer access the user's account alone does not work.
        assertEquals(AccountKeyState.MISSING,
            accountServiceStatus(AccountService.SCREENSCRAPER, AccountKeyInputs(screenScraperUser = "player")).state)
        val achievements = accountServiceStatus(AccountService.RETROACHIEVEMENTS, AccountKeyInputs(retroAchievementsUser = "player"))
        assertEquals(AccountKeyState.SIGNED_IN, achievements.state)
        assertEquals("player", achievements.account)
    }

    @Test fun everyServiceOpensThePlaceThatKeepsItsKey() {
        assertEquals(AccountTarget(SettingsCategory.SUBTITLES, ACCOUNT_LINK_ITEM + OPEN_SUBTITLES_ITEM_KEY),
            accountServiceTarget(AccountService.OPENSUBTITLES))
        assertEquals(SettingsCategory.TRAILERS, accountServiceTarget(AccountService.TMDB).page)
        assertEquals(AccountTarget(SettingsCategory.SPOTIFY, ACCOUNT_LINK_ITEM + "spotify:account"), accountServiceTarget(AccountService.FANART))
        // Game services open their sub-page through the same search words the games settings understand.
        assertEquals(GamesSettingsPage.METADATA,
            gamesSettingsPageForSearch(accountServiceTarget(AccountService.SCREENSCRAPER).link.removePrefix(ACCOUNT_LINK_QUERY)))
        assertEquals(GamesSettingsPage.METADATA,
            gamesSettingsPageForSearch(accountServiceTarget(AccountService.THEGAMESDB).link.removePrefix(ACCOUNT_LINK_QUERY)))
        assertEquals(GamesSettingsPage.ACHIEVEMENTS,
            gamesSettingsPageForSearch(accountServiceTarget(AccountService.RETROACHIEVEMENTS).link.removePrefix(ACCOUNT_LINK_QUERY)))
        // Every target is a real page (merged pages land on their host).
        AccountService.entries.forEach { assertEquals(it.name, accountServiceTarget(it).page, settingsPageHost(accountServiceTarget(it).page)) }
    }

    @Test fun lostSignInsLeadAndAreNotCountedAsInUse() {
        val state = SettingsUiState(
            plexEnabled = true, plexConfigured = true,
            xEnabled = true, xSignedIn = false,
        )
        val sources = listOf(SettingsCategory.PLEX, SettingsCategory.JELLYFIN, SettingsCategory.X)
        assertEquals(listOf(SettingsCategory.X, SettingsCategory.PLEX, SettingsCategory.JELLYFIN), orderedAccountSources(sources, state))
        val services = listOf(
            AccountServiceStatus(AccountService.TMDB, AccountKeyState.BUILT_IN),
            AccountServiceStatus(AccountService.FANART, AccountKeyState.MISSING),
            AccountServiceStatus(AccountService.SCREENSCRAPER, AccountKeyState.ACCOUNT_MISSING),
        )
        val summary = accountsSummary(sources, services, state)
        assertEquals(3, summary.inUse)
        assertEquals(listOf(SettingsCategory.X), summary.needsSignIn)
        assertTrue(accountsSummary(sources, services, state.copy(xSignedIn = true)).needsSignIn.isEmpty())
        assertEquals(4, accountsSummary(sources, services, state.copy(xSignedIn = true)).inUse)
    }

    @Test fun theAccountsPageIsListedInTheSourcesAreaAndTheOverview() {
        assertEquals(SettingsArea.SYSTEMS, SettingsCategory.ACCOUNTS.area)
        assertTrue(SettingsCategory.ACCOUNTS in settingsOverviewPages)
        assertTrue(SettingsCategory.ACCOUNTS in settingsOverviewTilePages)
        assertTrue(settingsPageAvailable(SettingsCategory.ACCOUNTS, handheld = false))
        assertTrue(settingsPageAvailable(SettingsCategory.ACCOUNTS, handheld = true))
        assertEquals(SettingsCategory.ACCOUNTS, SettingsCategory.fromKey("accounts"))
        assertEquals(SettingsCategory.ACCOUNTS, SettingsCategory.fromKey("konten"))
        // Every listed source opens a page of its own.
        accountSources.forEach { assertTrue(it.name, it.isMediaSource()) }
    }
}
