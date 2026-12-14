package com.ambient.tv.ui.gamepad.retro

import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyEvent
import android.view.MotionEvent
import com.ambient.tv.ui.keyboard.KEY_BINDING_LONG_PRESS_MS
import kotlin.math.abs
import kotlin.math.roundToInt

/** An input device as the game layer sees it. [descriptor] is stable across reconnects. */
data class RetroInputDevice(val id: Int, val kind: RetroInputKind, val descriptor: String, val name: String)

/**
 * Controllers, keyboards and remotes as libretro RetroPads (players 1–4). Installed as
 * GamepadInput.rawSink while a game is in front: mapped keys and controller motion never reach the
 * app, everything else (volume, unmapped keys, devices set to off) takes its normal way.
 *
 * Events arrive on the main thread; [buttons], [analog] and [trigger] are safe to read elsewhere.
 */
class RetroPadInput(
    private val config: () -> RetroInputConfig = { RetroInputSettings.config },
    private val profileContext: RetroInputProfileContext? = null,
    private val device: (deviceId: Int) -> RetroInputDevice = ::retroInputDevice,
    private val schedule: (delayMs: Long, task: () -> Unit) -> (() -> Unit),
    private val axisLayout: (deviceId: Int) -> com.ambient.tv.ui.gamepad.GamepadAxisLayout =
        { com.ambient.tv.ui.gamepad.GamepadAxisLayout.of(InputDevice.getDevice(it)) },
    /** Opens the game menu (the player OSD). */
    private val onMenu: () -> Unit,
    /** Rewind hotkey held (true) or let go (false). */
    private val onRewind: (Boolean) -> Unit = {},
    /** Fast forward hotkey pressed: toggles. */
    private val onFastForward: () -> Unit = {},
) {
    private class DeviceState(val info: RetroInputDevice, val layout: com.ambient.tv.ui.gamepad.GamepadAxisLayout,
                              schedule: (Long, () -> Unit) -> (() -> Unit)) {
        val keys = mutableMapOf<Int, RetroPadButton>()
        /** Held menu-hold keys that have not decided yet: key code → cancel. */
        val holds = RetroPadTimers<Int>(schedule)
        val pulses = RetroPadTimers<RetroPadButton>(schedule)
        /** Keys whose press opened the menu; their release is swallowed. */
        val menuKeys = mutableSetOf<Int>()
        /** Held rewind hotkeys. */
        val rewindKeys = mutableSetOf<Int>()
        val motion = RetroPhysicalMotion()
        var pulseButtons = 0
        var profileSettings: RetroInputConfig? = null
        var profile: RetroInputProfile? = null

        fun digitalButtons(): Int {
            var result = motion.hatButtons or pulseButtons
            for ((code, button) in keys) {
                // Android may emit a binary key alongside the same analog trigger. Keep the
                // axis' pressure and threshold authoritative once this device has reported it.
                if (code == KeyEvent.KEYCODE_BUTTON_L2 && motion.leftAxisSeen) continue
                if (code == KeyEvent.KEYCODE_BUTTON_R2 && motion.rightAxisSeen) continue
                result = result or button.mask
            }
            return result
        }

        fun buttons(): Int = motion.axisButtons or digitalButtons()
    }

    private val devices = mutableMapOf<Int, DeviceState>()
    /** Keep the device identity through a menu/pause release so hotplug still frees its slot. */
    private val observedDevices = mutableMapOf<Int, RetroInputDevice>()
    /** Controllers in the order they were first used: automatic players 1, 2, 3, 4. */
    /** Keep assigned player ports stable when another controller is unplugged. */
    private val automaticPorts = mutableMapOf<String, Int>()
    private val portSnapshots = RetroPortSnapshots(RetroPorts.COUNT)
    private var portSettings: RetroInputConfig? = null
    private var appliedSettings: RetroInputConfig? = null
    private val resolvedPorts = mutableMapOf<String, Int>()
    // Main-thread snapshots: rebuilt only when routing or observed device identity changes.
    private val rumbleRoutes = arrayOfNulls<List<Int>>(RetroPorts.COUNT)
    /** Virtual handset controls share player 1 with physical inputs; union, never replace, their state. */
    private var touchButtons = 0
    private val touchAnalog = IntArray(4)
    /** Authenticated companion phones have independent, explicitly assigned player ports. */
    private val remoteReserved = BooleanArray(RetroPorts.COUNT)
    private val remoteButtons = IntArray(RetroPorts.COUNT)
    private val remoteAnalog = IntArray(RetroPorts.COUNT * 4)
    private val remoteTriggers = IntArray(RetroPorts.COUNT * 2)
    private val remoteRawTriggers = IntArray(RetroPorts.COUNT * 2)
    private val remoteSuppressedTriggers = BooleanArray(RetroPorts.COUNT * 2)
    /** Each paired handset keeps its own persistent device descriptor and inherited profile. */
    private val remoteDescriptors = arrayOfNulls<String>(RetroPorts.COUNT)
    /** Profiles are immutable until the settings reference changes: no rebuild on every 60Hz frame. */
    private val remoteProfileSettings = arrayOfNulls<RetroInputConfig>(RetroPorts.COUNT)
    private val remoteProfiles = arrayOfNulls<RetroInputProfile>(RetroPorts.COUNT)
    // Metadata polls may refresh the cached profile before gameplay sees it.
    private val remoteAppliedProfiles = arrayOfNulls<RetroInputProfile>(RetroPorts.COUNT)
    private val remoteProjections = Array(RetroPorts.COUNT) { CompanionInputProjection() }
    private val remoteRawButtons = IntArray(RetroPorts.COUNT)
    /** Buttons held while an OSD opens must be physically released before playing again. */
    private val remoteSuppressed = IntArray(RetroPorts.COUNT)
    private val remoteRewindHeld = BooleanArray(RetroPorts.COUNT)
    private var rewindPublished = false
    private val remotePulseButtons = IntArray(RetroPorts.COUNT)
    private val remoteHoldTimers = RetroPadTimers<Pair<Int, RetroPadButton>>(schedule)
    private val remotePulseTimers = RetroPadTimers<Pair<Int, RetroPadButton>>(schedule)
    private val remoteHoldOpened = mutableSetOf<Pair<Int, RetroPadButton>>()

    /** Called on the main thread only when an aggregate button, stick or pressure changed. */
    var onChanged: (() -> Unit)? = null
    /** Immediate native hand-off, only for the changed aggregate port. Main thread. */
    var onPortChanged: ((Int) -> Unit)? = null

    /** Read one coherent sample for the native hand-off or another cross-thread consumer. */
    internal fun snapshot(port: Int): RetroPortSnapshot = portSnapshots.get(port)

    /** RETRO_DEVICE_JOYPAD bitmask of [port] (bit = RETRO_DEVICE_ID_JOYPAD_*). Any thread. */
    fun buttons(port: Int): Int = snapshot(port).buttons

    /** RETRO_DEVICE_ANALOG: [index] 0 left / 1 right stick, [axis] 0 x / 1 y, −32767…32767. Any thread. */
    fun analog(port: Int, index: Int, axis: Int): Int = snapshot(port).analog(index, axis)

    /** RETRO_DEVICE_INDEX_ANALOG_BUTTON L2/R2 pressure, 0…32767. Any thread. */
    fun trigger(port: Int, index: Int): Int = snapshot(port).trigger(index)

    /** A held virtual button. Always pair down/up; menu, pause and dispose clear it as well. */
    fun touchButton(button: RetroPadButton, pressed: Boolean) {
        reconcileInputSettings()
        val newMask = if (pressed) touchButtons or button.mask else touchButtons and button.mask.inv()
        if (newMask == touchButtons) return
        touchButtons = newMask
        recompute(0)
    }

    /** Virtual stick axes (−1…1). Coexists with a physical stick on the same port. */
    fun touchStick(index: Int, x: Float, y: Float) {
        if (index !in 0..1) return
        reconcileInputSettings()
        val at = index * 2
        val nextX = virtualStick(x)
        val nextY = virtualStick(y)
        if (touchAnalog[at] == nextX && touchAnalog[at + 1] == nextY) return
        touchAnalog[at] = nextX
        touchAnalog[at + 1] = nextY
        recompute(0)
    }

    /** Publish one complete virtual-pad sample without intermediate releases or axis updates. */
    internal fun touchState(frame: RetroTouchFrame) {
        reconcileInputSettings()
        val buttons = frame.buttons and 0xffff
        val lx = virtualStick(frame.leftX)
        val ly = virtualStick(frame.leftY)
        val rx = virtualStick(frame.rightX)
        val ry = virtualStick(frame.rightY)
        if (touchButtons == buttons && touchAnalog[0] == lx && touchAnalog[1] == ly &&
            touchAnalog[2] == rx && touchAnalog[3] == ry) return
        touchButtons = buttons
        touchAnalog[0] = lx
        touchAnalog[1] = ly
        touchAnalog[2] = rx
        touchAnalog[3] = ry
        recompute(0)
    }

    /** Player ports in use by local physical devices; remote claims avoid these where possible. */
    fun localUsedPorts(): Set<Int> = devices.values.mapNotNull { port(it.info) }.toSet()

    /** Main thread: active, enabled physical gameplay input, excluding touch/Companion holds. */
    fun hasActiveGamepad(deviceId: Int): Boolean = devices[deviceId]?.let {
        it.info.kind == RetroInputKind.GAMEPAD && port(it.info) != null &&
            (it.buttons() != 0 || it.motion.hasAnalog())
    } ?: false

    /** Reserve a phone's port so automatically assigned physical controllers skip it. */
    fun reserveRemotePort(port: Int, reserved: Boolean, descriptor: String? = null) {
        if (port !in 0 until RetroPorts.COUNT) return
        if (remoteReserved[port] == reserved && (!reserved || remoteDescriptors[port] == descriptor)) {
            reconcileInputSettings()
            return
        }
        if (remoteReserved[port]) clearRemotePort(port)
        remoteReserved[port] = reserved
        invalidatePorts()
        remoteDescriptors[port] = if (reserved) descriptor else null
        remoteProfileSettings[port] = null
        remoteProfiles[port] = null
        remoteProjections[port] = CompanionInputProjection()
        remoteAppliedProfiles[port] = if (reserved) companionProfile(port) else null
        // A reservation also changes routing without changing the config object.
        reconcileInputSettings(forceRouting = true)
    }

    /** A disconnect/pause is a hard release, not a short tap: never generate a mapped pulse. */
    fun clearRemotePort(port: Int, suppressHeld: Boolean = false) {
        if (port !in 0 until RetroPorts.COUNT || !remoteReserved[port]) return
        resetRemotePortState(port, suppressHeld)
        reconcileInputSettings()
        publishRewind()
        recompute(port)
    }

    private fun resetRemotePortState(port: Int, suppressHeld: Boolean) {
        if (suppressHeld) remoteSuppressed[port] = remoteSuppressed[port] or remoteRawButtons[port]
        else remoteSuppressed[port] = 0
        for (index in 0..1) {
            val at = port * 2 + index
            remoteSuppressedTriggers[at] = suppressHeld &&
                (remoteSuppressedTriggers[at] || remoteRawTriggers[at] > 0)
            remoteRawTriggers[at] = 0
            remoteTriggers[at] = 0
        }
        remoteHoldTimers.cancelWhere { it.first == port }
        remotePulseTimers.cancelWhere { it.first == port }
        remoteHoldOpened.removeAll { it.first == port }
        remoteRawButtons[port] = 0
        remotePulseButtons[port] = 0
        remoteRewindHeld[port] = false
        remoteButtons[port] = 0
        for (axis in 0 until 4) remoteAnalog[port * 4 + axis] = 0
    }

    /** Source buttons that [profile] binds to OSD/rewind/fast-forward actions instead of the game. */
    private fun companionHotkeySources(profile: RetroInputProfile?): Int {
        if (profile == null) return 0
        var mask = 0
        for (source in RetroPadButton.entries) {
            val code = companionControllerKey(source)
            if (profile.opensMenu(code) || profile.holdOpensMenu(code) ||
                profile.rewinds(code) || profile.fastForwards(code)) mask = mask or source.mask
        }
        return mask
    }

    private fun companionProfile(port: Int, settings: RetroInputConfig = config()): RetroInputProfile? {
        val descriptor = remoteDescriptors[port] ?: return null
        if (remoteProfiles[port] == null || remoteProfileSettings[port] !== settings) {
            remoteProfiles[port] = profileContext?.let { context ->
                settings.profile(RetroInputKind.COMPANION, context, deviceDescriptor = descriptor)
            } ?: settings.deviceProfile(RetroInputKind.COMPANION, descriptor)
            remoteProfileSettings[port] = settings
        }
        return remoteProfiles[port]
    }

    /** Labels follow this handset's remap, just as its actual buttons do. Metadata polls only. */
    fun remoteInputDescriptions(port: Int, core: Map<String, String>): Map<String, String> {
        if (port !in 0 until RetroPorts.COUNT) return emptyMap()
        val profile = companionProfile(port)
        return buildMap {
            for (source in RetroPadButton.entries) {
                val code = companionControllerKey(source)
                if (profile != null && (profile.opensMenu(code) || profile.holdOpensMenu(code) ||
                        profile.rewinds(code) || profile.fastForwards(code))) continue
                val target = if (profile == null) source else profile.button(code) ?: continue
                core["$port:${target.id}"]?.let { put("$port:${source.id}", it) }
            }
        }
    }

    /** Complete phone state, rather than synthetic clicks: holds, diagonals and analog axes survive. */
    fun remoteState(port: Int, buttons: Int, leftX: Float, leftY: Float, rightX: Float, rightY: Float,
                    leftTrigger: Float? = null, rightTrigger: Float? = null) {
        if (port !in 0 until RetroPorts.COUNT || !remoteReserved[port]) return
        reconcileInputSettings()
        if (!remoteReserved[port]) return
        val at = port * 4
        val incomingButtons = buttons and 0xffff
        val triggerAt = port * 2
        val incomingLeft = leftTrigger?.let(::pressure) ?: digitalPressure(incomingButtons, RetroPadButton.L2)
        val incomingRight = rightTrigger?.let(::pressure) ?: digitalPressure(incomingButtons, RetroPadButton.R2)
        remoteSuppressedTriggers[triggerAt] = remoteSuppressedTriggers[triggerAt] && incomingLeft > 0
        remoteSuppressedTriggers[triggerAt + 1] = remoteSuppressedTriggers[triggerAt + 1] && incomingRight > 0
        remoteRawTriggers[triggerAt] = incomingLeft
        remoteRawTriggers[triggerAt + 1] = incomingRight
        // A held phone menu button is not another press on every 60Hz heartbeat.
        remoteSuppressed[port] = remoteSuppressed[port] and incomingButtons
        val sourceButtons = incomingButtons and remoteSuppressed[port].inv()
        val profile = companionProfile(port)
        val previousRaw = remoteRawButtons[port]
        val previousPulse = remotePulseButtons[port]
        if (profile != null && previousRaw != sourceButtons) {
            for (source in RetroPadButton.entries) {
                val code = companionControllerKey(source)
                val wasDown = previousRaw and source.mask != 0
                val isDown = sourceButtons and source.mask != 0
                if (isDown == wasDown) continue
                val holdKey = port to source
                if (isDown) {
                    if (profile.opensMenu(code)) {
                        remoteRawButtons[port] = sourceButtons
                        openMenu()
                        return
                    }
                    if (profile.fastForwards(code)) onFastForward()
                    if (profile.holdOpensMenu(code)) {
                        remoteHoldTimers.arm(holdKey, KEY_BINDING_LONG_PRESS_MS) {
                            reconcileInputSettings()
                            if (remoteReserved[port] && remoteAppliedProfiles[port] == profile &&
                                remoteRawButtons[port] and source.mask != 0) {
                                remoteHoldOpened += holdKey
                                openMenu()
                            }
                        }
                    }
                } else if (profile.holdOpensMenu(code)) {
                    val pending = remoteHoldTimers.cancel(holdKey)
                    if (remoteHoldOpened.remove(holdKey).not() && pending) {
                        profile.button(code)?.let { target ->
                            remotePulseButtons[port] = remotePulseButtons[port] or target.mask
                            remotePulseTimers.arm(port to target, PULSE_MS) {
                                remotePulseButtons[port] = remotePulseButtons[port] and target.mask.inv()
                                reconcileInputSettings()
                                recompute(port)
                            }
                        }
                    }
                }
            }
        }
        remoteRawButtons[port] = sourceButtons
        val projection = remoteProjections[port]
        projection.update(profile, sourceButtons)
        val rewind = projection.rewind
        if (rewind != remoteRewindHeld[port]) {
            remoteRewindHeld[port] = rewind
            publishRewind()
        }
        val nextButtons = projection.buttons
        // A full chord must come from this one paired controller, not a heartbeat,
        // a previously suppressed key or buttons held on another player's device.
        if (profile != null && sourceButtons != previousRaw && config().menuCombo.matches(nextButtons)) {
            openMenu()
            return
        }
        val effectiveLeft = if (remoteSuppressedTriggers[triggerAt]) 0 else incomingLeft
        val effectiveRight = if (remoteSuppressedTriggers[triggerAt + 1]) 0 else incomingRight
        val nextLeft = projection.leftPressure(effectiveLeft, effectiveRight)
        val nextRight = projection.rightPressure(effectiveLeft, effectiveRight)
        val nextX = virtualStick(leftX)
        val nextY = virtualStick(leftY)
        val nextRX = virtualStick(rightX)
        val nextRY = virtualStick(rightY)
        // Heartbeat frames are often identical: don't force four-port recompute and native
        // onChanged dispatch every 500 ms when the actual controller state has not moved.
        if (remoteButtons[port] == nextButtons && remoteAnalog[at] == nextX &&
            remoteAnalog[at + 1] == nextY && remoteAnalog[at + 2] == nextRX &&
            remoteAnalog[at + 3] == nextRY && remoteTriggers[triggerAt] == nextLeft &&
            remoteTriggers[triggerAt + 1] == nextRight && remotePulseButtons[port] == previousPulse) return
        remoteButtons[port] = nextButtons
        remoteAnalog[at] = nextX
        remoteAnalog[at + 1] = nextY
        remoteAnalog[at + 2] = nextRX
        remoteAnalog[at + 3] = nextRY
        remoteTriggers[triggerAt] = nextLeft
        remoteTriggers[triggerAt + 1] = nextRight
        recompute(port)
    }

    fun onEvent(event: InputEvent): Boolean = when (event) {
        is KeyEvent -> onKey(event)
        is MotionEvent -> onMotion(event)
        else -> false
    }

    /** The player [info] plays as right now, or null (off or more than four players). */
    fun port(info: RetroInputDevice): Int? {
        val settings = currentPortSettings()
        resolvedPorts[info.descriptor]?.let { return it.takeIf { value -> value >= 0 } }
        val assigned = settings.ports[info.descriptor]
        val result = when {
            assigned != null && assigned != RetroPorts.AUTO -> assigned.takeIf { it in 0 until RetroPorts.COUNT }
            info.kind != RetroInputKind.GAMEPAD -> 0
            else -> {
                var reserved = 0
                for (value in settings.ports.values) if (value in 0 until RetroPorts.COUNT) reserved = reserved or (1 shl value)
                for (value in 0 until RetroPorts.COUNT) if (remoteReserved[value]) reserved = reserved or (1 shl value)
                val existing = automaticPorts[info.descriptor]
                if (existing != null && reserved and (1 shl existing) == 0) existing
                else {
                    var occupied = reserved
                    for ((descriptor, value) in automaticPorts) if (descriptor != info.descriptor)
                        occupied = occupied or (1 shl value)
                    val free = (0 until RetroPorts.COUNT).firstOrNull { occupied and (1 shl it) == 0 }
                    if (free == null) automaticPorts.remove(info.descriptor)
                    else automaticPorts[info.descriptor] = free
                    free
                }
            }
        }
        resolvedPorts[info.descriptor] = result ?: RetroPorts.OFF
        return result
    }

    private fun invalidatePorts() {
        resolvedPorts.clear()
        rumbleRoutes.fill(null)
    }

    private fun currentPortSettings(): RetroInputConfig {
        val settings = config()
        if (portSettings !== settings) {
            if (portSettings?.ports != settings.ports) {
                // Explicit assignments no longer occupy an old automatic slot.
                automaticPorts.keys.removeAll { descriptor ->
                    settings.ports[descriptor]?.let { it != RetroPorts.AUTO } == true
                }
                invalidatePorts()
            }
            portSettings = settings
        }
        return settings
    }

    private fun profile(state: DeviceState, settings: RetroInputConfig = config()): RetroInputProfile {
        if (state.profile == null || state.profileSettings !== settings) {
            state.profile = profileContext?.let {
                settings.profile(state.info.kind, it, deviceDescriptor = state.info.descriptor)
            } ?: settings.deviceProfile(state.info.kind, state.info.descriptor)
            state.profileSettings = settings
        }
        return requireNotNull(state.profile)
    }

    fun onKey(event: KeyEvent): Boolean {
        reconcileInputSettings()
        val state = state(event.deviceId) ?: return false
        val profile = profile(state)
        val code = event.keyCode
        val emergencyBack = state.info.kind == RetroInputKind.REMOTE &&
            code == KeyEvent.KEYCODE_BACK && !profile.opensMenu(code) && !profile.holdOpensMenu(code)
        if (!profile.handles(code) && code !in state.menuKeys && !emergencyBack) return false
        when (event.action) {
            KeyEvent.ACTION_DOWN -> if (event.repeatCount == 0 && code !in state.menuKeys) {
                if (emergencyBack) emergencyBackDown(state, profile, code) else keyDown(state, profile, code)
            }
            KeyEvent.ACTION_UP -> keyUp(state, profile, code, event.isCanceled)
        }
        return true
    }

    private fun emergencyBackDown(state: DeviceState, profile: RetroInputProfile, code: Int) {
        if (state.holds.contains(code)) return
        state.holds.arm(code, EMERGENCY_MENU_HOLD_MS) {
            finishLocalHold(state, profile, code)
        }
    }

    private fun finishLocalHold(state: DeviceState, pressedProfile: RetroInputProfile, code: Int) {
        reconcileInputSettings()
        if (devices[state.info.id] !== state) return
        // The timer already removed its token before invoking this callback.
        // Consume its release even if settings changed meanwhile.
        state.menuKeys += code
        if (state.profile != pressedProfile || port(state.info) == null) return
        openMenu()
    }

    private fun keyDown(state: DeviceState, profile: RetroInputProfile, code: Int) {
        if (profile.rewinds(code)) {
            if (state.rewindKeys.add(code)) publishRewind()
            return
        }
        if (profile.fastForwards(code)) {
            onFastForward()
            return
        }
        if (profile.opensMenu(code)) {
            state.menuKeys += code
            openMenu()
            return
        }
        if (profile.holdOpensMenu(code)) {
            if (state.holds.contains(code)) return
            state.holds.arm(code, KEY_BINDING_LONG_PRESS_MS) {
                finishLocalHold(state, profile, code)
            }
            return
        }
        val button = profile.button(code) ?: return
        state.keys[code] = button
        if (state.info.kind == RetroInputKind.GAMEPAD) {
            val combo = config().menuCombo
            // Only real simultaneous key holds on this device count. Never combine
            // players, stick axes or synthetic short-press pulses into a menu chord.
            if (button.mask and combo.mask != 0) {
                var held = 0
                for (pressed in state.keys.values) held = held or pressed.mask
                if (combo.matches(held)) {
                    // Consume the completing key before publishing a full chord to
                    // the core. Do not delay ordinary single-button gameplay.
                    state.menuKeys += state.keys.filterValues { it.mask and combo.mask != 0 }.keys
                    openMenu()
                    return
                }
            }
        }
        update(state)
    }

    private fun keyUp(state: DeviceState, profile: RetroInputProfile, code: Int, canceled: Boolean) {
        if (state.menuKeys.remove(code)) return
        if (state.rewindKeys.remove(code)) {
            publishRewind()
            return
        }
        if (state.holds.cancel(code)) {
            // A short press of a menu-hold key is its button, long enough for the core to see it.
            val button = profile.button(code)
            if (button != null && !canceled) pulse(state, button)
            return
        }
        if (state.keys.remove(code) != null) update(state)
    }

    private fun pulse(state: DeviceState, button: RetroPadButton) {
        state.pulseButtons = state.pulseButtons or button.mask
        state.pulses.arm(button, PULSE_MS) {
            state.pulseButtons = state.pulseButtons and button.mask.inv()
            reconcileInputSettings()
            if (devices[state.info.id] === state) update(state)
        }
        update(state)
    }

    fun onMotion(event: MotionEvent): Boolean {
        if (!event.isFromSource(InputDevice.SOURCE_JOYSTICK) || event.actionMasked != MotionEvent.ACTION_MOVE) return false
        reconcileInputSettings()
        val state = state(event.deviceId) ?: return false
        val profile = profile(state)
        fun mapped(code: Int): Int = profile.button(code)?.mask ?: 0
        var buttons = 0
        val hatX = event.getAxisValue(MotionEvent.AXIS_HAT_X)
        val hatY = event.getAxisValue(MotionEvent.AXIS_HAT_Y)
        if (hatX <= -0.5f) buttons = buttons or mapped(KeyEvent.KEYCODE_DPAD_LEFT)
        if (hatX >= 0.5f) buttons = buttons or mapped(KeyEvent.KEYCODE_DPAD_RIGHT)
        if (hatY <= -0.5f) buttons = buttons or mapped(KeyEvent.KEYCODE_DPAD_UP)
        if (hatY >= 0.5f) buttons = buttons or mapped(KeyEvent.KEYCODE_DPAD_DOWN)
        val hat = buttons
        val left = pressure(state.layout.leftTriggerValue(event))
        val right = pressure(state.layout.rightTriggerValue(event))
        fun triggerTarget(code: Int): RetroPadButton? {
            val target = profile.button(code) ?: return null
            return if (profile.opensMenu(code) || profile.holdOpensMenu(code) ||
                profile.rewinds(code) || profile.fastForwards(code)) null else target
        }
        val leftTarget = triggerTarget(KeyEvent.KEYCODE_BUTTON_L2)
        val rightTarget = triggerTarget(KeyEvent.KEYCODE_BUTTON_R2)
        if (left >= (ANALOG_MAX + 1) / 2) buttons = buttons or (leftTarget?.mask ?: 0)
        if (right >= (ANALOG_MAX + 1) / 2) buttons = buttons or (rightTarget?.mask ?: 0)
        // Avoid captured mutable values (IntRef allocations) in this high-rate path.
        val mappedLeft = maxOf(if (leftTarget == RetroPadButton.L2) left else 0,
            if (rightTarget == RetroPadButton.L2) right else 0)
        val mappedRight = maxOf(if (leftTarget == RetroPadButton.R2) left else 0,
            if (rightTarget == RetroPadButton.R2) right else 0)
        if (state.motion.update(
                buttons, hat, stick(event.getAxisValue(MotionEvent.AXIS_X)),
                stick(event.getAxisValue(MotionEvent.AXIS_Y)),
                stick(state.layout.rightStickX(event)), stick(state.layout.rightStickY(event)),
                mappedLeft, mappedRight, left, right,
            )) update(state)
        return true
    }

    // Local controllers and paired phones share a single rewind hold.
    // Only the aggregate transition may start or stop the native action.
    private fun publishRewind() {
        val held = devices.values.any { it.rewindKeys.isNotEmpty() } || remoteRewindHeld.any { it }
        if (held == rewindPublished) return
        rewindPublished = held
        onRewind(held)
    }

    /** Physical gamepads assigned to [port], even after pause releases their held input. */
    fun rumbleDeviceIds(port: Int): List<Int> {
        if (port !in 0 until RetroPorts.COUNT) return emptyList()
        currentPortSettings()
        rumbleRoutes[port]?.let { return it }
        // Preserve observed-device order and the existing automatic assignment rules.
        return buildList {
            for (info in observedDevices.values) {
                if (info.kind == RetroInputKind.GAMEPAD && port(info) == port) add(info.id)
            }
        }.also { rumbleRoutes[port] = it }
    }

    /** Lets go of everything (game paused, menu opened, focus lost). */
    fun releaseAll() {
        devices.values.forEach { state -> state.holds.clear(); state.pulses.clear() }
        devices.clear()
        touchButtons = 0
        touchAnalog.fill(0)
        for (port in 0 until RetroPorts.COUNT) if (remoteReserved[port]) resetRemotePortState(port, suppressHeld = true)
        remoteButtons.fill(0)
        remoteAnalog.fill(0)
        remoteTriggers.fill(0)
        publishRewind()
        for (port in 0 until RetroPorts.COUNT) recompute(port)
    }

    fun deviceRemoved(deviceId: Int) {
        val state = devices.remove(deviceId)
        val info = observedDevices.remove(deviceId) ?: state?.info
        if (info?.kind == RetroInputKind.GAMEPAD) automaticPorts.remove(info.descriptor)
        invalidatePorts()
        state?.holds?.clear()
        state?.pulses?.clear()
        reconcileInputSettings(forceRouting = true)
    }

    private fun openMenu() {
        // The game must not keep running with buttons held while its menu is open.
        devices.values.forEach { state ->
            // All held physical actions, including another device's
            // pending menu hold, must receive UP before a fresh press.
            state.menuKeys += state.keys.keys
            state.menuKeys += state.rewindKeys
            state.menuKeys += state.holds.keys()
            state.rewindKeys.clear()
            state.holds.clear()
            state.pulses.clear()
            state.keys.clear()
            state.motion.resetAll()
            state.pulseButtons = 0
        }
        touchButtons = 0
        touchAnalog.fill(0)
        for (port in 0 until RetroPorts.COUNT) {
            if (remoteReserved[port]) resetRemotePortState(port, suppressHeld = true)
        }
        remoteButtons.fill(0)
        remoteAnalog.fill(0)
        remoteTriggers.fill(0)
        publishRewind()
        recomputeAll()
        onMenu()
    }

    // Main-thread reconciliation runs once per immutable config change,
    // before an unchanged heartbeat or a key now assigned to OFF.
    // Moving a held controller keeps its input but clears its old port.
    // A changed mapping retires the previous logical actions.
    private fun reconcileInputSettings(forceRouting: Boolean = false) {
        val settings = currentPortSettings()
        val previous = appliedSettings
        if (previous === settings && !forceRouting) return
        appliedSettings = settings
        var changed = forceRouting || (previous != null &&
            (previous.ports != settings.ports || previous.dpadAsStick != settings.dpadAsStick))
        val iterator = devices.values.iterator()
        while (iterator.hasNext()) {
            val state = iterator.next()
            if (port(state.info) == null) {
                state.holds.clear()
                state.pulses.clear()
                iterator.remove()
                changed = true
                continue
            }
            val oldProfile = state.profile
            val newProfile = profile(state, settings)
            if (oldProfile != null && oldProfile != newProfile) {
                state.menuKeys += state.keys.keys
                state.menuKeys += state.holds.keys()
                state.menuKeys += state.rewindKeys
                state.holds.clear()
                state.pulses.clear()
                state.keys.clear()
                state.rewindKeys.clear()
                state.motion.resetActions()
                state.pulseButtons = 0
                // Physical stick axes are independent of button mappings.
                changed = true
            }
        }
        for (port in 0 until RetroPorts.COUNT) if (remoteReserved[port]) {
            val next = companionProfile(port, settings)
            val previous = remoteAppliedProfiles[port]
            if (previous != next) {
                // A remap applies to held game buttons on the next packet. Only a key
                // that is a menu/rewind/fast-forward hotkey in the old or new profile
                // must be released first: a hold never becomes a game press or an
                // OSD/rewind action halfway through.
                val heldHotkeys = remoteRawButtons[port] and
                    (companionHotkeySources(previous) or companionHotkeySources(next))
                val heldLeft = remoteRawTriggers[port * 2] > 0
                val heldRight = remoteRawTriggers[port * 2 + 1] > 0
                resetRemotePortState(port, suppressHeld = false)
                remoteSuppressed[port] = heldHotkeys
                remoteSuppressedTriggers[port * 2] = heldLeft && heldHotkeys and RetroPadButton.L2.mask != 0
                remoteSuppressedTriggers[port * 2 + 1] = heldRight && heldHotkeys and RetroPadButton.R2.mask != 0
                remoteAppliedProfiles[port] = next
                changed = true
            }
        }
        if (changed) {
            publishRewind()
            recomputeAll()
        }
    }

    private fun state(deviceId: Int): DeviceState? {
        devices[deviceId]?.let { existing ->
            return existing.takeIf { port(it.info) != null }
        }
        val info = device(deviceId)
        if (port(info) == null) return null
        if (observedDevices.put(deviceId, info) != info) rumbleRoutes.fill(null)
        return DeviceState(info, axisLayout(deviceId), schedule).also { devices[deviceId] = it }
    }

    private fun update(state: DeviceState) {
        val port = port(state.info) ?: return
        recompute(port)
    }

    private fun recomputeAll() {
        for (port in 0 until RetroPorts.COUNT) recompute(port)
    }

    private fun recompute(port: Int) {
        val virtualButtons = remoteButtons[port] or remotePulseButtons[port] or (if (port == 0) touchButtons else 0)
        var buttons = virtualButtons
        val at = port * 4
        val triggerAt = port * 2
        fun strongest(a: Int, b: Int): Int = if (abs(a) >= abs(b)) a else b
        var leftX = 0
        var leftY = 0
        var rightX = 0
        var rightY = 0
        val pulseAndTouch = remotePulseButtons[port] or (if (port == 0) touchButtons else 0)
        var leftTrigger = maxOf(remoteTriggers[triggerAt], digitalPressure(pulseAndTouch, RetroPadButton.L2))
        var rightTrigger = maxOf(remoteTriggers[triggerAt + 1], digitalPressure(pulseAndTouch, RetroPadButton.R2))
        // One pass, without allocating filtered device lists or six lists of candidate axes.
        for (state in devices.values) {
            if (port(state.info) != port) continue
            val digital = state.digitalButtons()
            val motion = state.motion
            buttons = buttons or motion.axisButtons or digital
            leftX = strongest(leftX, motion.leftX)
            leftY = strongest(leftY, motion.leftY)
            rightX = strongest(rightX, motion.rightX)
            rightY = strongest(rightY, motion.rightY)
            leftTrigger = maxOf(leftTrigger, motion.leftTrigger, digitalPressure(digital, RetroPadButton.L2))
            rightTrigger = maxOf(rightTrigger, motion.rightTrigger, digitalPressure(digital, RetroPadButton.R2))
        }
        // Preserve physical-device priority for equal opposing travel, then remote, then touch.
        leftX = strongest(leftX, remoteAnalog[at])
        leftY = strongest(leftY, remoteAnalog[at + 1])
        rightX = strongest(rightX, remoteAnalog[at + 2])
        rightY = strongest(rightY, remoteAnalog[at + 3])
        if (port == 0) {
            leftX = strongest(leftX, touchAnalog[0])
            leftY = strongest(leftY, touchAnalog[1])
            rightX = strongest(rightX, touchAnalog[2])
            rightY = strongest(rightY, touchAnalog[3])
        }
        if (config().dpadAsStick) {
            if (leftX == 0) leftX = dpadAxis(buttons, 0)
            if (leftY == 0) leftY = dpadAxis(buttons, 1)
        }
        if (portSnapshots.publish(port, buttons, leftX, leftY, rightX, rightY, leftTrigger, rightTrigger)) {
            onPortChanged?.invoke(port)
            onChanged?.invoke()
        }
    }

    private fun digitalPressure(buttons: Int, button: RetroPadButton): Int =
        if (buttons and button.mask != 0) ANALOG_MAX else 0

    private fun pressure(value: Float): Int =
        if (!value.isFinite()) 0 else (value.coerceIn(0f, 1f) * ANALOG_MAX).roundToInt()

    private fun dpadAxis(buttons: Int, axis: Int): Int {
        val negative = if (axis == 0) RetroPadButton.LEFT else RetroPadButton.UP
        val positive = if (axis == 0) RetroPadButton.RIGHT else RetroPadButton.DOWN
        return when {
            buttons and negative.mask != 0 && buttons and positive.mask == 0 -> -ANALOG_MAX
            buttons and positive.mask != 0 && buttons and negative.mask == 0 -> ANALOG_MAX
            else -> 0
        }
    }

    // Touch/Companion axes already have a configurable radial deadzone. Applying the
    // hardware deadzone again would discard their fine travel (including a user-selected 0%).
    private fun virtualStick(value: Float): Int =
        if (!value.isFinite()) 0 else (value.coerceIn(-1f, 1f) * ANALOG_MAX).roundToInt()

    private fun stick(value: Float): Int =
        if (!value.isFinite() || abs(value) < STICK_DEADZONE) 0 else (value.coerceIn(-1f, 1f) * ANALOG_MAX).roundToInt()

    internal companion object {
        const val ANALOG_MAX = 0x7fff
        const val PULSE_MS = 80L
        const val STICK_DEADZONE = 0.1f
        const val EMERGENCY_MENU_HOLD_MS = 1_800L
    }
}

/** Real devices someone can play with: controllers, keyboards and remotes with arrow keys. */
fun playableInputDevices(): List<RetroInputDevice> = InputDevice.getDeviceIds().toList()
    .mapNotNull { id -> InputDevice.getDevice(id)?.takeIf { !it.isVirtual }?.let { id to it } }
    .map { (id, device) -> retroInputDevice(id) to device }
    .filter { (info, device) ->
        info.kind != RetroInputKind.REMOTE ||
            (device.supportsSource(InputDevice.SOURCE_KEYBOARD) && device.hasKeys(KeyEvent.KEYCODE_DPAD_UP).firstOrNull() == true)
    }
    .map { it.first }
    .distinctBy { it.descriptor }

/** Classifies a real input device; unknown or virtual sources (phone remote) count as remote. */
fun retroInputDevice(deviceId: Int): RetroInputDevice {
    val device = InputDevice.getDevice(deviceId)
        ?: return RetroInputDevice(deviceId, RetroInputKind.REMOTE, "virtual", "")
    val kind = when {
        device.supportsSource(InputDevice.SOURCE_JOYSTICK) ||
            (device.supportsSource(InputDevice.SOURCE_GAMEPAD) && device.hasKeys(KeyEvent.KEYCODE_BUTTON_A).firstOrNull() == true) ->
            RetroInputKind.GAMEPAD
        device.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC -> RetroInputKind.KEYBOARD
        else -> RetroInputKind.REMOTE
    }
    return RetroInputDevice(deviceId, kind, device.descriptor ?: "device-$deviceId", device.name.orEmpty())
}
