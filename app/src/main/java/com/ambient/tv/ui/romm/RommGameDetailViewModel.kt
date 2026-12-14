package com.ambient.tv.ui.romm

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ambient.tv.games.library.LibraryGame
import com.ambient.tv.romm.RommAccount
import com.ambient.tv.romm.RommAccountStore
import com.ambient.tv.romm.RommCatalogOwner
import com.ambient.tv.romm.withRommRequestOwner
import com.ambient.tv.romm.RommClient
import com.ambient.tv.romm.RommKeys
import com.ambient.tv.romm.RommLibrary
import com.ambient.tv.romm.RommRom
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

data class RommGameDetailUiState(
    val loading: Boolean = true,
    val game: LibraryGame? = null,
    val rom: RommRom? = null,
    val platform: String = "",
    val busy: Boolean = false,
    val error: String? = null,
)

/** A RomM game's page: the device's copy at once, the server's current details when it answers. */
@HiltViewModel
class RommGameDetailViewModel @Inject constructor(
    saved: SavedStateHandle,
    private val romm: RommLibrary,
    private val client: RommClient,
    private val accounts: RommAccountStore,
    @ApplicationContext private val context: Context,
) : ViewModel() {
    private val fileId = saved.get<String>("fileId").orEmpty()
    private val mutable = MutableStateFlow(RommGameDetailUiState())
    val state: StateFlow<RommGameDetailUiState> = mutable.asStateFlow()
    private val identity = RommKeys.parse(fileId)
    private var displayedOwner: RommCatalogOwner<RommAccount>? = null
    private var fresh: Pair<RommCatalogOwner<RommAccount>, RommRom>? = null
    private var refreshJob: Job? = null
    private var refreshGeneration = 0L

    private fun owner(): RommCatalogOwner<RommAccount>? =
        accounts.captureOwner()?.takeIf { it.serverKey == identity?.first }

    private fun retireIfChanged(owner: RommCatalogOwner<RommAccount>?) {
        if (displayedOwner != owner) {
            displayedOwner = owner
            ++refreshGeneration
            refreshJob?.cancel()
            fresh = null
            mutable.value = RommGameDetailUiState(loading = owner != null)
        } else if (owner == null && mutable.value.loading) {
            mutable.value = RommGameDetailUiState(loading = false)
        }
    }

    private fun publish(owner: RommCatalogOwner<RommAccount>, block: () -> Unit): Boolean =
        displayedOwner == owner && accounts.publishIfCurrent(owner, block)

    init {
        viewModelScope.launch {
            combine(romm.state, accounts.changes) { _, _ -> Unit }.collectLatest {
                val owner = owner()
                retireIfChanged(owner)
                if (owner != null) reload(owner)
            }
        }
        refresh()
    }

    private suspend fun reload(owner: RommCatalogOwner<RommAccount>) {
        val captured = fresh
        val (game, rom, platform) = withContext(Dispatchers.IO) {
            val rom = captured?.takeIf { it.first == owner }?.second ?: romm.rom(fileId)
            Triple(romm.game(fileId), rom, rom?.let { romm.platform(it.platformId)?.title }.orEmpty())
        }
        // A slower cached projection cannot overwrite a newer fresh detail.
        if (fresh == captured) publish(owner) {
            mutable.update { it.copy(loading = false, game = game, rom = rom, platform = platform) }
        }
    }

    /** Current summary and details from the server; the device's copy stays when it does not answer. */
    fun refresh() {
        val owner = owner()
        retireIfChanged(owner)
        if (owner == null) return
        val romId = identity?.second ?: return
        val generation = ++refreshGeneration
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            if (!publish(owner) { mutable.update { it.copy(busy = true, error = null) } }) return@launch
            try {
                val result = withRommRequestOwner(owner.revision, accounts.changes, {
                    if (!accounts.isCurrent(owner)) throw CancellationException("RomM account changed")
                }) { client.rom(owner.account, romId) }
                if (generation == refreshGeneration && publish(owner) { fresh = owner to result }) reload(owner)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (generation == refreshGeneration) publish(owner) {
                    mutable.update { it.copy(error = rommErrorMessage(context, error)) }
                }
            } finally {
                if (generation == refreshGeneration) publish(owner) {
                    mutable.update { it.copy(busy = false) }
                }
            }
        }
    }

    fun favorite() {
        val owner = owner()?.takeIf { it == displayedOwner } ?: return
        val game = mutable.value.game ?: return
        viewModelScope.launch(Dispatchers.IO) {
            if (accounts.isCurrent(owner)) romm.setFavorite(game.fileId, !game.favorite)
        }
    }

    fun screenshots(): List<String> {
        val owner = owner()?.takeIf { it == displayedOwner } ?: return emptyList()
        val rom = mutable.value.rom ?: return emptyList()
        return romm.screenshotUrls(owner.account, rom).takeIf { accounts.isCurrent(owner) }.orEmpty()
    }
}
