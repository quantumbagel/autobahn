// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.bench

import android.graphics.Paint
import android.graphics.Typeface
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.unit.Constraints
import dev.quantumbagel.autobahn.car.input.CarInputMode
import java.util.concurrent.CopyOnWriteArrayList

/**
 * State of the bench/test counter screen. The counter occupies [left]..[right] × [top]..[bottom] as fractions of the
 * picture; its colour is the marker the instrumented test decodes from the received H.264 (blue for even counts, red
 * for odd).
 */
class BenchCounterState(
    val left: Float = 0.3f,
    val top: Float = 0.3f,
    val right: Float = 0.7f,
    val bottom: Float = 0.7f,
    /** Record every touch-down position (UI pixels) on the whole screen; this makes every touch count as consumed. */
    val recordTouches: Boolean = false,
) {
    val count = mutableIntStateOf(0)
    val backs = mutableIntStateOf(0)
    val downs: MutableList<Offset> = CopyOnWriteArrayList()

    @Volatile
    var pictureWidth: Int = 0
        private set

    @Volatile
    var pictureHeight: Int = 0
        private set

    fun counterRect(w: Int, h: Int): IntArray =
        intArrayOf((w * left).toInt(), (h * top).toInt(), (w * right).toInt(), (h * bottom).toInt())

    internal fun measured(w: Int, h: Int) {
        pictureWidth = w
        pictureHeight = h
    }

    companion object {
        val EVEN: Color = Color(0xFF0000FF)
        val ODD: Color = Color(0xFFFF0000)
        val BACKGROUND: Color = Color(0xFF202020)
    }
}

private val numberPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = android.graphics.Color.WHITE
    typeface = Typeface.DEFAULT_BOLD
    textAlign = Paint.Align.CENTER
}

/**
 * A large counter on a dark background, built from Compose UI primitives only. A tap counts, and so does a press of the
 * knob once the counter has focus. Back increments [BenchCounterState.backs].
 */
@Composable
fun BenchCounterScreen(state: BenchCounterState) {
    BackHandler { state.backs.intValue++ }
    val input = LocalInputModeManager.current as? CarInputMode
    val focus = remember { FocusRequester() }
    LaunchedEffect(input?.inputMode, input?.asked) {
        if (input?.inputMode == InputMode.Keyboard && !input.hasFocus) focus.requestFocus()
    }
    val observe = if (state.recordTouches) Modifier.pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                val e = awaitPointerEvent(PointerEventPass.Initial)
                e.changes.forEach { if (it.changedToDownIgnoreConsumed()) state.downs += it.position }
            }
        }
    } else Modifier
    Layout(
        content = {
            val count = state.count.intValue
            Layout(
                content = {},
                modifier = Modifier
                    .drawBehind {
                        drawRect(if (count % 2 == 0) BenchCounterState.EVEN else BenchCounterState.ODD)
                        drawIntoCanvas { c ->
                            numberPaint.textSize = size.height * 0.5f
                            c.nativeCanvas.drawText(count.toString(), size.width / 2, size.height * 0.68f, numberPaint)
                        }
                    }
                    .focusRequester(focus)
                    .onFocusChanged { input?.hasFocus = it.isFocused }
                    .onKeyEvent { e ->
                        val press = e.key == Key.DirectionCenter || e.key == Key.Enter
                        if (press && e.type == KeyEventType.KeyUp) state.count.intValue++
                        press
                    }
                    .focusTarget()
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                val e = awaitPointerEvent()
                                for (c in e.changes) {
                                    if (c.changedToDown()) {
                                        c.consume()
                                    } else if (c.changedToUp()) {
                                        val p = c.position
                                        if (p.x >= 0 && p.y >= 0 && p.x < size.width && p.y < size.height) state.count.intValue++
                                        c.consume()
                                    }
                                }
                            }
                        }
                    },
            ) { _, constraints -> layout(constraints.maxWidth, constraints.maxHeight) {} }
        },
        modifier = Modifier.drawBehind { drawRect(BenchCounterState.BACKGROUND) }.then(observe),
    ) { measurables, constraints ->
        val w = constraints.maxWidth
        val h = constraints.maxHeight
        state.measured(w, h)
        val r = state.counterRect(w, h)
        val p = measurables.first().measure(Constraints.fixed(r[2] - r[0], r[3] - r[1]))
        layout(w, h) { p.place(r[0], r[1]) }
    }
}
