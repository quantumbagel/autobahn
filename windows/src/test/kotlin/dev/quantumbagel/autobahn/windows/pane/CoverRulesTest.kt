// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.pane

import dev.quantumbagel.autobahn.windows.pane.CoverRules.Companion.HIGH
import dev.quantumbagel.autobahn.windows.pane.CoverRules.Companion.WIDE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A covered window takes no touches, so its cover may stay only for as long as the app has not drawn itself. */
class CoverRulesTest {
    private fun picture(of: (x: Int, y: Int) -> Int) = IntArray(WIDE * HIGH) { of(it % WIDE, it / WIDE) }

    /** When the cover goes, of frames 16 ms apart; null when only its deadline ends it. */
    private fun CoverRules.goneAfter(frame: (Int) -> IntArray): Long? =
        (0L..1_800L step 16).firstOrNull { ready(frame((it / 16).toInt()), 5_000 + it) }

    private val light = picture { _, _ -> 200 }
    private val darkApp = picture { x, y -> if (x in 10..50 && y in 10..30) 90 else 0 }

    @Test
    fun anAppThatFillsItsWindowIsShownAsSoonAsItStandsStill() {
        assertEquals(32L, CoverRules(light, wider = true, higher = false).goneAfter { light })
    }

    @Test
    fun aDarkAppAndOneThatNeverStandsStillAreNotHeldUntilTheDeadline() {
        assertEquals(32L, CoverRules(darkApp, wider = true, higher = true).goneAfter { darkApp })
        val game = { i: Int -> picture { x, _ -> (x * 7 + i * 40) % 200 + 20 } }
        assertEquals(32L, CoverRules(game(0), wider = true, higher = false).goneAfter(game))
    }

    @Test
    fun roomTheAppHasNotDrawnInYetStaysCovered() {
        val band = picture { x, _ -> if (x < 40) 200 else 0 }
        assertNull(CoverRules(light, wider = true, higher = false).goneAfter { band })
        assertEquals(640L, CoverRules(light, wider = true, higher = false).goneAfter { if (it < 38) band else light })
        assertNull("nothing at all", CoverRules(darkApp, wider = true, higher = false).goneAfter { picture { _, _ -> 0 } })
        assertNull("no picture to tell by", CoverRules(null, wider = false, higher = false).goneAfter { band })
    }

    @Test
    fun anAppThatComesBackIsCoveredUntilItHasDrawnItselfAgain() {
        val pane = PaneMachine(1, 1, "a.map")
        fun says() = PaneSays.of(elsewhere = false, covered = false, on = true, failed = pane.state is PaneState.Failed, pane.state, pane.wasEverConfirmed)
        pane.start()
        pane.attached(7)
        assertEquals("the first time", PaneSays.STARTING, says())
        pane.topReported("a.map/.Main", visible = true)
        pane.frameSeen()
        assertEquals(PaneSays.NOTHING, says())

        pane.suspended()
        assertEquals("its surface went", PaneSays.RETURNING, says())
        pane.resumed()
        assertEquals("a new one is empty", PaneSays.RETURNING, says())
        pane.frameSeen()
        assertEquals(PaneSays.NOTHING, says())

        pane.suspended()
        pane.failed("no picture")
        assertEquals(PaneSays.FAILED, says())
    }
}
