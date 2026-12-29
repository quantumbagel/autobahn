// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.render

import androidx.compose.runtime.BroadcastFrameClock
import dev.quantumbagel.autobahn.core.edit.DividerSpan
import dev.quantumbagel.autobahn.core.geometry.DividerRef
import dev.quantumbagel.autobahn.core.screen.Axis
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.SurfaceIntent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DividerTest {
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun caughtOnTheWayOutOnlyTheReturnIsSaved() = runTest {
        val clock = BroadcastFrameClock()
        var time = 0L
        fun frames(count: Int) = repeat(count) {
            runCurrent()
            time += 16_000_000
            clock.sendFrame(time)
            runCurrent()
        }
        val span = DividerSpan(DividerRef(emptyList(), 0), Axis.ROW, 900.0, 450.0, 280.0, 620.0)
        val edits = mutableListOf<SurfaceIntent>()
        val gestures = ArrangeGestures()
        val grip = DividerControl(span, 7, gestures) { edits += it }
        grip.begin()
        grip.drag(60.0)
        fun release(speed: Double) {
            grip.release(speed)
            val flight = gestures.flight!!
            launch(clock) { grip.settle(flight, 1f) {} }
        }
        release(600.0)
        frames(4)
        val caught = gestures.divider!!.firstDp
        assertTrue(caught > 510.0 && caught < 600.0)
        grip.begin()
        assertTrue("no edit on the way out", edits.isEmpty())
        grip.drag(-30.0)
        assertEquals(caught - 30.0, gestures.divider!!.firstDp, 0.001)
        release(-1400.0)
        frames(45)
        assertEquals(EditIntent.MoveDivider(span.ref, -150.0, 7), edits.single())
    }
}
