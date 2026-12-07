package com.ambient.tv.ui.romm

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ambient.tv.games.library.GameLibraryRepository
import com.ambient.tv.games.library.LibraryGame
import com.ambient.tv.romm.RommAccount
import com.ambient.tv.romm.RommAccountStore
import com.ambient.tv.romm.RommCatalogOwner
import com.ambient.tv.romm.RommAuthException
import com.ambient.tv.romm.RommLibrary
import com.ambient.tv.romm.RommMenuPlatform
import com.ambient.tv.ui.games.GameLibraryUiState
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

data class RommLibraryUiState(
    /** The shared game library state, so header, chips, sort bar and view panel are the same ones. */
    val library: GameLibraryUiState = GameLibraryUiState(),
    val platforms: List<RommMenuPlatform> = emptyList(),
    val signedIn: Boolean = false,
    val hasCatalog: Boolean = false,
    /** Showing the device's copy because the server did not answer (or its machine is offline). */
    val offline: Boolean = false,
    /** The machine RomM runs on is known to be offline (shared with the other servers on it). */
    val serverOffline: Boolean = false,
    val signInRejected: Boolean = false,
    val error: String? = null,
)

/**
 * The RomM library in the game library's look: grid, list and rows, sort and title options are the
 * same settings the local games use. Opening it reads the server again when the copy is old.
 */
@HiltViewModel
class RommLibraryViewModel @Inject constructor(
    private val romm: RommLibrary,
    private val accounts: RommAccountStore,
    private val gameLibrary: GameLibraryRepository,
    private val hosts: com.ambient.tv.connectivity.HostConnectivity,
    @ApplicationContext private val context: Context,
) : ViewModel() {
    private val mutable = MutableStateFlow(RommLibraryUiState())
    val state: StateFlow<RommLibraryUiState> = mutable.asStateFlow()
    private val section = MutableStateFlow("all")
    private val query = MutableStateFlow("")
    private var displayedOwner: RommCatalogOwner<RommAccount>? = null
    private var refreshGeneration = 0L

    private fun retireIfChanged(owner: RommCatalogOwner<RommAccount>?) {
        if (displayedOwner == owner) return
        displayedOwner = owner
        refreshGeneration++
        mutable.update { current ->
            current.copy(library = current.library.copy(games = emptyList(), busy = false, ready = owner == null),
                platforms = emptyList(), signedIn = owner != null, hasCatalog = false,
                offline = false, signInRejected = false, error = null)
        }
    }

    private fun publish(owner: RommCatalogOwner<RommAccount>, block: () -> Unit): Boolean =
        displayedOwner == owner && accounts.publishIfCurrent(owner, block)

    init {
        viewModelScope.launch {
            combine(romm.state, gameLibrary.revisions, accounts.changes, section, query) { _, _, _, section, query -> section to query }
                .collectLatest { (section, query) -> reload(section, query) }
        }
        // Like the other server pages: an offline machine shows in the page header, nowhere else.
        viewModelScope.launch {
            hosts.states.collect {
                val offline = hosts.health(HOST_SYSTEM) == com.ambient.tv.connectivity.HostHealth.OFFLINE
                mutable.update { state -> state.copy(serverOffline = offline) }
            }
        }
        viewModelScope.launch {
            accounts.changes.collectLatest {
                val owner = accounts.captureOwner() ?: return@collectLatest
                val stale = com.ambient.tv.romm.rommCatalogRefreshNeeded(
                    owner, accounts::isCurrent,
                    { pinned -> withContext(Dispatchers.IO) { romm.catalogFor(pinned)?.fetchedAt } },
                    System::currentTimeMillis, STALE_AFTER_MS,
                )
                if (stale) refresh(owner)
            }
        }
    }

    private suspend fun reload(section: String, query: String) {
        val owner = accounts.captureOwner()
        retireIfChanged(owner)
        val sort = gameLibrary.sortKey()
        val descending = gameLibrary.sortDescending()
        val titleStyle = gameLibrary.titleStyle()
        val snapshot = if (owner == null) null else withContext(Dispatchers.IO) {
            romm.browseSnapshot(owner, section, query, sort, descending, titleStyle)
        }
        fun update() {
            if (this.section.value != section || this.query.value != query) return
            val libraryState = romm.state.value.takeIf { owner != null &&
                it.serverKey == owner.serverKey && it.ownerRevision == owner.revision }
            val busy = libraryState?.refreshing == true
            val hasCatalog = snapshot?.hasCatalog == true
            mutable.update { current ->
                current.copy(
                    library = current.library.copy(
                        games = snapshot?.games.orEmpty(),
                        section = section,
                        query = query,
                        view = gameLibrary.viewStyle(section),
                        gridColumns = gameLibrary.gridColumns(section),
                        listRows = gameLibrary.listRows(),
                        titleStyle = titleStyle,
                        sortKey = sort,
                        sortDescending = descending,
                        busy = busy,
                        ready = hasCatalog || !busy,
                    ),
                    platforms = snapshot?.platforms.orEmpty(),
                    signedIn = owner != null,
                    hasCatalog = hasCatalog,
                )
            }
        }
        if (owner == null) {
            if (accounts.captureOwner() == null && displayedOwner == null) update()
        } else if (snapshot != null) publish(owner, ::update)
    }

    fun section(value: String) {
        section.value = value
    }

    fun query(value: String) {
        query.value = value
    }

    /** Reads the server again; the copy on this device stays when it does not answer. */
    fun refresh() {
        val owner = accounts.captureOwner()
        if (owner == null) {
            retireIfChanged(null)
            return
        }
        refresh(owner)
    }

    private fun refresh(owner: RommCatalogOwner<RommAccount>) {
        // The IO age check may have raced another account change. Never retag it.
        if (!accounts.publishIfCurrent(owner) { retireIfChanged(owner) }) return
        val generation = ++refreshGeneration
        viewModelScope.launch {
            if (!publish(owner) { mutable.update { it.copy(error = null) } }) return@launch
            try {
                romm.refresh(owner)
                if (generation == refreshGeneration) publish(owner) {
                    mutable.update { it.copy(offline = false, signInRejected = false, error = null) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (generation == refreshGeneration) publish(owner) {
                    mutable.update { it.copy(
                        offline = error !is RommAuthException,
                        signInRejected = error is RommAuthException,
                        error = rommErrorMessage(context, error),
                        library = it.library.copy(ready = true),
                    ) }
                }
            }
        }
    }

    fun favorite(game: LibraryGame) {
        viewModelScope.launch(Dispatchers.IO) { romm.setFavorite(game.fileId, !game.favorite) }
    }

    // The local library's view settings: the same grid, list and sort for every game.
    fun view(value: String) = gameLibrary.setViewStyle(value, section.value)
    fun gridColumns(value: Int) = gameLibrary.setGridColumns(value, section.value)
    fun listRows(value: Int) = gameLibrary.setListRows(value)
    fun titleStyle(value: String) = gameLibrary.setTitleStyle(value)
    fun sort(value: String) = gameLibrary.setSortKey(value)
    fun sortDescending(value: Boolean) = gameLibrary.setSortDescending(value)

    private companion object {
        const val STALE_AFTER_MS = 10 * 60 * 1000L
        const val HOST_SYSTEM = "romm"
    }
}
