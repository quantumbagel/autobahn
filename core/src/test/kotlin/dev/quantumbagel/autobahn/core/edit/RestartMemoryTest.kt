// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.edit

import dev.quantumbagel.autobahn.core.FakeClock
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.id
import dev.quantumbagel.autobahn.core.rowDoc
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.store.FileScreenStore
import dev.quantumbagel.autobahn.core.store.InMemoryScreenStore
import dev.quantumbagel.autobahn.core.store.ScreenStore
import dev.quantumbagel.autobahn.core.tile
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** What a restart (a new [ScreenEditor] on the same store) remembers about requests and revisions, pinned. */
class RestartMemoryTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val clock = FakeClock()
    private var drive = DriveState.MOVING
    private val start: ScreenDocument = rowDoc(tile("clock"), tile("trip"))

    private fun editor(store: ScreenStore) = ScreenEditor(
        store = store,
        registry = TileRegistry.builtIn(),
        clock = clock,
        activeProfile = { DisplayProfiles.WIDE_CAR },
        driving = ParkGate { drive },
    )

    private fun detailed(requestId: String, base: Long, temporary: Boolean = false) = EditRequest(
        requestId, EditSource.TOUCH, base, EditOp.ReplaceContent(id("b"), tile("vehicle")), temporary,
    )

    // ------------------------------------------------------------------ rejected request ids

    @Test
    fun aRejectedRequestIdIsRememberedWhileTheEditorLivesButNotAcrossARestart() {
        val store = InMemoryScreenStore(start, clock)
        val first = editor(store)
        val rejected = first.submit(detailed("req-1", first.live.revision))
        assertTrue("$rejected", rejected is EditResult.Rejected)
        assertEquals(Stage.DRIVING, (rejected as EditResult.Rejected).stage)

        // Same editor: the recorded answer comes back even though the car has since parked, and nothing executes.
        drive = DriveState.PARKED_VERIFIED
        assertSame(rejected, first.submit(detailed("req-1", first.live.revision)))
        assertEquals(1L, store.read().head.revision)

        // After a restart the rejection is forgotten: a rejected request did nothing, so replaying it is safe and
        // is simply judged again, now against the world as it is.
        val second = editor(store)
        val replayed = second.submit(detailed("req-1", second.live.revision))
        assertTrue("$replayed", replayed is EditResult.Committed)
        assertEquals(2L, store.read().head.revision)
    }

    @Test
    fun aCommittedRequestIdIsRememberedAcrossARestartAndNeverExecutesAgain() {
        drive = DriveState.PARKED_VERIFIED
        val store = InMemoryScreenStore(start, clock)
        val first = editor(store)
        val done = first.submit(detailed("req-2", first.live.revision)) as EditResult.Committed

        val second = editor(store)
        val again = second.submit(detailed("req-2", second.live.revision)) as EditResult.Committed
        assertEquals(done.revision, again.revision)
        assertEquals("nothing is awaited for a replayed commit", emptySet<Any>(), again.affectedPanes)
        assertEquals(1, store.commits)
    }

    // ------------------------------------------------------------------ revision numbers of unsaved changes

    @Test
    fun aRestartNeverHandsOutARevisionNumberAnUnsavedChangeHadBeforeIt() {
        drive = DriveState.PARKED_VERIFIED
        val store = InMemoryScreenStore(start, clock)
        val first = editor(store)
        // Two unsaved edits: the screen was revision 1 (saved), then 2 and 3 (unsaved, never stored).
        val a = first.submit(detailed("t1", first.live.revision, temporary = true)) as EditResult.Committed
        val b = first.submit(
            EditRequest("t2", EditSource.TOUCH, a.revision, EditOp.ReplaceContent(id("a"), tile("vehicle")), true),
        ) as EditResult.Committed
        assertEquals(listOf(2L, 3L), listOf(a.revision, b.revision))

        // The process dies. Something outside it (a queued request, a remote view) still holds "revision 3".
        val restarted = editor(store)
        assertEquals("unsaved changes are gone", 1L, restarted.live.revision)
        val fresh = restarted.submit(detailed("t3", restarted.live.revision, temporary = true)) as EditResult.Committed
        assertNotEquals("a different screen must not get a number the lost one had", a.revision, fresh.revision)
        assertNotEquals(b.revision, fresh.revision)

        val oldRequestAgainstTheLostScreen = EditRequest(
            "late", EditSource.AUTOMATION, b.revision, EditOp.ReplaceContent(id("b"), tile("counter")), true,
        )
        val answer = restarted.submit(oldRequestAgainstTheLostScreen)
        assertTrue("$answer", answer is EditResult.Rejected && answer.stage == Stage.REVISION)
    }

    @Test
    fun theReservationSurvivesAFileStoreRestartToo() {
        drive = DriveState.PARKED_VERIFIED
        val dir = folder.root.toPath().resolve("screens")
        val first = editor(FileScreenStore.open(dir, clock) { start })
        val a = first.submit(detailed("t1", first.live.revision, temporary = true)) as EditResult.Committed

        val restarted = editor(FileScreenStore.open(dir, clock) { start })
        val fresh = restarted.submit(detailed("t2", restarted.live.revision, temporary = true)) as EditResult.Committed
        assertTrue("${fresh.revision} must be beyond ${a.revision}", fresh.revision > a.revision)
    }

    @Test
    fun withNoUnsavedChangesNumbersAreExactlyAsBefore() {
        drive = DriveState.PARKED_VERIFIED
        val store = InMemoryScreenStore(start, clock)
        val first = editor(store)
        assertEquals(2L, (first.submit(detailed("s1", 1)) as EditResult.Committed).revision)
        val restarted = editor(store)
        val next = restarted.submit(
            EditRequest("s2", EditSource.TOUCH, 2, EditOp.ReplaceContent(id("a"), tile("vehicle"))),
        ) as EditResult.Committed
        assertEquals("a restart with nothing unsaved leaves no gap", 3L, next.revision)
    }
}
