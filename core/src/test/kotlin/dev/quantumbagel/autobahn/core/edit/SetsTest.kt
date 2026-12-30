// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.edit

import dev.quantumbagel.autobahn.core.FakeClock
import dev.quantumbagel.autobahn.core.app
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.leaf
import dev.quantumbagel.autobahn.core.row
import dev.quantumbagel.autobahn.core.rowDoc
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.allSets
import dev.quantumbagel.autobahn.core.screen.isBare
import dev.quantumbagel.autobahn.core.screen.lastSet
import dev.quantumbagel.autobahn.core.screen.leaves
import dev.quantumbagel.autobahn.core.screen.openPanes
import dev.quantumbagel.autobahn.core.screen.paneIdFor
import dev.quantumbagel.autobahn.core.store.FileScreenStore
import dev.quantumbagel.autobahn.core.tile.TestTiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** An evening with sets: made by opening apps, left and come back to, changed, closed, undone, and there after a restart. */
class SetsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val clock = FakeClock()
    private var n = 0
    private var profile = DisplayProfiles.WIDE_CAR
    private val maps = app("com.example.maps")
    private val music = app("com.example.music")
    private val mail = app("com.example.mail")
    private val notes = app("com.example.notes")

    private fun editor() = ScreenEditor(
        store = FileScreenStore.open(folder.root.toPath(), clock) { rowDoc(PaneContent.Empty) },
        registry = TestTiles.registry(), clock = clock, activeProfile = { profile },
        driving = DrivingCheck.UNRESTRICTED, capability = CapabilityCheck.ANY,
    )

    private fun ScreenEditor.run(op: EditOp) = submit(EditRequest("r${++n}", EditSource.TOUCH, live.revision, op)).also {
        assertTrue("$op: $it", it is EditResult.Committed)
    }

    private fun ScreenEditor.shown() = live.layout.panes.map { (it.content as? PaneContent.App)?.packageName?.substringAfterLast('.') }
    private fun ScreenEditor.open() = live.openPanes.map { (it.content as PaneContent.App).packageName.substringAfterLast('.') }.toSet()

    /** [beside] what is there, at the near side. */
    private fun ScreenEditor.add(content: PaneContent) {
        val id = live.paneIdFor(content)
        run(EditOp.Arrange(row(leaf(id.value, 376.0), live.layout.wide.withWeight(667.0)), mapOf(id to content), live.sets.ground))
    }

    @Test
    fun setsKeepThemselvesAndAnAppIsOneAppInAllOfThem() {
        val e = editor()
        assertTrue("nothing is open at first", e.live.layout.isBare)
        e.run(EditOp.NewSet(maps))
        e.add(music)
        val first = e.live.layout
        assertEquals("the empty set became the first one", 1, e.live.allSets.size)

        e.run(EditOp.NewSet(mail))
        e.add(music)
        assertEquals(listOf("music", "mail"), e.shown())
        assertEquals("music is the same window in both", first.panes.single { it.content == music }.id, e.live.paneIdFor(music))
        assertEquals(setOf("maps", "music", "mail"), e.open())

        // There and back again is no step for Undo.
        assertFalse((e.run(EditOp.VisitSet(e.live.lastSet!!.id)) as EditResult.Committed).step)
        assertEquals(first, e.live.layout)
        e.run(EditOp.VisitSet(e.live.lastSet!!.id))
        val expected = e.undone(1)!!
        val earlier = e.undone(2)!!
        assertTrue((e.run(EditOp.Undo) as EditResult.Committed).step)
        assertTrue("known before it was done", e.live.sameContentAs(expected) && e.undone(1)!!.sameContentAs(earlier))
        assertNull(e.undone(50))
        assertEquals("Undo took back the last change, not the visits", listOf("mail"), e.shown())
        e.add(music)

        // Instead of mail: that goes on out of sight, and is closed only when somebody closes it.
        val id = e.live.paneIdFor(notes)
        e.run(EditOp.Arrange(row(leaf(e.live.paneIdFor(music).value), leaf(id.value)), mapOf(id to notes)))
        assertEquals(listOf("mail"), e.live.sets.resting.map { (it.content as PaneContent.App).packageName.substringAfterLast('.') })
        assertTrue("mail" in e.open())

        e.run(EditOp.CloseApp(e.live.paneIdFor(music)))
        assertEquals("closed in every set", setOf("maps", "mail", "notes"), e.open())
        assertEquals(listOf("notes"), e.shown())
        e.run(EditOp.Undo)
        assertEquals("and back in every set", 2, e.live.allSets.count { set -> set.layout.panes.any { it.content == music } })

        val again = editor()
        assertEquals("all of it is there after a restart", e.live, again.live)
        assertEquals(first, again.live.lastSet!!.layout)
    }

    @Test
    fun closingWhatIsLeftEndsWithNothing() {
        val e = editor()
        for (app in listOf(maps, music, mail)) e.run(EditOp.NewSet(app))
        e.run(EditOp.MoveSet(e.live.sets.current, 0))
        assertEquals(listOf(mail, maps, music), e.live.allSets.map { it.layout.panes.single().content })
        // The set you are in goes with its only app, and you are where you were before.
        e.run(EditOp.CloseApp(e.live.paneIdFor(mail)))
        assertEquals(listOf("music"), e.shown())
        // Closing a set closes no app.
        e.run(EditOp.CloseSet(e.live.sets.current))
        assertEquals(listOf("maps"), e.shown())
        assertEquals(setOf("maps", "music"), e.open())
        e.run(EditOp.CloseApp(e.live.paneIdFor(maps)))
        assertTrue(e.live.layout.isBare)
        assertEquals("music still rests", setOf("music"), e.open())
    }

    @Test
    fun aSavedLayoutOpensAsASetAndNothingIsLost() {
        val e = editor()
        e.run(EditOp.NewSet(maps))
        e.add(music)
        e.run(EditOp.SaveAs("Every day"))
        e.run(EditOp.Arrange(leaf(e.live.paneIdFor(maps).value)))
        val changed = e.live.layout
        e.run(EditOp.SwitchTo("Every day"))
        assertEquals(setOf("maps", "music"), e.shown().toSet())
        assertEquals("Every day", e.live.activeScreen)
        assertEquals("what was changed is still the set before", changed, e.live.lastSet!!.layout)
        e.run(EditOp.VisitSet(e.live.lastSet!!.id))
        e.run(EditOp.SwitchTo("Every day"))
        assertEquals("opened again it is the same set", 2, e.live.allSets.size)
        assertEquals(e.live.layout.ids.toSet(), e.live.layout.portrait!!.leaves().toSet<PaneId>())
    }

    /** The assistant and automations say what to show, not where every window goes. An app stays one app for them too. */
    @Test
    fun whatIsAskedForByNameIsTheAppThatIsOpenAlready() {
        val e = editor()
        e.run(EditOp.NewSet(maps))
        e.add(music)
        val first = e.live.sets.current
        e.run(EditOp.NewSet(mail))

        e.run(EditOp.AddPane(notes))
        assertEquals("a new app takes nobody's id", setOf("maps", "music", "mail", "notes"), e.open())
        e.run(EditOp.AddPane(music))
        assertEquals("it is in another set, so that is where it goes", first, e.live.sets.current)
        assertEquals(setOf("maps", "music", "mail", "notes"), e.open())
        assertEquals(4, e.live.openPanes.size)

        e.run(EditOp.VisitSet(e.live.lastSet!!.id))
        e.run(EditOp.AddPane(music, beside = e.live.paneIdFor(mail)))
        assertEquals("beside something here, it comes here", setOf("mail", "notes", "music"), e.shown().toSet())
        assertEquals("and is the same app", 2, e.live.allSets.count { it.layout.panes.any { pane -> pane.id == e.live.paneIdFor(music) } })

        e.run(EditOp.CloseApp(e.live.paneIdFor(notes)))
        e.run(EditOp.ReplaceContent(e.live.paneIdFor(music), notes))
        assertEquals("replaced here, not in the other set", setOf("maps", "music", "mail", "notes"), e.open())
        assertEquals(setOf("mail", "notes"), e.shown().toSet())

        // Closed by the assistant it is closed in both sets, as with a finger.
        e.run(EditOp.AddPane(music, beside = e.live.paneIdFor(mail)))
        e.run(EditOp.ClosePane(e.live.paneIdFor(music)))
        assertEquals(setOf("maps", "mail", "notes"), e.open())
    }

    /** A foldable that is closed, or a window that got smaller: what is open is still there to go to, and to close. */
    @Test
    fun aSetThatHasNoRoomAnyMoreCanStillBeGoneToAndClosed() {
        val e = editor()
        e.run(EditOp.NewSet(maps))
        e.add(music)
        e.run(EditOp.NewSet(mail))
        profile = DisplayProfile("Small", 480, 300, 160)
        assertTrue(e.liveProblems(listOf(profile)).isEmpty())
        e.run(EditOp.VisitSet(e.live.lastSet!!.id))
        assertTrue("two windows are too many for it", e.liveProblems(listOf(profile)).isNotEmpty())
        e.run(EditOp.VisitSet(e.live.lastSet!!.id))
        e.run(EditOp.CloseApp(e.live.paneIdFor(mail)))
        assertEquals(setOf("maps", "music"), e.shown().toSet())
    }
}
