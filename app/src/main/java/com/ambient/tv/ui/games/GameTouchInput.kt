package com.ambient.tv.ui.games

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize
import com.ambient.tv.ui.gamepad.retro.RetroPadButton
import com.ambient.tv.ui.gamepad.retro.TouchControlStyle
import com.ambient.tv.ui.gamepad.retro.RetroTouchFrame
import com.ambient.tv.ui.gamepad.retro.retroTouchDirectionBits
import kotlin.math.abs
import kotlin.math.hypot

/** One continuous face-button area lets a thumb roll between buttons without being lifted. */
internal val GameTouchLayout.faceButtonsBounds: Rect?
    get() {
        val faces = faces.mapNotNull { buttons[it] }
        if (faces.isEmpty()) return null
        return Rect(
            faces.minOf { it.left }, faces.minOf { it.top },
            faces.maxOf { it.right }, faces.maxOf { it.bottom },
        )
    }

internal data class GameTouchInputState(
    val buttons: Set<RetroPadButton> = emptySet(),
    val leftStick: Offset = Offset.Zero,
    val rightStick: Offset = Offset.Zero,
    val leftStickHeld: Boolean = false,
    val rightStickHeld: Boolean = false,
)

/** One light pulse for newly pressed game buttons; movement, held contacts and release are silent. */
internal fun gameTouchButtonFeedback(
    enabled: Boolean,
    previous: Set<RetroPadButton>,
    current: Set<RetroPadButton>,
): Boolean = enabled && current.any { button ->
    button !in previous && when (button) {
        RetroPadButton.UP, RetroPadButton.DOWN, RetroPadButton.LEFT, RetroPadButton.RIGHT -> false
        else -> true
    }
}

/**
 * Shared contact state for the on-screen pad. Positions are in the layout's logical dp space.
 * Each visual receiver forwards its captured pointers here, including moves outside its bounds;
 * gaps have no receiver and can still deliver native pointer input to the game underneath.
 *
 * Like RetroArch's dpad_area / abxy_area, the two digital clusters have eight angular sectors.
 * A face-button gesture can roll into an adjacent button (or their two-button sector). D-pad
 * and analog gestures stay with their original control, even if the thumb slips off its edge.
 */
internal class GameTouchInput(private val layout: GameTouchLayout,
    style: TouchControlStyle = TouchControlStyle(),
    private val singleDirectionDpad: Boolean = false,
) {
    private val deadzone = style.normalized().stickDeadzonePercent / 100f
    private val diagonalBoundary = when (style.diagonalSensitivity) {
        0 -> .65f
        2 -> .25f
        else -> .41421356f
    }
    private enum class Target { DPAD, LEFT_STICK, RIGHT_STICK, FACES, BUTTONS, IGNORED_STICK }
    private class Contact(val target: Target, var position: Offset) {
        var buttons = 0
        var stick = Offset.Zero
        val holdsStick: Boolean get() = target == Target.LEFT_STICK || target == Target.RIGHT_STICK
    }

    private val contacts = linkedMapOf<Long, Contact>()
    private val faces = layout.faceButtonsBounds
    private val faceButtons = layout.faces.fold(0) { mask, button -> mask or button.mask }
    private var buttonMask = 0
    private var batchDepth = 0
    private var stateDirty = false

    /** Multiple contact changes from one pointer event publish only their final aggregate. */
    inline fun batch(change: () -> Unit) {
        batchDepth++
        try {
            change()
        } finally {
            batchDepth--
            if (batchDepth == 0 && stateDirty) {
                stateDirty = false
                updateState()
            }
        }
    }

    private fun requestStateUpdate() {
        if (batchDepth != 0) stateDirty = true else updateState()
    }

    var state: GameTouchInputState = GameTouchInputState()
        private set

    /** True also means a neutral cluster-center contact was captured and must be consumed. */
    fun press(id: Long, position: Offset): Boolean {
        if (id in contacts) return move(id, position)
        if (!finiteTouchPosition(position)) return false
        var target = when {
            layout.dpad?.contains(position) == true -> Target.DPAD
            layout.leftStick?.contains(position) == true -> Target.LEFT_STICK
            layout.rightStick?.contains(position) == true -> Target.RIGHT_STICK
            faces?.contains(position) == true -> Target.FACES
            layout.buttons.values.any { it.contains(position) } -> Target.BUTTONS
            else -> return false
        }
        // A second finger must neither move an occupied stick nor take it over on release.
        // It remains captured until UP, so it cannot turn into a stray OSD/native-screen tap.
        if ((target == Target.LEFT_STICK || target == Target.RIGHT_STICK) &&
            contacts.values.any { it.target == target }) {
            target = Target.IGNORED_STICK
        }
        val contact = Contact(target, position)
        contacts[id] = contact
        if (refresh(contact) || contact.holdsStick) requestStateUpdate()
        return true
    }

    fun move(id: Long, position: Offset): Boolean {
        val contact = contacts[id] ?: return false
        if (contact.target != Target.IGNORED_STICK && contact.position != position) {
            contact.position = position
            if (refresh(contact)) requestStateUpdate()
        }
        return true
    }

    fun release(id: Long): Boolean {
        val contact = contacts.remove(id) ?: return false
        if (contact.buttons != 0 || contact.holdsStick) requestStateUpdate()
        return true
    }

    /** Cancel the shared gesture only if this receiver still owns a live contact.
     * A stale cancellation after a lifecycle clear must not release a new gesture.
     */
    fun cancelGesture(id: Long): Boolean {
        if (id !in contacts) return false
        clear()
        return true
    }

    /** Cancel, orientation changes and removal of the overlay always leave a neutral pad. */
    fun clear() {
        contacts.clear()
        requestStateUpdate()
    }

    /** Re-evaluate only the moving contact, without allocating digital button sets. */
    private fun refresh(contact: Contact): Boolean {
        val position = contact.position
        val buttons = when (contact.target) {
            Target.DPAD -> layout.dpad?.let { dpadMask(position, it, diagonalBoundary, singleDirectionDpad) } ?: 0
            Target.FACES -> faceMaskAt(position)
            Target.BUTTONS -> utilityMaskAt(position)
            else -> 0
        }
        val stick = when (contact.target) {
            Target.LEFT_STICK -> layout.leftStick?.let { stickAxes(position, it, deadzone) } ?: Offset.Zero
            Target.RIGHT_STICK -> layout.rightStick?.let { stickAxes(position, it, deadzone) } ?: Offset.Zero
            else -> Offset.Zero
        }
        if (buttons == contact.buttons && stick == contact.stick) return false
        contact.buttons = buttons
        contact.stick = stick
        return true
    }

    private fun updateState() {
        var leftStick = Offset.Zero
        var rightStick = Offset.Zero
        var leftStickHeld = false
        var rightStickHeld = false
        var mask = 0
        for (contact in contacts.values) {
            mask = mask or contact.buttons
            when (contact.target) {
                Target.LEFT_STICK -> { leftStick = contact.stick; leftStickHeld = true }
                Target.RIGHT_STICK -> { rightStick = contact.stick; rightStickHeld = true }
                else -> Unit
            }
        }
        if (mask == buttonMask && leftStick == state.leftStick && rightStick == state.rightStick &&
            leftStickHeld == state.leftStickHeld && rightStickHeld == state.rightStickHeld) return
        val buttons = if (mask == buttonMask) state.buttons else buttonsFromMask(mask)
        buttonMask = mask
        state = GameTouchInputState(buttons, leftStick, rightStick, leftStickHeld, rightStickHeld)
    }

    // A captured thumb cluster can roll within its own area, but cannot activate a
    // different cluster or a utility key (e.g. Start/Power) while leaving that area.
    private fun faceMaskAt(position: Offset): Int {
        if (!finiteTouchPosition(position) || faces == null || !faces.contains(position)) return 0
        if (layout.faceShape != GameTouchFaceShape.DIAMOND) return rolledFaceMask(position)
        return eightWayMask(
            position, faces, deadzone = .16f,
            up = RetroPadButton.X, down = RetroPadButton.B,
            left = RetroPadButton.Y, right = RetroPadButton.A,
        ) and faceButtons
    }

    private fun utilityMaskAt(position: Offset): Int {
        if (!finiteTouchPosition(position)) return 0
        return layout.buttons.entries.firstOrNull { (button, bounds) ->
            button.mask and faceButtons == 0 && bounds.contains(position)
        }?.key?.mask ?: 0
    }

    /** Two-/three-/six-button pads keep rolling chords without exposing phantom ABXY inputs. */
    private fun rolledFaceMask(position: Offset): Int {
        var nearest: RetroPadButton? = null
        var next: RetroPadButton? = null
        var distance = Float.POSITIVE_INFINITY
        var nextDistance = Float.POSITIVE_INFINITY
        layout.faces.forEach { button ->
            val bounds = layout.buttons[button] ?: return@forEach
            val x = (position.x - bounds.center.x) / bounds.width
            val y = (position.y - bounds.center.y) / bounds.height
            val squared = x * x + y * y
            if (squared < distance) {
                next = nearest; nextDistance = distance
                nearest = button; distance = squared
            } else if (squared < nextDistance) {
                next = button; nextDistance = squared
            }
        }
        var mask = 0
        if (distance <= .64f) mask = mask or (nearest?.mask ?: 0)
        if (nextDistance <= .64f && nextDistance <= distance + .15f) mask = mask or (next?.mask ?: 0)
        return mask
    }
}

/** Angular sectors keep cardinal/diagonal directions consistent at every thumb distance. */
internal fun touchDpadDirections(position: Offset, size: IntSize): Set<RetroPadButton> =
    buttonsFromMask(dpadMask(position, Rect(0f, 0f, size.width.toFloat(), size.height.toFloat())))

private fun finiteTouchPosition(position: Offset): Boolean =
    position != Offset.Unspecified && position.x.isFinite() && position.y.isFinite()

private fun buttonsFromMask(mask: Int): Set<RetroPadButton> = if (mask == 0) emptySet() else buildSet {
    for (button in RetroPadButton.entries) if (mask and button.mask != 0) add(button)
}

private fun dpadMask(position: Offset, bounds: Rect, diagonalBoundary: Float = .41421356f,
    singleDirection: Boolean = false): Int = eightWayMask(
    position, bounds, deadzone = .22f, diagonalBoundary = diagonalBoundary, singleDirection = singleDirection,
    up = RetroPadButton.UP, down = RetroPadButton.DOWN,
    left = RetroPadButton.LEFT, right = RetroPadButton.RIGHT,
)

private fun eightWayMask(
    position: Offset,
    bounds: Rect,
    deadzone: Float,
    up: RetroPadButton,
    down: RetroPadButton,
    left: RetroPadButton,
    right: RetroPadButton,
    diagonalBoundary: Float = .41421356f,
    singleDirection: Boolean = false,
): Int {
    if (!finiteTouchPosition(position) || bounds.width <= 0f || bounds.height <= 0f) return 0
    val x = (position.x - bounds.center.x) / (bounds.width / 2f)
    val y = (position.y - bounds.center.y) / (bounds.height / 2f)
    if (!x.isFinite() || !y.isFinite() || hypot(x, y) <= deadzone) return 0
    // Action pads select one command per contact rather than a movement diagonal.
    if (singleDirection) return if (abs(x) >= abs(y)) (if (x < 0f) left else right).mask
        else (if (y < 0f) up else down).mask
    // tan(22.5 degrees): four cardinal and four diagonal sectors, each 45 degrees wide.
    var mask = 0
    if (abs(x) >= abs(y) * diagonalBoundary) mask = mask or (if (x < 0f) left else right).mask
    if (abs(y) >= abs(x) * diagonalBoundary) mask = mask or (if (y < 0f) up else down).mask
    return mask
}

/** A small radial deadzone prevents center jitter; the remaining travel spans the full range. */
internal fun touchStickAxes(position: Offset, size: IntSize): Offset =
    stickAxes(position, Rect(0f, 0f, size.width.toFloat(), size.height.toFloat()))

private fun stickAxes(position: Offset, bounds: Rect, deadzone: Float = .12f): Offset {
    if (!finiteTouchPosition(position) || bounds.width <= 0f || bounds.height <= 0f) return Offset.Zero
    val x = (position.x - bounds.center.x) / (bounds.width * .42f)
    val y = (position.y - bounds.center.y) / (bounds.height * .42f)
    val distance = hypot(x, y)
    if (!distance.isFinite() || distance <= deadzone) return Offset.Zero
    val strength = (distance.coerceAtMost(1f) - deadzone) / (1f - deadzone)
    return Offset(x / distance * strength, y / distance * strength)
}

/**
 * N64 visual slots are projected onto the real input contract before sending local or remote
 * input. Both pinned N64 cores use B/Y for A/B. Standard mode uses the right analog axes for
 * C directions; independent mode uses X/A/L/R and moves the shoulder buttons to Select/R2.
 */
internal fun n64IndependentTouchMapping(actions: Map<RetroPadButton, String>): Boolean =
    actions.values.any { it.equals("C-Left", ignoreCase = true) } &&
        actions.values.any { it.equals("L Shoulder", ignoreCase = true) }

private val N64_C_SLOTS = setOf(RetroPadButton.X, RetroPadButton.A, RetroPadButton.L3, RetroPadButton.R3)

internal fun gameTouchN64Buttons(buttons: Set<RetroPadButton>, independent: Boolean): Set<RetroPadButton> {
    if (buttons.none { it in N64_C_SLOTS || (independent && (it == RetroPadButton.L || it == RetroPadButton.R)) })
        return buttons
    return buildSet {
        for (button in buttons) {
            if (button in N64_C_SLOTS) continue
            add(if (!independent) button else when (button) {
                RetroPadButton.L -> RetroPadButton.SELECT
                RetroPadButton.R -> RetroPadButton.R2
                else -> button
            })
        }
    }
}

internal fun gameTouchOutputState(
    state: GameTouchInputState,
    presentation: GameTouchPresentation,
    independentN64: Boolean,
    cachedN64Buttons: Set<RetroPadButton>? = null,
): GameTouchInputState {
    if (presentation.stickActions.isNotEmpty()) {
        fun keypad(axis: Offset, index: Int): Offset {
            val actions = presentation.stickActions.getOrNull(index).orEmpty()
            if (actions.isEmpty()) return axis
            return when (gameTouchKeypadDirection(axis, actions)) {
                RetroPadButton.LEFT -> Offset(-1f, 0f)
                RetroPadButton.RIGHT -> Offset(1f, 0f)
                RetroPadButton.UP -> Offset(0f, -1f)
                RetroPadButton.DOWN -> Offset(0f, 1f)
                else -> Offset.Zero
            }
        }
        return state.copy(leftStick = keypad(state.leftStick, 0), rightStick = keypad(state.rightStick, 1))
    }
    if (!presentation.n64) return state
    fun held(button: RetroPadButton) = if (button in state.buttons) 1f else 0f
    // The pinned N64 cores use the native BUTTONS bit layout; the X axis is conventional.
    val x = held(RetroPadButton.R3) - held(RetroPadButton.L3)
    val y = held(RetroPadButton.A) - held(RetroPadButton.X)
    val horizontal = RetroPadButton.L3 in state.buttons || RetroPadButton.R3 in state.buttons
    val vertical = RetroPadButton.X in state.buttons || RetroPadButton.A in state.buttons
    return state.copy(
        buttons = cachedN64Buttons ?: gameTouchN64Buttons(state.buttons, independentN64),
        rightStick = Offset(if (horizontal) x else state.rightStick.x,
            if (vertical) y else state.rightStick.y),
    )
}

/** A keypad press is a single cardinal; reject unassigned directions and diagonals as chords. */
internal fun gameTouchKeypadDirection(axis: Offset, actions: Map<RetroPadButton, String>): RetroPadButton? {
    if (!finiteTouchPosition(axis) || hypot(axis.x, axis.y) < .25f) return null
    val direction = if (abs(axis.x) >= abs(axis.y))
        (if (axis.x < 0f) RetroPadButton.LEFT else RetroPadButton.RIGHT)
    else (if (axis.y < 0f) RetroPadButton.UP else RetroPadButton.DOWN)
    return direction.takeIf { it in actions }
}

/** Convert one projected touch update into the same local/remote pad frame. */
internal fun gameTouchFrame(raw: GameTouchInputState, projected: GameTouchInputState,
                            presentation: GameTouchPresentation): RetroTouchFrame {
    val left = if (presentation.stickActions.getOrNull(0).orEmpty().isNotEmpty())
        retroTouchDirectionBits(projected.leftStick.x, projected.leftStick.y) else 0
    val right = if (presentation.n64) {
        (if (RetroPadButton.L3 in raw.buttons) 1 else 0) or
            (if (RetroPadButton.R3 in raw.buttons) 2 else 0) or
            (if (RetroPadButton.X in raw.buttons) 4 else 0) or
            (if (RetroPadButton.A in raw.buttons) 8 else 0)
    } else if (presentation.stickActions.getOrNull(1).orEmpty().isNotEmpty())
        retroTouchDirectionBits(projected.rightStick.x, projected.rightStick.y) else 0
    return RetroTouchFrame(projected.buttons.fold(0) { mask, button -> mask or button.mask },
        projected.leftStick.x, projected.leftStick.y, projected.rightStick.x, projected.rightStick.y,
        left or (right shl 4))
}
