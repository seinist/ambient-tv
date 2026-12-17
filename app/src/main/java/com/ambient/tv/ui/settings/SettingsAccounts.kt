package com.ambient.tv.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.VideogameAsset
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ambient.tv.R
import com.ambient.tv.data.local.BuiltInKeys
import com.ambient.tv.data.local.TokenStore
import com.ambient.tv.ui.mobile.LocalHandheldUi
import com.ambient.tv.ui.common.StatusTone

/*
 * Accounts & keys: one page that lists every sign-in and access key the app can use, what each
 * is for and its state. The accounts stay where they belong in context (the source's page, the
 * subtitle page, the games settings): every row opens that place, so nothing is kept twice.
 */

/** Sources that sign in to an account or a server (other sources need none). */
internal val accountSources = listOf(
    SettingsCategory.PLEX, SettingsCategory.JELLYFIN, SettingsCategory.EMBY, SettingsCategory.TVHEADEND,
    SettingsCategory.YOUTUBE, SettingsCategory.SPOTIFY, SettingsCategory.TELEGRAM, SettingsCategory.X,
    SettingsCategory.ROMM, SettingsCategory.MOONLIGHT, SettingsCategory.FILES,
)

/** Services that need the user's own key or account; each lives in the page it serves. */
internal enum class AccountService(
    /** The service's own name, the same in every language. */
    val title: String,
    val useRes: Int,
    val icon: ImageVector,
) {
    OPENSUBTITLES("OpenSubtitles", R.string.accounts_use_opensubtitles, Icons.Filled.Subtitles),
    TMDB("TMDB", R.string.accounts_use_tmdb, Icons.Filled.Movie),
    FANART("fanart.tv", R.string.accounts_use_fanart, Icons.Filled.Image),
    SCREENSCRAPER("ScreenScraper", R.string.accounts_use_game_metadata, Icons.Filled.VideogameAsset),
    THEGAMESDB("TheGamesDB", R.string.accounts_use_game_metadata, Icons.Filled.SportsEsports),
    RETROACHIEVEMENTS("RetroAchievements", R.string.accounts_use_retroachievements, Icons.Filled.EmojiEvents),
}

/** State of one service's key or account. */
internal enum class AccountKeyState(val labelRes: Int, val tone: StatusTone?) {
    BUILT_IN(R.string.accounts_state_built_in, StatusTone.OK),
    SIGNED_IN(R.string.settings_source_signed_in, StatusTone.OK),
    CONFIGURED(R.string.settings_source_configured, StatusTone.OK),
    /** ScreenScraper: the app's developer access is there, the user's own account (quota) is not. */
    ACCOUNT_MISSING(R.string.accounts_state_account_missing, StatusTone.INFO),
    MISSING(R.string.settings_source_not_configured, null),
}

/** What the stored keys say; read from [TokenStore] and the built-in keys of a private build. */
internal data class AccountKeyInputs(
    val openSubtitlesKey: Boolean = false,
    val openSubtitlesBuiltIn: Boolean = false,
    val openSubtitlesUser: String? = null,
    val tmdbKey: Boolean = false,
    val tmdbBuiltIn: Boolean = false,
    val fanartKey: Boolean = false,
    val fanartBuiltIn: Boolean = false,
    val screenScraperDev: Boolean = false,
    val screenScraperBuiltIn: Boolean = false,
    val screenScraperUser: String? = null,
    val theGamesDbKey: Boolean = false,
    val theGamesDbBuiltIn: Boolean = false,
    val retroAchievementsUser: String? = null,
) {
    companion object {
        fun from(tokens: TokenStore): AccountKeyInputs {
            val games = tokens.gameMetadataCredentials()
            return AccountKeyInputs(
                openSubtitlesKey = !tokens.openSubtitlesApiKey.isNullOrBlank(),
                openSubtitlesBuiltIn = BuiltInKeys.openSubtitlesApiKey != null,
                openSubtitlesUser = tokens.openSubtitlesUsername?.takeIf(String::isNotBlank),
                tmdbKey = !tokens.tmdbApiKey.isNullOrBlank(),
                tmdbBuiltIn = BuiltInKeys.tmdbApiKey != null,
                fanartKey = !tokens.fanartApiKey.isNullOrBlank(),
                fanartBuiltIn = BuiltInKeys.fanartApiKey != null,
                screenScraperDev = games.screenScraperReady,
                screenScraperBuiltIn = BuiltInKeys.screenScraper != null,
                screenScraperUser = games.screenScraperUser?.takeIf { it.isNotBlank() && !games.screenScraperPassword.isNullOrBlank() },
                theGamesDbKey = games.theGamesDbReady,
                theGamesDbBuiltIn = BuiltInKeys.theGamesDbApiKey != null,
                retroAchievementsUser = tokens.retroAchievementsUser?.takeIf { it.isNotBlank() && !tokens.retroAchievementsToken.isNullOrBlank() },
            )
        }
    }
}

/** A service's state and the account it is signed in with, if any. */
internal data class AccountServiceStatus(val service: AccountService, val state: AccountKeyState, val account: String? = null)

internal fun accountServiceStatus(service: AccountService, inputs: AccountKeyInputs): AccountServiceStatus = when (service) {
    AccountService.OPENSUBTITLES -> AccountServiceStatus(service, when {
        // A key alone searches; the account adds the download quota.
        inputs.openSubtitlesUser != null && inputs.openSubtitlesKey -> AccountKeyState.SIGNED_IN
        inputs.openSubtitlesBuiltIn -> AccountKeyState.BUILT_IN
        inputs.openSubtitlesKey -> AccountKeyState.CONFIGURED
        else -> AccountKeyState.MISSING
    }, inputs.openSubtitlesUser.takeIf { inputs.openSubtitlesKey })
    AccountService.TMDB -> AccountServiceStatus(service, keyState(inputs.tmdbBuiltIn, inputs.tmdbKey))
    AccountService.FANART -> AccountServiceStatus(service, keyState(inputs.fanartBuiltIn, inputs.fanartKey))
    AccountService.SCREENSCRAPER -> AccountServiceStatus(service, when {
        !inputs.screenScraperDev -> AccountKeyState.MISSING
        inputs.screenScraperUser != null -> AccountKeyState.SIGNED_IN
        else -> AccountKeyState.ACCOUNT_MISSING
    }, inputs.screenScraperUser.takeIf { inputs.screenScraperDev })
    AccountService.THEGAMESDB -> AccountServiceStatus(service, keyState(inputs.theGamesDbBuiltIn, inputs.theGamesDbKey))
    AccountService.RETROACHIEVEMENTS -> AccountServiceStatus(service,
        if (inputs.retroAchievementsUser != null) AccountKeyState.SIGNED_IN else AccountKeyState.MISSING, inputs.retroAchievementsUser)
}

private fun keyState(builtIn: Boolean, stored: Boolean) = when {
    builtIn -> AccountKeyState.BUILT_IN
    stored -> AccountKeyState.CONFIGURED
    else -> AccountKeyState.MISSING
}

/** Where a service's key is kept: the page, and the row or sub-page it lands on there. */
internal data class AccountTarget(val page: SettingsCategory, val link: String)

internal fun accountServiceTarget(service: AccountService): AccountTarget = when (service) {
    AccountService.OPENSUBTITLES -> AccountTarget(SettingsCategory.SUBTITLES, ACCOUNT_LINK_ITEM + OPEN_SUBTITLES_ITEM_KEY)
    AccountService.TMDB -> AccountTarget(SettingsCategory.TRAILERS, "accounts")
    AccountService.FANART -> AccountTarget(SettingsCategory.SPOTIFY, ACCOUNT_LINK_ITEM + "spotify:account")
    AccountService.SCREENSCRAPER, AccountService.THEGAMESDB -> AccountTarget(SettingsCategory.GAMES, ACCOUNT_LINK_QUERY + "metadata")
    AccountService.RETROACHIEVEMENTS -> AccountTarget(SettingsCategory.GAMES, ACCOUNT_LINK_QUERY + "achievement")
}

/** Item key of the OpenSubtitles account on the subtitles page. */
internal const val OPEN_SUBTITLES_ITEM_KEY = "subtitles:opensubtitles"
/** A link that lands on a row of the target page ("item:<key>"). */
internal const val ACCOUNT_LINK_ITEM = "item:"
/** A link that opens a sub-page by its search word ("query:<word>"), as the games settings do. */
internal const val ACCOUNT_LINK_QUERY = "query:"

/** Services this build and device can use: their page exists (Spotify and the games are optional). */
internal fun offeredAccountServices(handheld: Boolean): List<AccountService> = AccountService.entries.filter { service ->
    val page = accountServiceTarget(service).page
    settingsPageAvailable(page, handheld) &&
        // Game services only once games can be played (the page alone may only offer the engine).
        (page != SettingsCategory.GAMES || com.ambient.tv.modules.SystemModuleAvailability.libretroOffered)
}

/** Sources with an account this build and device offer. */
internal fun offeredAccountSources(handheld: Boolean): List<SettingsCategory> =
    accountSources.filter { settingsPageAvailable(it, handheld) }

/**
 * A source whose sign-in was lost while it is switched on: Spotify without its authorization,
 * X without its session. Other sources are on by default or need no account to be useful.
 */
internal fun accountSourceNeedsSignIn(category: SettingsCategory, state: SettingsUiState): Boolean = when (category) {
    SettingsCategory.SPOTIFY -> state.spotifyEnabled && !state.spotifyWebAuthorized
    SettingsCategory.X -> state.xEnabled && !state.xSignedIn
    else -> false
}

/** Set-up sources first (problems leading), then the others; services keep their order. */
internal fun orderedAccountSources(sources: List<SettingsCategory>, state: SettingsUiState): List<SettingsCategory> =
    sources.sortedBy { category ->
        when {
            accountSourceNeedsSignIn(category, state) -> 0
            sourceConfigured(category, state) -> 1
            else -> 2
        }
    }

/** Counts for the overview tile: accounts in use and the sources that need a new sign-in. */
internal data class AccountsSummary(val inUse: Int, val needsSignIn: List<SettingsCategory>)

internal fun accountsSummary(sources: List<SettingsCategory>, services: List<AccountServiceStatus>, state: SettingsUiState) =
    AccountsSummary(
        inUse = sources.count { sourceConfigured(it, state) && !accountSourceNeedsSignIn(it, state) } +
            services.count { it.state != AccountKeyState.MISSING },
        needsSignIn = sources.filter { accountSourceNeedsSignIn(it, state) },
    )

/** The Accounts & keys page: sources with an account, services with a key, services without one. */
internal fun LazyListScope.accountsItems(state: SettingsUiState, services: List<AccountServiceStatus>, sources: List<SettingsCategory>) {
    item(key = "accounts:intro") { com.ambient.tv.ui.common.SettingsHint(stringResource(R.string.accounts_intro)) }
    item(key = "accounts:sources-title") { SettingsSubheader(stringResource(R.string.accounts_section_sources)) }
    accountCardRows("accounts:source", orderedAccountSources(sources, state)) { category, modifier ->
        val system = settingsSystem(category)
        val needsSignIn = accountSourceNeedsSignIn(category, state)
        val status = if (needsSignIn) stringResource(R.string.accounts_state_sign_in_again) else settingsPageSummary(category, state)
        val tone = when {
            needsSignIn -> StatusTone.WARNING
            sourceConfigured(category, state) -> StatusTone.OK
            else -> null
        }
        val open = LocalOpenSettingsPage.current
        SettingsSourceCard(system, settingsCategoryTitle(category),
            detail = system?.let { stringResource(com.ambient.tv.ui.setup.setupSystemDescriptionRes(it)) },
            status = status, tone = tone, modifier = modifier) { open(category, "accounts") }
    }
    item(key = "accounts:services-title") { SettingsSubheader(stringResource(R.string.accounts_section_services)) }
    accountCardRows("accounts:service", services) { status, modifier ->
        val open = LocalOpenSettingsPage.current
        val label = stringResource(status.state.labelRes)
        SettingsSourceCard(null, status.service.title,
            detail = stringResource(status.service.useRes),
            status = status.account?.let { "$label · $it" } ?: label,
            tone = status.state.tone, modifier = modifier, icon = status.service.icon) {
            val target = accountServiceTarget(status.service)
            open(target.page, target.link)
        }
    }
    item(key = "accounts:without") {
        com.ambient.tv.ui.common.SettingsHint(stringResource(R.string.accounts_without_account))
    }
}

/** Cards two by two on the TV, one per row on the phone; each row a list item of its own. */
private fun <T> LazyListScope.accountCardRows(prefix: String, entries: List<T>, card: @Composable (T, Modifier) -> Unit) {
    val rows = entries.chunked(2)
    items(rows.size, key = { index -> "$prefix:$index" }) { index ->
        val handheld = LocalHandheldUi.current
        val row = rows[index]
        if (handheld) {
            androidx.compose.foundation.layout.Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { card(it, Modifier.fillMaxWidth()) }
            }
        } else Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            row.forEach { card(it, Modifier.weight(1f).fillMaxHeight()) }
            repeat(2 - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}
