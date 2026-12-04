package com.ambient.tv.ui.navigation

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.SmartDisplay
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.Subscriptions
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import com.ambient.tv.R
import com.ambient.tv.data.local.SystemNameOverrides
import com.ambient.tv.ui.common.AppDialog
import com.ambient.tv.ui.theme.LocalUiTokens
import com.ambient.tv.ui.common.MediaSystem
import com.ambient.tv.ui.common.OverlayLazyScrollbar
import com.ambient.tv.ui.common.SystemLogo
import com.ambient.tv.ui.common.TvActionButton
import com.ambient.tv.ui.common.TvSettingRow
import com.ambient.tv.ui.common.TvTextField
import com.ambient.tv.ui.common.noSurfaceBorder
import com.ambient.tv.ui.common.noSurfaceScale
import com.ambient.tv.ui.common.transparentSurfaceColors
import com.ambient.tv.ui.mobile.LocalHandheldUi
import com.ambient.tv.ui.sound.LocalUiSoundPlayer
import com.ambient.tv.ui.sound.rememberUiSoundAction
import com.ambient.tv.ui.theme.appControlSurface
import com.ambient.tv.ui.theme.menuFocusMotion
import com.ambient.tv.ui.common.TvLazyColumn as LazyColumn
import com.ambient.tv.util.runBestEffort

/** One editable menu entry: the systems the television sidebar and the handheld menu both list. */
internal data class MenuOrderItem(
    val id: String,
    val label: String,
    val icon: ImageVector,
    val system: MediaSystem? = null,
    /** Configured but without a menu row right now (offline, no libraries, suppressed). */
    val hidden: Boolean = false,
    /** Canonical menu name, independent of any saved custom name. */
    val defaultLabel: String = label,
    /** Its server is offline: the menu keeps the row and marks its icon with a dot. */
    val offline: Boolean = false,
)

/** Mirrors the icons the television sidebar gives each system. */
internal fun menuSystemIcon(system: MediaSystem): ImageVector = when (system) {
    MediaSystem.FILES -> Icons.Filled.Folder
    MediaSystem.TRAILERS -> Icons.Filled.Movie
    MediaSystem.YOUTUBE -> Icons.Filled.SmartDisplay
    MediaSystem.TELEGRAM -> Icons.Filled.Subscriptions
    MediaSystem.SPOTIFY, MediaSystem.RADIO -> Icons.Filled.Headphones
    MediaSystem.TVHEADEND -> Icons.Filled.Tv
    MediaSystem.IPTV -> Icons.Filled.LiveTv
    MediaSystem.ROMM, MediaSystem.MOONLIGHT -> Icons.Filled.SportsEsports
    else -> Icons.Filled.VideoLibrary
}

/**
 * The menu systems in their stored order: every configured system, regardless of whether a server
 * is currently reachable, so hiding one does not drop it out of the editor.
 */
@Composable
internal fun menuOrderItems(state: SidebarUiState): List<MenuOrderItem> {
    val items = menuOrderSystems(state).map { system ->
        MenuOrderItem(system.key, menuSystemName(system), menuSystemIcon(system), system,
            defaultLabel = menuSystemDefaultName(system), offline = system.key in state.offlineSystems)
    } + (if (state.gamesAvailable) listOf(
        MenuOrderItem(GAMES_MENU_ID, gamesMenuName(), Icons.Filled.SportsEsports,
            defaultLabel = stringResource(R.string.game_library_title)),
    ) else emptyList()) + if (state.weatherEnabled) listOf(
        MenuOrderItem(WEATHER_MENU_ID, weatherMenuName(), Icons.Filled.Cloud,
            defaultLabel = stringResource(R.string.weather_title), offline = "weather" in state.offlineSystems),
    ) else emptyList()
    return sidebarOrderedEntries(items, state.systemOrder) { it.id }
}

/**
 * Only fields the user actually changed count as edited. A field still showing the name the
 * menu last saved, the provider name or the default menu label stores no override, so opening
 * and closing the editor never turns a display label into a custom name.
 */
internal fun menuOrderRenames(
    names: Map<String, String>,
    shown: Map<String, String>,
    providers: Map<String, String>,
    defaults: Map<String, String>,
): Pair<Map<String, String>, Set<String>> {
    val edited = names.filter { (id, name) -> name.trim() != shown[id]?.trim() }.keys
    val renamed = names.filter { (id, name) ->
        id in edited && name.isNotBlank() && name.trim() != providers[id] && name.trim() != defaults[id]
    }
    return renamed to edited
}

internal fun menuOrderSystems(state: SidebarUiState): List<MediaSystem> =
    buildList {
        if (state.dlnaServers.isNotEmpty()) add(MediaSystem.DLNA)
        if (state.filesEnabled) add(MediaSystem.FILES)
        if (state.plexEnabled) add(MediaSystem.PLEX)
        if (state.jellyfinEnabled) add(MediaSystem.JELLYFIN)
        if (state.embyEnabled) add(MediaSystem.EMBY)
        if (state.trailersConfigured) add(MediaSystem.TRAILERS)
        if (state.youtubeEnabled) add(MediaSystem.YOUTUBE)
        if (state.spotifyEnabled && state.spotifyAuthorized) add(MediaSystem.SPOTIFY)
        if (state.telegramEnabled && state.telegramAuthorized) add(MediaSystem.TELEGRAM)
        if (state.radioEnabled) add(MediaSystem.RADIO)
        if (state.rommEnabled) add(MediaSystem.ROMM)
        if (state.moonlightEnabled) add(MediaSystem.MOONLIGHT)
        if (state.tvheadendEnabled) add(MediaSystem.TVHEADEND)
        if (state.liveTvSources.any { it.source.system == "iptv" }) add(MediaSystem.IPTV)
    }
        .sortedBy { state.systemOrder.indexOf(it.key).let { index -> if (index < 0) Int.MAX_VALUE else index } }

/**
 * The list looks like the menu it edits: the same icons and names, dividers as gaps, a server
 * that is offline with the menu's dot and an entry without a menu row right now dimmed. Its
 * reason is only spelled out in the detail area of the selected entry.
 *
 * Television: OK on a row lifts it; Up/Down move it one place at a time (saved at once), OK drops
 * it and Back restores the place it had. Handheld keeps the move buttons in the detail area.
 * Order and names are saved immediately, including when closing with Back. Television and handheld
 * landscape put the detail area beside the list; a portrait phone stacks it underneath.
 */
@Composable
internal fun MenuOrderDialog(
    systems: List<MenuOrderItem>,
    onApplyOrder: (List<String>) -> Unit,
    onRename: (Map<String, String>, Set<String>) -> Unit,
    onDismiss: () -> Unit,
    dividersAfter: Set<String> = emptySet(),
    onToggleDivider: ((String) -> Unit)? = null,
    /** False for a system's entries (library/sub-page names come from the source). */
    renamable: Boolean = true,
    title: String? = null,
) {
    // Each field starts with the name the menu shows; one left empty or set back to the
    // provider's name stores no override.
    val providers = systems.associate { item ->
        item.id to (item.system?.brand ?: item.defaultLabel)
    }
    val defaults = systems.associate { item -> item.id to item.defaultLabel }
    // Compare with the last saved draft, so changing a name and then restoring its original
    // value also restores persistence instead of leaving the intermediate edit behind.
    val savedNames = remember { systems.associate { it.id to it.label }.toMutableMap() }
    val names = remember { mutableStateMapOf<String, String>().apply { systems.forEach { put(it.id, it.label) } } }
    var draftOrder by remember { mutableStateOf(systems.map { it.id }) }
    val draftItems = remember(draftOrder, systems) {
        draftOrder.mapNotNull { id -> systems.find { it.id == id } }
    }
    val handheld = LocalHandheldUi.current
    fun moveDraft(id: String, delta: Int) {
        val from = draftOrder.indexOf(id)
        if (from < 0) return
        val to = (from + delta).coerceIn(0, draftOrder.lastIndex)
        if (to == from) return
        draftOrder = draftOrder.toMutableList().also {
            it.removeAt(from)
            it.add(to, id)
        }
        // Saved on change (like settings): no separate save step.
        onApplyOrder(draftOrder)
    }
    // Names are saved while typing, like every other setting (no separate save step).
    val saveNames = {
        val snapshot = names.toMap()
        val (renamed, edited) = menuOrderRenames(snapshot, savedNames, providers, defaults)
        onRename(renamed, edited)
        savedNames.putAll(snapshot)
    }
    var selectedId by remember { mutableStateOf(systems.firstOrNull()?.id) }
    val selected = draftItems.firstOrNull { it.id == selectedId } ?: draftItems.firstOrNull()
    val selectedIndex = selected?.let { draftItems.indexOf(it) } ?: -1
    // Television move mode: the lifted entry and the order to restore on Back.
    var movingId by remember { mutableStateOf<String?>(null) }
    var moveOrigin by remember { mutableStateOf<List<String>?>(null) }
    var moveOriginIndex by remember { mutableStateOf(-1) }
    val rowFocus = remember { mutableMapOf<String, FocusRequester>() }
    fun startMove(id: String) {
        moveOrigin = draftOrder
        moveOriginIndex = draftOrder.indexOf(id)
        selectedId = id
        movingId = id
    }
    fun finishMove() {
        movingId = null
        moveOrigin = null
    }
    fun cancelMove() {
        val origin = moveOrigin
        if (origin != null && origin != draftOrder) {
            draftOrder = origin
            onApplyOrder(origin)
        }
        finishMove()
    }
    val applyAndClose = {
        if (movingId != null) finishMove()
        onApplyOrder(draftOrder)
        saveNames()
        onDismiss()
    }
    val listState = rememberLazyListState()
    // Keep the lifted entry in view while it travels past the visible rows.
    LaunchedEffect(movingId, draftOrder) {
        val id = movingId ?: return@LaunchedEffect
        val index = draftOrder.indexOf(id)
        val visible = listState.layoutInfo.visibleItemsInfo
        val fullyVisible = visible.any { it.index == index && it.offset >= listState.layoutInfo.viewportStartOffset &&
            it.offset + it.size <= listState.layoutInfo.viewportEndOffset }
        if (index >= 0 && !fullyVisible) listState.animateScrollToItem((index - 1).coerceAtLeast(0))
    }
    val scrollbarContentFocus = remember { FocusRequester() }
    val stacked = com.ambient.tv.ui.mobile.isNarrowHandheldWindow()
    AppDialog(
        onDismiss = applyAndClose,
        // Back while an entry is lifted puts it back instead of closing the editor.
        onDismissRequest = { if (movingId != null) cancelMove() else applyAndClose() },
        title = title ?: stringResource(R.string.sidebar_manage_menu),
        hint = stringResource(if (renamable) R.string.sidebar_order_hint else R.string.sidebar_entry_order_hint),
        fillHeight = true,
        scrollable = false,
        widthFraction = if (handheld) null else 0.78f,
        maxWidth = if (handheld) Dp.Unspecified else 1080.dp,
        maxHeightFraction = 0.9f,
        footer = {
            TvActionButton(text = stringResource(R.string.settings_home_genre_done), onClick = applyAndClose)
        },
    ) {
        // Only the list is virtualized; the detail area belongs to the selected entry.
        val list: @Composable (Modifier) -> Unit = { listModifier ->
            Box(listModifier) {
                LazyColumn(
                    modifier = Modifier.focusRequester(scrollbarContentFocus).focusGroup().fillMaxSize().padding(end = 14.dp),
                    state = listState,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    itemsIndexed(draftItems, key = { _, item -> item.id }) { position, item ->
                        val focus = rowFocus.getOrPut(item.id) { FocusRequester() }
                        Column {
                            MenuOrderRow(
                                item = item,
                                label = names[item.id].orEmpty().ifBlank { item.label },
                                position = position + 1,
                                selected = item.id == selected?.id,
                                moving = item.id == movingId,
                                onClick = {
                                    selectedId = item.id
                                    if (!handheld && movingId == null) startMove(item.id)
                                },
                                onFocused = { if (movingId == null) selectedId = item.id },
                                onMove = { delta -> moveDraft(item.id, delta) },
                                onDrop = ::finishMove,
                                onCancel = ::cancelMove,
                                modifier = Modifier.focusRequester(focus),
                            )
                            if (item.id in dividersAfter && position < draftItems.lastIndex) {
                                Box(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 7.dp, bottom = 7.dp).height(1.dp)
                                    .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.3f)))
                            }
                        }
                    }
                }
                // OverlayLazyScrollbar stays hidden while the complete list fits and becomes
                // visible as soon as the system list needs scrolling.
                OverlayLazyScrollbar(listState, Modifier.align(Alignment.CenterEnd).fillMaxHeight(), contentFocus = scrollbarContentFocus)
            }
        }
        val detail: @Composable (Modifier) -> Unit = { detailModifier ->
            Column(
                detailModifier
                    .clip(RoundedCornerShape(LocalUiTokens.current.panelRadius))
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.55f))
                    // With the keyboard open, or on a short screen, the detail area scrolls.
                    .verticalScroll(rememberScrollState())
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (selected == null) return@Column
                val moving = movingId == selected.id
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(52.dp).clip(RoundedCornerShape(14.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .graphicsLayer { alpha = if (selected.hidden) 0.45f else 1f },
                        contentAlignment = Alignment.Center,
                    ) {
                        val mediaSystem = selected.system
                        if (mediaSystem != null) SystemLogo(mediaSystem, size = 30.dp)
                        else Icon(selected.icon, null, Modifier.size(30.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        Text(names[selected.id].orEmpty().ifBlank { selected.label }, style = MaterialTheme.typography.titleMedium,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            stringResource(R.string.sidebar_customize_position, selectedIndex + 1, draftItems.size),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (moving) {
                    MenuOrderMoveProgress(from = moveOriginIndex + 1, to = selectedIndex + 1)
                    MenuOrderKeyHint(stringResource(R.string.sidebar_moving_hint))
                    return@Column
                }
                when {
                    selected.offline -> MenuOrderStatus(Icons.Filled.CloudOff, MaterialTheme.colorScheme.error,
                        stringResource(R.string.sidebar_status_offline_title), stringResource(R.string.sidebar_status_offline_body))
                    selected.hidden -> MenuOrderStatus(Icons.Filled.Info, MaterialTheme.colorScheme.onSurfaceVariant,
                        stringResource(R.string.sidebar_status_hidden_title), stringResource(R.string.sidebar_status_hidden_body))
                }
                if (renamable) TvTextField(
                    value = names[selected.id].orEmpty(),
                    onValueChange = {
                        names[selected.id] = it.take(SystemNameOverrides.MAX_LENGTH)
                        saveNames()
                    },
                    label = stringResource(R.string.sidebar_customize_name),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                )
                if (handheld) {
                    // Touch has no lifted row: the arrows move the selected entry.
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TvActionButton(
                            text = stringResource(R.string.sidebar_move_up),
                            icon = Icons.Filled.ArrowUpward,
                            onClick = { moveDraft(selected.id, -1) },
                            modifier = Modifier.weight(1f),
                            enabled = selectedIndex > 0,
                            fillWidth = true,
                        )
                        TvActionButton(
                            text = stringResource(R.string.sidebar_move_down),
                            icon = Icons.Filled.ArrowDownward,
                            onClick = { moveDraft(selected.id, 1) },
                            modifier = Modifier.weight(1f),
                            enabled = selectedIndex >= 0 && selectedIndex < draftItems.lastIndex,
                            fillWidth = true,
                        )
                    }
                } else if (draftItems.size > 1) {
                    TvActionButton(
                        text = stringResource(R.string.sidebar_move),
                        icon = Icons.Filled.SwapVert,
                        onClick = {
                            startMove(selected.id)
                            rowFocus[selected.id]?.let { runBestEffort { it.requestFocus() } }
                        },
                        fillWidth = true,
                    )
                }
                if (onToggleDivider != null && selectedIndex in 0 until draftItems.lastIndex) {
                    TvSettingRow(
                        title = stringResource(R.string.sidebar_divider_below),
                        checked = selected.id in dividersAfter,
                        onCheckedChange = { onToggleDivider(selected.id) },
                    )
                }
                val shownName = names[selected.id].orEmpty().trim()
                if (renamable && shownName.isNotEmpty() && shownName != providers[selected.id] && shownName != defaults[selected.id]) {
                    TvActionButton(
                        text = stringResource(R.string.sidebar_name_reset, providers[selected.id] ?: selected.defaultLabel),
                        icon = Icons.Filled.Restore,
                        onClick = {
                            names[selected.id] = providers[selected.id] ?: selected.defaultLabel
                            saveNames()
                        },
                        fillWidth = true,
                    )
                }
                if (!handheld && draftItems.size > 1) {
                    MenuOrderKeyHint(stringResource(R.string.sidebar_order_keys_hint))
                }
            }
        }
        if (stacked) {
            Column(
                modifier = Modifier.fillMaxSize().focusGroup(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // The list keeps the leftover height so the detail area below stays reachable.
                list(Modifier.fillMaxWidth().weight(1f))
                detail(Modifier.fillMaxWidth().weight(1f, fill = false))
            }
        } else {
            Row(
                modifier = Modifier.fillMaxSize().focusGroup(),
                horizontalArrangement = Arrangement.spacedBy(18.dp),
                verticalAlignment = Alignment.Top,
            ) {
                list(Modifier.weight(1f).fillMaxHeight())
                detail(Modifier.widthIn(min = 280.dp, max = 360.dp).fillMaxHeight())
            }
        }
    }
}

/**
 * One entry as the menu shows it: icon (with the menu's offline dot), name and a quiet place
 * number. Selection is a filled surface (shared [appControlSurface]), never a stroke.
 */
@Composable
private fun MenuOrderRow(
    item: MenuOrderItem,
    label: String,
    position: Int,
    selected: Boolean,
    moving: Boolean,
    onClick: () -> Unit,
    onFocused: () -> Unit,
    onMove: (Int) -> Unit,
    onDrop: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val uiSounds = LocalUiSoundPlayer.current
    val activate = rememberUiSoundAction(onClick = onClick)
    val shape = RoundedCornerShape(LocalUiTokens.current.controlRadius)
    var focused by remember { mutableStateOf(false) }
    // OK that lifted the row may still be held: only a press made while moving drops it.
    var dropPressed by remember { mutableStateOf(false) }
    val content: @Composable RowScope.() -> Unit = {
        Box {
            Icon(item.icon, null, Modifier.size(20.dp),
                tint = if (moving) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
            if (item.offline) MenuOrderOfflineDot(Modifier.align(Alignment.TopEnd).offset(x = 3.dp, y = (-2).dp))
        }
        Text(label, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
            fontWeight = if (moving) FontWeight.SemiBold else null, modifier = Modifier.weight(1f))
        if (moving) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Filled.ExpandLess, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                Icon(Icons.Filled.ExpandMore, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
            }
        }
        Text(position.toString(), style = MaterialTheme.typography.labelMedium,
            color = if (moving) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f))
    }
    val rowModifier = Modifier.fillMaxWidth().sizeIn(minHeight = 44.dp)
        .appControlSurface(focused, selected = selected || moving, shape = shape, prominent = moving)
        .padding(horizontal = 14.dp, vertical = 8.dp)
    if (LocalHandheldUi.current) {
        val interactions = remember { MutableInteractionSource() }
        val pressed by interactions.collectIsPressedAsState()
        Row(
            modifier.fillMaxWidth()
                .graphicsLayer { alpha = if (item.hidden) 0.45f else 1f }
                .clip(shape)
                .clickable(interactionSource = interactions, indication = null, onClick = activate)
                .sizeIn(minHeight = 48.dp)
                .appControlSurface(false, selected = selected, shape = shape, pressed = pressed)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
        return
    }
    Surface(
        onClick = activate,
        colors = transparentSurfaceColors(),
        scale = noSurfaceScale(),
        border = noSurfaceBorder(),
        shape = ClickableSurfaceDefaults.shape(shape = shape),
        modifier = modifier
            .padding(2.dp)
            .menuFocusMotion(focused || moving, focusedScale = if (moving) 1.025f else 1.012f)
            .graphicsLayer { alpha = if (item.hidden && !moving) 0.45f else 1f }
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) { uiSounds?.playFocus(); onFocused() }
            }
            .onPreviewKeyEvent { event ->
                if (!moving) return@onPreviewKeyEvent false
                val down = event.type == KeyEventType.KeyDown
                when (event.key) {
                    Key.DirectionUp -> { if (down) onMove(-1); true }
                    Key.DirectionDown -> { if (down) onMove(1); true }
                    // The lifted entry keeps the focus until it is dropped.
                    Key.DirectionLeft, Key.DirectionRight -> true
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                        if (down) dropPressed = true
                        else if (dropPressed) { dropPressed = false; onDrop() }
                        true
                    }
                    Key.Back, Key.Escape -> { if (!down) onCancel(); true }
                    else -> false
                }
            },
    ) {
        Row(rowModifier, horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically,
            content = content)
    }
}

/** Same marker as the menu's offline dot. */
@Composable
private fun MenuOrderOfflineDot(modifier: Modifier) {
    Box(
        modifier.size(8.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surface)
            .padding(1.5.dp).clip(CircleShape).background(MaterialTheme.colorScheme.error),
    )
}

@Composable
private fun MenuOrderStatus(icon: ImageVector, tint: Color, title: String, body: String) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(LocalUiTokens.current.controlRadius))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)).padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(icon, null, Modifier.size(20.dp), tint = tint)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun MenuOrderMoveProgress(from: Int, to: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(from.toString(), style = MaterialTheme.typography.displaySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Icon(Icons.Filled.SwapVert, null, Modifier.size(26.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(to.toString(), style = MaterialTheme.typography.displaySmall, color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
private fun MenuOrderKeyHint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
