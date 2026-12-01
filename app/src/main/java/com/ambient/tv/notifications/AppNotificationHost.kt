package com.ambient.tv.notifications

import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Login
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.ambient.tv.R
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.ui.common.MediaSystem
import com.ambient.tv.ui.home.UnreachableServerViewModel
import com.ambient.tv.ui.common.SystemLogo
import com.ambient.tv.ui.common.systemName
import com.ambient.tv.ui.mobile.LocalHandheldUi
import com.ambient.tv.ui.performance.LocalPerformanceProfile
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

private object NotificationWindows {
    val dialogs = mutableStateListOf<Any>()
}

/** Ordinary notices and the shared connection session have one presentation owner. */
@Composable
fun AppNotificationHost(
    dialog: Boolean = false,
    hidden: Boolean = false,
    playback: Boolean = false,
    autoFocusWake: Boolean = false,
    wakeFocus: TvWakeFocusState = remember { TvWakeFocusState() },
    onWakeNavigateToSidebar: () -> Boolean = { false },
    onWakeFocusReleased: () -> Unit = {},
    statusUiState: ConnectionStatusUiState = remember { ConnectionStatusUiState() },
    handheldBottomInset: androidx.compose.ui.unit.Dp = 0.dp,
    onCancelConnection: ((AppNotice) -> Unit)? = null,
    onRetryConnection: ((AppNotice) -> Unit)? = null,
    canRetryConnection: ((AppNotice) -> Boolean)? = null,
) {
    val window = remember { Any() }
    DisposableEffect(dialog) {
        if (dialog) NotificationWindows.dialogs.add(window)
        onDispose { NotificationWindows.dialogs.remove(window) }
    }
    val ownsPresentation = if (dialog) NotificationWindows.dialogs.lastOrNull() === window
        else NotificationWindows.dialogs.isEmpty()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val accessibility = LocalAccessibilityManager.current
    val presenting by rememberUpdatedState(!hidden)
    val playing by rememberUpdatedState(playback)
    val displayDuration = rememberNotificationDisplayDuration()
    val currentDisplayDuration by rememberUpdatedState(displayDuration)
    if (!dialog) {
        LaunchedEffect(lifecycle, accessibility) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    AppNotifications.store.state.first {
                        it.pending.isNotEmpty() || it.visible.isNotEmpty() ||
                            it.connectivity.working || it.connectivity.visible
                    }
                    val longTimeout = accessibility?.calculateRecommendedTimeoutMillis(7_000, true, true, true) ?: 7_000
                    val shortTimeout = accessibility?.calculateRecommendedTimeoutMillis(3_000, true, true, true) ?: 3_000
                    AppNotifications.store.tick(
                        presenting && currentDisplayDuration.enabled,
                        playing,
                        // Off hides routine notices, but must not erase the live connection session.
                        (if (currentDisplayDuration.enabled) currentDisplayDuration.timeoutScale else 1f) *
                            maxOf(1f, longTimeout.toFloat() / 7_000, shortTimeout.toFloat() / 3_000),
                    )
                    delay(100)
                }
            }
        }
    }
    val notices = AppNotifications.store.state
    val presentation = remember(notices) { notices.map { it.visible to it.connectivity }.distinctUntilChanged() }
    // Pending/history-only changes cannot alter the visible overlay or its focus targets.
    val snapshot by presentation.collectAsState(initial = notices.value.let { it.visible to it.connectivity })
    val status = snapshot.second
    val visible = if (ownsPresentation && !hidden && displayDuration.enabled) snapshot.first else emptyList()
    val queuedOthers = visible.filterNot { it.notice.kind in CONNECTIVITY_KINDS }
    val reduced = LocalPerformanceProfile.current.reducedEffects || rememberAnimationsDisabled()
    val handheld = LocalHandheldUi.current
    val canPresentStatus = ownsPresentation && !hidden && !dialog
    val hasCancelled = status.rows.any { it.notice.cancelled }
    val needsStatusEntry = status.working || status.hasErrors || hasCancelled
    val showStatus = canPresentStatus && !statusUiState.isDetailsOpen && displayDuration.enabled && status.visible
    val showBadge = canPresentStatus && !statusUiState.isDetailsOpen && status.rows.isNotEmpty() &&
        ((status.minimized && needsStatusEntry) ||
            (!displayDuration.enabled && needsStatusEntry) ||
            (handheld && (status.hasErrors || hasCancelled) && !status.visible))
    val showDetails = canPresentStatus && statusUiState.isDetailsOpen
    val others = queuedOthers.take(if (showStatus || showBadge) 1 else 2)
    if (!dialog) SideEffect {
        statusUiState.updateAvailability(needsStatusEntry || status.visible || statusUiState.isDetailsOpen)
    }
    val windowFocused = androidx.compose.ui.platform.LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(status.sessionId, showStatus, showDetails, status.visible, status.working, windowFocused) {
        if ((showStatus || showDetails) && status.visible && windowFocused) {
            withFrameNanos { }
            AppNotifications.store.markConnectivityPresented()
        }
    }
    val sounds = com.ambient.tv.ui.sound.LocalUiSoundPlayer.current
    val announced = remember { mutableSetOf<Pair<Long, NoticePhase>>() }
    LaunchedEffect(others, sounds) {
        val fresh = others.filter { announced.add(it.id to it.notice.phase) }
        val kind = when {
            fresh.any { it.notice.phase == NoticePhase.ERROR } -> com.ambient.tv.ui.sound.UiSound.ERROR
            fresh.any { it.notice.phase == NoticePhase.SUCCESS && !it.notice.quietSuccess } -> com.ambient.tv.ui.sound.UiSound.SUCCESS
            else -> null
        }
        kind?.let { sounds?.play(it) }
        if (announced.size > 128) {
            val latest = notices.value
            val retainedIds = HashSet<Long>()
            latest.history.forEach { retainedIds.add(it.id) }
            latest.pending.forEach { retainedIds.add(it.id) }
            latest.visible.forEach { retainedIds.add(it.id) }
            announced.removeAll { it.first !in retainedIds }
        }
    }
    // One terminal sound for the whole attempt, never a chime for each VPN/service transition.
    var successSoundSession by remember { mutableLongStateOf(0L) }
    val errorSounds = remember { mutableSetOf<Pair<Long, String>>() }
    LaunchedEffect(status.sessionId, status.working, status.hasErrors, status.primary?.key, showStatus, windowFocused, sounds) {
        if (!showStatus || !windowFocused) return@LaunchedEffect
        if (status.hasErrors) {
            val key = status.sessionId to (status.primary?.key ?: "connection")
            if (errorSounds.add(key)) sounds?.play(com.ambient.tv.ui.sound.UiSound.ERROR)
        } else if (!status.working && status.presented && status.rows.isNotEmpty() &&
            status.rows.all { it.notice.phase == NoticePhase.SUCCESS } && successSoundSession != status.sessionId) {
            successSoundSession = status.sessionId
            sounds?.play(com.ambient.tv.ui.sound.UiSound.SUCCESS)
        }
        if (errorSounds.size > 32) errorSounds.removeAll { it.first != status.sessionId }
    }
    val needsActions = showStatus || showBadge || showDetails
    val wakeVm: UnreachableServerViewModel? = if (needsActions &&
        (onCancelConnection == null || onRetryConnection == null || canRetryConnection == null)) hiltViewModel() else null
    val cancel: (AppNotice) -> Unit = onCancelConnection ?: { wakeVm?.cancelConnection(it) }
    val retry: (AppNotice) -> Unit = onRetryConnection ?: { wakeVm?.retryConnection(it) }
    val retryable: (AppNotice) -> Boolean = canRetryConnection ?: { wakeVm?.canRetryConnection(it) == true }
    val scope = rememberCoroutineScope()
    fun openDetailsFromStatus() {
        statusUiState.openDetails {
            if (!handheld) scope.launch {
                repeat(8) {
                    withFrameNanos { }
                    if (wakeFocus.requestFocus()) return@launch
                }
                onWakeFocusReleased()
            }
        }
    }
    fun statusFocusReleased() {
        // Opening Details deliberately removes the summary while the panel takes focus.
        if (!statusUiState.isDetailsOpen) onWakeFocusReleased()
    }
    Box(Modifier.fillMaxSize()
        .then(if (handheld) Modifier.windowInsetsPadding(WindowInsets.safeDrawing) else Modifier)
        .padding(horizontal = if (handheld) 16.dp else 40.dp, vertical = if (handheld) 12.dp else 32.dp)) {
        Column(
            Modifier.align(Alignment.TopEnd).widthIn(max = if (handheld) 360.dp else 420.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!handheld && showStatus) {
                CompactConnectionStatus(
                    status, reduced, ::openDetailsFromStatus, cancel,
                    autoFocus = autoFocusWake && !playback, wakeFocus = wakeFocus,
                    onNavigateToSidebar = onWakeNavigateToSidebar, onFocusReleased = ::statusFocusReleased,
                )
            } else if (!handheld && showBadge) {
                ConnectionStatusBadge(
                    status.hasErrors, ::openDetailsFromStatus,
                    sessionId = status.sessionId, autoFocus = autoFocusWake && !playback, wakeFocus = wakeFocus,
                    onNavigateToSidebar = onWakeNavigateToSidebar, onFocusReleased = ::statusFocusReleased,
                )
            }
            others.forEach { entry ->
                key(entry.id) {
                    DismissibleNotification(handheld, onDismiss = { AppNotifications.dismiss(entry.notice.key) }) {
                        NotificationCard(entry.notice, reduced)
                    }
                }
            }
        }
        if (handheld && (showStatus || showBadge)) {
            Box(Modifier.align(Alignment.BottomCenter).padding(bottom = handheldBottomInset).widthIn(max = 440.dp)) {
                if (showBadge) {
                    ConnectionStatusBadge(status.hasErrors, ::openDetailsFromStatus)
                } else {
                    MinimizableConnectionStatus(statusUiState::minimize) {
                        CompactConnectionStatus(status, reduced, ::openDetailsFromStatus, cancel)
                    }
                }
            }
        }
    }
    if (showDetails) ConnectionStatusDetails(
        status, reduced, statusUiState::closeDetails, cancel, retry, retryable,
    )
}

private val CONNECTIVITY_KINDS = setOf(NoticeKind.CONNECTION, NoticeKind.WAKE, NoticeKind.VPN)

/** The intro shares the compact summary and leaves presentation lifetime to the shared store. */
@Composable
fun IntroConnectionStatus(status: ConnectivitySnapshot, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(14.dp)
    val colors = MaterialTheme.colorScheme
    ConnectionStatusSummary(
        status, LocalPerformanceProfile.current.reducedEffects || rememberAnimationsDisabled(),
        modifier.background(colors.surface.copy(alpha = .96f), shape)
            .border(1.dp, colors.onSurface.copy(alpha = .16f), shape).padding(14.dp),
    )
}

/** Gesture handling is limited to the card, leaving the surrounding overlay touch-through. */
@Composable
private fun DismissibleNotification(
    enabled: Boolean,
    onDismiss: () -> Unit,
    content: @Composable () -> Unit,
) {
    if (!enabled) {
        content()
        return
    }
    var offset by remember { mutableFloatStateOf(0f) }
    val threshold = with(LocalDensity.current) { 72.dp.toPx() }
    val dismissCurrent by rememberUpdatedState(onDismiss)
    Box(Modifier
        .offset { IntOffset(offset.roundToInt(), 0) }
        .semantics { dismiss { dismissCurrent(); true } }
        .pointerInput(threshold) {
            detectHorizontalDragGestures(
                onDragCancel = { offset = 0f },
                onDragEnd = {
                    if (abs(offset) >= threshold) dismissCurrent()
                    offset = 0f
                },
                onHorizontalDrag = { change, distance ->
                    change.consume()
                    offset += distance
                },
            )
        },
    ) { content() }
}

@Composable
private fun rememberNotificationDisplayDuration(): NotificationDisplayDuration {
    val context = LocalContext.current
    val preferences = remember(context) {
        context.getSharedPreferences("ambient_settings", android.content.Context.MODE_PRIVATE)
    }
    var value by remember(preferences) {
        mutableStateOf(NotificationDisplayDuration.fromKey(
            preferences.getString(AppPreferences.KEY_NOTIFICATION_DISPLAY_DURATION, "normal"),
        ))
    }
    DisposableEffect(preferences) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == AppPreferences.KEY_NOTIFICATION_DISPLAY_DURATION) {
                value = NotificationDisplayDuration.fromKey(
                    preferences.getString(AppPreferences.KEY_NOTIFICATION_DISPLAY_DURATION, "normal"),
                )
            }
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        onDispose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return value
}

@Composable
private fun rememberAnimationsDisabled(): Boolean {
    val resolver = LocalContext.current.contentResolver
    fun disabled() = Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    var value by remember(resolver) { mutableStateOf(disabled()) }
    DisposableEffect(resolver) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { value = disabled() }
        }
        resolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, observer)
        onDispose { resolver.unregisterContentObserver(observer) }
    }
    return value
}

@Composable
fun noticeTitle(notice: AppNotice): String {
    val providers = notice.systems.mapNotNull(MediaSystem::fromKey).map { systemName(it) }.distinct().joinToString(", ")
    val fallback = stringResource(when (notice.kind) {
        NoticeKind.VPN -> R.string.notice_vpn
        NoticeKind.CONNECTION -> R.string.notice_network
        else -> R.string.notice_app
    })
    return listOfNotNull(providers.takeIf(String::isNotBlank) ?: fallback, notice.subject?.takeIf(String::isNotBlank)).distinct().joinToString(" · ")
}

@Composable
fun noticeMessage(notice: AppNotice): String = stringResource(notice.message, *notice.args.toTypedArray())

@Composable
private fun NotificationCard(notice: AppNotice, reduced: Boolean, grouped: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val statusColor = if (notice.phase == NoticePhase.ERROR) colors.error else colors.primary
    val shape = RoundedCornerShape(14.dp)
    Row(
        Modifier.fillMaxWidth().then(if (grouped) Modifier else Modifier
            .background(colors.surface.copy(alpha = .98f), shape)
            .border(1.dp, colors.onSurface.copy(alpha = .16f), shape))
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
            .padding(14.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(36.dp)) {
            val system = notice.systems.distinct().singleOrNull()?.let(MediaSystem::fromKey)
            if (system != null) SystemLogo(system, Modifier.align(Alignment.Center), 28.dp)
            else Icon(kindIcon(notice.kind), null, Modifier.size(28.dp).align(Alignment.Center), tint = colors.onSurface)
            if (system != null) Icon(kindIcon(notice.kind), null,
                Modifier.align(Alignment.BottomEnd).background(colors.surface, RoundedCornerShape(4.dp)).padding(2.dp).size(14.dp), tint = colors.onSurfaceVariant)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(noticeTitle(notice), style = MaterialTheme.typography.titleSmall, color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Crossfade(noticeMessage(notice), animationSpec = tween(if (reduced) 0 else 120), label = "noticeText") { message ->
                Text(message, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
                    minLines = 1, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        Crossfade(notice.phase, animationSpec = tween(if (reduced) 0 else 160), label = "noticeStatus") { phase ->
            Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                if (phase == NoticePhase.WORKING && !reduced) CircularProgressIndicator(Modifier.size(22.dp), color = statusColor, strokeWidth = 2.dp)
                else Icon(when (phase) {
                    NoticePhase.WORKING -> Icons.Filled.HourglassEmpty
                    NoticePhase.SUCCESS -> Icons.Filled.CheckCircle
                    NoticePhase.ERROR -> Icons.Filled.Warning
                    NoticePhase.INFO -> Icons.Filled.Info
                }, null, Modifier.size(22.dp), tint = statusColor)
            }
        }
    }
}

private fun kindIcon(kind: NoticeKind) = when (kind) {
    NoticeKind.WAKE -> Icons.Filled.PowerSettingsNew
    NoticeKind.VPN -> Icons.Filled.VpnKey
    NoticeKind.LOGIN -> Icons.AutoMirrored.Filled.Login
    NoticeKind.LIBRARY -> Icons.Filled.VideoLibrary
    NoticeKind.RECORDING -> Icons.Filled.FiberManualRecord
    NoticeKind.SETTINGS -> Icons.Filled.Settings
    NoticeKind.PLAYBACK -> Icons.Filled.PlayArrow
    NoticeKind.CONNECTION -> Icons.Filled.Lan
}
