package com.ambient.tv.ui.games

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.ambient.tv.games.GameTouchMode
import com.ambient.tv.ui.gamepad.retro.RetroPadButton
import com.ambient.tv.ui.gamepad.retro.TouchControlStyle
import com.ambient.tv.ui.gamepad.retro.RetroTouchFrame
import kotlin.math.roundToInt

private val DPAD_BUTTONS = setOf(
    RetroPadButton.UP, RetroPadButton.DOWN, RetroPadButton.LEFT, RetroPadButton.RIGHT,
)

/**
 * Shared by local play and the phone's TV controller. Neo-RetroPad's flat outlines and continuous
 * eight-way areas are drawn natively: artwork and hit areas are deliberately separate. Only the
 * control areas receive pointers; the rest of the picture stays available to native touch cores.
 */
@Composable
internal fun GameTouchControls(
    mode: GameTouchMode,
    onButton: (RetroPadButton, Boolean) -> Unit,
    onStick: (Int, Float, Float) -> Unit,
    modifier: Modifier = Modifier,
    onDpadDirections: ((Set<RetroPadButton>) -> Unit)? = null,
    portrait: Boolean? = null,
    applySafeInsets: Boolean = true,
    // The remote sends one complete button mask per change, including a direct A-to-B slide.
    onButtonsChanged: ((Set<RetroPadButton>) -> Unit)? = null,
    style: TouchControlStyle = TouchControlStyle(),
    presentation: GameTouchPresentation = GameTouchPresentation.Generic,
    coreActions: Map<RetroPadButton, String> = emptyMap(),
    layoutOverride: GameTouchLayout? = null,
    onFrame: ((RetroTouchFrame) -> Unit)? = null,
) {
    BoxWithConstraints(modifier.then(if (applySafeInsets) Modifier.safeDrawingPadding() else Modifier)) {
        val tall = portrait ?: (maxWidth < maxHeight)
        val density = LocalDensity.current.density
        val opacity = style.opacityPercent.coerceIn(25, 100) / 100f
        val lifecycleOwner = LocalLifecycleOwner.current
        val pulse by rememberUpdatedState(rememberGameButtonHaptic())
        val buttonHaptics by rememberUpdatedState(style.buttonHaptics)
        // Only size and the active orientation's position affect geometry. Opacity,
        // haptics and input tuning must not rebuild the layout.
        val verticalPosition = if (tall) style.portraitPosition else style.landscapePosition
        val layout = remember(mode, maxWidth, maxHeight, tall, style.scalePercent, verticalPosition, presentation, layoutOverride) {
            layoutOverride ?: gameTouchLayout(mode, maxWidth.value, maxHeight.value, tall, style, presentation)
        }
        // A new layout cancels every old contact before its new targets become interactive.
        val independentN64 = presentation.n64 && n64IndependentTouchMapping(coreActions)
        key(layout, presentation, independentN64, style.stickDeadzonePercent, style.diagonalSensitivity, density, lifecycleOwner) {
            val input = remember { GameTouchInput(layout, style,
                singleDirectionDpad = presentation.dpadActions.isNotEmpty()) }
            var state by remember { mutableStateOf(input.state) }
            val projection = remember { GameTouchProjection(input.state, presentation, independentN64) }
            val currentOnButton by rememberUpdatedState(onButton)
            val currentOnStick by rememberUpdatedState(onStick)
            val currentOnDpad by rememberUpdatedState(onDpadDirections)
            val currentOnButtons by rememberUpdatedState(onButtonsChanged)
            val currentOnFrame by rememberUpdatedState(onFrame)
            val publish: () -> Unit = publish@{
                val previousRaw = state
                val nextRaw = input.state
                if (previousRaw == nextRaw) return@publish
                state = nextRaw
                val previous = projection.output
                val wholeFrame = currentOnFrame
                val previousFrame = if (wholeFrame != null) projection.frame else null
                projection.update(nextRaw)
                val next = projection.output
                if (wholeFrame != null) {
                    val nextFrame = projection.frame
                    if (previousFrame != nextFrame) wholeFrame(nextFrame)
                } else {
                    if (previous.buttons != next.buttons) {
                        val wholePad = currentOnButtons
                        if (wholePad != null) wholePad(next.buttons)
                        else {
                            val dpad = currentOnDpad
                            if (dpad != null && previous.buttons.intersect(DPAD_BUTTONS) != next.buttons.intersect(DPAD_BUTTONS)) {
                                dpad(next.buttons.intersect(DPAD_BUTTONS))
                            }
                            (previous.buttons + next.buttons).forEach { button ->
                                if ((dpad == null || button !in DPAD_BUTTONS) &&
                                    (button in previous.buttons) != (button in next.buttons)) {
                                    currentOnButton(button, button in next.buttons)
                                }
                            }
                        }
                    }
                    if (previous.leftStick != next.leftStick) currentOnStick(0, next.leftStick.x, next.leftStick.y)
                    if (previous.rightStick != next.rightStick) currentOnStick(1, next.rightStick.x, next.rightStick.y)
                }
                if (gameTouchButtonFeedback(buttonHaptics, previousRaw.buttons, nextRaw.buttons)) {
                    pulse()
                }
            }
            val currentPublish by rememberUpdatedState(publish)
            var acceptingInput by remember(lifecycleOwner) {
                mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
            }
            DisposableEffect(input, lifecycleOwner) {
                val observer = LifecycleEventObserver { _, event ->
                    when (event) {
                        Lifecycle.Event.ON_RESUME -> acceptingInput = true
                        Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP, Lifecycle.Event.ON_DESTROY -> {
                            acceptingInput = false
                            input.clear()
                            currentPublish()
                        }
                        else -> Unit
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose {
                    acceptingInput = false
                    lifecycleOwner.lifecycle.removeObserver(observer)
                    input.clear()
                    currentPublish()
                }
            }
            fun Rect.receiver(): Modifier = position().size(width.dp, height.dp)
                .graphicsLayer { alpha = opacity }
                .gameTouchInput(input, topLeft, density, { acceptingInput }) { currentPublish() }

            layout.dpad?.let { bounds ->
                GameTouchDpad(state.buttons, bounds.receiver().testTag("game-touch-dpad"), presentation.digitalJoystick, presentation.dpadActions)
            }
            layout.leftStick?.let { bounds ->
                val actions = presentation.stickActions.getOrNull(0).orEmpty()
                if (actions.isEmpty()) GameTouchStick(bounds.width.dp, state.leftStick, state.leftStickHeld,
                    presentation.stickLabels.getOrElse(0) { "L" },
                    bounds.receiver().testTag("game-touch-stick-0"))
                else GameTouchDpad(gameTouchKeypadDirection(state.leftStick, actions)?.let { setOf(it) }.orEmpty(),
                    bounds.receiver().testTag("game-touch-stick-0"), actions = actions, keypad = true)
            }
            layout.rightStick?.let { bounds ->
                val actions = presentation.stickActions.getOrNull(1).orEmpty()
                if (actions.isEmpty()) GameTouchStick(bounds.width.dp, state.rightStick, state.rightStickHeld,
                    presentation.stickLabels.getOrElse(1) { "R" },
                    bounds.receiver().testTag("game-touch-stick-1"))
                else GameTouchDpad(gameTouchKeypadDirection(state.rightStick, actions)?.let { setOf(it) }.orEmpty(),
                    bounds.receiver().testTag("game-touch-stick-1"), actions = actions, keypad = true)
            }
            layout.faceButtonsBounds?.let { cluster ->
                // One receiver includes the intermediate A+B / B+Y / Y+X / X+A sectors.
                Box(cluster.receiver().testTag("game-touch-face-area")) {
                    layout.faces.forEach { button ->
                        layout.buttons[button]?.let { bounds ->
                            GameTouchButton(button, button in state.buttons,
                                Modifier.offset((bounds.left - cluster.left).dp, (bounds.top - cluster.top).dp)
                                    .size(bounds.width.dp, bounds.height.dp),
                                label = presentation.labels[button].orEmpty(),
                                action = if (presentation.n64) when (button) {
                                    RetroPadButton.X -> "C Up"
                                    RetroPadButton.A -> "C Down"
                                    RetroPadButton.L3 -> "C Left"
                                    RetroPadButton.R3 -> "C Right"
                                    else -> null
                                } else coreActions[button], face = true,
                                visualScale = presentation.faceVisualScale[button] ?: 1f,
                                oval = button in presentation.ovalFaces)
                        }
                    }
                }
            }
            layout.buttons.filterKeys { it !in layout.faces }.forEach { (button, bounds) ->
                GameTouchButton(button, button in state.buttons, bounds.receiver(),
                    label = presentation.labels[button].orEmpty(),
                    action = if (presentation.n64) null else coreActions[button], face = false)
            }
        }
    }
}

private fun Rect.position(): Modifier = Modifier.offset(left.dp, top.dp)

/**
 * An original contact keeps its receiver until UP, even when it slides to another button.
 * DOWN/MOVE/UP are all consumed; an ancestor must never interpret the final UP as an OSD tap.
 * Fingers that started on the native picture are never acquired halfway through their gesture.
 */
private fun Modifier.gameTouchInput(
    input: GameTouchInput,
    origin: Offset,
    density: Float,
    acceptingInput: () -> Boolean,
    onStateChanged: () -> Unit,
): Modifier = then(GameTouchReceiverElement(input, origin, density, acceptingInput, onStateChanged))

private data class GameTouchReceiverElement(
    val input: GameTouchInput,
    val origin: Offset,
    val density: Float,
    val acceptingInput: () -> Boolean,
    val onStateChanged: () -> Unit,
) : ModifierNodeElement<GameTouchReceiverNode>() {
    override fun create() = GameTouchReceiverNode(this)
    override fun update(node: GameTouchReceiverNode) = node.update(this)
    override fun InspectorInfo.inspectableProperties() {
        name = "gameTouchInput"
    }
}

private class GameTouchReceiverNode(
    private var receiver: GameTouchReceiverElement,
) : Modifier.Node(), PointerInputModifierNode {
    private val contacts = mutableSetOf<PointerId>()

    fun update(next: GameTouchReceiverElement) {
        if (receiver.input !== next.input || receiver.origin != next.origin || receiver.density != next.density) {
            cancelContacts()
        }
        receiver = next
    }

    override fun onPointerEvent(pointerEvent: PointerEvent, pass: PointerEventPass, bounds: IntSize) {
        if (pass != PointerEventPass.Main) return
        val input = receiver.input
        val before = input.state
        input.batch {
            pointerEvent.changes.forEach { change ->
                val position = receiver.origin + change.position / receiver.density
                if (!change.previousPressed && change.pressed && !change.isConsumed && receiver.acceptingInput() &&
                    input.press(change.id.value, position)) {
                    contacts.add(change.id)
                }
                if (change.id in contacts) {
                    if (change.pressed) input.move(change.id.value, position)
                    else {
                        input.release(change.id.value)
                        contacts.remove(change.id)
                    }
                    change.consume()
                }
            }
        }
        if (input.state !== before) receiver.onStateChanged()
    }

    // Cancellation is not an ordinary UP. Compose may cancel several independent hit
    // targets in sequence; never publish an intermediate, partially released remote pad.
    override fun onCancelPointerInput() = cancelContacts()
    override fun onDetach() = cancelContacts()

    private fun cancelContacts() {
        val input = receiver.input
        val before = input.state
        for (id in contacts) if (input.cancelGesture(id.value)) break
        contacts.clear()
        if (input.state !== before) receiver.onStateChanged()
    }
}

@Composable
private fun GameTouchDpad(selected: Set<RetroPadButton>, modifier: Modifier = Modifier,
    digitalJoystick: Boolean = false, actions: Map<RetroPadButton, String> = emptyMap(), keypad: Boolean = false) {
    val accent = MaterialTheme.colorScheme.primary
    val label = stringResource(GameTouchMode.DPAD.titleRes)
    val textMeasurer = rememberTextMeasurer()
    val accessible = if (actions.isEmpty()) label else "$label: ${actions.values.joinToString(", ")}"
    Canvas(modifier.semantics { contentDescription = accessible }) {
        val side = size.minDimension
        if (digitalJoystick) {
            val x = (if (RetroPadButton.RIGHT in selected) 1f else 0f) - (if (RetroPadButton.LEFT in selected) 1f else 0f)
            val y = (if (RetroPadButton.DOWN in selected) 1f else 0f) - (if (RetroPadButton.UP in selected) 1f else 0f)
            drawCircle(Color.White.copy(alpha = .46f), side * .45f, style = Stroke(2.dp.toPx()))
            drawCircle(Color.White.copy(alpha = .16f), side * .32f, style = Stroke(1.dp.toPx()))
            val knob = center + Offset(x * side * .22f, y * side * .22f)
            drawCircle(if (x != 0f || y != 0f) accent.copy(alpha = .36f) else Color.Black.copy(alpha = .30f), side * .21f, knob)
            drawCircle(Color.White.copy(alpha = .74f), side * .21f, knob, style = Stroke(2.dp.toPx()))
            return@Canvas
        }
        val segment = Path().apply {
            moveTo(side * .34f, side * .05f)
            lineTo(side * .66f, side * .05f)
            lineTo(side * .66f, side * .30f)
            lineTo(side * .50f, side * .46f)
            lineTo(side * .34f, side * .30f)
            close()
        }
        val arrow = Path().apply {
            moveTo(side * .50f, side * .17f)
            lineTo(side * .45f, side * .23f)
            lineTo(side * .55f, side * .23f)
            close()
        }
        listOf(RetroPadButton.UP, RetroPadButton.RIGHT, RetroPadButton.DOWN, RetroPadButton.LEFT)
            .forEachIndexed { index, button ->
                if (keypad && button !in actions) return@forEachIndexed
                val held = button in selected
                rotate(index * 90f) {
                    drawPath(segment, if (held) accent.copy(alpha = .36f) else Color.Black.copy(alpha = .30f))
                    drawPath(segment, Color.Black.copy(alpha = .45f), style = Stroke(3.dp.toPx()))
                    drawPath(segment, if (held) accent else Color.White.copy(alpha = .74f), style = Stroke(2.dp.toPx()))
                    if (button !in actions)
                        drawPath(arrow, Color.White.copy(alpha = if (held) 1f else .70f), style = Stroke(1.5.dp.toPx()))
                }
                actions[button]?.let { action ->
                    val location = when (button) {
                        RetroPadButton.UP -> Offset(side * .5f, side * .20f)
                        RetroPadButton.RIGHT -> Offset(side * .80f, side * .5f)
                        RetroPadButton.DOWN -> Offset(side * .5f, side * .80f)
                        else -> Offset(side * .20f, side * .5f)
                    }
                    val measured = textMeasurer.measure(action, TextStyle(
                        color = Color.White, fontSize = (side.toSp().value * .068f).coerceIn(7f, 13f).sp,
                        fontWeight = FontWeight.Medium), maxLines = 1, softWrap = false)
                    drawText(measured, topLeft = location - Offset(measured.size.width / 2f, measured.size.height / 2f))
                }
            }
        drawCircle(Color.White.copy(alpha = .24f), radius = 2.dp.toPx())
    }
}

@Composable
private fun GameTouchStick(
    diameter: Dp,
    axes: Offset,
    held: Boolean,
    label: String,
    modifier: Modifier = Modifier,
) {
    val accent = MaterialTheme.colorScheme.primary
    val pixels = with(LocalDensity.current) { diameter.toPx() }
    Box(modifier.padding(3.dp).border(2.dp, Color.White.copy(alpha = .46f), CircleShape),
        contentAlignment = Alignment.Center) {
        Box(Modifier.size(diameter * .68f).border(1.dp, Color.White.copy(alpha = .16f), CircleShape))
        Box(
            Modifier.offset {
                val travel = pixels * .25f
                IntOffset((axes.x * travel).roundToInt(), (axes.y * travel).roundToInt())
            }.size(diameter * .44f).clip(CircleShape)
                .background(if (held) accent.copy(alpha = .30f) else Color.Black.copy(alpha = .30f))
                .border(2.dp, if (held) accent else Color.White.copy(alpha = .70f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(label, color = Color.White.copy(alpha = .84f),
                fontSize = 17.sp, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
private fun GameTouchButton(button: RetroPadButton, pressed: Boolean, modifier: Modifier = Modifier,
    label: String, action: String? = null, face: Boolean, visualScale: Float = 1f, oval: Boolean = false,
) {
    val utility = button == RetroPadButton.START || button == RetroPadButton.SELECT
    val caption = action?.takeUnless { it.equals(label, ignoreCase = true) }
    if (utility) {
        GameTouchUtilityButton(button, pressed, modifier, label, caption)
        return
    }
    val shape = if (face && !oval) CircleShape else RoundedCornerShape(if (oval) 50 else 12)
    val accent = MaterialTheme.colorScheme.primary
    val ink = if (pressed) Color.White else Color.White.copy(alpha = .84f)
    val labelStyle = TextStyle(shadow = Shadow(Color.Black.copy(alpha = .75f), blurRadius = 4f))
    BoxWithConstraints(
        modifier.testTag("game-touch-${button.key}")
            .semantics { role = Role.Button; contentDescription = if (caption == null) label else "$label: $caption" },
        contentAlignment = Alignment.Center,
    ) {
        val inset = (minOf(maxWidth, maxHeight) * ((1f - visualScale) / 2f)).coerceAtLeast(3.dp)
        Box(Modifier.size((maxWidth - inset * 2).coerceAtLeast(1.dp), ((maxHeight - inset * 2) * if (oval) .72f else 1f).coerceAtLeast(1.dp))
            .clip(shape).background(if (pressed) accent.copy(alpha = .36f) else Color.Black.copy(alpha = .30f))
            .border(3.dp, Color.Black.copy(alpha = .45f), shape)
            .border(2.dp, if (pressed) accent else Color.White.copy(alpha = .74f), shape),
            contentAlignment = Alignment.Center) {
        // Keep the original console's printed label centered. Core-specific action descriptions
        // remain available through accessibility semantics without adding a second visible label.
        GameTouchFittedLabel(label, if (face) 23 else 16, ink, labelStyle)
        }
    }
}

/**
 * Start/Select as on the real pads: a slim capsule in the same flat outline as every other
 * control, with the printed name and no extra glyphs. The whole (at least 48 dp) slot stays
 * the touch target; only the drawing is slimmer.
 */
@Composable
private fun GameTouchUtilityButton(button: RetroPadButton, pressed: Boolean, modifier: Modifier,
    label: String, caption: String?,
) {
    val accent = MaterialTheme.colorScheme.primary
    val ink = if (pressed) Color.White else Color.White.copy(alpha = .84f)
    val shape = RoundedCornerShape(50)
    val text = label.uppercase(java.util.Locale.ROOT)
    BoxWithConstraints(
        modifier.testTag("game-touch-${button.key}")
            .semantics { role = Role.Button; contentDescription = if (caption == null) label else "$label: $caption" },
        contentAlignment = Alignment.Center,
    ) {
        val pillWidth = (maxWidth - 6.dp).coerceAtLeast(1.dp)
        Box(
            Modifier.size(pillWidth, minOf(28.dp, maxHeight)).clip(shape)
                .background(if (pressed) accent.copy(alpha = .36f) else Color.Black.copy(alpha = .30f))
                .border(3.dp, Color.Black.copy(alpha = .45f), shape)
                .border(2.dp, if (pressed) accent else Color.White.copy(alpha = .74f), shape),
            contentAlignment = Alignment.Center,
        ) {
            GameTouchFittedLabel(text, 11, ink,
                TextStyle(shadow = Shadow(Color.Black.copy(alpha = .75f), blurRadius = 4f)))
        }
    }
}

/** Fit the actual glyph run, including multi-character console labels and user font scaling. */
@Composable
private fun GameTouchFittedLabel(label: String, preferredSp: Int, ink: Color, style: TextStyle) {
    BoxWithConstraints(Modifier.padding(horizontal = 3.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center) {
        val measurer = rememberTextMeasurer()
        val density = LocalDensity.current
        val limits = with(density) { Constraints(maxWidth = maxWidth.roundToPx().coerceAtLeast(0),
            maxHeight = maxHeight.roundToPx().coerceAtLeast(0)) }
        val fitted = remember(label, preferredSp, limits, density, style, measurer) {
            (preferredSp downTo 1).firstOrNull { sp ->
                !measurer.measure(label, style = style.copy(fontSize = sp.sp, fontWeight = FontWeight.Medium),
                    softWrap = false, maxLines = 1, constraints = limits).hasVisualOverflow
            } ?: 1
        }
        Text(label, fontSize = fitted.sp, fontWeight = FontWeight.Medium,
            style = style, color = ink, maxLines = 1, softWrap = false, textAlign = TextAlign.Center)
    }
}
