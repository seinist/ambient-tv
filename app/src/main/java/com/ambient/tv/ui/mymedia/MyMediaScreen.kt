package com.ambient.tv.ui.mymedia

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ambient.tv.R
import com.ambient.tv.data.mymedia.MyMediaDatabase
import com.ambient.tv.data.mymedia.MyMediaRepository
import com.ambient.tv.data.mymedia.MyMediaWork
import com.ambient.tv.ui.common.BrowseStatusKind
import com.ambient.tv.ui.common.BrowseStatusPanel
import com.ambient.tv.ui.common.ContentRow
import com.ambient.tv.ui.common.ContentRowData
import com.ambient.tv.ui.common.MediaSystem
import com.ambient.tv.ui.common.MediaTileStyle
import com.ambient.tv.ui.common.PageHeader
import com.ambient.tv.ui.common.SystemPageTitle
import com.ambient.tv.ui.common.TvChip
import com.ambient.tv.ui.common.TvLazyColumn
import com.ambient.tv.ui.common.pageHeaderTop
import com.ambient.tv.ui.theme.screenGutter
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

data class MyMediaOverviewState(
    val loading: Boolean = true,
    val rows: List<ContentRowData> = emptyList(),
    val hasLibraries: Boolean = false,
    val updating: Boolean = false,
    val error: String? = null,
)

/** The overview of My Media: continue watching, new episodes and what was added per library. */
@OptIn(FlowPreview::class)
@HiltViewModel
class MyMediaOverviewViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: MyMediaRepository,
    private val database: MyMediaDatabase,
    private val work: MyMediaWork,
) : ViewModel() {
    private val mutable = MutableStateFlow(MyMediaOverviewState())
    val state: StateFlow<MyMediaOverviewState> = mutable.asStateFlow()
    private var job: Job? = null

    init {
        load()
        // A scan or a watched mark changes the rows; reload calmly instead of on every write.
        viewModelScope.launch { database.revision.drop(1).debounce(1_500).collect { load() } }
        viewModelScope.launch { work.state.collect { s -> mutable.value = mutable.value.copy(updating = s.phase != MyMediaWork.Phase.IDLE) } }
    }

    fun load() {
        job?.cancel()
        job = viewModelScope.launch {
            if (!database.exists()) { mutable.value = mutable.value.copy(loading = false, rows = emptyList(), hasLibraries = false); return@launch }
            val sections = repository.getLibrarySections().getOrElse { error ->
                mutable.value = mutable.value.copy(loading = false, error = error.message); return@launch
            }
            val rows = buildList {
                repository.getOnDeck().getOrNull().orEmpty().takeIf { it.isNotEmpty() }?.let {
                    add(ContentRowData(context.getString(R.string.home_continue_watching), it, MediaTileStyle.CONTINUE, "mymedia.continue", showDescription = false))
                }
                val episodes = sections.filter { it.type == "show" }.flatMap { section -> repository.getRecentEpisodes(section.key, ROW_LIMIT).getOrNull().orEmpty() }
                    .sortedByDescending { it.addedAt ?: 0L }.take(ROW_LIMIT)
                if (episodes.isNotEmpty()) add(ContentRowData(context.getString(R.string.home_recently_added_episodes), episodes, MediaTileStyle.EPISODE, "mymedia.episodes"))
                sections.forEach { section ->
                    val items = repository.getSectionPreview(section.key, "addedAt:desc", ROW_LIMIT).getOrNull().orEmpty()
                    if (items.isNotEmpty()) add(ContentRowData("${section.title} · ${context.getString(R.string.home_recently_added)}", items,
                        if (section.type == "artist") MediaTileStyle.POSTER else MediaTileStyle.AUTO, "mymedia.section.${section.key}"))
                }
            }
            mutable.value = mutable.value.copy(loading = false, rows = rows, hasLibraries = sections.isNotEmpty(), error = null)
        }
    }

    fun updateNow() = work.updateNow(null)

    private companion object {
        const val ROW_LIMIT = 40
    }
}

@Composable
fun MyMediaScreen(
    onItemClick: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onBack: (() -> Unit)? = null,
    viewModel: MyMediaOverviewViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsState()
    LaunchedEffect(Unit) { viewModel.load() }
    androidx.activity.compose.BackHandler(enabled = onBack != null) { onBack?.invoke() }
    Column(Modifier.fillMaxSize()) {
        PageHeader(
            Modifier.fillMaxWidth().padding(start = screenGutter(), end = screenGutter(), top = pageHeaderTop(12.dp)),
            actions = {
                if (state.hasLibraries) TvChip(text = stringResource(R.string.my_media_update_now), selected = false, icon = Icons.Filled.Refresh,
                    iconOnly = true, loading = state.updating, onClick = viewModel::updateNow)
                TvChip(text = stringResource(R.string.nav_system_settings, stringResource(R.string.my_media_title)), selected = false,
                    icon = Icons.Filled.Settings, iconOnly = true, onClick = onOpenSettings)
            },
            title = { SystemPageTitle(MediaSystem.MY_MEDIA) },
        )
        when {
            state.loading && state.rows.isEmpty() -> BrowseStatusPanel(title = stringResource(R.string.player_loading), kind = BrowseStatusKind.INFO)
            state.error != null && state.rows.isEmpty() -> BrowseStatusPanel(title = stringResource(R.string.my_media_error_generic), body = state.error,
                kind = BrowseStatusKind.ERROR, actionLabel = stringResource(R.string.home_retry), onAction = viewModel::load)
            !state.hasLibraries -> BrowseStatusPanel(title = stringResource(R.string.my_media_title), body = stringResource(R.string.my_media_intro),
                kind = BrowseStatusKind.EMPTY, actionLabel = stringResource(R.string.my_media_add_library), onAction = onOpenSettings)
            state.rows.isEmpty() -> BrowseStatusPanel(title = stringResource(R.string.my_media_overview_empty),
                body = if (state.updating) stringResource(R.string.my_media_update_notification) else null, kind = BrowseStatusKind.EMPTY,
                actionLabel = stringResource(R.string.my_media_update_now), onAction = viewModel::updateNow)
            else -> TvLazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                items(state.rows, key = { it.id }) { row ->
                    ContentRow(row = row, onItemClick = { onItemClick(it.ratingKey) })
                }
            }
        }
    }
}
