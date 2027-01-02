// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.edit

import dev.quantumbagel.autobahn.core.FakeClock
import dev.quantumbagel.autobahn.core.arrange.SetMemory
import dev.quantumbagel.autobahn.core.arrange.SetPlans
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.app
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.leaf
import dev.quantumbagel.autobahn.core.row
import dev.quantumbagel.autobahn.core.rowDoc
import dev.quantumbagel.autobahn.core.screen.Pane
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.ScreenCodec
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import dev.quantumbagel.autobahn.core.screen.ScreenLimits
import dev.quantumbagel.autobahn.core.screen.allSets
import dev.quantumbagel.autobahn.core.screen.isBare
import dev.quantumbagel.autobahn.core.screen.lastSet
import dev.quantumbagel.autobahn.core.screen.openPanes
import dev.quantumbagel.autobahn.core.screen.paneIdFor
import dev.quantumbagel.autobahn.core.screen.without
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
        capability = CapabilityCheck.ANY,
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

        // Dropping the final group into Apps keeps both apps open.
        e.run(EditOp.NewSet(maps))
        e.add(music)
        val both = e.live.allSets
        e.run(EditOp.CloseSet(e.live.sets.current))
        assertTrue(e.live.layout.isBare)
        assertEquals(setOf("music", "maps"), e.open())
        e.run(EditOp.Undo)
        assertEquals(both, e.live.allSets)
    }

    @Test
    fun anEmptyDashboardNeverBorrowsTheIdOfAnAppInOpen() {
        val e = editor()
        e.run(EditOp.NewSet(maps))
        e.add(music)
        val player = e.live.paneIdFor(music)
        e.run(EditOp.TakeOut(player, e.live.sets.current))
        e.run(EditOp.CloseApp(e.live.paneIdFor(maps)))
        assertTrue(e.live.layout.isBare)
        assertFalse(player in e.live.layout.ids)

        // RC3 could save the empty window with the same ID as the player.
        val old = e.live.copy(layout = ScreenLayout.single(Pane(player, PaneContent.Empty)))
        val plans = SetPlans(LayoutSolver(), null)
        assertEquals(EditOp.NewSet(music), plans.going(old, music, profile, SetMemory())?.op)
        val repaired = ScreenCodec.decode(ScreenCodec.encode(old)).valueOrNull()!!
        assertFalse(player in repaired.layout.ids)
        assertEquals(listOf(Pane(player, music)), repaired.sets.resting)

        val again = editor()
        again.run(plans.going(again.live, music, profile, SetMemory())!!.op)
        assertEquals(listOf(Pane(player, music)), again.live.layout.panes)
        assertTrue(again.live.sets.resting.isEmpty())
    }

    @Test
    fun removingASetNeverClosesAnotherAppToMakeSpaceInOpen() {
        val e = editor()
        repeat(ScreenLimits.MAX_RESTING) { index ->
            val content = app("com.example.resting$index")
            e.run(EditOp.NewSet(content))
            e.run(EditOp.TakeOut(e.live.paneIdFor(content), e.live.sets.current))
        }
        e.run(EditOp.NewSet(maps))
        e.add(music)
        val before = e.live
        val remove = EditOp.CloseSet(before.sets.current)
        val result = e.submit(EditRequest("full", EditSource.TOUCH, before.revision, remove))
        assertTrue(result is EditResult.Rejected && "Open" in result.reason)
        assertEquals(before, e.live)
        assertEquals(before, editor().live)

        // A swap at the limit makes room for the app that leaves in the very same edit.
        val first = before.sets.resting.first()
        e.run(EditOp.Arrange(row(leaf(first.id.value), leaf(before.paneIdFor(maps).value)), moved = first.id))
        assertEquals(before.sets.resting.drop(1) + before.layout.panes.first { it.content == music }, e.live.sets.resting)
        e.run(EditOp.Undo)

        before.sets.resting.take(2).forEach { e.run(EditOp.CloseApp(it.id)) }
        e.run(remove)
        assertTrue(e.live.layout.isBare)
        assertEquals(before.sets.resting.drop(2) + before.layout.panes, e.live.sets.resting)
    }

    @Test
    fun insertingBetweenSetsKeepsTheCurrentSetAndMovesTheAppInOneEdit() {
        val e = editor()
        e.run(EditOp.NewSet(maps))
        e.add(music)
        val source = e.live.sets.current
        e.run(EditOp.NewSet(mail))
        val before = e.live
        e.run(EditOp.NewSet(music, shown = false, from = source, before = before.sets.current))
        assertEquals(listOf(maps, music, mail), e.live.allSets.map { it.members.single().content })
        assertEquals(before.sets.current, e.live.sets.current)
        assertEquals(2, e.live.sets.at)
        assertEquals(before.sets.previous, e.live.sets.previous)
        assertEquals(e.live, editor().live)
        e.run(EditOp.Undo)
        assertTrue(before.sameContentAs(e.live))
        e.run(EditOp.NewSet(notes, before = before.sets.current))
        assertEquals(listOf(source, e.live.sets.current, before.sets.current), e.live.allSets.map { it.id })
        assertEquals(before.sets.current, e.live.lastSet?.id)
    }

    @Test
    fun closingTheLastWindowChoosesTheSameNeighbourAsClosingItsSet() {
        val e = editor()
        for (app in listOf(maps, music, mail, notes)) e.run(EditOp.NewSet(app))
        // The previous set has gone, so both ways out should take us to the adjacent set.
        e.run(EditOp.CloseSet(e.live.lastSet!!.id))
        e.run(EditOp.CloseSet(e.live.sets.current))
        val neighbour = e.shown()
        assertEquals(listOf("music"), neighbour)
        e.run(EditOp.Undo)
        e.run(EditOp.CloseApp(e.live.paneIdFor(notes)))
        assertEquals(neighbour, e.shown())
    }

    @Test
    fun aThirdLaunchLeavesBothWindowsInPlaceAndAFullSetStaysIntact() {
        val e = editor()
        val plans = SetPlans(LayoutSolver(), null)
        val memory = SetMemory()
        fun open(app: PaneContent) = e.run(plans.going(e.live, app, profile, memory)!!.op)
        open(maps)
        open(music)
        val pair = e.live.layout
        open(notes)
        assertTrue("no launch evicts another window", pair.ids.all { it in e.live.layout.ids })
        val id = e.live.paneIdFor(notes)
        e.run(EditOp.TakeOut(id, e.live.sets.current))
        assertEquals(pair, e.live.layout)
        assertEquals(listOf(notes), e.live.sets.resting.map { it.content })
        open(notes)
        open(mail)
        val full = e.live.layout
        assertEquals(profile.maxWindows, full.panes.size)
        open(app("com.example.player"))
        assertEquals(full, e.live.lastSet!!.layout)
        assertEquals(listOf("player"), e.shown())
        e.run(EditOp.Undo)
        assertEquals(full, e.live.layout)
    }

    @Test
    fun openingAnAppHereKeepsTheSplitAcrossSetChanges() {
        // This display fits all four windows.
        profile = DisplayProfile("Large tablet", 1920, 1200, 160)
        var e = editor()
        val plans = SetPlans(LayoutSolver(), null)
        val memory = SetMemory()
        fun open(app: PaneContent) = e.run(plans.going(e.live, app, profile, memory)!!.op)
        open(mail)
        assertEquals(listOf("mail"), e.shown())
        e.run(EditOp.NewSet(maps))
        e.add(music)
        val saved = e.live.allSets
        open(mail)
        assertEquals("stay here", saved.last().id, e.live.sets.current)
        assertEquals(2, e.live.allSets.count { set -> set.members.any { it.content == mail } })
        assertEquals(3, e.live.layout.ids.size)
        assertNull("a visible app needs no layout edit", plans.going(e.live, maps, profile, memory))
        val visitor = e.live.paneIdFor(mail)
        val split = e.live.layout
        e.run(EditOp.NewSet(notes))
        assertEquals("the new set opens alone", listOf("notes"), e.shown())
        assertEquals("a visit belongs to the set we left", split, e.live.lastSet!!.layout)
        e = editor()
        e.run(EditOp.VisitSet(saved.last().id))
        assertEquals(split, e.live.layout)
        e.run(EditOp.TakeOut(visitor, e.live.sets.current))
        assertEquals("the return split survived the set change", saved.last(), e.live.allSets.first { it.id == saved.last().id })
        e.run(EditOp.CloseSet(e.live.lastSet!!.id))
        open(mail)
        open(notes)
        assertEquals(setOf("maps", "music", "mail", "notes"), e.shown().toSet())
        e = editor()
        e.run(EditOp.TakeOut(e.live.paneIdFor(notes), e.live.sets.current))
        assertEquals(split, e.live.layout)
        e.run(EditOp.Arrange(e.live.layout.wide.without(visitor)!!))
        assertEquals("restore every weight and orientation", saved, e.live.allSets)
        open(mail)
        assertEquals("restore the local window first", saved.last().id, e.live.sets.current)
        assertEquals(split, e.live.layout)
        assertTrue(visitor in e.live.layout.ids)
    }

    @Test
    fun pushingAWindowAwayLeavesItsPlayerOpenAndTheOtherSetAlone() {
        var e = editor()
        e.run(EditOp.NewSet(maps))
        val id = e.live.paneIdFor(music)
        fun pull() = e.run(EditOp.Arrange(row(leaf(id.value), e.live.layout.wide), mapOf(id to music), e.live.sets.ground))
        fun away() = e.run(EditOp.Arrange(e.live.layout.wide.without(id)!!))

        pull()
        e.run(EditOp.Arrange(row(leaf(id.value, 376.0), leaf(e.live.paneIdFor(maps).value, 667.0))))
        e = editor()
        away()
        assertEquals(listOf("maps"), e.shown())
        assertTrue("no handle left behind", e.live.sets.tucked.isEmpty())
        assertEquals("the player is still open", listOf(music), e.live.sets.resting.map { it.content })
        e.run(EditOp.Undo)
        assertEquals(setOf("music", "maps"), e.shown().toSet())
        away()

        // Borrow the same player from another set, then put it away in the set it actually belongs to.
        e.run(EditOp.NewSet(music))
        e.add(mail)
        val other = e.live.layout
        e.run(EditOp.VisitSet(e.live.lastSet!!.id))
        pull()
        away()
        assertEquals(other, e.live.lastSet!!.layout)
        assertTrue(e.live.sets.tucked.isEmpty() && e.live.sets.resting.isEmpty())
        e.run(EditOp.VisitSet(e.live.lastSet!!.id))
        away()
        pull()
        away()
        assertEquals("no membership remains", listOf(mail), e.live.layout.panes.map { it.content })
        assertEquals(listOf(id), e.live.sets.resting.map { it.id })
    }

    @Test
    fun anEmptyDashboardAndExplicitFullScreenUseTheSameWindows() {
        val e = editor()
        val plans = SetPlans(LayoutSolver(), null)
        val memory = SetMemory()
        fun show(app: PaneContent) {
            e.run(plans.going(e.live, app, profile, memory)!!.op)
            assertTrue(app in e.live.layout.panes.map { it.content })
        }
        fun away(app: PaneContent) = e.run(EditOp.TakeOut(e.live.paneIdFor(app), e.live.sets.current))
        show(music)
        show(mail)
        away(mail)
        assertEquals(listOf("music"), e.shown())
        away(music)
        assertTrue(e.live.layout.isBare)
        assertEquals(setOf("mail", "music"), e.open())
        e.run(EditOp.NewSet(maps))
        e.add(notes)
        val before = e.live.allSets
        e.run(EditOp.Fullscreen(e.live.paneIdFor(maps)))
        val full = e.live
        val visitor = full.paneIdFor(mail)
        val partial = EditOp.Arrange(row(leaf(visitor.value), leaf(full.fullscreen!!.value)), moved = visitor)
        assertTrue(e.submit(EditRequest("partial", EditSource.TOUCH, full.revision, partial)) is EditResult.Rejected)
        assertEquals("placing beside a full-screen app mustn't lose its neighbours", full, e.live)
        show(mail)
        assertEquals(setOf("maps", "notes", "mail"), e.shown().toSet())
        e.run(EditOp.Undo)
        assertEquals(before, e.live.allSets)
        assertEquals(e.live.paneIdFor(maps), e.live.fullscreen)
        show(notes)
        assertNull("the requested app was behind Maps", e.live.fullscreen)
        assertEquals(before, e.live.allSets)
        e.run(EditOp.NewSet(music))
        assertEquals(before.single(), e.live.lastSet)
        assertEquals(listOf("music"), e.shown())
        show(notes)
        e.run(EditOp.VisitSet(before.single().id))
        assertEquals(setOf(music, notes), e.live.lastSet!!.members.map { it.content }.toSet())
        e.run(EditOp.VisitSet(e.live.lastSet!!.id))
        assertEquals(setOf("music", "notes"), e.shown().toSet())
        away(notes)
        assertEquals(listOf(music), e.live.layout.panes.map { it.content })
    }

    @Test
    fun movingOutOfASetAndPushingAwayBothRemoveMembership() {
        val e = editor()
        fun tuck(app: PaneContent) = e.live.paneIdFor(app).let { id -> e.run(EditOp.Arrange(e.live.layout.wide.without(id)!!)) }
        fun names(panes: List<Pane>) = panes.map { (it.content as PaneContent.App).packageName.substringAfterLast('.') }
        fun members(set: Int) = names(e.live.allSets.first { it.id == set }.members)
        fun resting() = names(e.live.sets.resting)
        e.run(EditOp.NewSet(maps))
        e.add(music)
        val first = e.live.sets.current
        val both = e.live.layout
        tuck(music)
        assertEquals(listOf("maps"), e.shown())
        assertEquals(listOf("maps"), members(first))
        assertEquals(listOf("music"), resting())
        assertEquals(both, e.live.sets.splits.single().layout)

        e.run(EditOp.NewSet(mail))
        e.add(notes)
        val second = e.live.sets.current
        assertEquals(listOf("music"), resting())
        val again = editor()
        assertEquals(e.live, again.live)
        e.run(EditOp.VisitSet(first))
        assertEquals("remembered with its set", both, e.live.sets.splits.single { it.id == first }.layout)
        e.run(SetPlans(LayoutSolver(), null).going(e.live, music, profile, SetMemory())!!.op)
        assertEquals(both.wide, e.live.layout.wide)
        assertEquals(emptyList<Any>(), e.live.sets.tucked)

        // Out of a set that isn't on screen, and back.
        val before = e.live
        e.run(EditOp.TakeOut(e.live.paneIdFor(notes), second))
        assertEquals(listOf("mail"), members(second))
        assertEquals(listOf("notes"), resting())
        assertEquals("the set on screen is as it was", before.layout, e.live.layout)
        e.run(EditOp.RestoreRevision(before.revision))
        assertTrue(e.live.sameContentAs(before))
        // Neither closing nor removing the last member silently brings an earlier window back.
        tuck(maps)
        e.run(EditOp.TakeOut(e.live.paneIdFor(music), first))
        assertEquals(listOf(second), e.live.allSets.map { it.id })
        assertEquals(listOf("maps", "music"), resting())
        e.run(EditOp.Undo)
        e.run(EditOp.CloseApp(e.live.paneIdFor(music)))
        assertEquals(listOf(second), e.live.allSets.map { it.id })
        assertEquals(listOf("maps"), resting())

        // From one set into another it moves, in one step.
        e.run(EditOp.NewSet(maps))
        val third = e.live.sets.current
        val id = e.live.paneIdFor(notes)
        e.run(EditOp.Arrange(row(leaf(id.value), e.live.layout.wide), moved = id, from = second))
        assertEquals(listOf("notes", "maps") to listOf("mail"), members(third) to members(second))
        e.run(EditOp.Undo)
        assertEquals(listOf("maps") to setOf("mail", "notes"), members(third) to members(second).toSet())

        // Expanding the destination during a drag shows it and moves the window in the same edit.
        val destination = e.live.layout.wide
        e.run(EditOp.VisitSet(second))
        val beforeDrop = e.live
        e.run(EditOp.Arrange(row(leaf(id.value), destination), set = third, moved = id, from = second, visit = true))
        assertEquals(third, e.live.sets.current)
        assertEquals(listOf("notes", "maps") to listOf("mail"), e.shown() to members(second))
        assertTrue(e.live.sameContentAs(editor().live))
        e.run(EditOp.Undo)
        assertTrue(beforeDrop.sameContentAs(e.live))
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
        assertTrue("open it here too", first != e.live.sets.current && "music" in e.shown())
        assertEquals(setOf("maps", "music", "mail", "notes"), e.open())
        assertEquals(4, e.live.openPanes.size)

        e.run(EditOp.TakeOut(e.live.paneIdFor(music), e.live.sets.current))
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
