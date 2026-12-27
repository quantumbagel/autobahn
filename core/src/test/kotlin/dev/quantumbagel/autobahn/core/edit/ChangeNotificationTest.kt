// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.edit

import dev.quantumbagel.autobahn.core.FakeClock
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.id
import dev.quantumbagel.autobahn.core.rowDoc
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.store.HistoryEntry
import dev.quantumbagel.autobahn.core.store.InMemoryScreenStore
import dev.quantumbagel.autobahn.core.store.Origin
import dev.quantumbagel.autobahn.core.store.StoreTransaction
import dev.quantumbagel.autobahn.core.tile
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** A host learns of every change to the live and the saved screen from the editor's own flows, exactly once each. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChangeNotificationTest {
    private val clock = FakeClock()
    private var n = 0
    private val start: ScreenDocument = rowDoc(tile("clock"), tile("trip"))
    private val store = InMemoryScreenStore(start, clock)
    private val editor = ScreenEditor(
        store = store,
        registry = TileRegistry.builtIn(),
        clock = clock,
        activeProfile = { DisplayProfiles.WIDE_CAR },
        driving = ParkGate { DriveState.PARKED_VERIFIED },
    )

    private fun run(
        op: EditOp,
        temporary: Boolean = false,
        confirmed: Boolean = false,
        base: Long = editor.live.revision,
        requestId: String = "r${++n}",
    ): EditResult = editor.submit(EditRequest(requestId, EditSource.AUTOMATION, base, op, temporary, confirmed))

    private fun ScreenDocument.tileOf(pane: String): String =
        (layout.content(id(pane)) as dev.quantumbagel.autobahn.core.screen.PaneContent.Tile).tileId

    private fun EditResult.ok(): EditResult.Committed = this as? EditResult.Committed ?: throw AssertionError("$this")

    /** Everything the three flows published, in order, starting with their values at subscription. */
    private class Seen(scope: TestScope, editor: ScreenEditor) {
        val snapshots = ArrayList<ScreenSnapshot>()
        val live = ArrayList<ScreenDocument>()
        val saved = ArrayList<ScreenDocument>()

        init {
            val d = UnconfinedTestDispatcher(scope.testScheduler)
            scope.backgroundScope.launch(d) { editor.snapshots.collect { snapshots += it } }
            scope.backgroundScope.launch(d) { editor.liveDocument.collect { live += it } }
            scope.backgroundScope.launch(d) { editor.savedDocument.collect { saved += it } }
        }
    }

    @Test
    fun theFlowsStartAtTheCurrentScreenAndNeverLeaveItBehindTheEditor() = runTest {
        val seen = Seen(this, editor)
        assertEquals(ScreenSnapshot(start, start, false), editor.snapshots.value)
        assertEquals(1, seen.snapshots.size)
        assertEquals(listOf(start), seen.live)
        assertEquals(listOf(start), seen.saved)
        assertSame(editor.live, editor.liveDocument.value)
        assertEquals(editor.saved, editor.savedDocument.value)
    }

    @Test
    fun aCommittedEditIsPublishedOnceOnBothFlowsWithItsRevision() = runTest {
        val seen = Seen(this, editor)
        val r = run(EditOp.ReplaceContent(id("b"), tile("vehicle"))).ok()
        assertFalse(r.temporary)

        assertEquals(2, seen.snapshots.size)
        assertEquals(r.revision, seen.snapshots.last().live.revision)
        assertEquals(r.revision, seen.snapshots.last().saved.revision)
        assertFalse(seen.snapshots.last().hasUnsavedChanges)
        assertEquals(listOf(start.revision, r.revision), seen.live.map { it.revision })
        assertEquals(listOf(start.revision, r.revision), seen.saved.map { it.revision })
        assertEquals(editor.live, editor.liveDocument.value)
        assertEquals(editor.saved, editor.savedDocument.value)
        assertEquals("what is on screen is what was asked for", "vehicle", editor.liveDocument.value.tileOf("b"))
    }

    @Test
    fun aTemporaryEditChangesTheLiveScreenOnlyAndEachOneIsPublishedOnce() = runTest {
        val seen = Seen(this, editor)
        val first = run(EditOp.ReplaceContent(id("a"), tile("vehicle")), temporary = true).ok()
        val second = run(EditOp.ReplaceContent(id("b"), tile("clock")), temporary = true).ok()
        assertTrue(first.temporary && second.temporary)
        assertTrue(second.revision > first.revision)

        assertEquals(listOf(start.revision, first.revision, second.revision), seen.live.map { it.revision })
        assertEquals("the saved screen did not move", listOf(start.revision), seen.saved.map { it.revision })
        assertEquals(3, seen.snapshots.size)
        assertTrue(seen.snapshots.drop(1).all { it.hasUnsavedChanges })
        assertEquals(start.revision, seen.snapshots.last().saved.revision)
        assertEquals(second.revision, editor.liveDocument.value.revision)
        assertTrue(editor.hasUnsavedChanges)
    }

    @Test
    fun savingWritesWhatIsOnScreenSoOnlyTheSavedFlowAndTheSnapshotMove() = runTest {
        val temp = run(EditOp.ReplaceContent(id("a"), tile("vehicle")), temporary = true).ok()
        val seen = Seen(this, editor)
        val saved = run(EditOp.Save).ok()

        assertEquals("Save keeps the number the screen already had", temp.revision, saved.revision)
        assertEquals(
            "the saved screen advanced exactly once",
            listOf(start.revision, temp.revision),
            seen.saved.map { it.revision })
        assertEquals("the live screen is the same content: nothing to re-render", 1, seen.live.size)
        assertEquals("one snapshot for the flip from unsaved to saved", 2, seen.snapshots.size)
        assertFalse(seen.snapshots.last().hasUnsavedChanges)
        assertEquals(seen.snapshots.last().live, seen.snapshots.last().saved)
    }

    @Test
    fun undoOfUnsavedChangesPutsTheSavedScreenBackOnTheLiveFlow() = runTest {
        run(EditOp.ReplaceContent(id("a"), tile("vehicle")), temporary = true).ok()
        val seen = Seen(this, editor)
        val undone = run(EditOp.Undo).ok()

        assertEquals(start.revision, undone.revision)
        assertEquals(listOf(seen.live.first().revision, start.revision), seen.live.map { it.revision })
        assertEquals("the saved screen did not change", 1, seen.saved.size)
        assertEquals(2, seen.snapshots.size)
        assertEquals(ScreenSnapshot(start, start, false), seen.snapshots.last())
    }

    @Test
    fun undoOfASavedEditAndRestoreEachWriteOneNewRevisionToBothFlows() = runTest {
        val edit = run(EditOp.ReplaceContent(id("b"), tile("vehicle"))).ok()
        val seen = Seen(this, editor)

        val undone = run(EditOp.Undo).ok()
        assertTrue(undone.revision > edit.revision)
        assertEquals(listOf(edit.revision, undone.revision), seen.live.map { it.revision })
        assertEquals(listOf(edit.revision, undone.revision), seen.saved.map { it.revision })
        assertEquals(2, seen.snapshots.size)
        assertEquals(tile("trip"), seen.live.last().layout.content(id("b")))

        val restored = run(EditOp.RestoreRevision(edit.revision)).ok()
        assertEquals(listOf(edit.revision, undone.revision, restored.revision), seen.live.map { it.revision })
        assertEquals(listOf(edit.revision, undone.revision, restored.revision), seen.saved.map { it.revision })
        assertEquals(3, seen.snapshots.size)
        assertEquals("vehicle", seen.live.last().tileOf("b"))
    }

    @Test
    fun namedScreenEditsPublishOncePerEditWithAndWithoutUnsavedChanges() = runTest {
        run(EditOp.SaveAs("Weekend")).ok()
        run(EditOp.ReplaceContent(id("b"), tile("vehicle"))).ok()
        run(EditOp.SaveAs("Work")).ok()
        val seen = Seen(this, editor)

        val renamed = run(EditOp.RenameScreen("Weekend", "Trip")).ok()
        assertEquals(2, seen.snapshots.size)
        assertEquals(renamed.revision, seen.snapshots.last().saved.revision)

        // Unsaved changes follow the name but stay unsaved: the live number changes too, the flag stays.
        run(EditOp.ReplaceContent(id("a"), tile("vehicle")), temporary = true).ok()
        val count = seen.snapshots.size
        val renamedAgain = run(EditOp.RenameScreen("Work", "Office")).ok()
        assertEquals(count + 1, seen.snapshots.size)
        assertTrue(seen.snapshots.last().hasUnsavedChanges)
        assertEquals("Office", seen.snapshots.last().live.activeScreen)
        assertEquals("Office", seen.snapshots.last().saved.activeScreen)
        assertTrue(renamedAgain.temporary)
        assertEquals(renamedAgain.revision, seen.snapshots.last().live.revision)

        run(EditOp.Undo).ok() // discard the unsaved change
        val before = seen.snapshots.size
        val deleted = run(EditOp.DeleteScreen("Trip"), confirmed = true).ok()
        assertEquals(before + 1, seen.snapshots.size)
        assertEquals(deleted.revision, seen.snapshots.last().saved.revision)
        assertEquals(listOf("Office"), editor.namedScreens)
    }

    @Test
    fun switchingToANamedScreenPublishesTheLoadedScreen() = runTest {
        run(EditOp.SaveAs("Weekend")).ok()
        run(EditOp.ReplaceContent(id("b"), tile("vehicle"))).ok()
        val seen = Seen(this, editor)
        val switched = run(EditOp.SwitchTo("weekend")).ok()
        assertEquals(2, seen.live.size)
        assertEquals(switched.revision, seen.live.last().revision)
        assertEquals(tile("trip"), seen.live.last().layout.content(id("b")))
        assertEquals("Weekend", seen.snapshots.last().live.activeScreen)
    }

    @Test
    fun aRefusedOrReplayedRequestPublishesNothing() = runTest {
        val edit = run(EditOp.ReplaceContent(id("b"), tile("vehicle")), requestId = "once").ok()
        val seen = Seen(this, editor)

        run(EditOp.ClosePane(id("zzz"))) as EditResult.Rejected                      // unknown pane
        run(EditOp.ReplaceContent(id("a"), tile("no-such-tile"))) as EditResult.Rejected // capability
        run(EditOp.ReplaceContent(id("a"), tile("clock")), base = edit.revision - 1) as EditResult.Rejected // stale
        run(EditOp.Save) as EditResult.Rejected                                       // nothing to save
        run(EditOp.RestoreRevision(9_999)) as EditResult.Rejected // not kept
        val replay = run(EditOp.ReplaceContent(id("b"), tile("clock")), requestId = "once")
        assertEquals("the recorded result is returned again", edit, replay)

        assertEquals(1, seen.snapshots.size)
        assertEquals(1, seen.live.size)
        assertEquals(1, seen.saved.size)
    }

    @Test
    fun aSaveThatLostARaceRefreshesTheSavedScreenAndPublishesThatOnce() = runTest {
        val seen = Seen(this, editor)
        // Another writer commits to the same store behind the editor's back.
        val head = store.read().head
        val other = head.document.copy(revision = head.revision + 10)
        store.commit(
            StoreTransaction(
                head.revision,
                HistoryEntry(other, Origin.EDIT, "other", "other-1", head.revision, 1, 0)
            )
        )

        val r = run(EditOp.ReplaceContent(id("b"), tile("vehicle")))
        assertEquals(Stage.REVISION, (r as EditResult.Rejected).stage)
        assertEquals(2, seen.snapshots.size)
        assertEquals(other.revision, seen.snapshots.last().saved.revision)
        assertEquals(other.revision, editor.savedDocument.value.revision)
        assertEquals("the editor now agrees with the store", store.read().head.revision, editor.saved.revision)
    }

    @Test
    fun everySuccessfulEditInAMixedRunPublishesExactlyOneSnapshotAndTheFlowsEndAtTheEditorsOwnView() = runTest {
        val seen = Seen(this, editor)
        var accepted = 0
        fun step(r: EditResult) {
            if (r is EditResult.Committed) accepted++
        }
        step(run(EditOp.ReplaceContent(id("a"), tile("vehicle"))))
        step(run(EditOp.ReplaceContent(id("b"), tile("clock")), temporary = true))
        step(run(EditOp.SetTheme(editor.live.theme.copy()), temporary = true))
        step(run(EditOp.Save))
        step(run(EditOp.SaveAs("One")))
        step(run(EditOp.ReplaceContent(id("a"), tile("clock")), temporary = true))
        step(run(EditOp.Undo))
        step(run(EditOp.Undo))
        step(run(EditOp.RenameScreen("One", "Two")))
        step(run(EditOp.Reset))
        step(run(EditOp.Undo))
        step(run(EditOp.ClosePane(id("nope"))))
        step(run(EditOp.DeleteScreen("Two"), confirmed = true))

        assertEquals("one snapshot per accepted edit, after the first", accepted + 1, seen.snapshots.size)
        assertEquals(editor.live, editor.liveDocument.value)
        assertEquals(editor.saved, editor.savedDocument.value)
        assertEquals(ScreenSnapshot(editor.live, editor.saved, editor.hasUnsavedChanges), editor.snapshots.value)
        assertTrue("a live emission only for a changed live screen", seen.live.zipWithNext().all { (a, b) -> a != b })
        assertEquals(editor.live, seen.live.last())
        assertEquals(editor.saved, seen.saved.last())
    }
}
