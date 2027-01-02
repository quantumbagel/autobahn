// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.pane

import dev.quantumbagel.autobahn.windows.pane.CoverRules.Companion.HIGH
import dev.quantumbagel.autobahn.windows.pane.CoverRules.Companion.WIDE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
        assertEquals(32L, CoverRules(light).goneAfter { light })
    }

    @Test
    fun aDarkAppAndOneThatNeverStandsStillAreNotHeldUntilTheDeadline() {
        assertEquals(32L, CoverRules(darkApp).goneAfter { darkApp })
        val game = { i: Int -> picture { x, _ -> (x * 7 + i * 40) % 200 + 20 } }
        assertEquals(32L, CoverRules(game(0)).goneAfter(game))
    }

    @Test
    fun roomTheAppHasNotDrawnInYetStaysCovered() {
        val band = picture { x, _ -> if (x < 40) 200 else 0 }
        assertNull(CoverRules(light).goneAfter { band })
        assertEquals(640L, CoverRules(light).goneAfter { if (it < 38) band else light })
        assertNull("nothing at all", CoverRules(darkApp).goneAfter { picture { _, _ -> 0 } })
        assertNull("no picture to tell by", CoverRules(null).goneAfter { band })
        val smaller = picture { _, y -> if (y in 8..31) 200 else 0 }
        assertEquals("a window that only got narrower", 640L, CoverRules(light).goneAfter { if (it < 38) smaller else light })
    }

    @Test
    fun anAppThatIsBlackAsThePhoneGoesToSleepHasNoPictureToShowAfterwards() {
        assertTrue(CoverRules.plain(picture { _, _ -> 0 }))
        assertFalse(CoverRules.plain(darkApp))
    }

    @Test
    fun aReturningWindowWaitsOutTheZoomButNotAnEndlesslyMovingGame() {
        val rules = PictureRules()
        fun frame(ms: Long, width: Int): PictureRules.Next {
            val pixels = IntArray(32 * 32) { if (it % 32 < width) 0xffeeeeee.toInt() else 0xff111111.toInt() }
            return rules.next(PixelStats.lumaVariance(pixels), PixelStats.meanLuma(pixels), ms, true, ms, pixels)
        }
        assertEquals("cold launch", PictureRules.Next.FIRST_FRAME, frame(100, 20))
        rules.restart(returning = true)
        for (i in 0..4) assertEquals(PictureRules.Next.WAIT, frame(100L + 20 * i, 22 - i))
        assertEquals(PictureRules.Next.WAIT, frame(200, 18))
        assertEquals(PictureRules.Next.FIRST_FRAME, frame(220, 18))

        rules.restart(returning = true)
        assertTrue((0..10).any { frame(100L + 20 * it, 10 + it) == PictureRules.Next.FIRST_FRAME })
    }

    @Test
    fun anAppThatComesBackIsCoveredUntilItHasDrawnItselfAgain() {
        val pane = PaneMachine(1, 1, "a.map")
        fun says() = PaneSays.of(elsewhere = false, covered = false, on = true, failed = pane.state is PaneState.Failed, pane.state, pane.wasEverConfirmed)
        pane.start()
        pane.attached(7)
        assertEquals("the first time", PaneSays.STARTING, says())
        pane.topReported("a.map/.Main", visible = true, inputReady = false)
        pane.frameSeen()
        assertEquals("Android's splash can be the first nonblank frame", PaneSays.STARTING, says())
        pane.topReported("a.map/.Main", visible = true)
        assertEquals(PaneSays.NOTHING, says())

        pane.suspended()
        assertEquals("its surface went", PaneSays.RETURNING, says())
        pane.resumed()
        assertEquals("a new one is empty", PaneSays.RETURNING, says())
        pane.frameSeen()
        assertEquals(PaneSays.NOTHING, says())

        // Asleep it is out of sight, which is no exit, however late that is heard. Without its task it has gone.
        fun left(hides: Boolean, task: Boolean = true) = pane.topReported("a.map/.Main", visible = false, phoneHides = hides, intendedTaskPresent = task)
            .filterIsInstance<PaneEvent.AppLeft>().map { it.reason }
        assertEquals(listOf(AppLeftReason.PHONE_HIDES), left(hides = true))
        assertEquals(listOf(AppLeftReason.CLOSED), left(hides = true, task = false))
        pane.topReported("a.map/.Main", visible = true)
        assertEquals(listOf(AppLeftReason.CLOSED), left(hides = false))
        pane.topReported("a.map/.Main", visible = true)

        // One that nobody sees has nothing to lose by the lock, and is not started again after it.
        pane.suspended()
        assertEquals(emptyList<AppLeftReason>(), left(hides = true))
        pane.failed("no picture")
        assertEquals(PaneSays.FAILED, says())
    }

    /** As one app starts on a tablet each time: it asks for a permission that was decided long ago. */
    @Test
    fun aPermissionScreenThatShowsNothingIsNoQuestion() {
        val ask = "com.google.android.permissioncontroller/.GrantPermissionsActivity"
        fun started() = PaneMachine(1, 1, "a.film").apply {
            attached(3)
            frameSeen()
            topReported("a.film/.Main", visible = true, inputReady = false)
        }
        val passing = started()
        passing.topReported(ask, visible = true, inputReady = false, topDenied = true)
        assertFalse(passing.asksFirst)
        passing.topReported("a.film/.Main", visible = true)
        assertTrue(passing.state is PaneState.Interactive)
        // The app was there: what it asks later is no reason to say that it never came.
        passing.topReported(ask, visible = true, topDenied = true)
        assertFalse(passing.asksFirst)

        val asking = started()
        asking.topReported(ask, visible = true, inputReady = false, topDenied = true)
        asking.topReported(ask, visible = true, topDenied = true)
        assertTrue("its window takes touches now", asking.asksFirst)
    }
}
