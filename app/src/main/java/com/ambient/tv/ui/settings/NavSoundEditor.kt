package com.ambient.tv.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import com.ambient.tv.ui.common.OverlayScrollbar
import androidx.compose.ui.Alignment
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.tv.material3.Text
import com.ambient.tv.R
import com.ambient.tv.ui.common.RightPanelValueSlider
import com.ambient.tv.ui.common.SettingsActionRow
import com.ambient.tv.ui.common.TvActionButton
import com.ambient.tv.ui.common.TvSettingRow
import com.ambient.tv.ui.sound.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NavSoundEditor(
    value: String,
    volume: Float,
    onValueChange: (String) -> Unit,
    soundsEnabled: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    onVolumeChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val handheld = com.ambient.tv.ui.mobile.LocalHandheldUi.current
    val player = LocalUiSoundPlayer.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val bank = remember(value) { NavSoundBank.decode(value) }
    var event by rememberSaveable { mutableStateOf(UiSound.FOCUS) }
    var message by remember { mutableStateOf<Int?>(null) }
    var busy by remember { mutableStateOf(false) }
    var sequence by remember { mutableStateOf<Job?>(null) }
    var previewOnChange by rememberSaveable { mutableStateOf(true) }
    var pendingPreview by remember { mutableStateOf<Job?>(null) }
    var exportSnapshot by rememberSaveable { mutableStateOf("") }
    // The bank before the last pack change, so one press brings custom tweaks back.
    var undoBank by remember { mutableStateOf<String?>(null) }
    fun stop() {
        pendingPreview?.cancel(); pendingPreview = null
        sequence?.cancel(); sequence = null
        player?.stopPreview()
    }
    fun startPreview(kind: UiSound, next: NavSoundDesign, gain: Float = volume): Boolean {
        message = null
        val accepted = player?.preview(kind, next, gain) { started ->
            if (!started) message = R.string.nav_editor_output_failed
        } == true
        if (!accepted) message = R.string.nav_editor_muted
        return accepted
    }
    fun previewChange(kind: UiSound, next: NavSoundDesign, gain: Float = volume) {
        stop()
        if (previewOnChange && next.enabled) {
            pendingPreview = scope.launch {
                delay(200)
                startPreview(kind, next, gain)
            }
        }
    }
    DisposableEffect(player) { onDispose { stop() } }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_STOP) { stop() }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) scope.launch {
            busy = true
            val snapshot = exportSnapshot
            message = withContext(Dispatchers.IO) {
                runCatching {
                    requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(snapshot.toByteArray(Charsets.UTF_8)) }
                }.fold({ R.string.nav_editor_exported }, { R.string.nav_editor_file_error })
            }
            busy = false
        }
    }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            busy = true
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = requireNotNull(context.contentResolver.openInputStream(uri)).use { it.readBytesBounded(32768) }
                    NavSoundBank.import(bytes.toString(Charsets.UTF_8))
                }
            }
            result.onSuccess { undoBank = null; onValueChange(it.encode()); previewChange(event, it.design(event)); message = R.string.nav_editor_imported }
                .onFailure { message = R.string.nav_editor_file_error }
            busy = false
        }
    }
    var section by rememberSaveable { mutableStateOf("voice") }
    var fineTune by rememberSaveable { mutableStateOf(false) }
    val design = bank.design(event)
    fun update(next: NavSoundDesign) {
        val normalized = next.normalized()
        if (normalized == bank.design(event)) return
        onValueChange(bank.with(event, normalized).encode())
        message = null
        undoBank = null
        previewChange(event, normalized)
    }
    val collator = rememberLabelCollator()
    val presets = sortedByLabel(NavSoundDesign.presetNames.map { it to stringResource(navSoundPresetLabel(it)) }, collator)
    val identityFocus = remember { FocusRequester() }
    val transferFocus = remember { FocusRequester() }
    val sequenceFocus = remember { FocusRequester() }
    fun focusFirst(vararg targets: FocusRequester) = targets.any { runCatching { it.requestFocus() }.getOrDefault(false) }
    // A preset describes the sound, not whether the event is switched on.
    fun matches(sound: NavSoundDesign, name: String, kind: UiSound) =
        sound.copy(enabled = true) == NavSoundDesign.preset(name, kind).copy(enabled = true).normalized()
    val preset = presets.firstOrNull { matches(design, it.first, event) }?.first ?: "custom"
    val activePack = presets.firstOrNull { (name, _) -> UiSound.entries.all { matches(bank.design(it), name, it) } }?.first
    /** Every event takes the pack's sound; which events are switched on stays as it is. */
    fun applyPack(name: String) {
        var next = bank
        UiSound.entries.forEach { kind ->
            next = next.with(kind, NavSoundDesign.preset(name, kind).copy(enabled = bank.design(kind).enabled))
        }
        val encoded = next.encode()
        if (encoded != bank.encode()) {
            undoBank = bank.encode()
            onValueChange(encoded)
        }
        message = null
        previewChange(UiSound.SELECT, next.design(UiSound.SELECT))
    }
    /** Resting on a pack plays its focus and select sounds, so packs are compared without leaving the list. */
    fun demoPack(name: String) {
        stop()
        if (!previewOnChange) return
        pendingPreview = scope.launch {
            delay(300)
            for (kind in listOf(UiSound.FOCUS, UiSound.SELECT)) {
                val sound = NavSoundDesign.preset(name, kind)
                if (!startPreview(kind, sound)) break
                delay((sound.audibleMs() + 150).coerceAtMost(1200).toLong())
            }
        }
    }
    val transferActions: @Composable RowScope.() -> Unit = {
                TvActionButton(stringResource(R.string.nav_editor_import), {
                    stop()
                    runCatching { import.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }
                        .onFailure { message = R.string.nav_editor_file_error }
                }, modifier = Modifier.focusRequester(transferFocus), enabled = !busy)
                TvActionButton(stringResource(R.string.nav_editor_export), {
                    stop(); exportSnapshot = bank.encode()
                    runCatching { export.launch("ambient-navigation-sounds.json") }.onFailure { message = R.string.nav_editor_file_error }
                }, enabled = !busy)
    }
    // Suppress ordinary navigation feedback; only the draft preview should be audible.
    CompositionLocalProvider(LocalUiSoundPlayer provides null,
        androidx.compose.material3.LocalContentColor provides MaterialTheme.colorScheme.onSurface,
        androidx.tv.material3.LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
        Column(modifier.fillMaxSize().onPreviewKeyEvent { event ->
            // Activity input feedback precedes this LocalUiSoundPlayer=null scope. Suppress
            // that event too, so editing a draft still produces only its explicit preview.
            val native = event.nativeKeyEvent
            if (native.action == android.view.KeyEvent.ACTION_DOWN)
                player?.suppressNavigationInput(native.keyCode, native.eventTime)
            false
        }, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val playSequence: () -> Unit = {
                val running = sequence != null
                stop()
                if (!running) {
                    sequence = scope.launch {
                        val self = coroutineContext[Job]
                        try {
                            for (kind in UiSound.entries) {
                                val sound = bank.design(kind)
                                if (!sound.enabled) continue
                                if (!startPreview(kind, sound)) break
                                delay((sound.audibleMs() + 200).coerceAtMost(2500).toLong())
                            }
                        } finally {
                            if (sequence === self) sequence = null
                        }
                    }
                }
                Unit
            }
            val general: @Composable ColumnScope.() -> Unit = {
                SettingsSubheader(stringResource(R.string.settings_section_general_sound_general))
                TvSettingRow(
                    title = stringResource(R.string.settings_nav_sounds),
                    body = stringResource(R.string.settings_nav_sounds_hint),
                    checked = soundsEnabled, onCheckedChange = onEnabledChange,
                )
                RightPanelValueSlider(
                    title = stringResource(R.string.settings_nav_sounds_volume),
                    value = (volume * 100).toInt(), valueRange = 0..100, step = 5,
                    valueLabel = "${(volume * 100).toInt()}%",
                    onValueChange = {
                        onVolumeChange(it / 100f)
                        // Hear the new level right away instead of pressing Play afterwards.
                        previewChange(event, bank.design(event), it / 100f)
                    },
                )
                TvSettingRow(stringResource(R.string.nav_editor_preview_on_change), checked = previewOnChange,
                    onCheckedChange = { previewOnChange = it; stop() })
                Text(stringResource(R.string.settings_nav_sounds_draft_hint),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            val sequenceButton: @Composable RowScope.() -> Unit = {
                TvActionButton(stringResource(if (sequence != null) R.string.nav_editor_stop else R.string.nav_editor_sequence),
                    playSequence, Modifier.focusRequester(sequenceFocus), selected = true)
            }
            val packs: @Composable ColumnScope.() -> Unit = {
                SettingsSubheader(stringResource(R.string.nav_editor_packs))
                Text(stringResource(if (activePack == null) R.string.nav_editor_packs_custom else R.string.nav_editor_packs_hint),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    presets.forEach { (name, label) ->
                        var focused by remember { mutableStateOf(false) }
                        TvActionButton(
                            if (name == NavSoundDesign.DEFAULT_PRESET) stringResource(R.string.nav_editor_pack_default, label) else label,
                            { applyPack(name) },
                            Modifier.onFocusChanged { state ->
                                val now = state.hasFocus
                                if (now && !focused) demoPack(name)
                                focused = now
                            },
                            selected = activePack == name,
                        )
                    }
                }
                // Test right beside the packs: hear the whole bank without leaving the list.
                SettingsActionRow {
                    sequenceButton()
                    undoBank?.let { previous ->
                        TvActionButton(stringResource(R.string.nav_editor_undo), {
                            // Undo disappears once used; keep focus beside it on the test button.
                            if (!handheld) focusFirst(sequenceFocus)
                            undoBank = null
                            onValueChange(previous)
                            message = null
                            previewChange(event, NavSoundBank.decode(previous).design(event))
                        })
                    }
                }
                message?.let {
                    Text(stringResource(it), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            val identity: @Composable ColumnScope.() -> Unit = {
                SettingsSubheader(stringResource(R.string.settings_section_general_sound_event))
                SettingsSelect(label = stringResource(R.string.nav_editor_event), options = UiSound.entries.map { kind ->
                    SettingsSelectOption(stringResource(soundLabel(kind)), event == kind, { if (event != kind) { event = kind; message = null; previewChange(kind, bank.design(kind)) } })
                })
                SettingsSelect(label = stringResource(R.string.nav_editor_preset), options = (if (preset == "custom") listOf(SettingsSelectOption(stringResource(R.string.nav_editor_custom), true, {})) else emptyList()) +
                    presets.map { (name, label) -> SettingsSelectOption(label, preset == name,
                        { update(NavSoundDesign.preset(name, event).copy(enabled = design.enabled)) }) })
                TvSettingRow(stringResource(R.string.nav_editor_enabled), checked = design.enabled,
                    onCheckedChange = { update(design.copy(enabled = it)) })
                SettingsActionRow {
                    TvActionButton(stringResource(R.string.nav_editor_play), {
                        stop()
                        startPreview(event, design)
                    }, enabled = design.enabled, selected = true)
                    TvActionButton(stringResource(R.string.nav_editor_reset), { update(NavSoundDesign.preset(NavSoundDesign.DEFAULT_PRESET, event)) })
                }
            }
            val controls: @Composable ColumnScope.() -> Unit = {
                NavSoundSectionTabs(section) { section = it }
                Text(stringResource(navSoundSectionHint(section)),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                NavSoundSectionControls(section, design, collator, ::update)
            }
            val fineTuning: @Composable ColumnScope.() -> Unit = {
                identity()
                Spacer(Modifier.height(4.dp))
                controls()
            }
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                // The footer owns the file actions. A short slot cannot hold two columns
                // above that bar, so it stacks into the one scrolling panel.
                val sideBySide = !handheld && maxWidth >= 680.dp && maxHeight >= 220.dp
                val leaveEditor = { focusFirst(transferFocus) }
                if (sideBySide) {
                    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                        EditorPanel(Modifier.width(340.dp).fillMaxHeight(), focus = identityFocus,
                            down = leaveEditor) {
                            general()
                            packs()
                        }
                        EditorPanel(Modifier.weight(1f).fillMaxHeight(),
                            down = leaveEditor, left = { focusFirst(identityFocus) }, content = fineTuning)
                    }
                } else {
                    EditorPanel(Modifier.fillMaxSize(), focus = identityFocus, down = leaveEditor) {
                        general()
                        packs()
                        TvSettingRow(stringResource(R.string.nav_editor_fine_tune),
                            body = stringResource(R.string.nav_editor_fine_tune_hint),
                            checked = fineTune, onCheckedChange = { fineTune = it })
                        if (fineTune) fineTuning()
                        if (handheld) {
                            SettingsSubheader(stringResource(R.string.settings_section_general_transfer))
                            SettingsActionRow(content = transferActions)
                            NavSoundSync(bank.encode(), volume, soundsEnabled)
                        }
                    }
                }
            }
            if (!handheld) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SettingsSubheader(stringResource(R.string.settings_section_general_transfer))
                    SettingsActionRow(content = transferActions)
                }
                NavSoundSync(bank.encode(), volume, soundsEnabled)
            }
        }
    }
}

@Composable
private fun EditorPanel(
    modifier: Modifier,
    focus: FocusRequester? = null,
    down: () -> Boolean = { false },
    left: () -> Boolean = { false },
    content: @Composable ColumnScope.() -> Unit,
) {
    val scroll = rememberScrollState()
    val scrollbarContentFocus = remember { FocusRequester() }
    val shape = RoundedCornerShape(16.dp)
    Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .3f), shape)
        .border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = .08f), shape).padding(12.dp)) {
        Column(Modifier.focusRequester(scrollbarContentFocus).focusGroup().fillMaxSize().padding(end = if (scroll.maxValue > 0) 12.dp else 0.dp)
            .panelEdges(focus, down, left).verticalScroll(scroll),
            verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
        if (scroll.maxValue > 0) OverlayScrollbar(scroll, Modifier.align(Alignment.CenterEnd).fillMaxHeight(), contentFocus = scrollbarContentFocus)
    }
}

/**
 * Keeps D-pad moves inside the panel while a target exists there. At the bottom edge [down] picks
 * the next control outside, at the left edge [left]; Up may leave for the page controls.
 */
private fun Modifier.panelEdges(focus: FocusRequester?, down: () -> Boolean, left: () -> Boolean): Modifier = composed {
    if (com.ambient.tv.ui.mobile.LocalHandheldUi.current) return@composed Modifier
    val focusManager = LocalFocusManager.current
    var inside by remember { mutableStateOf(false) }
    Modifier
        .onKeyEvent { event ->
            if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
            val direction = when (event.key) {
                Key.DirectionUp -> FocusDirection.Up
                Key.DirectionDown -> FocusDirection.Down
                Key.DirectionLeft -> FocusDirection.Left
                else -> return@onKeyEvent false
            }
            inside = true
            val moved = try { focusManager.moveFocus(direction) } finally { inside = false }
            when {
                moved -> true
                direction == FocusDirection.Down -> down()
                direction == FocusDirection.Left -> left()
                else -> focusManager.moveFocus(direction)
            }
        }
        .then(if (focus != null) Modifier.focusRequester(focus) else Modifier)
        .focusProperties { onExit = { if (inside) cancelFocusChange() } }
        .focusGroup()
}

private fun java.io.InputStream.readBytesBounded(limit: Int): ByteArray {
    val output = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(4096)
    while (true) {
        val count = read(buffer)
        if (count < 0) break
        require(output.size() + count <= limit)
        output.write(buffer, 0, count)
    }
    return output.toByteArray()
}

private fun soundLabel(kind: UiSound): Int = when (kind) {
    UiSound.FOCUS -> R.string.nav_editor_focus
    UiSound.SELECT -> R.string.nav_editor_select
    UiSound.BACK -> R.string.nav_editor_back
    UiSound.TOGGLE_ON -> R.string.nav_editor_on
    UiSound.TOGGLE_OFF -> R.string.nav_editor_off
    UiSound.VALUE -> R.string.nav_editor_value
    UiSound.SUCCESS -> R.string.nav_editor_success
    UiSound.ERROR -> R.string.nav_editor_error
}
