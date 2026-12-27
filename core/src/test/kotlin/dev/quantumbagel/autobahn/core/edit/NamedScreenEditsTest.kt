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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Renaming and deleting saved screens, through the one edit pipeline like every other edit. */
class NamedScreenEditsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val clock = FakeClock()
    private var drive = DriveState.PARKED_VERIFIED
    private var n = 0
    private val start: ScreenDocument = rowDoc(tile("clock"), tile("trip"))

    private fun editor(store: ScreenStore) = ScreenEditor(
        store = store,
        registry = TileRegistry.builtIn(),
        clock = clock,
        activeProfile = { DisplayProfiles.WIDE_CAR },
        driving = ParkGate { drive },
    )

    private fun ScreenEditor.run(
        op: EditOp,
        confirmed: Boolean = false,
        temporary: Boolean = false,
        base: Long = live.revision,
        requestId: String = "r${++n}",
    ): EditResult = submit(EditRequest(requestId, EditSource.TOUCH, base, op, temporary, confirmed))

    private fun EditResult.ok(): EditResult.Committed = this as? EditResult.Committed ?: throw AssertionError("$this")

    private fun EditResult.rejected(stage: Stage): EditResult.Rejected {
        val r = this as? EditResult.Rejected ?: throw AssertionError("expected a rejection, got $this")
        assertEquals(r.reason, stage, r.stage)
        return r
    }

    private fun twoSaved(store: ScreenStore = InMemoryScreenStore(start, clock)): ScreenEditor {
        val editor = editor(store)
        editor.run(EditOp.SaveAs("Weekend")).ok()
        editor.run(EditOp.ReplaceContent(id("b"), tile("vehicle"))).ok()
        editor.run(EditOp.SaveAs("Work")).ok()
        return editor
    }

    // ------------------------------------------------------------------ rename

    @Test
    fun renamingASavedScreenKeepsItsLayoutAndGoesThroughTheRevisionCheck() {
        val editor = twoSaved()
        val layoutBefore = editor.live.layout
        val before = editor.live.revision
        val r = editor.run(EditOp.RenameScreen("weekend", "Trip")).ok()
        assertTrue(r.revision > before)
        assertEquals(listOf("Trip", "Work"), editor.namedScreens)
        assertEquals("the live layout is untouched", layoutBefore, editor.live.layout)
        editor.run(EditOp.SwitchTo("trip")).ok()
        assertEquals("the renamed screen still holds the layout saved as Weekend", start.layout, editor.live.layout)
        assertEquals("Trip", editor.live.activeScreen)

        editor.run(EditOp.RenameScreen("Trip", "Weekend"), base = before).rejected(Stage.REVISION)
        assertEquals(listOf("Trip", "Work"), editor.namedScreens)
    }

    @Test
    fun theActiveScreenFollowsItsNewNameAndACaseOnlyChangeIsAllowed() {
        val editor = twoSaved()
        assertEquals("Work", editor.live.activeScreen)
        editor.run(EditOp.RenameScreen("Work", "Office")).ok()
        assertEquals("Office", editor.live.activeScreen)
        assertEquals("Office", editor.saved.activeScreen)
        editor.run(EditOp.RenameScreen("office", "OFFICE")).ok()
        assertEquals(listOf("Weekend", "OFFICE"), editor.namedScreens)
    }

    @Test
    fun renamingToAnExistingNameIsRejectedWithAReasonAPersonCanActOn() {
        val store = InMemoryScreenStore(start, clock)
        val editor = twoSaved(store)
        val commits = store.commits
        val r = editor.run(EditOp.RenameScreen("Weekend", "work")).rejected(Stage.REQUEST)
        assertEquals("There's already a layout called work. Choose another name.", r.reason)
        assertEquals(commits, store.commits)
        assertEquals(listOf("Weekend", "Work"), editor.namedScreens)
    }

    @Test
    fun otherRenameMistakesAreRejectedInWords() {
        val editor = twoSaved()
        assertEquals(
            "No layout called Nope.",
            editor.run(EditOp.RenameScreen("Nope", "X")).rejected(Stage.REQUEST).reason,
        )
        assertEquals(
            "Use a name of 1 to 32 characters.",
            editor.run(EditOp.RenameScreen("Weekend", "   ")).rejected(Stage.REQUEST).reason,
        )
        assertEquals(
            "Weekend already has that name.",
            editor.run(EditOp.RenameScreen("weekend", "Weekend")).rejected(Stage.REQUEST).reason,
        )
    }

    // ------------------------------------------------------------------ delete

    @Test
    fun deletingIsConsequentialAndNeedsConfirmation() {
        val editor = twoSaved()
        val request = EditRequest("d", EditSource.VOICE, editor.live.revision, EditOp.DeleteScreen("Weekend"))
        assertTrue("callers can see it needs a confirmation before they submit", request.consequential)
        assertFalse(EditRequest("x", EditSource.VOICE, 1, EditOp.RenameScreen("a", "b")).consequential)
        assertFalse(EditRequest("y", EditSource.VOICE, 1, EditOp.Undo).consequential)

        val refused = editor.submit(request).rejected(Stage.REQUEST)
        assertEquals("Deleting Weekend can't be undone. Confirm to delete it.", refused.reason)
        assertEquals(listOf("Weekend", "Work"), editor.namedScreens)

        // The same request id was rejected, so a confirmed retry under a new id goes through.
        editor.run(EditOp.DeleteScreen("weekend"), confirmed = true).ok()
        assertEquals(listOf("Work"), editor.namedScreens)
    }

    @Test
    fun deletingTheActiveScreenLeavesTheLiveLayoutUnassociated() {
        val editor = twoSaved()
        val layout = editor.live.layout
        assertEquals("Work", editor.live.activeScreen)
        editor.run(EditOp.DeleteScreen("Work"), confirmed = true).ok()
        assertEquals("the live layout stays exactly as it was", layout, editor.live.layout)
        assertNull("but is no longer a saved name", editor.live.activeScreen)
        assertNull(editor.saved.activeScreen)
        assertEquals(listOf("Weekend"), editor.namedScreens)
        // It can be saved again under any name, including the one just deleted.
        editor.run(EditOp.SaveAs("Work")).ok()
        assertEquals("Work", editor.live.activeScreen)
    }

    @Test
    fun deletingAnotherScreenKeepsTheActiveName() {
        val editor = twoSaved()
        editor.run(EditOp.DeleteScreen("Weekend"), confirmed = true).ok()
        assertEquals("Work", editor.live.activeScreen)
    }

    @Test
    fun deletingAnUnknownScreenIsRejectedBeforeAskingForConfirmation() {
        val editor = twoSaved()
        val r = editor.run(EditOp.DeleteScreen("Nope"), confirmed = true).rejected(Stage.REQUEST)
        assertEquals("No layout called Nope.", r.reason)
    }

    @Test
    fun undoStepsBackThroughLayoutEditsNotThroughADeletedName() {
        val editor = twoSaved()
        val atWork = editor.live.layout
        editor.run(EditOp.ReplaceContent(id("a"), tile("vehicle"))).ok()
        editor.run(EditOp.DeleteScreen("Work"), confirmed = true).ok()
        assertEquals(listOf("Weekend"), editor.namedScreens)

        // Undo reverses the last layout edit (the replaced pane), it does not bring the name back, and the restored
        // revision must not point at a screen that no longer exists.
        editor.run(EditOp.Undo).ok()
        assertEquals(atWork, editor.live.layout)
        assertNull(editor.live.activeScreen)
        assertEquals(listOf("Weekend"), editor.namedScreens)
    }

    // ------------------------------------------------------------------ the pipeline's other stages

    @Test
    fun theSamePipelineAppliesDrivingIdempotencyAndUnsavedChanges() {
        val editor = twoSaved()
        drive = DriveState.MOVING
        editor.run(EditOp.RenameScreen("Weekend", "Trip")).rejected(Stage.DRIVING)
        editor.run(EditOp.DeleteScreen("Weekend"), confirmed = true).rejected(Stage.DRIVING)
        drive = DriveState.PARKED_VERIFIED

        // Unsaved changes are neither saved by a rename nor lost by it; they follow the name.
        editor.run(EditOp.ReplaceContent(id("a"), tile("vehicle")), temporary = true).ok()
        assertTrue(editor.hasUnsavedChanges)
        val savedLayout = editor.saved.layout
        val liveLayout = editor.live.layout
        val first = editor.run(EditOp.RenameScreen("Work", "Office"), requestId = "once").ok()
        assertTrue(first.temporary)
        assertTrue(editor.hasUnsavedChanges)
        assertEquals(liveLayout, editor.live.layout)
        assertEquals(savedLayout, editor.saved.layout)
        assertEquals("Office", editor.live.activeScreen)
        assertEquals("Office", editor.saved.activeScreen)

        // Idempotent: the same id answers with the recorded result and executes nothing.
        assertEquals(
            first,
            editor.submit(EditRequest("once", EditSource.TOUCH, 0, EditOp.RenameScreen("Work", "Office")))
        )
        assertEquals(listOf("Weekend", "Office"), editor.namedScreens)
    }

    // ------------------------------------------------------------------ storage

    @Test
    fun theFileStoreKeepsRenamesAndDeletesAcrossARestartAndAReplayedRequestDoesNotRunAgain() {
        val dir = folder.root.toPath().resolve("screens")
        val first = twoSaved(FileScreenStore.open(dir, clock) { start })
        first.run(EditOp.RenameScreen("Weekend", "Trip"), requestId = "rename").ok()
        first.run(EditOp.DeleteScreen("Work"), confirmed = true, requestId = "delete").ok()

        val reopened = editor(FileScreenStore.open(dir, clock) { start })
        assertEquals(listOf("Trip"), reopened.namedScreens)
        assertNull(reopened.live.activeScreen)
        val replay = reopened.submit(
            EditRequest("delete", EditSource.TOUCH, reopened.live.revision, EditOp.DeleteScreen("Work"), false, true),
        )
        assertTrue("a committed request is remembered after a restart: $replay", replay is EditResult.Committed)
        assertEquals(listOf("Trip"), reopened.namedScreens)
    }
}
