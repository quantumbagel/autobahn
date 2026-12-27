// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.edit

import dev.quantumbagel.autobahn.core.FakeClock
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.id
import dev.quantumbagel.autobahn.core.pane.PaneObservation
import dev.quantumbagel.autobahn.core.rowDoc
import dev.quantumbagel.autobahn.core.store.InMemoryScreenStore
import dev.quantumbagel.autobahn.core.tile
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Observing a committed edit's outcome without polling: a stream per request id and a suspending wait. */
@OptIn(ExperimentalCoroutinesApi::class)
class OutcomeObservationTest {
    private val clock = FakeClock()
    private var n = 0
    private val editor = ScreenEditor(
        store = InMemoryScreenStore(rowDoc(tile("clock"), tile("trip")), clock),
        registry = TileRegistry.builtIn(),
        clock = clock,
        activeProfile = { DisplayProfiles.WIDE_CAR },
        driving = DrivingCheck.UNRESTRICTED,
    )

    private fun add(content: String = "vehicle", temporary: Boolean = false): EditResult.Committed =
        editor.submit(
            EditRequest("r${++n}", EditSource.TOUCH, editor.live.revision, EditOp.AddPane(tile(content)), temporary),
        ) as EditResult.Committed

    private val p1 = id("p1")

    @Test
    fun awaitOutcomeResolvesWhenAllPanesAppear() = runTest {
        val r = add()
        val waiting = async { editor.awaitOutcome(r.requestId) }
        runCurrent()
        assertTrue(waiting.isActive)
        editor.report(r.requestId, p1, PaneObservation.Appeared)
        assertEquals(EditOutcome.AllAppeared(r.requestId, setOf(p1)), waiting.await())
    }

    @Test
    fun awaitOutcomeSaysWhichPaneFailedAndWhy() = runTest {
        val r = add()
        val waiting = async { editor.awaitOutcome(r.requestId) }
        runCurrent()
        editor.report(r.requestId, p1, PaneObservation.Failed("the app closed itself"))
        val outcome = waiting.await() as EditOutcome.PaneFailed
        assertEquals(listOf(PaneFailure(p1, "the app closed itself")), outcome.failures)
        assertEquals(listOf(RecoveryAction.Retry(p1), RecoveryAction.Restore(r.previousRevision)), outcome.actions)
    }

    @Test
    fun aPaneNeverReportedFailsAtTheEditorsDeadlineInTheCallersTime() = runTest {
        val r = add()
        val outcome = editor.awaitOutcome(r.requestId) as EditOutcome.PaneFailed
        assertEquals(ScreenEditor.OUTCOME_TIMEOUT_MILLIS, testScheduler.currentTime)
        assertEquals(listOf(PaneFailure(p1, "It didn't appear within 15 seconds.")), outcome.failures)
        assertEquals("the editor now says the same", outcome, editor.outcome(r.requestId))
        // A report that arrives after the expiry changes nothing.
        assertEquals(outcome, editor.report(r.requestId, p1, PaneObservation.Appeared))
    }

    @Test
    fun theWaitIsShortenedByTheEditorsOwnClockWhenTimeAlreadyPassed() = runTest {
        val r = add()
        clock.advance(14_000)
        val outcome = editor.awaitOutcome(r.requestId)
        assertEquals(1_000L, testScheduler.currentTime)
        assertTrue(outcome is EditOutcome.PaneFailed)
    }

    @Test
    fun aShorterTimeoutReturnsPendingAndFailsNothing() = runTest {
        val r = add()
        val outcome = editor.awaitOutcome(r.requestId, timeoutMillis = 1_000)
        assertEquals(EditOutcome.Pending(r.requestId, setOf(p1)), outcome)
        assertEquals(1_000L, testScheduler.currentTime)
        assertEquals(EditOutcome.Pending(r.requestId, setOf(p1)), editor.outcome(r.requestId))
        // Still reportable afterwards.
        assertTrue(editor.report(r.requestId, p1, PaneObservation.Appeared) is EditOutcome.AllAppeared)
    }

    @Test
    fun anEditWithNothingToAwaitAndUnknownIdsReturnAtOnce() = runTest {
        val closed = editor.submit(EditRequest("c", EditSource.TOUCH, editor.live.revision, EditOp.ClosePane(id("b"))))
        assertEquals(EditOutcome.AllAppeared("c", emptySet()), editor.awaitOutcome("c"))
        assertNull(editor.awaitOutcome("never-submitted"))
        val rejected =
            editor.submit(EditRequest("bad", EditSource.TOUCH, editor.live.revision, EditOp.ClosePane(id("zz"))))
        assertTrue(rejected is EditResult.Rejected)
        assertNull(editor.awaitOutcome("bad"))
        assertEquals(0L, testScheduler.currentTime)
        assertTrue(closed is EditResult.Committed)
    }

    @Test
    fun theUpdateStreamEmitsPendingThenTheFinalOutcomeAndEnds() = runTest {
        val r = add()
        val seen = ArrayList<EditOutcome>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) {
            editor.outcomeUpdates(r.requestId).toList(seen)
        }
        assertEquals(listOf<EditOutcome>(EditOutcome.Pending(r.requestId, setOf(p1))), seen)
        editor.report(r.requestId, p1, PaneObservation.Failed("no frame"))
        collector.join()
        assertEquals(2, seen.size)
        assertTrue(seen.last() is EditOutcome.PaneFailed)
        // A stream started after the end gives the final outcome straight away, then ends.
        assertEquals(listOf(seen.last()), editor.outcomeUpdates(r.requestId).toList())
    }

    @Test
    fun retryReopensTheStreamAndTheNewDeadlineApplies() = runTest {
        val r = add()
        editor.report(r.requestId, p1, PaneObservation.Failed("boom"))
        assertEquals(tile("vehicle", mapOf("reading" to "speed")), editor.retry(r.requestId, p1))
        assertEquals(EditOutcome.Pending(r.requestId, setOf(p1)), editor.outcome(r.requestId))
        val waiting = async { editor.awaitOutcome(r.requestId) }
        runCurrent()
        editor.report(r.requestId, p1, PaneObservation.Appeared)
        assertEquals(EditOutcome.AllAppeared(r.requestId, setOf(p1)), waiting.await())
    }

    @Test
    fun theStreamAndTheWaitAreEmptyOrImmediateForIdsThatNeverCommitted() = runTest {
        assertEquals(emptyList<EditOutcome>(), editor.outcomeUpdates("nope").toList())
    }

    // ------------------------------------------------------------------ late reports for a superseded edit

    @Test
    fun aLateReportForAPaneALaterEditReplacedIsIgnored() = runTest {
        val first = add("vehicle")
        val second = editor.submit(
            EditRequest("swap", EditSource.TOUCH, editor.live.revision, EditOp.ReplaceContent(p1, tile("counter"))),
        ) as EditResult.Committed
        assertEquals(setOf(p1), second.affectedPanes)

        // The host's report about the old content arrives late, saying it failed.
        val late = editor.report(first.requestId, p1, PaneObservation.Failed("old content died"))
        assertEquals(
            "nothing of the first request is awaited any more",
            EditOutcome.AllAppeared(first.requestId, emptySet()),
            late
        )
        assertEquals(EditOutcome.AllAppeared(first.requestId, emptySet()), editor.awaitOutcome(first.requestId))

        // The replacing request is untouched by it and resolves on its own report.
        assertEquals(EditOutcome.Pending(second.requestId, setOf(p1)), editor.outcome(second.requestId))
        assertEquals(
            EditOutcome.AllAppeared(second.requestId, setOf(p1)),
            editor.report(second.requestId, p1, PaneObservation.Appeared),
        )
    }

    @Test
    fun aFailureAlreadyRecordedIsKeptEvenAfterTheScreenMovesOn() = runTest {
        val first = add("vehicle")
        editor.report(first.requestId, p1, PaneObservation.Failed("no frame"))
        editor.submit(
            EditRequest(
                "swap",
                EditSource.TOUCH,
                editor.live.revision,
                EditOp.ReplaceContent(p1, tile("counter"))
            )
        )
        assertTrue(editor.outcome(first.requestId) is EditOutcome.PaneFailed)
    }

    @Test
    fun discardingUnsavedChangesEndsTheWaitForTheirPanes() = runTest {
        val temp = add("vehicle", temporary = true)
        val waiting = async { editor.awaitOutcome(temp.requestId) }
        runCurrent()
        editor.submit(EditRequest("undo", EditSource.TOUCH, editor.live.revision, EditOp.Undo))
        assertEquals(EditOutcome.AllAppeared(temp.requestId, emptySet()), waiting.await())
        assertEquals("no 15 s wait for a pane that is gone", 0L, testScheduler.currentTime)
    }
}
