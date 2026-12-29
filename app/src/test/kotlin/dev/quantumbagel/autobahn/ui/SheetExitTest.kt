// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.layer.GraphicsLayer
import dev.quantumbagel.autobahn.home.Sheet
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The order Apps really opens and closes in: its host is composed and applied first, and the sheet only afterwards, when
 * [AppPlacementHost]'s `BoxWithConstraints` is laid out. What the host does must not end what the sheet goes on from.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SheetExitTest {
    @Test
    fun openedAgainOnItsWayBackAppsTurnsRoundWhereItIs() = display {
        sheet = null
        frames(3)
        val apps = motion
        val left = apps.out.value
        assertTrue("on its way: $left", left in 0.2f..0.95f)
        sheet = Sheet.HomeMenu
        frames(1)
        assertSame(apps, motion)
        assertTrue("from $left to ${motion.out.value}", motion.out.value > left - 0.3f)
        frames(30)
        assertEquals(1f, motion.out.value, 0f)
    }

    @Test
    fun aSheetThatOpensMeanwhileTakesOverTheScrim() = display {
        sheet = null
        frames(2)
        val left = motion.dim()
        sheet = Sheet.PlaceApp("an.app", "An app")
        frames(1)
        assertTrue("from $left to ${motion.dim()}", motion.dim() > left - 0.3f && motion.dim() > 0.3f)
        assertNull("the picture is gone", exit.sheet)
    }

    @Test
    fun backFromAnotherSheetKeepsTheScrimDark() = display {
        sheet = Sheet.Screens
        frames(40)
        sheet = Sheet.HomeMenu
        frames(1)
        assertEquals(1f, motion.dim(), 0f)
        assertEquals("no second flight", 1f, motion.out.value, 0f)
    }

    @Test
    fun afterAnotherSheetWasClosedAppsComesOutOfHome() = display {
        sheet = Sheet.Screens
        frames(40)
        sheet = null
        frames(1)
        sheet = Sheet.HomeMenu
        frames(1)
        assertEquals(0f, motion.out.value, 0f)
    }

    @Test
    fun appsGoesHomeOnlyWhenControlCenterComesAndLeavesItsScrimUntilThatIsWhole() = display {
        center = true
        sheet = null
        frames(20)
        assertEquals("nothing is there yet", 1f, exit.leaving?.out?.value)
        var shown by mutableStateOf(0.5f)
        exit.cover = { shown }
        frames(20)
        assertEquals("back in Home", 0f, exit.leaving?.out?.value)
        assertEquals("as dark as it was", 1f, exit.left, 0f)
        shown = 1f
        frames(2)
        assertNull(exit.sheet)
    }

    @Test
    fun controlCenterDuringTheWayBackDoesNotDarkenTheScrimAgain() = display {
        sheet = null
        frames(4)
        val before = motion.dim()
        center = true
        frames(1)
        assertTrue("from $before to ${exit.left}", exit.left in 0.01f..before)
        assertTrue("goes on", motion.out.value < 0.95f)
    }

    /** Never a blank surface that is large enough to be noticed, and nothing left of it when it is taken away. */
    @Test
    fun theContentsTravelWithTheSheetUntilTheyAreTooSmallToRead() {
        for (i in 0..1000) {
            val out = i / 1000f
            if (sizeOut(out) >= 0.5f) assertEquals("at $out", 1f, contentsOut(out), 0f)
            if (contentsOut(out) == 0f) assertTrue("at $out", sizeOut(out) < 0.12f)
        }
        assertEquals(0f, sizeOut(0.05f), 0f)
        assertEquals(1f, sizeOut(1f), 0f)
    }

    private class Display(
        private val test: TestScope, private val clock: BroadcastFrameClock, scope: CoroutineScope,
    ) {
        val exit = SheetExit(NoPictures, scope)
        var sheet: Sheet? by mutableStateOf(Sheet.HomeMenu)
        var center by mutableStateOf(false)
        lateinit var motion: SheetMotion
        private var now = 0L
        val layout = ArrayDeque<() -> Unit>()

        fun frames(count: Int) = with(test) {
            repeat(count) {
                Snapshot.sendApplyNotifications()
                runCurrent()
                now += 16_000_000
                clock.sendFrame(now)
                runCurrent()
                while (layout.isNotEmpty()) layout.removeFirst()()
            }
        }
    }

    private fun display(check: Display.() -> Unit) = runTest {
        val clock = BroadcastFrameClock()
        val job = Job()
        val scope = CoroutineScope(coroutineContext + clock + job)
        val recomposer = Recomposer(scope.coroutineContext)
        scope.launch { recomposer.runRecomposeAndApplyChanges() }
        val display = Display(this, clock, scope)
        val host = Composition(NoNodes(), recomposer)
        host.setContent {
            CompositionLocalProvider(LocalSheetExit provides display.exit) {
                display.exit.returning(display.sheet, allows = true, center = display.center)
                val open = display.sheet
                // Only Apps and the placement of an app are in a layout of their own ([AppPlacementHost]).
                if (open == Sheet.Screens) {
                    display.motion = rememberSheetMotion(SheetPlacement.OVERVIEW, still = false)
                } else if (open != null) {
                    val context = rememberCompositionContext()
                    val inner = remember { Composition(NoNodes(), context) }
                    DisposableEffect(inner) { onDispose(inner::dispose) }
                    SideEffect {
                        display.layout += {
                            inner.setContent {
                                display.motion = if (open == Sheet.HomeMenu) {
                                    rememberSheetMotion(SheetPlacement.APPS, still = false, returns = true)
                                } else rememberSheetMotion(SheetPlacement.TASK, still = false)
                            }
                        }
                    }
                }
            }
        }
        display.frames(40)
        assertEquals("Apps is open", 1f, display.motion.out.value, 0f)
        display.check()
        host.dispose()
        recomposer.cancel()
        job.cancel()
    }

    private object NoPictures : GraphicsContext {
        override fun createGraphicsLayer(): GraphicsLayer = error("nothing is drawn")
        override fun releaseGraphicsLayer(layer: GraphicsLayer) = Unit
    }

    private class NoNodes : AbstractApplier<Unit>(Unit) {
        override fun insertTopDown(index: Int, instance: Unit) = Unit
        override fun insertBottomUp(index: Int, instance: Unit) = Unit
        override fun remove(index: Int, count: Int) = Unit
        override fun move(from: Int, to: Int, count: Int) = Unit
        override fun onClear() = Unit
    }
}
