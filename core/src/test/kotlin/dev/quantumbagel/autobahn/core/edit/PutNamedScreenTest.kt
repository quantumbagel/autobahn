// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.edit

import dev.quantumbagel.autobahn.core.FakeClock
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.id
import dev.quantumbagel.autobahn.core.rowDoc
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ScreenLimits
import dev.quantumbagel.autobahn.core.store.InMemoryScreenStore
import dev.quantumbagel.autobahn.core.tile
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Saving a layout under a name without making it live: what an imported profile's saved screens need. */
class PutNamedScreenTest {
    private val clock = FakeClock()
    private var drive = DriveState.PARKED_VERIFIED
    private var n = 0
    private val start: ScreenDocument = rowDoc(tile("clock"), tile("trip"))
    private val other = rowDoc(tile("vehicle"), tile("counter"), tile("clock")).layout

    private fun editor() = ScreenEditor(
        store = InMemoryScreenStore(start, clock),
        registry = TileRegistry.builtIn(),
        clock = clock,
        activeProfile = { DisplayProfiles.WIDE_CAR },
        driving = ParkGate { drive },
    )

    private fun ScreenEditor.run(op: EditOp, confirmed: Boolean = false, temporary: Boolean = false): EditResult =
        submit(EditRequest("r${++n}", EditSource.IMPORT, live.revision, op, temporary, confirmed))

    @Test
    fun aNamedScreenIsAddedWithItsLayoutAndTheLiveScreenStaysAsItWas() {
        val e = editor()
        val live = e.live
        val r = e.run(EditOp.PutNamedScreen("Weekend", other))
        assertTrue("$r", r is EditResult.Committed)
        assertEquals(live.layout, e.live.layout)
        assertEquals(listOf("Weekend"), e.namedScreens)
        assertEquals(other, e.namedScreenLayouts.single().layout)
        // Not an Undo step: Undo is not offered for it.
        assertTrue(!e.undoAvailable)
        // Switching to it shows that layout.
        assertTrue(e.run(EditOp.SwitchTo("weekend")) is EditResult.Committed)
        assertEquals(other.panes, e.live.layout.panes)
    }

    @Test
    fun unsavedChangesAreLeftAloneByIt() {
        val e = editor()
        e.run(EditOp.ReplaceContent(id("a"), tile("vehicle")), temporary = true)
        assertTrue(e.hasUnsavedChanges)
        val live = e.live.layout
        assertTrue(e.run(EditOp.PutNamedScreen("Work", other)) is EditResult.Committed)
        assertTrue(e.hasUnsavedChanges)
        assertEquals(live, e.live.layout)
    }

    @Test
    fun replacingAnExistingNameNeedsReplaceAndConfirmation() {
        val e = editor()
        e.run(EditOp.SaveAs("Weekend"))
        val kept = e.namedScreenLayouts.single().layout
        assertEquals(Stage.REQUEST, (e.run(EditOp.PutNamedScreen("weekend", other)) as EditResult.Rejected).stage)
        val needs = e.run(EditOp.PutNamedScreen("weekend", other, replace = true)) as EditResult.Rejected
        assertTrue(needs.reason, needs.reason.contains("can't be undone"))
        assertEquals(kept, e.namedScreenLayouts.single().layout)
        assertTrue(
            e.run(
                EditOp.PutNamedScreen("weekend", other, replace = true),
                confirmed = true
            ) is EditResult.Committed
        )
        assertEquals("Weekend", e.namedScreenLayouts.single().name)
        assertEquals(other, e.namedScreenLayouts.single().layout)
    }

    @Test
    fun theStoredLayoutMustFitAndPassTheDrivingCheckLikeAnyEdit() {
        val e = editor()
        // Four counters side by side do not fit the compact car.
        val crowded = rowDoc(tile("places"), tile("places"), tile("places"), tile("places")).layout
        val r = e.run(EditOp.PutNamedScreen("Crowded", crowded))
        assertEquals(Stage.FIT, (r as EditResult.Rejected).stage)
        assertTrue(e.namedScreens.isEmpty())

        drive = DriveState.MOVING
        assertEquals(Stage.DRIVING, (e.run(EditOp.PutNamedScreen("Later", other)) as EditResult.Rejected).stage)
    }

    @Test
    fun theLimitOnSavedScreensHolds() {
        val e = editor()
        repeat(ScreenLimits.MAX_NAMED_SCREENS) { i ->
            assertTrue(e.run(EditOp.PutNamedScreen("S$i", other)) is EditResult.Committed)
        }
        val r = e.run(EditOp.PutNamedScreen("One more", other)) as EditResult.Rejected
        assertTrue(r.reason, r.reason.contains("up to"))
    }
}
