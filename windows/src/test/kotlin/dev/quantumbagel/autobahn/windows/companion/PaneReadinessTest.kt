// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Readiness as a pane state (item 1), its fallback when the text cannot tell (item #3), and the dumpsys bound (item 5). */
class PaneReadinessTest {
    private val probe = "dev.quantumbagel.autobahn.probe"
    private var now = 0L

    private fun dump(frame: String, snapshot: Boolean = false) = buildString {
        if (snapshot) append("      0: name=transition snapshot: Display{#9 state=ON size=807x634 ROTATION_0}#1, id=1, displayId=9, inputConfig=NO_INPUT_CHANNEL, alpha=1, frame=[0,0][807,475], globalScale=1, touchableRegion=<empty>\n")
        append("      1: name=PointerEventDispatcherOverlay9, id=2, displayId=9, inputConfig=NOT_FOCUSABLE | TRUSTED_OVERLAY | SPY, alpha=1, frame=[0,0][0,0], globalScale=1\n")
        append("      2: name=8f7ab5d $probe/$probe.EmbeddableActivity, id=3, displayId=9, inputConfig=0x0, alpha=1, frame=$frame, globalScale=1\n")
    }

    private fun look(r: PaneReadiness, text: String, key: String = "k"): PaneReadiness.Verdict? {
        val epoch = r.epoch
        return r.record(key, epoch, TouchDiagnostics.readiness(text, 9, probe, 807, 634, r.previousFrame()))
    }

    @Test
    fun item1_resizeMakesThePaneSettleUntilTheRuleHoldsOnTheNewSize() {
        val r = PaneReadiness { now }
        assertTrue(look(r, dump("[0,0][807,475]"), "k")!!.let { !it.ready }) // the first look: still moving
        assertTrue(look(r, dump("[0,0][807,475]"))!!.ready) // at rest
        assertFalse("ready: no more looks for the same top", r.needsLook("k"))

        r.resized("the display is being resized")
        assertEquals("the display is being resized", r.settlingReason)
        assertTrue("a resize re-arms the looks", r.needsLook("k"))
        val covered = look(r, dump("[0,0][807,634]", snapshot = true))!!
        assertFalse(covered.ready)
        assertTrue(covered.settling)
        assertEquals("transition snapshot covers the display", covered.reason)
        val settled = look(r, dump("[0,0][807,634]"))!!
        assertTrue(settled.ready)
        assertNull(r.settlingReason)
    }

    @Test
    fun aLookTakenBeforeAResizeIsNotReported() {
        val r = PaneReadiness { now }
        val epoch = r.epoch
        val before = TouchDiagnostics.readiness(dump("[0,0][807,634]"), 9, probe, 807, 634)
        r.resized("the display is being resized")
        assertNull(r.record("k", epoch, before))
        assertEquals("the display is being resized", r.settlingReason)
    }

    @Test
    fun textThatCannotTellFallsBackToTheOlderRule() {
        val r = PaneReadiness { now }
        r.resized("the display is being resized")
        val v = look(r, "Input Dispatcher State:\n  FocusedWindows: <none>\n")!!
        assertTrue(v.ready)
        assertTrue(v.unknown)
        assertNull(r.settlingReason)
    }

    @Test
    fun onlyNoWindowListedForThreeSecondsAlsoFallsBack() {
        val r = PaneReadiness { now }
        val other = dump("[0,0][807,634]").replace(probe, "com.example.other")
        now = 1000
        assertFalse(look(r, other)!!.ready)
        now = 1000 + PaneReadiness.NO_WINDOW_FALLBACK_MS - 1
        assertFalse(look(r, other)!!.ready)
        now = 1000 + PaneReadiness.NO_WINDOW_FALLBACK_MS
        val v = look(r, other)!!
        assertTrue(v.ready)
        assertTrue(v.unknown)
    }

    @Test
    fun item5_dumpsysIsRateLimitedAndAFailureIsCounted() {
        var runs = 0
        var fail = false
        val source = DumpsysSource({ runs++; if (fail) null else "dump $runs" }, { now })
        now = 0
        assertEquals("dump 1", source.read())
        now = DumpsysSource.MIN_INTERVAL_MS - 1
        assertEquals("within the interval: the last text, no new process", "dump 1", source.read())
        assertEquals(1, runs)
        now = DumpsysSource.MIN_INTERVAL_MS
        fail = true // killed at its timeout (Platform.dumpsys)
        assertNull(source.read())
        assertEquals(2, source.runs)
        assertEquals(1, source.failures)
    }
}
