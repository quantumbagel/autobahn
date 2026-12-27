// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.pane

import dev.quantumbagel.autobahn.core.FakeClock
import dev.quantumbagel.autobahn.core.app
import dev.quantumbagel.autobahn.core.id
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.tile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PaneRuntimeTest {
    private val clock = FakeClock()
    private val runtime = PaneRuntime(clock)
    private val music = app("org.example.music")
    private val a = id("a")
    private val b = id("b")
    private val c = id("c")

    /** Brings [pane] to interactive the honest way: attach, a real frame, the right identity. */
    private fun show(
        pane: dev.quantumbagel.autobahn.core.screen.PaneId,
        content: dev.quantumbagel.autobahn.core.screen.PaneContent = tile("clock")
    ): Generation {
        val gen = runtime.request(pane, content)
        runtime.attached(pane, gen)
        runtime.frameObserved(pane, gen)
        runtime.identityObserved(pane, gen, ContentIdentity.expectedFor(content))
        return gen
    }

    @Test
    fun aPaneBecomesInteractiveOnlyWithAFrameAndTheVerifiedIdentity() {
        val gen = runtime.request(a, music)
        assertEquals(PaneState.REQUESTED, runtime.status(a)!!.state)
        runtime.attached(a, gen)
        assertEquals(PaneState.ATTACHED, runtime.status(a)!!.state)
        assertTrue(runtime.inputPermit(a) is InputPermit.Denied)
        runtime.frameObserved(a, gen)
        assertEquals(PaneState.VISIBLE, runtime.status(a)!!.state)
        assertEquals("That window's app hasn't been checked yet.", (runtime.inputPermit(a) as InputPermit.Denied).reason)
        assertNull(runtime.observation(a))
        runtime.identityObserved(a, gen, ContentIdentity.RunningApp("org.example.music"))
        assertEquals(PaneState.INTERACTIVE, runtime.status(a)!!.state)
        assertEquals(InputPermit.Granted(a, gen), runtime.inputPermit(a))
        assertEquals(PaneObservation.Appeared, runtime.observation(a))
    }

    @Test
    fun identityBeforeTheFrameStillWaitsForTheFrame() {
        val gen = runtime.request(a, music)
        runtime.attached(a, gen)
        runtime.identityObserved(a, gen, ContentIdentity.RunningApp("org.example.music"))
        assertEquals("That window hasn't shown anything yet.", (runtime.inputPermit(a) as InputPermit.Denied).reason)
        runtime.frameObserved(a, gen)
        assertEquals(PaneState.INTERACTIVE, runtime.status(a)!!.state)
    }

    @Test
    fun theWrongAppInThePaneFailsItAndNeverGetsInput() {
        val gen = runtime.request(a, music)
        runtime.frameObserved(a, gen)
        runtime.identityObserved(a, gen, ContentIdentity.RunningApp("org.example.launcher"))
        val status = runtime.status(a)!!
        assertEquals(PaneState.FAILED, status.state)
        assertTrue(status.reason!!, status.reason.contains("org.example.launcher instead of org.example.music"))
        assertTrue(runtime.inputPermit(a) is InputPermit.Denied)
        assertTrue(runtime.observation(a) is PaneObservation.Failed)
    }

    @Test
    fun aShortcutOrMirrorIsNeverReportedAsARunningApp() {
        val gen = runtime.request(a, app("org.example.music", HostingMode.SHORTCUT))
        runtime.frameObserved(a, gen)
        // A host that claims the app itself is running there is contradicting what was asked for.
        runtime.identityObserved(a, gen, ContentIdentity.RunningApp("org.example.music"))
        assertEquals(PaneState.FAILED, runtime.status(a)!!.state)

        show(b, app("org.example.music", HostingMode.MIRROR))
        assertEquals(PaneState.INTERACTIVE, runtime.status(b)!!.state)
        assertFalse(runtime.status(b)!!.presentation.isIndependentApp)
    }

    @Test
    fun callbacksFromAReplacedGenerationAreIgnoredAndCounted() {
        val old = runtime.request(a, music)
        runtime.attached(a, old)
        val current = runtime.request(a, music)
        assertTrue(runtime.frameObserved(a, old) is CallbackResult.Ignored)
        assertTrue(
            runtime.identityObserved(
                a,
                old,
                ContentIdentity.RunningApp("org.example.music")
            ) is CallbackResult.Ignored
        )
        assertTrue(runtime.failed(a, old, "late crash report") is CallbackResult.Ignored)
        assertEquals(3, runtime.ignoredCallbacks)
        assertEquals(PaneState.REQUESTED, runtime.status(a)!!.state)
        assertEquals(current, runtime.status(a)!!.generation)
        assertTrue(runtime.inputPermit(a) is InputPermit.Denied)
    }

    @Test
    fun callbacksAfterCloseAreIgnoredAndAnOldPermitIsWorthless() {
        val gen = show(a)
        val permit = runtime.inputPermit(a) as InputPermit.Granted
        runtime.close(a)
        assertTrue(runtime.frameObserved(a, gen) is CallbackResult.Ignored)
        assertFalse(runtime.inputDelivered(permit))
        assertEquals(2, runtime.ignoredCallbacks)
        assertEquals(PaneState.CLOSED, runtime.status(a)!!.state)
    }

    @Test
    fun anUnknownPaneCallbackIsIgnored() {
        assertTrue(runtime.attached(id("ghost"), Generation(99)) is CallbackResult.Ignored)
        assertEquals(1, runtime.ignoredCallbacks)
    }

    @Test
    fun atMostOnePaneHasKeyboardFocusAndOnlyAnInteractiveOne() {
        show(a)
        show(b)
        val pending = runtime.request(c, music)
        assertFalse(runtime.focus(c))
        assertTrue(runtime.focus(a))
        assertTrue(runtime.focus(b))
        assertEquals(b, runtime.focused)
        runtime.attached(c, pending)
        // Re-requesting the focused pane (a new generation) takes focus away until it is interactive again.
        runtime.request(b, tile("clock"))
        assertNull(runtime.focused)
    }

    @Test
    fun aFailingOrClosingFocusedPaneLosesFocus() {
        val gen = show(a)
        runtime.focus(a)
        runtime.failed(a, gen, "crashed")
        assertNull(runtime.focused)
        show(b)
        runtime.focus(b)
        runtime.close(b)
        assertNull(runtime.focused)
    }

    @Test
    fun fullscreenTakesFocusAndRestoreKeepsIt() {
        show(a)
        show(b)
        runtime.focus(a)
        assertTrue(runtime.enterFullscreen(b))
        assertEquals(b, runtime.fullscreen)
        assertEquals(b, runtime.focused)
        runtime.exitFullscreen()
        assertNull(runtime.fullscreen)
        assertEquals(b, runtime.focused)
    }

    @Test
    fun memoryPressureSuspendsTheLeastRecentlyInteractiveAndNeverTheFocusedPane() {
        show(a)
        clock.advance(1_000)
        show(b)
        clock.advance(1_000)
        show(c)
        clock.advance(1_000)
        runtime.inputDelivered(runtime.inputPermit(a) as InputPermit.Granted)
        runtime.focus(b)
        // b is focused; of a and c, c was last interactive before a's recent input.
        assertEquals(listOf(c), runtime.onMemoryPressure(1))
        assertEquals(PaneState.SUSPENDED, runtime.status(c)!!.state)
        assertEquals(listOf(a), runtime.onMemoryPressure(5))
        assertEquals(PaneState.INTERACTIVE, runtime.status(b)!!.state)
        assertEquals(emptyList<Any>(), runtime.onMemoryPressure(1))
    }

    @Test
    fun panesHiddenBehindFullscreenAreSuspendedFirstAndTheFullscreenPaneNever() {
        show(a)
        clock.advance(1_000)
        show(b)
        clock.advance(1_000)
        show(c)
        runtime.enterFullscreen(a)
        runtime.clearFocus()
        assertEquals(listOf(b, c), runtime.onMemoryPressure(3))
        assertEquals(PaneState.INTERACTIVE, runtime.status(a)!!.state)
    }

    @Test
    fun aSuspendedPaneComesBackOnlyThroughANewGeneration() {
        val old = show(a)
        runtime.onMemoryPressure(1)
        assertTrue(runtime.frameObserved(a, old) is CallbackResult.Ignored)
        val fresh = show(a)
        assertTrue(fresh.value > old.value)
        assertEquals(PaneState.INTERACTIVE, runtime.status(a)!!.state)
    }

    @Test
    fun anAppLeavingThreeTimesInFiveMinutesIsStoppedUntilRetried() {
        val gen = show(a, music)
        assertEquals(LeaveVerdict.RELAUNCH, runtime.appLeft(a, gen))
        assertTrue(runtime.inputPermit(a) is InputPermit.Denied)
        runtime.frameObserved(a, gen)
        runtime.identityObserved(a, gen, ContentIdentity.RunningApp("org.example.music"))
        clock.advance(60_000)
        assertEquals(LeaveVerdict.RELAUNCH, runtime.appLeft(a, gen))
        clock.advance(60_000)
        assertEquals(LeaveVerdict.STOPPED, runtime.appLeft(a, gen))
        assertEquals(PaneState.FAILED, runtime.status(a)!!.state)
        assertTrue(runtime.status(a)!!.reason!!.contains("closed 3 times"))
    }

    @Test
    fun leavesFurtherApartThanTheWindowNeverStopTheApp() {
        val gen = show(a, music)
        repeat(5) {
            assertEquals(LeaveVerdict.RELAUNCH, runtime.appLeft(a, gen))
            clock.advance(3 * 60_000)
        }
    }
}
