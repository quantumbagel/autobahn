// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows

import dev.quantumbagel.autobahn.windows.pane.PaneDeadlines
import dev.quantumbagel.autobahn.windows.pane.PaneEvent
import dev.quantumbagel.autobahn.windows.pane.PaneOwnership
import dev.quantumbagel.autobahn.windows.pane.PaneOwnership.Attach
import dev.quantumbagel.autobahn.windows.pane.PaneOwnership.Park
import dev.quantumbagel.autobahn.windows.pane.PaneOwnership.Release
import dev.quantumbagel.autobahn.windows.pane.PaneState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Panes the host keeps while no view shows them: who holds them, which they are, and what ends them. */
class KeptPaneTest {
    private val ownership = PaneOwnership<String>()
    private val armed = ArrayList<Int>()
    private val cancelled = ArrayList<Int>()

    private fun keep(pane: Int, generation: Int = 1, view: String = "home", kept: Boolean = true): Park {
        ownership.attach(pane, generation, view)
        return ownership.parkWith(pane, generation, view, "stand", kept) { token ->
            armed += token
            PaneOwnership.Cancel { cancelled += token }
        }
    }

    @Test
    fun theViewIsLetGoAndTheNextOneTakesTheSamePaneBack() {
        assertTrue(keep(1) is Park.Kept)
        assertEquals("the view itself is not held", "stand", ownership.holderOf(1, 1))
        assertEquals(mapOf(1 to 1), ownership.keptParks())
        assertEquals(Attach.Resume("stand"), ownership.attach(1, 1, "home again"))
        assertEquals("home again", ownership.holderOf(1, 1))
        assertEquals(emptyMap<Int, Int>(), ownership.keptParks())
        assertEquals("its timer is cancelled", armed, cancelled)
    }

    @Test
    fun theReleasedViewCannotEndWhatIsKept() {
        keep(1)
        assertEquals(Release.Unknown, ownership.release(1, 1, "home"))
        assertTrue(ownership.isParked(1, 1))
    }

    @Test
    fun onlyPanesKeptForTheHostAreListedNotThoseOfARecreatedActivity() {
        keep(1)
        keep(2, generation = 7)
        keep(3, kept = false)
        assertEquals(mapOf(1 to 1, 2 to 7), ownership.keptParks())
        ownership.discard(1, 1)
        assertEquals(mapOf(2 to 7), ownership.keptParks())
        assertTrue(ownership.expireParked(2, 7, armed[1]))
        assertEquals(emptyMap<Int, Int>(), ownership.keptParks())
        assertTrue("the recreated activity's is untouched", ownership.isParked(3, 1))
    }

    @Test
    fun aNewAttemptOfAKeptPaneReplacesIt() {
        keep(1)
        val a = ownership.attach(1, 2, "home again") as Attach.Open
        assertEquals("the kept one is closed", 1, a.replaced)
        assertEquals(emptyMap<Int, Int>(), ownership.keptParks())
    }

    @Test
    fun aPaneAnotherDisplayWaitsForGoesThereInsteadOfBeingKept() {
        ownership.attach(1, 1, "phone")
        ownership.attach(1, 1, "car")
        assertEquals(Park.NotKept, ownership.parkWith(1, 1, "car", "stand", true) { PaneOwnership.Cancel { } })
        assertEquals(Release.HandBack("phone"), ownership.release(1, 1, "car"))
    }

    @Test
    fun whatHappensToItMeanwhileStillReachesTheHost() {
        val seen = ArrayList<PaneEvent>()
        val stand = ParkedOwner { seen += it }
        val closed = PaneEvent.StateChanged(1, 1, PaneState.Closed)
        stand.onPaneEvent(closed)
        assertEquals(listOf<PaneEvent>(closed), seen)
        assertFalse("nothing waits for a surface of it", stand.surfaceExpected)
        assertNull(stand.currentSurface())
        ParkedOwner(null).onPaneEvent(closed)
    }

    @Test
    fun aKeptPaneOutlivesARecreationByFarButNotForever() {
        val d = PaneDeadlines()
        assertTrue(d.keepMillis > 10 * d.reattachMillis)
        assertTrue(d.keepMillis <= 30 * 60_000L)
    }
}
