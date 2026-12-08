package com.ambient.tv.companion

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import com.ambient.tv.R
import com.ambient.tv.ui.common.StepFooter
import com.ambient.tv.data.local.SettingsBackup
import com.ambient.tv.ui.common.AppDialog
import com.ambient.tv.ui.common.TvActionButton
import com.ambient.tv.ui.common.TvSettingRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The device a transfer goes to until the user picks one. Re-evaluated on every state change, so
 * a TV that connects or turns up after the dialog opened is chosen without a tap; a stale second
 * pairing that nothing can reach no longer leaves the target empty.
 */
internal fun initialSyncTarget(state: CompanionState, selectable: (CompanionPeer) -> Boolean = { true }): String? =
    state.target?.fingerprint?.takeIf { state.online && state.paired.any { peer -> peer.fingerprint == it } }
        ?: state.paired.singleOrNull { it.fingerprint in state.syncPeers }?.fingerprint
        ?: state.paired.singleOrNull()?.fingerprint
        ?: state.paired.singleOrNull(selectable)?.fingerprint

internal fun syncCapability(mode: String) = when (mode) {
    "preferences" -> "settings_only"
    "nav_sounds" -> "nav_sounds"
    else -> "settings_sync"
}

@Composable
internal fun CompanionSyncDialog(vm: CompanionViewModel, navSnapshot: SettingsBackup? = null, onDismiss: () -> Unit) {
    val manager = vm.manager
    val state by manager.state.collectAsState()
    val handheld = com.ambient.tv.ui.mobile.LocalHandheldUi.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var source by remember { mutableStateOf(navSnapshot) }
    var sourceFields by remember { mutableStateOf<Set<String>?>(null) }
    var mode by rememberSaveable { mutableStateOf(if (navSnapshot != null) "nav_sounds" else "preferences") }
    var selected by rememberSaveable { mutableStateOf<List<String>?>(null) }
    // Opened from a TV's card or detail page: that TV is the target.
    var pickedId by rememberSaveable { mutableStateOf(state.transferTarget) }
    var credentials by rememberSaveable { mutableStateOf(false) }
    // Sign-in sessions (tokens) and passwords/keys are separate choices, both off by default.
    var sessions by rememberSaveable { mutableStateOf(false) }
    var sent by rememberSaveable { mutableStateOf(false) }
    var loading by remember { mutableStateOf(navSnapshot == null) }
    var failed by remember { mutableStateOf(false) }
    var profilesOmitted by remember { mutableStateOf(false) }
    var fromFile by remember { mutableStateOf(false) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var showAccounts by rememberSaveable { mutableStateOf(false) }
    var stepName by rememberSaveable { mutableStateOf(SyncStep.TARGET.name) }
    var attemptedTarget by remember { mutableStateOf<String?>(null) }
    fun reload() {
        scope.launch {
            loading = true
            val result = withContext(Dispatchers.IO) { runCatching { vm.settings.snapshot() } }
            result.exceptionOrNull()?.let { android.util.Log.w("CompanionSync", "Settings snapshot failed", it) }
            source = result.getOrNull(); sourceFields = null; failed = result.isFailure; loading = false; fromFile = false
        }
    }
    LaunchedEffect(Unit) { if (navSnapshot == null) reload() }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            loading = true
            val result = withContext(Dispatchers.IO) { runCatching {
                val raw = requireNotNull(context.contentResolver.openInputStream(uri)).use {
                    it.readBytesLimited(CompanionBackupPolicy.MAX_BYTES).toString(Charsets.UTF_8)
                }
                vm.settings.preview(raw) to CompanionBackupPolicy.presentFields(raw)
            } }
            result.onSuccess { (snapshot, fields) -> source = snapshot; sourceFields = fields; selected = null; fromFile = true }
            failed = result.isFailure; loading = false
        }
    }
    val now by produceState(android.os.SystemClock.elapsedRealtime()) {
        while (true) { kotlinx.coroutines.delay(5_000); value = android.os.SystemClock.elapsedRealtime() }
    }
    val reach = state.paired.associate { it.fingerprint to manager.reachability(it, state, now) }
    fun selectable(peer: CompanionPeer) = reach[peer.fingerprint]?.let { if (handheld) it.allowsActions() else it == PeerReachability.CONNECTED } == true
    val targetId = pickedId?.takeIf { id -> state.paired.any { it.fingerprint == id } } ?: initialSyncTarget(state, ::selectable)
    val choices = remember(source) { source?.let(::syncAccountChoices).orEmpty() }
    // A selection from an earlier snapshot whose IDs no longer exist falls back to the default.
    val accountIds = selected?.toSet()?.intersect(choices.map { it.key }.toSet())?.takeIf { selected!!.isEmpty() || it.isNotEmpty() }
        ?: defaultSyncAccounts(choices)
    val target = state.paired.firstOrNull { it.fingerprint == targetId }
    val reverse = state.syncPeers[targetId]
    val connected = target != null && (reverse != null || state.target?.fingerprint == targetId && state.online)
    val supported = connected && (reverse ?: state.remote?.capabilities)?.contains(syncCapability(mode)) == true
    val directionAllowed = companionReceiveModeAllowed(handheld, mode)
    val includeAccounts = mode in setOf("accounts", "settings")
    val sendCredentials = credentials && includeAccounts
    val sendSessions = sessions && includeAccounts
    if (handheld) DisposableEffect(manager) { manager.startPageSearch(); onDispose { manager.stopSearchUnlessPanel() } }
    val connecting = target != null && !connected && state.busy && state.target?.fingerprint == targetId
    val locked = sent || state.backupBusy
    val dirty = manager.settingsDirty && mode != "nav_sounds"
    // A running transfer keeps its device even if another TV connects meanwhile.
    LaunchedEffect(locked) { if (locked && pickedId == null) pickedId = targetId }
    LaunchedEffect(targetId, connected, reach[targetId], locked, attemptedTarget) {
        if (handheld && target != null && !connected && !locked && selectable(target) && attemptedTarget != targetId) {
            attemptedTarget = targetId
            manager.connect(state.devices.firstOrNull { it.fingerprint == targetId } ?: target)
        }
    }
    val reason = when {
        sent -> when {
            state.backupBusy -> R.string.companion_transfer_running
            state.backupStatus == "applied" -> R.string.companion_import_done
            state.backupStatus in setOf("rejected", "expired") -> R.string.companion_import_cancelled
            state.backupStatus == "failed" || !connected -> R.string.companion_backup_failed
            else -> R.string.sync_waiting
        }
        state.backupBusy -> R.string.companion_backup_failed_busy
        target == null -> when {
            state.paired.isEmpty() -> R.string.sync_no_devices
            handheld && state.paired.none(::selectable) -> R.string.sync_no_connectable
            else -> R.string.sync_reason_pick
        }
        connecting -> R.string.sync_reason_connecting
        !connected -> if (handheld) R.string.sync_no_connectable else R.string.sync_tv_no_phone
        !directionAllowed -> R.string.sync_phone_to_tv_only
        // Capabilities arrive with the TV's first status answer; until then this is still connecting.
        reverse == null && state.remote == null -> R.string.sync_reason_connecting
        !supported -> R.string.nav_sync_update
        dirty -> R.string.sync_save_first
        loading -> R.string.sync_loading
        failed -> R.string.companion_backup_failed
        mode == "accounts" && choices.isEmpty() -> R.string.sync_reason_no_accounts_found
        mode == "accounts" && accountIds.isEmpty() -> R.string.sync_reason_no_accounts
        else -> null
    }
    val canSend = directionAllowed && supported && !locked && !loading && !failed && !dirty && source != null && (mode != "accounts" || accountIds.isNotEmpty())
    val steps = syncSteps(navSounds = navSnapshot != null, includeAccounts = includeAccounts)
    val stepIndex = syncStepIndex(steps, SyncStep.valueOf(stepName))
    val step = steps[stepIndex]
    val goTo: (Int) -> Unit = { stepName = steps[it.coerceIn(steps.indices)].name }
    val nextEnabled = !locked && syncStepReady(step, hasTarget = target != null,
        accountsReady = mode != "accounts" || accountIds.isNotEmpty())
    AppDialog(title = stringResource(if (navSnapshot != null) R.string.nav_sync_title else R.string.sync_title),
        hint = if (!sent) stringResource(R.string.sync_confirmation_hint) else null,
        widthFraction = com.ambient.tv.ui.common.stepDialogWidthFraction(),
        maxWidth = com.ambient.tv.ui.common.StepDialogMaxWidth, maxHeightFraction = .94f, onDismiss = onDismiss,
        // The Back key goes one step back; after a transfer, and from the first step, it closes.
        onDismissRequest = { if (sent) onDismiss() else com.ambient.tv.ui.common.previousStepOrDismiss(stepIndex, goTo, onDismiss) },
        contentPageKey = stepIndex, footer = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                // Why Transfer is unavailable, and what was left out, as status lines above the buttons
                // (on the device step and the review step, where they decide what happens next).
                if (step == SyncStep.TARGET || step == SyncStep.REVIEW) {
                    reason?.let { com.ambient.tv.ui.common.StatusLine(stringResource(it), com.ambient.tv.ui.common.StatusTone.WARNING) }
                }
                if (sent && profilesOmitted) com.ambient.tv.ui.common.StatusLine(stringResource(R.string.sync_profiles_omitted))
                if (dirty && manager.saveSettingsBeforeTransfer != null) {
                    TvActionButton(stringResource(R.string.sync_save_reload), {
                        failed = manager.saveSettingsBeforeTransfer?.invoke { reload() } != true
                    }, fillWidth = true)
                }
                // The shared footer rule: Back/Cancel on the left, Next/Transfer/Close on the right.
                com.ambient.tv.ui.common.DialogFooterRow(Modifier.fillMaxWidth()) {
                    if (sent) TvActionButton(stringResource(R.string.companion_close), onDismiss)
                    else StepFooter(stepIndex, steps.size, goTo, onDismiss, nextEnabled) {
                        TvActionButton(stringResource(R.string.sync_send_action), {
                            val snapshot = source ?: return@TvActionButton
                            val result = runCatching {
                                val chosen = if (includeAccounts) selectSyncAccounts(snapshot, accountIds) else snapshot
                                CompanionBackupPolicy.prepareWithInfo(chosen, sendCredentials, mode, sendSessions, sourceFields)
                            }
                            result.onSuccess {
                                profilesOmitted = it.profilesOmitted
                                sent = manager.sendSettings(it.json, mode, sendCredentials, target, sendSessions,
                                    monogram = if (includeAccounts) MONOGRAM_CHOICE in accountIds else snapshot.telegramEnabled); failed = !sent
                            }
                                .onFailure { failed = true }
                        }, enabled = canSend, selected = canSend)
                    }
                }
            }
        }) {
        val modeHint = @Composable { key: String -> stringResource(if (key == "preferences") R.string.sync_preferences_hint
            else if (key == "nav_sounds") R.string.nav_sync_hint else R.string.sync_accounts_hint) }
        com.ambient.tv.ui.common.StepScaffold(syncStepLabels(steps), stepIndex) {
            when (step) {
                SyncStep.TARGET -> {
                    // Every paired device with its state; the one transfers go to is marked.
                    state.paired.forEach { peer ->
                        TvActionButton(peer.name, { pickedId = peer.fingerprint; attemptedTarget = null },
                            selected = targetId == peer.fingerprint, enabled = !locked && selectable(peer), fillWidth = true)
                    }
                    if (target != null) CompanionReachabilityLabel(reach[targetId] ?: PeerReachability.UNREACHABLE)
                    com.ambient.tv.ui.common.LocalNetworkPermissionSetting(onGranted = manager::onLocalNetworkPermissionGranted)
                    if (state.paired.isEmpty()) TvActionButton(stringResource(R.string.companion_pair), manager::pairForTransfer, fillWidth = true)
                    if (target != null && !connected && !connecting && !locked && handheld) {
                        TvActionButton(stringResource(R.string.sync_retry_connection), { attemptedTarget = null; manager.discover() }, fillWidth = true)
                        TvActionButton(stringResource(R.string.companion_connection_settings), manager::showConnectionSettings, fillWidth = true)
                    }
                    if (connecting || loading) androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                SyncStep.CONTENT -> {
                    if (navSnapshot == null) {
                        com.ambient.tv.ui.common.SettingsSectionHeader(stringResource(R.string.sync_content_label))
                        // One choice row per scope; its explanation shows in the description field while focused.
                        listOf("preferences" to R.string.sync_preferences, "accounts" to R.string.sync_accounts, "settings" to R.string.sync_all).forEach { (key, label) ->
                            com.ambient.tv.ui.common.RightPanelChoice(text = stringResource(label), selected = mode == key,
                                onClick = { mode = key; failed = false }, enabled = !locked, description = modeHint(key),
                                modifier = Modifier.fillMaxWidth())
                        }
                    }
                    // The choice rows explain themselves (description field on TV, under the row on phones);
                    // the sounds-only transfer has no choice row, so its explanation stays here.
                    if (mode == "nav_sounds") Text(modeHint(mode))
                    if (navSnapshot == null) {
                        TvActionButton(stringResource(R.string.sync_more_options), { advanced = !advanced }, selected = advanced, enabled = !locked, fillWidth = true)
                        if (advanced) {
                            if (handheld) TvActionButton(stringResource(R.string.sync_sounds), { mode = "nav_sounds" }, selected = mode == "nav_sounds", enabled = !locked, fillWidth = true)
                            Text(stringResource(if (fromFile) R.string.companion_selected_backup else R.string.companion_current_settings))
                            TvActionButton(stringResource(R.string.companion_choose_backup), {
                                runCatching { picker.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }.onFailure { failed = true }
                            }, enabled = !locked && !loading, fillWidth = true)
                            TvActionButton(stringResource(R.string.sync_reload), { reload() }, enabled = !locked && !loading, fillWidth = true)
                        }
                    }
                }
                SyncStep.ACCOUNTS -> {
                    // The account list opens on request; its button shows how many are included.
                    TvActionButton(stringResource(R.string.sync_accounts_selected, accountIds.size, choices.size),
                        { showAccounts = !showAccounts }, selected = showAccounts, enabled = !locked, fillWidth = true)
                    if (showAccounts) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TvActionButton(stringResource(R.string.sync_select_all), { selected = defaultSyncAccounts(choices).toList() }, enabled = !locked)
                            TvActionButton(stringResource(R.string.sync_select_none), { selected = emptyList() }, enabled = !locked)
                        }
                        choices.forEach { choice ->
                            TvSettingRow(title = choice.label, checked = choice.key in accountIds, enabled = !locked,
                                onCheckedChange = { checked -> selected = (if (checked) accountIds + choice.key else accountIds - choice.key).toList() })
                        }
                    }
                    if (WIREGUARD_CHOICE in accountIds) com.ambient.tv.ui.common.StatusLine(stringResource(R.string.sync_wireguard_hint), com.ambient.tv.ui.common.StatusTone.WARNING)
                    // What is sent stays visible; each explanation belongs to its switch.
                    TvSettingRow(title = stringResource(R.string.companion_include_sessions),
                        body = stringResource(if (sessions) R.string.sync_sessions_on else R.string.sync_sessions_off),
                        checked = sessions, enabled = !locked, onCheckedChange = { sessions = it })
                    TvSettingRow(title = stringResource(R.string.companion_include_credentials),
                        body = stringResource(if (credentials) R.string.sync_credentials_on else R.string.sync_credentials_off),
                        checked = credentials, enabled = !locked, onCheckedChange = { credentials = it })
                }
                SyncStep.REVIEW -> {
                    val change = { to: SyncStep -> { goTo(steps.indexOf(to)) } }
                    com.ambient.tv.ui.common.StepSummaryRow(stringResource(R.string.sync_step_target), target?.name ?: "–",
                        change(SyncStep.TARGET), !locked)
                    if (SyncStep.CONTENT in steps) {
                        com.ambient.tv.ui.common.StepSummaryRow(stringResource(R.string.sync_step_content), stringResource(syncModeLabel(mode)),
                            change(SyncStep.CONTENT), !locked)
                        com.ambient.tv.ui.common.StepSummaryRow(stringResource(R.string.sync_summary_source),
                            stringResource(if (fromFile) R.string.companion_selected_backup else R.string.companion_current_settings),
                            change(SyncStep.CONTENT), !locked)
                    } else Text(modeHint(mode))
                    if (SyncStep.ACCOUNTS in steps) {
                        com.ambient.tv.ui.common.StepSummaryRow(stringResource(R.string.sync_summary_accounts),
                            stringResource(R.string.sync_summary_count, accountIds.size, choices.size), change(SyncStep.ACCOUNTS), !locked)
                        com.ambient.tv.ui.common.StepSummaryRow(stringResource(R.string.companion_include_sessions),
                            stringResource(if (sessions) R.string.sync_summary_included else R.string.sync_summary_not_included),
                            change(SyncStep.ACCOUNTS), !locked)
                        com.ambient.tv.ui.common.StepSummaryRow(stringResource(R.string.companion_include_credentials),
                            stringResource(if (credentials) R.string.sync_summary_included else R.string.sync_summary_not_included),
                            change(SyncStep.ACCOUNTS), !locked)
                    }
                    if (loading) androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (failed) TvActionButton(stringResource(R.string.sync_reload), { reload() }, fillWidth = true)
                    if (sent && !state.backupBusy && state.backupStatus != "pending") {
                        TvActionButton(stringResource(R.string.sync_another), {
                            sent = false; failed = false; stepName = SyncStep.TARGET.name; if (navSnapshot == null) reload()
                        }, fillWidth = true)
                    }
                }
            }
        }
    }
}

/** The steps of a transfer. Sounds-only transfers skip the content choice; accounts only when they are sent. */
internal enum class SyncStep { TARGET, CONTENT, ACCOUNTS, REVIEW }

internal fun syncSteps(navSounds: Boolean, includeAccounts: Boolean): List<SyncStep> = buildList {
    add(SyncStep.TARGET)
    if (!navSounds) {
        add(SyncStep.CONTENT)
        if (includeAccounts) add(SyncStep.ACCOUNTS)
    }
    add(SyncStep.REVIEW)
}

/** Where [current] sits in [steps]; a step that no longer applies falls to the next one that does. */
internal fun syncStepIndex(steps: List<SyncStep>, current: SyncStep): Int =
    steps.indexOf(current).takeIf { it >= 0 } ?: steps.indexOfFirst { it.ordinal > current.ordinal }.takeIf { it >= 0 } ?: steps.lastIndex

/** Next needs a device on the first step and at least one account when only accounts are sent. */
internal fun syncStepReady(step: SyncStep, hasTarget: Boolean, accountsReady: Boolean) = when (step) {
    SyncStep.TARGET -> hasTarget
    SyncStep.ACCOUNTS -> accountsReady
    else -> true
}

internal fun syncModeLabel(mode: String) = when (mode) {
    "preferences" -> R.string.sync_preferences
    "accounts" -> R.string.sync_accounts
    "nav_sounds" -> R.string.sync_sounds
    else -> R.string.sync_all
}

@Composable
private fun syncStepLabels(steps: List<SyncStep>) = steps.map {
    stringResource(when (it) {
        SyncStep.TARGET -> R.string.sync_step_target
        SyncStep.CONTENT -> R.string.sync_step_content
        SyncStep.ACCOUNTS -> R.string.sync_step_accounts
        SyncStep.REVIEW -> R.string.sync_step_review
    })
}
