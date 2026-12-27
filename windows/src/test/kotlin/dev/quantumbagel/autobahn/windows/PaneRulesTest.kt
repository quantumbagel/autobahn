// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows

import dev.quantumbagel.autobahn.windows.pane.MissedAction
import dev.quantumbagel.autobahn.windows.pane.PaneDeadlines
import dev.quantumbagel.autobahn.windows.pane.PaneFailure
import dev.quantumbagel.autobahn.windows.pane.PaneMachine
import dev.quantumbagel.autobahn.windows.pane.PaneOwnership
import dev.quantumbagel.autobahn.windows.pane.PaneOwnership.Attach
import dev.quantumbagel.autobahn.windows.pane.PaneOwnership.Release
import dev.quantumbagel.autobahn.windows.pane.PaneStage
import dev.quantumbagel.autobahn.windows.pane.PaneState
import dev.quantumbagel.autobahn.windows.pane.StageRules
import dev.quantumbagel.autobahn.windows.pane.TouchReport
import dev.quantumbagel.autobahn.windows.pane.WireGeneration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PaneRulesTest {
    /** Stands in for a pane view (the phone's window, the car's presentation). */
    private class View(val name: String) {
        override fun toString() = name
    }

    private val phone = View("phone")
    private val car = View("car")
    private val third = View("third")

    // ------------------------------------------------------------------------------------------------ ownership

    @Test
    fun theFirstViewOpensAndBindingAgainChangesNothing() {
        val o = PaneOwnership<View>()
        assertEquals(Attach.Open<View>(null, emptyList()), o.attach(1, 2, phone))
        assertEquals(Attach.AlreadyHeld, o.attach(1, 2, phone))
        assertEquals(phone, o.holderOf(1, 2))
    }

    @Test
    fun aNewerGenerationReplacesTheOlderOneAndDisplacesItsViews() {
        val o = PaneOwnership<View>()
        o.attach(1, 2, phone)
        o.attach(1, 2, car) // phone waits
        val a = o.attach(1, 3, third)
        assertEquals(Attach.Open(2, listOf(car, phone)), a)
        assertEquals(third, o.holderOf(1, 3))
        assertNull("generation 2 is gone", o.holderOf(1, 2))
        assertEquals(0, o.olderIgnored)
    }

    @Test
    fun theSameViewBindingANewerGenerationDisplacesNobody() {
        val o = PaneOwnership<View>()
        o.attach(1, 2, phone)
        assertEquals(Attach.Open<View>(2, emptyList()), o.attach(1, 3, phone))
    }

    @Test
    fun theSameGenerationFromAnotherViewIsAHandoverAndComesBackWhenItLetsGo() {
        val o = PaneOwnership<View>()
        o.attach(1, 2, phone)
        assertEquals(Attach.HandOver(phone), o.attach(1, 2, car))
        assertEquals(car, o.holderOf(1, 2))
        assertEquals(listOf(phone), o.waitingFor(1, 2))
        // The waiting view asking again (AppPaneView.claim; a plain re-bind of the same values never gets here) is a
        // handover the other way.
        assertEquals(Attach.HandOver(car), o.attach(1, 2, phone))
        assertEquals(phone, o.holderOf(1, 2))
        assertEquals(Release.HandBack(car), o.release(1, 2, phone))
        assertEquals(Release.Close, o.release(1, 2, car))
        assertNull(o.holderOf(1, 2))
        assertEquals(2, o.handovers)
        assertEquals(1, o.handbacks)
    }

    @Test
    fun handBacksGoInTheReverseOrderOfTheHandovers() {
        val o = PaneOwnership<View>()
        o.attach(1, 2, phone)
        o.attach(1, 2, car)
        o.attach(1, 2, third)
        assertEquals(Release.HandBack(car), o.release(1, 2, third))
        assertEquals(Release.HandBack(phone), o.release(1, 2, car))
        assertEquals(Release.Close, o.release(1, 2, phone))
    }

    @Test
    fun aWaitingViewThatLetsGoJustStopsWaiting() {
        val o = PaneOwnership<View>()
        o.attach(1, 2, phone)
        o.attach(1, 2, car)
        assertEquals(Release.StopWaiting, o.release(1, 2, phone))
        assertEquals("nobody to hand back to", Release.Close, o.release(1, 2, car))
    }

    @Test
    fun anOlderGenerationIsIgnoredAndCountedNotThrown() {
        val o = PaneOwnership<View>()
        o.attach(1, 5, car)
        assertEquals(Attach.IgnoreOlder(5), o.attach(1, 4, phone))
        assertEquals(Attach.IgnoreOlder(5), o.attach(1, 1, third))
        assertEquals(2, o.olderIgnored)
        assertEquals("the newer one is untouched", car, o.holderOf(1, 5))
        assertEquals(Release.Unknown, o.release(1, 4, phone))
    }

    @Test
    fun aPaneThatEndedByItselfCanBeBoundAgainAndItsWaitersAreTold() {
        val o = PaneOwnership<View>()
        o.attach(1, 2, phone)
        o.attach(1, 2, car)
        assertEquals(listOf(phone), o.finished(1, 2))
        assertEquals(emptyList<View>(), o.waitingFor(1, 2))
        assertEquals(
            "the same generation again: a new session",
            Attach.Open<View>(null, emptyList()),
            o.attach(1, 2, phone)
        )
    }

    @Test
    fun aDiscardedPaneIsForgottenAndItsWaitersReturned() {
        val o = PaneOwnership<View>()
        o.attach(1, 2, phone)
        o.attach(1, 2, car)
        assertEquals(listOf(phone), o.discard(1, 2))
        assertNull(o.holderOf(1, 2))
        assertEquals(Attach.Open<View>(null, emptyList()), o.attach(1, 2, car))
    }

    @Test
    fun panesAreIndependent() {
        val o = PaneOwnership<View>()
        o.attach(1, 9, phone)
        assertEquals(Attach.Open<View>(null, emptyList()), o.attach(2, 1, car))
        assertEquals(phone, o.holderOf(1, 9))
    }

    // ------------------------------------------------------------------------------------------------ deadlines

    @Test
    fun everyNonTerminalStartStateHasADeadline() {
        fun pending(state: PaneState, sent: Boolean = true, expected: Boolean = true, confirmed: Boolean = false) =
            StageRules.pending(state, sent, expected, confirmed)
        assertEquals(PaneStage.SURFACE, pending(PaneState.Requested, sent = false))
        assertEquals(PaneStage.ATTACH, pending(PaneState.Requested))
        assertEquals(
            "sent, the view off screen: still waiting for the companion",
            PaneStage.ATTACH,
            pending(PaneState.Requested, expected = false)
        )
        assertEquals(PaneStage.FRAME, pending(PaneState.Attached(4)))
        assertEquals(PaneStage.CONFIRM, pending(PaneState.FrameSeen(4)))
        assertNull("not on screen and nothing asked for", pending(PaneState.Requested, sent = false, expected = false))
        assertNull("the user left the app: not a stall", pending(PaneState.FrameSeen(4), confirmed = true))
        assertNull(pending(PaneState.Interactive(4, "a.b/.C")))
        assertNull(pending(PaneState.Suspended(4)))
        assertNull(pending(PaneState.Failed("x")))
        assertNull(pending(PaneState.Closed))
    }

    @Test
    fun oneRetryThenATypedFailure() {
        for (stage in listOf(PaneStage.ATTACH, PaneStage.FRAME, PaneStage.CONFIRM)) {
            assertEquals(stage.name, MissedAction.NEW_ATTEMPT, StageRules.onMissed(stage, 1, everConfirmed = false))
            assertEquals(stage.name, MissedAction.FAIL, StageRules.onMissed(stage, 0, everConfirmed = false))
        }
        assertEquals(MissedAction.RENEW_SURFACE, StageRules.onMissed(PaneStage.SURFACE, 1, false))
        assertEquals(MissedAction.FAIL, StageRules.onMissed(PaneStage.SURFACE, 0, false))
        assertEquals(
            listOf(PaneFailure.NO_SURFACE, PaneFailure.NOT_ATTACHED, PaneFailure.NO_FRAME, PaneFailure.NOT_CONFIRMED, PaneFailure.NOT_SETTLED),
            PaneStage.entries.map { it.failure },
        )
    }

    @Test
    fun afterTheAppWasConfirmedARetryNeverStartsItAgain() {
        assertEquals(MissedAction.RESEND_SURFACE, StageRules.onMissed(PaneStage.FRAME, 1, everConfirmed = true))
        assertEquals(MissedAction.FAIL, StageRules.onMissed(PaneStage.ATTACH, 1, everConfirmed = true))
        assertEquals(MissedAction.FAIL, StageRules.onMissed(PaneStage.CONFIRM, 1, everConfirmed = true))
    }

    @Test
    fun theSentenceSaysWhatDidNotHappen() {
        assertEquals(
            "the companion did not make the pane's display within 5 s",
            StageRules.sentence(PaneStage.ATTACH, 5_000, "a.b", null),
        )
        assertEquals(
            "a.b was not confirmed on top within 10 s (on top: c.d/.E)",
            StageRules.sentence(PaneStage.CONFIRM, 10_000, "a.b", "c.d/.E"),
        )
    }

    @Test
    fun deadlinesAreBoundedAndAtMostOneRetry() {
        val d = PaneDeadlines()
        assertTrue(PaneStage.entries.all { d.millis(it) in 1..10_000 })
        assertEquals(1, d.automaticRetries)
        assertThrows(IllegalArgumentException::class.java) { PaneDeadlines(automaticRetries = 2) }
        assertThrows(IllegalArgumentException::class.java) { PaneDeadlines(attachMillis = 0) }
    }

    @Test
    fun aFailureCarriesItsType() {
        val m = PaneMachine(1, 1, "a.b")
        m.failed("no display", PaneFailure.NOT_ATTACHED)
        assertEquals(PaneState.Failed("no display", PaneFailure.NOT_ATTACHED), m.state)
        assertEquals("the old one-argument form still works", PaneFailure.OTHER, PaneState.Failed("x").failure)
    }

    // ------------------------------------------------------------------------------------------------ wire generations

    @Test
    fun aRetryIsNewerToTheCompanionAndTheNextGenerationIsNewerThanBoth() {
        val g1a0 = WireGeneration.of(1, 0)
        val g1a1 = WireGeneration.of(1, 1)
        val g2a0 = WireGeneration.of(2, 0)
        assertTrue(g1a0 < g1a1 && g1a1 < g2a0)
        assertEquals(WireGeneration.MAX_GENERATION * 2 + 1, WireGeneration.of(WireGeneration.MAX_GENERATION, 1))
        assertThrows(IllegalArgumentException::class.java) { WireGeneration.of(WireGeneration.MAX_GENERATION + 1, 0) }
        assertThrows(IllegalArgumentException::class.java) { WireGeneration.of(-1, 0) }
        assertThrows(IllegalArgumentException::class.java) { WireGeneration.of(1, 2) }
    }

    // ------------------------------------------------------------------------------------------------ first touch

    private val app = "dev.quantumbagel.autobahn.probe"
    private val ready = TouchReport(
        delivered = true, msAfterInteractive = 0, topComponent = "$app/$app.EmbeddableActivity", topVisible = true,
        taskFocused = true, taskRunning = true, inputFocus = "$app/$app.EmbeddableActivity", focusRequest = "OK",
        appWindow = "0x0 [0,0][528,440]", startingWindow = null, diagnosed = true,
    )

    @Test
    fun aFirstTouchThatShouldLandHasNoProblem() {
        assertNull(ready.problem(app))
        assertNull("not diagnosed: nothing to say from the dispatcher", ready.copy(diagnosed = false, inputFocus = null, appWindow = null).problem(app))
    }

    @Test
    fun aFirstTouchThatMayNotLandSaysWhy() {
        assertEquals("the input dispatcher found no window for it", ready.copy(delivered = false).problem(app))
        assertEquals(
            "a starting window was still on the display (Splash Screen $app)",
            ready.copy(startingWindow = "Splash Screen $app").problem(app),
        )
        assertEquals(
            "the app's window was not yet visible to input (NOT_VISIBLE [22,0][22,0])",
            ready.copy(appWindow = "NOT_VISIBLE [22,0][22,0]").problem(app),
        )
        assertEquals("the input dispatcher listed no window of $app", ready.copy(appWindow = null).problem(app))
        assertEquals(
            "input focus on the display was on no window (request: NOT_VISIBLE)",
            ready.copy(inputFocus = null, focusRequest = "NOT_VISIBLE").problem(app),
        )
        assertEquals("the app's task was not focused", ready.copy(taskFocused = false).problem(app))
    }

    @Test
    fun item12_aFirstTouchProblemNamesPackagesNeverActivities() {
        val other = ready.copy(inputFocus = "com.example.other/com.example.other.SecretScreen").problem(app)!!
        assertEquals("input focus on the display was on a window of com.example.other (request: OK)", other)
        assertTrue(!other.contains("SecretScreen"))
    }

    // ------------------------------------------------------------------------------------------------ settling

    @Test
    fun item1_settlingHasADeadlineWithOneRetryThenATypedFailure() {
        assertEquals(PaneStage.SETTLE, StageRules.pending(PaneState.Settling(4, "a.b/.C"), true, true, true))
        assertEquals("the app keeps its task", MissedAction.RESEND_SURFACE, StageRules.onMissed(PaneStage.SETTLE, 1, everConfirmed = true))
        assertEquals(MissedAction.FAIL, StageRules.onMissed(PaneStage.SETTLE, 0, everConfirmed = true))
        assertEquals(PaneFailure.NOT_SETTLED, PaneStage.SETTLE.failure)
        assertEquals(5_000, PaneDeadlines().millis(PaneStage.SETTLE))
    }

    // ------------------------------------------------------------------------------------------------ recreation

    /** Arms nothing; records the tokens and the cancels. */
    private class Timers {
        val armed = ArrayList<Int>()
        val cancelled = ArrayList<Int>()
        fun arm(token: Int): PaneOwnership.Cancel {
            armed += token
            return PaneOwnership.Cancel { cancelled += token }
        }
    }

    @Test
    fun item1b_aRecreatedActivitysViewTakesTheParkedPaneBack() {
        val o = PaneOwnership<View>()
        val t = Timers()
        o.attach(1, 3, phone)
        val kept = o.park(1, 3, phone, t::arm)
        assertTrue("the only holder, going away with its activity", kept is PaneOwnership.Park.Kept)
        assertTrue(o.isParked(1, 3))
        assertEquals("the new activity's view gets the same session", Attach.Resume(phone), o.attach(1, 3, car))
        assertEquals(1, o.reattached)
        assertTrue(!o.isParked(1, 3))
        assertEquals("taken back: its timer is cancelled", t.armed, t.cancelled)
        val token = (kept as PaneOwnership.Park.Kept).token
        assertTrue("taken back: nothing to close", !o.expireParked(1, 3, token))
        assertEquals(Release.Close, o.release(1, 3, car))
    }

    @Test
    fun item1b_aParkedPaneNobodyTookBackIsClosedAfterTheGrace() {
        val o = PaneOwnership<View>()
        o.attach(1, 3, phone)
        val token = (o.park(1, 3, phone, Timers()::arm) as PaneOwnership.Park.Kept).token
        assertTrue("the grace ran out: the caller closes it", o.expireParked(1, 3, token))
        assertTrue("only once", !o.expireParked(1, 3, token))
        assertEquals("a later bind opens anew", Attach.Open<View>(null, emptyList<View>()), o.attach(1, 3, car))
        assertEquals(5_000, PaneDeadlines().reattachMillis)
    }

    @Test
    fun item1b_onlyTheTimerOfTheCurrentParkExpiresIt() {
        val o = PaneOwnership<View>()
        val t = Timers()
        o.attach(1, 3, phone)
        val first = (o.park(1, 3, phone, t::arm) as PaneOwnership.Park.Kept).token
        o.attach(1, 3, car)
        val second = (o.park(1, 3, car, t::arm) as PaneOwnership.Park.Kept).token
        assertTrue(first != second)
        assertTrue("the earlier park's timer is a no-op", !o.expireParked(1, 3, first))
        assertTrue(o.isParked(1, 3))
        assertTrue(o.expireParked(1, 3, second))
        assertEquals("the firing timer is not cancelled, the earlier one was", listOf(first), t.cancelled)
    }

    @Test
    fun item1b_aPaneShownElsewhereIsHandedBackNotParked() {
        val o = PaneOwnership<View>()
        val t = Timers()
        o.attach(1, 3, phone)
        o.attach(1, 3, car) // handover: the phone waits
        assertEquals("the car does not hold it alone", PaneOwnership.Park.NotKept, o.park(1, 3, car, t::arm))
        assertEquals(Release.HandBack(phone), o.release(1, 3, car))
        assertTrue(o.park(1, 3, phone, t::arm) is PaneOwnership.Park.Kept)
        assertEquals("a newer generation replaces a parked one", Attach.Open(3, listOf(phone)), o.attach(1, 4, car))
        assertEquals("and cancels its timer", t.armed, t.cancelled)
    }

    @Test
    fun item1b_aParkedPaneThatEndsByItselfIsForgottenAndItsTimerCancelled() {
        val o = PaneOwnership<View>()
        val t = Timers()
        o.attach(1, 3, phone)
        val token = (o.park(1, 3, phone, t::arm) as PaneOwnership.Park.Kept).token
        assertEquals(emptyList<View>(), o.finished(1, 3))
        assertEquals(t.armed, t.cancelled)
        assertNull(o.holderOf(1, 3))
        assertTrue(!o.expireParked(1, 3, token))
        assertEquals(Attach.Open<View>(null, emptyList()), o.attach(1, 3, car))
    }
}
