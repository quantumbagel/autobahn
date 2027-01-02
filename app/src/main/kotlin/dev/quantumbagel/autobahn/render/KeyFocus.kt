// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.render

import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.car.input.CarInputMode
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor
import kotlin.math.abs
import kotlinx.coroutines.launch

// What the knob, the pad and a keyboard need beyond Compose's own focus: a ring that can be seen from the driver's seat,
// and, on the car display, a place for the focus whenever nothing has it.

// ------------------------------------------------------------------------------------------------------- the ring

/** In two tones, so one of them stands out whatever is under it: a window, the rail or the accent. */
internal fun DrawScope.drawFocusRing(outer: Color, inner: Color, corner: Dp) {
    val width = 3.dp.toPx()
    fun ring(color: Color, inset: Float) {
        val box = Size(size.width - 2 * inset, size.height - 2 * inset)
        if (box.width <= 0f || box.height <= 0f) return
        val radius = (corner.toPx() - inset).coerceIn(0f, minOf(box.width, box.height) / 2)
        drawRoundRect(color, Offset(inset, inset), box, CornerRadius(radius), Stroke(width))
    }
    ring(outer, width / 2)
    ring(inner, width * 1.5f)
}

/**
 * The feedback of everything that can be pressed: [press], and [drawFocusRing] around what has the
 * focus. Material's own sign of focus is a faint tone. The theme provides this, so no control has to ask for it.
 */
internal data class RingIndication(private val press: IndicationNodeFactory) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = PressAndRing(interactionSource, press)
}

/** A press darkens what is under the finger at once and lets go of it gently. No ripple: nothing spreads from where the finger happened to be. */
internal data object PressTone : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = PressNode(interactionSource)
}

private class PressNode(private val source: InteractionSource) : Modifier.Node(), DrawModifierNode, CompositionLocalConsumerModifierNode {
    private val tone = Animatable(0f)

    override fun onAttach() {
        coroutineScope.launch {
            val down = mutableSetOf<PressInteraction.Press>()
            source.interactions.collect {
                when (it) {
                    is PressInteraction.Press -> down += it
                    is PressInteraction.Release -> down -= it.press
                    is PressInteraction.Cancel -> down -= it.press
                    else -> return@collect
                }
                launch { if (down.isEmpty()) tone.animateTo(0f, tween(180)) else tone.snapTo(1f) }
            }
        }
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        if (tone.value > 0f) drawRect(currentValueOf(LocalPalette).onSurface.toColor(), alpha = 0.1f * tone.value)
    }
}

private class PressAndRing(source: InteractionSource, press: IndicationNodeFactory) : DelegatingNode() {
    init {
        // Compose draws these in the order they are given here: the press draws the content too, then the ring goes on top.
        delegate(press.create(source))
        delegate(RingNode(source))
    }
}

private class RingNode(private val source: InteractionSource) :
    Modifier.Node(), DrawModifierNode, CompositionLocalConsumerModifierNode {
    private var focused = false

    override fun onAttach() {
        coroutineScope.launch {
            var count = 0
            source.interactions.collect {
                if (it is FocusInteraction.Focus) count++ else if (it is FocusInteraction.Unfocus) count--
                if (focused == count > 0) return@collect
                focused = count > 0
                invalidateDraw()
            }
        }
    }

    /** Not the content: [PressAndRing]'s other part has drawn it. */
    override fun ContentDrawScope.draw() {
        if (!focused) return
        val palette = currentValueOf(LocalPalette)
        // What is as high as wide is a round button, and clips a ring with corners.
        val round = abs(size.width - size.height) < 1f
        drawFocusRing(palette.onSurface.toColor(), palette.surface.toColor(), if (round) (size.width / 2).toDp() else Dash.controlCorner)
    }
}

// -------------------------------------------------------------------------------------------- where the focus goes

/**
 * Where the car display's focus goes when nothing has it: into the [Surface] on top (a sheet, Talk), else back to the
 * control of the dashboard it left, else to Home on the rail, which is always there.
 */
internal class FocusLanding(
    private val leave: () -> Unit,
    private val comeBack: () -> Boolean,
    private val home: () -> Boolean,
    private val changed: (Surface?) -> Unit,
) {
    /**
     * [enter] focuses its first useful control. One that [asks] may put a question on the screen at any moment: the focus
     * then waits for the next key, which only lights it, so no key already on its way can answer.
     */
    class Surface(val asks: Boolean = false, val enter: () -> Boolean)

    private val surfaces = mutableStateListOf<Surface>()
    private var left = false
    val top: Surface? get() = surfaces.lastOrNull()

    fun open(surface: Surface) {
        if (surfaces.isEmpty()) {
            leave()
            left = true
        }
        surfaces += surface
        changed(top)
    }

    fun close(surface: Surface) {
        val wasTop = surface === top
        surfaces -= surface
        if (wasTop) changed(top)
    }

    /** False when there is nothing to focus yet; ask again a frame later. */
    fun land(): Boolean {
        top?.let { return it.enter() }
        // Once only: what was left may be gone by the next time, and Home is a better guess than an old place.
        val back = left && comeBack()
        left = false
        return back || home()
    }
}

/** What the controls of a display that is driven by keys need to know. Null where Android's own focus rules are enough. */
internal class KeyFocus(val landing: FocusLanding, val windows: FocusRequester, val home: FocusRequester)

internal val LocalKeyFocus = staticCompositionLocalOf<KeyFocus?> { null }

/**
 * Gives the car display its one order of focus, that of [content]: the dashboard ([dashboardFocus]: the windows, the
 * rail, the dividers), then what lies over it. While the knob, the pad or keys are in use, something always has it.
 * Elsewhere this is only a box.
 */
@Composable
internal fun KeyFocusHost(modifier: Modifier, content: @Composable BoxScope.() -> Unit) {
    val input = LocalInputModeManager.current
    val car = input as? CarInputMode
    val manager = LocalFocusManager.current
    val windows = remember { FocusRequester() }
    val home = remember { FocusRequester() }
    val focus = remember(windows, home, manager, car) {
        // An app in front of everything may hide the rail, and Home with it.
        val landing = FocusLanding(
            leave = { windows.saveFocusedChild() },
            comeBack = { windows.restoreFocusedChild() },
            home = { home.enter() || windows.enter() },
            changed = { top ->
                // Close the gate as the question joins the composition, before another input or frame.
                car?.surfaceChanged(top?.asks == true)
                if (top?.asks == true) manager.clearFocus(force = true)
            },
        )
        KeyFocus(landing, windows, home)
    }
    var has by remember { mutableStateOf(false) }
    if (car != null) {
        val landing = focus.landing
        val top = landing.top
        val keys = car.inputMode == InputMode.Keyboard
        val seen = remember(car) { Seen() }
        LaunchedEffect(keys, has, top, car.asked) {
            val opened = top != null && top !== seen.top
            seen.top = top
            if (!keys || car.waitingForKey || (has && !opened && !car.waitingForFocus)) return@LaunchedEffect
            repeat(LANDING_FRAMES) { frame ->
                withFrameNanos {}
                if (top !== landing.top || car.waitingForKey) return@LaunchedEffect
                // A window that was just chosen moves the focus to its actions by itself: that goes first.
                if (frame > 0 && landing.land()) {
                    car.endWait()
                    return@LaunchedEffect
                }
            }
        }
        DisposableEffect(car) {
            onDispose {
                car.hasFocus = false
                car.surfaceChanged(asks = false)
            }
        }
    }
    CompositionLocalProvider(LocalKeyFocus provides focus.takeIf { car != null }) {
        Box(
            modifier.onFocusChanged {
                has = it.hasFocus
                car?.hasFocus = it.hasFocus
            },
            content = content,
        )
    }
}

/** The dashboard under everything else: the focus comes back into it to the control it left. */
@Composable
internal fun Modifier.dashboardFocus(): Modifier =
    LocalKeyFocus.current?.let { focusRequester(it.windows).focusGroup() } ?: this

/** What the landing has already answered. Not snapshot state: only its effect reads it. */
private class Seen(var top: FocusLanding.Surface? = null)

/** Takes the focus while this is on the car display, and gives it back when it goes. [enter]: see [FocusLanding.Surface]. */
@Composable
internal fun FocusSurface(vararg enter: FocusRequester, asks: Boolean = false) {
    val landing = LocalKeyFocus.current?.landing ?: return
    DisposableEffect(landing, asks) {
        val surface = FocusLanding.Surface(asks) { enter.any { it.enter() } }
        landing.open(surface)
        onDispose { landing.close(surface) }
    }
}

/** Focuses what is inside. False also when it is not on screen yet, which Compose reports by throwing. */
internal fun FocusRequester.enter(): Boolean = try {
    requestFocus(FocusDirection.Enter)
} catch (_: IllegalStateException) {
    false
}

/** The controls of a new surface can take the focus once they are placed; a list may load a little longer. */
private const val LANDING_FRAMES = 60

// ------------------------------------------------------------------------------------------------- press and hold

/** Tells a press from a hold of the same key. A press acts when it ends, a hold while it is still down. */
internal class PressOrHold {
    private enum class State { UP, DOWN, HELD }

    private var state = State.UP
    private var presses = 0

    /** The number of the press this starts, or null for a repeat of a key that is down. */
    fun down(): Int? {
        if (state != State.UP) return null
        state = State.DOWN
        return ++presses
    }

    /** Press number [press] has lasted for the hold's time: true when that should act. */
    fun held(press: Int): Boolean = (state == State.DOWN && press == presses).also { if (it) state = State.HELD }

    /** True when the press should act: it ended before it became a hold. */
    fun up(): Boolean = (state == State.DOWN).also { state = State.UP }

    fun cancel() {
        state = State.UP
    }
}
