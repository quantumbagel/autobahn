// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows

import dev.quantumbagel.autobahn.windows.pane.AppLeftReason
import dev.quantumbagel.autobahn.windows.pane.MissedAction
import dev.quantumbagel.autobahn.windows.pane.PaneEvent
import dev.quantumbagel.autobahn.windows.pane.PaneMachine
import dev.quantumbagel.autobahn.windows.pane.PaneStage
import dev.quantumbagel.autobahn.windows.pane.PaneState
import dev.quantumbagel.autobahn.windows.pane.StageRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private const val APP = "dev.example.app"
private const val MAIN = "$APP/.Main"

/**
 * A pane without a surface (Settings are open, no display shows it): Android hides its app, which is not the app
 * leaving, or it would be started again and lose what it was doing. The companion's reports are simulated.
 */
class OutOfSightTest {
    private val m = PaneMachine(1, 1, APP).apply {
        attached(7)
        frameSeen()
        topReported(MAIN, visible = true)
        check(state is PaneState.Interactive)
    }

    private fun List<PaneEvent>.left() = filterIsInstance<PaneEvent.AppLeft>().map { it.reason }

    @Test
    fun anAppHiddenWithItsPaneHasNotLeftAndComesBackAsItWas() {
        m.suspended()
        assertEquals(emptyList<AppLeftReason>(), m.topReported(MAIN, visible = false).left())
        assertEquals(PaneState.Suspended(7), m.state)
        m.resumed()
        // The new view has another size, so the companion reports the top again before the app is back.
        assertEquals(emptyList<AppLeftReason>(), m.topReported(MAIN, visible = false).left())
        m.frameSeen()
        assertTrue("it is waited for", m.isReturning)
        assertEquals(emptyList<AppLeftReason>(), m.topReported(MAIN, visible = true).left())
        assertEquals(PaneState.Interactive(7, MAIN), m.state)
        assertFalse(m.isReturning)
    }

    @Test
    fun afterItsReturnLeavingCountsAgain() {
        m.suspended()
        m.topReported(MAIN, visible = false)
        m.resumed()
        m.frameSeen()
        m.topReported(MAIN, visible = true)
        assertEquals(listOf(AppLeftReason.CLOSED), m.topReported(MAIN, visible = false).left())
    }

    @Test
    fun aShortBreakThatTheCompanionNeverNoticedNeedsNoNewReport() {
        m.suspended()
        m.resumed()
        assertFalse(m.isReturning)
        m.frameSeen()
        assertTrue(m.state is PaneState.Interactive)
        assertEquals(listOf(AppLeftReason.CLOSED), m.topReported(null, visible = false).left())
    }

    @Test
    fun anAppThatEndsOutOfSightIsGone() {
        m.suspended()
        m.topReported(MAIN, visible = false)
        assertEquals(
            listOf(AppLeftReason.CLOSED),
            m.topReported(null, visible = false, intendedTaskPresent = false).left(),
        )
        assertEquals("said once", emptyList<AppLeftReason>(), m.topReported(null, visible = false).left())
    }

    @Test
    fun anAppThatNeverComesBackFailsSoItCanBeTriedAgain() {
        m.suspended()
        m.topReported(MAIN, visible = false)
        m.resumed()
        m.frameSeen()
        val stage = StageRules.pending(m.state, true, true, m.wasEverConfirmed && !m.isReturning)
        assertEquals(PaneStage.CONFIRM, stage)
        assertEquals(
            "it is not started again by itself", MissedAction.FAIL, StageRules.onMissed(stage!!, 1, m.wasEverConfirmed),
        )
    }

    @Test
    fun anAppThatEndsUnderAnotherScreenIsReportedGoneToo() {
        assertEquals(listOf(AppLeftReason.COVERED), m.topReported("dev.other/.Screen", visible = true).left())
        assertEquals(
            "still covered", emptyList<AppLeftReason>(), m.topReported("dev.other/.Second", visible = true).left(),
        )
        assertEquals(
            listOf(AppLeftReason.CLOSED),
            m.topReported("dev.other/.Second", visible = true, intendedTaskPresent = false).left(),
        )
    }
}
