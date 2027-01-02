// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.render

import androidx.compose.runtime.BroadcastFrameClock
import dev.quantumbagel.autobahn.core.arrange.ArrangeRoom
import dev.quantumbagel.autobahn.core.arrange.Arranger
import dev.quantumbagel.autobahn.core.arrange.Outcome
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.geometry.RectDp
import dev.quantumbagel.autobahn.core.screen.AppSet
import dev.quantumbagel.autobahn.core.screen.Axis
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.Pane
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import dev.quantumbagel.autobahn.core.screen.SetShelf
import dev.quantumbagel.autobahn.core.screen.Side
import dev.quantumbagel.autobahn.core.screen.allSets
import dev.quantumbagel.autobahn.core.screen.leaves
import dev.quantumbagel.autobahn.theme.labelLines
import kotlin.math.abs
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A line under a finger, on a stepped clock: it follows, it can be caught and turned round, and it never jumps. */
@OptIn(ExperimentalCoroutinesApi::class)
class DeskTest {
    private val music = PaneId("music")
    private val maps = PaneId("maps")
    private val rules = Arranger(ArrangeRoom(RectDp(112.0, 0.0, 1051.0, 480.0), Side.START, listOf(376.0, 521.0, 667.0), 376.0, 4))
    private val start = rules.standing(
        LayoutNode.Split(Axis.ROW, listOf(LayoutNode.Leaf(music, 376.0), LayoutNode.Leaf(maps, 667.0))), maps,
    )

    @Test
    fun undoNeverDisplacesMediaOrNavigation() {
        for (rail in listOf(RectDp(0.0, 0.0, 112.0, 480.0), RectDp(936.0, 0.0, 112.0, 800.0), RectDp(0.0, 708.0, 360.0, 72.0))) {
            val side = rail.height > rail.width
            val places = edgePlaces(rail, side)
            val undo = undoBounds(places, side)
            assertTrue(places.values.all { it.bottom <= undo.y + 0.01 || it.y >= undo.bottom - 0.01 ||
                    it.right <= undo.x + 0.01 || it.x >= undo.right - 0.01 })
        }
        assertTrue("the clock always opens notifications", !EdgeState(message = "chat").pulls(EdgePlace.NOW))
    }

    @Test
    fun theEmptyPlaceIsWhereTheNextAppReallyGoes() {
        val one = rules.standing(LayoutNode.Leaf(maps), maps)
        assertEquals(rules.places(rules.seat(one, music).next)[music], rules.placeForSecond(one))
        assertEquals("there is a second one already", null, rules.placeForSecond(start))
        val narrow = Arranger(ArrangeRoom(RectDp(0.0, 0.0, 200.0, 200.0), Side.BOTTOM, listOf(100.0), 100.0, 1))
        assertEquals("no room", null, narrow.placeForSecond(narrow.standing(LayoutNode.Leaf(maps), maps)))
    }

    @Test
    fun perpendicularDividersFollowBothEndsDuringADrag() {
        val rules = Arranger(this.rules.room.copy(area = RectDp(112.0, 0.0, 1051.0, 800.0)))
        for (axis in Axis.entries) {
            val desk = Desk()
            val row = axis == Axis.ROW
            fun pair(a: PaneId, b: PaneId) = LayoutNode.Split(if (row) Axis.COLUMN else Axis.ROW, listOf(LayoutNode.Leaf(a), LayoutNode.Leaf(b)))
            val four = rules.standing(LayoutNode.Split(axis, listOf(pair(music, PaneId("mail")), pair(maps, PaneId("notes")))))
            desk.settle(rules.places(four), animate = false)
            val lines = rules.lines(four)
            val main = lines.single { it.axis == axis }
            desk.grab(rules, four, main)
            for (by in listOf(-120.0, 90.0)) {
                desk.drag(by)
                for (line in lines - main) {
                    val pane = desk.pose(line.before.single())!!
                    val gap = desk.gapOf(line)!!
                    if (row) {
                        assertEquals(pane.x, gap.x, 0.001)
                        assertEquals(pane.right, gap.right, 0.001)
                        assertEquals(pane.bottom, gap.y, 0.001)
                    } else {
                        assertEquals(pane.y, gap.y, 0.001)
                        assertEquals(pane.bottom, gap.bottom, 0.001)
                        assertEquals(pane.right, gap.x, 0.001)
                    }
                }
            }
        }
    }

    @Test
    fun aLineIsThrownCaughtAndTurnedRoundWithoutAJump() = runTest {
        val clock = BroadcastFrameClock()
        val desk = Desk()
        backgroundScope.launch(clock) { desk.glides.run() }
        var time = 0L
        var last = 0.0
        fun edge() = desk.pose(music)!!.right
        fun frames(count: Int, most: Double = 60.0) = repeat(count) {
            runCurrent()
            time += 16_000_000
            clock.sendFrame(time)
            runCurrent()
            assertTrue("a jump of ${abs(edge() - last)} dp", abs(edge() - last) <= most)
            assertEquals("the gap stays the gap", 8.0, desk.pose(maps)!!.x - edge(), 0.001)
            last = edge()
        }
        desk.settle(rules.places(start), animate = false)
        last = edge()
        val line = rules.lines(start).single()

        desk.grab(rules, start, line)
        for (by in listOf(20.0, 55.0, 90.0)) {
            desk.drag(by)
            assertEquals("it is under the finger", 112 + 376 + by, edge(), 0.001)
        }
        last = edge()
        val thrown = desk.release(900.0)!!
        val first = desk.pending!!
        assertTrue("thrown on", thrown.at > 500.0)
        frames(4)
        val caught = edge()
        assertTrue("on its way", caught > last - 60 && !desk.still)

        desk.grab(rules, start, line)
        assertTrue("a late window capture cannot commit the first release", !desk.submit(first, 1L))
        assertEquals("it stops where it was caught", caught, edge(), 0.001)
        desk.drag(-40.0)
        assertEquals(caught - 40, edge(), 0.001)
        last = edge()
        val back = desk.release(-1500.0)!!
        assertEquals("turned round, to the narrow place and not out of sight", 376.0, back.at, 0.001)
        assertEquals(setOf(music, maps), back.next.tree.leaves().toSet())
        frames(60)
        desk.settle(rules.places(back.next), animate = true)
        desk.arrive(rules.places(back.next))
        frames(4)
        assertTrue(desk.still)
        assertEquals(112 + 376.0, edge(), 0.5)

        // Opening Apps interrupts a saved flick. The windows still have to reach the saved split.
        desk.grab(rules, start, line)
        desk.drag(120.0)
        last = edge()
        val next = desk.release(900.0)!!.next
        assertTrue(desk.submit(desk.pending!!, 1L))
        val places = rules.places(next)
        desk.settle(places, animate = true, committed = next.tree, revision = 2L)
        desk.arrive(places)
        frames(60)
        assertEquals(places.getValue(music).right, edge(), 0.001)
    }

    @Test
    fun releasingAnOldDividerCannotRemoveANewWindow() {
        val desk = Desk()
        desk.settle(rules.places(start), animate = false)
        val before = desk.dividerGeneration
        desk.grab(rules, start, rules.lines(start).single())
        desk.drag(120.0)
        val clock = PaneId("clock")
        val three = rules.evened(rules.standing(LayoutNode.Split(Axis.ROW, listOf(music, maps, clock).map { LayoutNode.Leaf(it) })))
        val places = rules.places(three)
        desk.settle(places, animate = false, committed = three.tree, revision = 2L)
        assertTrue("also cancel a down still below touch slop", desk.dividerGeneration != before)
        assertEquals(null, desk.release(0.0))
        assertEquals(places.getValue(clock), desk.pose(clock))
    }

    @Test
    fun aSecondReleaseCanUndoAResizeAlreadySentToTheEditor() {
        val line = rules.lines(start).single()
        for (arrived in listOf(true, false)) {
            val desk = Desk()
            desk.settle(rules.places(start), animate = false)
            desk.grab(rules, start, line)
            desk.drag(270.0)
            val wide = desk.release(0.0)!!.next
            val first = desk.pending!!
            assertTrue(desk.submit(first, 1L))
            val before = desk.dividerGeneration
            fun accepted() = desk.settle(rules.places(wide), animate = true, committed = wide.tree, revision = 2L)
            if (arrived) accepted()
            val seen = if (arrived) wide else start
            desk.grab(rules, seen, rules.lines(seen).single())
            desk.drag(-270.0)
            assertEquals(start.tree, desk.release(0.0)!!.next.tree)
            val back = desk.pending!!
            if (!arrived) {
                assertTrue("wait for the new revision", !desk.submit(back, 1L))
                accepted()
            }
            assertEquals("a caught line stays under the finger", before, desk.dividerGeneration)
            assertTrue("the original split is a real edit after the flick was saved", desk.submit(back, 2L))
            desk.settle(rules.places(start), animate = true, committed = start.tree, revision = 3L)
            assertTrue(desk.pending == null && desk.submitted == null)
        }
    }

    /** 120 Hz, with Android's animations at half their length: what composes on the way takes a frame as long as a third of the movement. */
    @Test
    fun aLateFrameHoldsAMovementUpAndAFlickGoesOnAtTheFingersSpeed() = runTest {
        val clock = BroadcastFrameClock()
        val glides = Glides().apply { scale = 0.5f }
        val glide = Glide(glides)
        backgroundScope.launch(clock) { glides.run() }
        var time = 0L
        fun frame(millis: Long = 8): Double {
            val was = glide.value
            runCurrent()
            time += millis * 1_000_000
            clock.sendFrame(time)
            runCurrent()
            return glide.value - was
        }
        glide.to(1000.0)
        repeat(60) { frame() }
        assertEquals(1000.0, glide.value, 0.001)

        glide.to(0.0)
        val first = frame()
        assertTrue("the first frame is one frame's worth, not $first", first in -60.0..-5.0)
        val late = frame(65)
        assertTrue("a jump of $late", late > -150)
        repeat(60) { frame() }
        assertEquals(0.0, glide.value, 0.001)

        // Let go at 3 dp a millisecond, 900 dp from where it goes.
        glide.to(900.0, speed = 3_000.0)
        val flicked = frame()
        assertTrue("24 dp a frame under the finger, then $flicked", flicked in 20.0..75.0)
        var most = 0.0
        repeat(60) { frame(); most = maxOf(most, glide.value) }
        assertTrue("never past it: $most", most <= 900.0 && glide.value == 900.0)
    }

    @Test
    fun pushedIntoTheEdgeTheWindowGoesAndACancelledPullChangesNothing() {
        val desk = Desk().apply { glides.scale = 0f }
        desk.settle(rules.places(start), animate = false)
        val line = rules.lines(start).single()
        desk.grab(rules, start, line)
        desk.drag(-120.0)
        assertTrue("it says that music would not go yet", desk.run!!.leaving().getValue(music) < 1f)
        desk.cancel()
        assertEquals(376.0, desk.run!!.at.value, 0.001)

        desk.grab(rules, start, line)
        desk.drag(-300.0)
        assertEquals(1f, desk.run!!.leaving().getValue(music))
        assertTrue("it leaves into the edge instead of being squeezed", desk.pose(music)!!.width >= 279.9)
        val gone = desk.release(0.0)!!
        assertEquals(listOf(maps), gone.next.tree.leaves())
        assertEquals("and the edge brings it back", listOf(music), gone.next.tucked.single().ids)
    }

    /** Three beside each other, and a hand on the first: the others make room as it goes along, and let go of or not, nothing ever jumps. */
    @Test
    fun aWindowInTheHandMovesTheOthersWithoutAJumpAlsoWhenItChangesItsMind() = runTest {
        val clock = BroadcastFrameClock()
        val desk = Desk()
        backgroundScope.launch(clock) { desk.glides.run() }
        val mail = PaneId("mail")
        val all = listOf(music, maps, mail)
        val three = rules.evened(rules.standing(LayoutNode.Split(Axis.ROW, all.map { LayoutNode.Leaf(it) })))
        desk.settle(rules.places(three), animate = false)
        var time = 0L
        var last = all.associateWith { desk.pose(it)!! }
        fun frames(count: Int) = repeat(count) {
            runCurrent()
            time += 16_000_000
            clock.sendFrame(time)
            runCurrent()
            val now = all.mapNotNull { id -> desk.pose(id)?.let { id to it } }.toMap()
            for ((id, r) in now) last[id]?.let { was -> assertTrue("$id jumped from $was to $r", abs(r.x - was.x) + abs(r.y - was.y) < 160) }
            last = now
        }
        val hand = Taken(desk.glides, music, three, rules, 1, 280.0, 240.0, byHand = true)
        assertEquals("taken up it is still in its place", null, hand.over(290.0, 240.0))
        val under = hand.over(1050.0, 440.0)!!
        assertEquals(Side.BOTTOM, (under.drop!!.outcome as Outcome.Beside).side)
        desk.show(rules.places(under.next))
        frames(5)
        // Into the edge instead, and out of it again before it is there.
        val away = hand.over(60.0, 240.0)!!
        assertEquals("the edge has it", null to listOf(music), away.drop to away.next.tucked.single().ids)
        val out = rules.places(three).getValue(music).let { it.copy(x = 112 - it.width - 8) }
        desk.show(rules.places(away.next), music to out)
        frames(4)
        desk.show(rules.places(three))
        frames(3)
        desk.show(rules.places(away.next), music to out)
        frames(3)
        // The document has put it away: it goes on from where it is until nobody sees it.
        desk.settle(rules.places(away.next), animate = true)
        assertTrue("still on its way", music in desk.leaving)
        frames(3)
        // Undo, at once.
        desk.settle(rules.places(three), animate = true)
        assertTrue(desk.leaving.isEmpty())
        frames(60)
        assertTrue(desk.still)
        for ((id, r) in rules.places(three)) assertTrue("$id", r.approximately(desk.pose(id)!!, 0.5))
    }

    /** "Music full screen", said to the assistant: the edge has to bring the other one back, as when a hand made it so. */
    @Test
    fun uprightTheAppsAreAGridFromTheTopThatIsScrolledAndBesideTheEdgeTheyStayARun() {
        val apps = (1..40).map { DeskApp(PaneContent.App("app.$it"), "Name $it") }
        fun phone(count: Int, font: Float = 1f) = AppRun(FarPlan(RectDp(0.0, 0.0, 411.0, 842.0), DockPosition.BOTTOM), apps.take(count), emptyList(), sets = false, HEAD_DP, font = font)
        val few = phone(6)
        assertEquals(listOf(4, 2), few.cells.groupBy { it.y }.values.map { it.size })
        assertEquals("nothing to scroll, and nowhere to go sideways", listOf(0.0, 0.0), listOf(few.cells.first().y, few.tall + few.end))
        val many = phone(40)
        assertTrue("no column is cut", many.cells.all { it.x + many.cellWidth <= many.view.width + 0.001 })
        assertEquals("the last row can be reached", many.cells.last().let { it.y + it.height }, many.tall + many.view.height, 0.001)
        assertEquals("large letters have room", 3, phone(40, font = 2f).cells.count { it.y == 0.0 })
        assertTrue(!AppRun(FarPlan(RectDp(112.0, 0.0, 1051.0, 480.0), DockPosition.START), apps, emptyList(), sets = false, HEAD_DP).grid)
    }

    /** A tablet in split screen, and an upright phone with the buttons at its side: little is left beside the sets until they are out of the way. */
    @Test
    fun besideTheSetsOfANarrowWindowTheAppsKeepTheirSizeAndNewSetItsPlace() {
        val apps = (1..40).map { DeskApp(PaneContent.App("app.$it"), "Name $it") }
        for (content in listOf(RectDp(112.0, 0.0, 528.0, 800.0), RectDp(112.0, 0.0, 299.0, 842.0), RectDp(112.0, 0.0, 688.0, 480.0))) for (font in listOf(1f, 1.4f)) {
            val plan = FarPlan(content, DockPosition.START)
            val run = AppRun(plan, apps, emptyList(), sets = true, HEAD_DP, font = font)
            assertTrue("$content at $font: ${run.cellWidth}", run.cellWidth >= 84)
            val tabs = RectDp(run.view.x, run.view.y - HEAD_DP, 2 * run.tab, HEAD_DP)
            val fresh = newSetAt(plan, run).let { it.copy(x = it.right - AppRun.NEW_SET, width = AppRun.NEW_SET) }
            assertTrue("$content at $font: $tabs and $fresh", tabs.right <= fresh.x || fresh.bottom <= tabs.y)
        }
    }

    /** What a cell has around the icon and the name: 6 dp twice and the mark of an open app. A line of a name is 1.2 times its letters. */
    @Test
    fun iconsGrowWithTheLettersAndLeaveWholeNamesTheirRoomOnEveryDisplay() {
        val apps = (1..40).map { DeskApp(PaneContent.App("app.$it"), "Long name $it") }
        val wide = listOf(RectDp(112.0, 0.0, 1051.0, 480.0), RectDp(112.0, 0.0, 688.0, 480.0), RectDp(112.0, 0.0, 802.0, 411.0), RectDp(112.0, 0.0, 1168.0, 800.0))
        val plans = wide.map { FarPlan(it, DockPosition.START) } + listOf(RectDp(0.0, 0.0, 411.0, 842.0), RectDp(0.0, 0.0, 360.0, 568.0)).map { FarPlan(it, DockPosition.BOTTOM) }
        for (plan in plans) for (sets in listOf(false, true)) {
            fun run(font: Float) = AppRun(plan, apps, emptyList(), sets, HEAD_DP, font = font)
            val usual = run(1f)
            for (font in listOf(1f, 1.15f, 1.3f, 1.5f, 2f)) {
                val run = run(font)
                val letters = if (run.cellWidth < 96) 14 else 16
                val name = letters * font * 1.2 * labelLines(font)
                val at = "${plan.content} at $font: ${run.icon} in ${run.cellWidth} x ${run.cells.first().height}"
                assertTrue(at, run.cells.all { it.height >= run.icon + name + 17 } && run.icon <= run.cellWidth - 8)
                assertTrue(at, run.icon >= usual.icon && (font == 1f || run.icon > usual.icon))
            }
        }
    }

    /** With the edge at the right the run goes on where the sets stand. */
    @Test
    fun aFingerOnASetNeverTakesAnAppThatGoesOnBehindIt() {
        val plan = FarPlan(RectDp(0.0, 0.0, 1051.0, 480.0), DockPosition.END)
        val apps = (1..40).map { DeskApp(PaneContent.App("app.$it"), "Name $it") }
        val run = AppRun(plan, apps, emptyList(), sets = true, HEAD_DP)
        val glides = Glides().apply { scale = 0f }
        val strip = Strip(glides).apply {
            follow(listOf(1), 1, animate = false)
            zoom.set(1.0)
        }
        val edits = mutableListOf<String>()
        val edge = RectDp(1051.0, 0.0, 112.0, 480.0)
        val places = edgePlaces(edge, vertical = true)
        val hands = Hands(
            strip, plan, run, edge, apps to 1, { _, _ -> }, { key, at -> edits += "move $key to $at" },
            { _, _, _, _ -> null }, {}, { _, _ -> }, { null }, { _, _, _ -> }, { false }, places, emptyMap(), glides, {},
            remove = { edits += "remove $it" }, undo = true,
        )
        for (at in listOf(0.0, run.sets / 2)) {
            strip.run.set(at)
            val spot = strip.spot(1, plan)
            val (x, y) = spot.x + 20 to run.view.y + 20
            assertEquals("the set is there", 1, hands.setAt(x, y))
            assertEquals("and no app over it", null, hands.appAt(x, y))
            assertTrue("beside it there is one", hands.appAt(run.view.x + 20, y) != null)
        }

        // Crossing the next set en route to Apps must never save a second edit, even on cancellation.
        strip.run.set(0.0)
        strip.follow(listOf(1, 2), 1, false)
        val undo = undoBounds(places, vertical = true)
        val x = undo.x + undo.width / 2
        val y = undo.y + undo.height / 2
        assertEquals("a preview lies under the floating button", 2, hands.setAt(x, y))
        assertTrue("it can't start a drag there", hands.onUndo(x, y))
        for (cancelled in listOf(true, false)) {
            val lifted = Lifted(glides, 1, strip.order)
            strip.lifted = lifted
            carrySet(hands, lifted, plan.pitch, 0.0, 900.0, 240.0)
            assertEquals(listOf(2, 1), strip.order)
            carrySet(hands, lifted, plan.pitch, 700.0, 200.0, 240.0)
            assertTrue(lifted.removing)
            assertTrue(edits.isEmpty())
            dropSet(hands, lifted, 200.0, cancelled)
            assertEquals(listOf(1, 2), strip.order)
        }
        assertEquals(listOf("remove 1"), edits)
        strip.follow(listOf(2), 2, animate = true)
        assertEquals("no fading copy at the old position", listOf(2), strip.keys)

        val player = places.getValue(EdgePlace.PLAY)
        fun pull() = hands.pullAt(player.x + player.width / 2, player.y + player.height / 2)
        assertEquals("the set picker handles the swipe", null, pull())
        strip.empty(true, animate = false)
        assertEquals("the empty dashboard still has its media drawer", EdgePlace.PLAY, pull())
    }

    @Test
    fun droppingAfterTheLastSetStartsAnotherOneOnEveryEdge() {
        for (dock in DockPosition.entries) {
            val plan = FarPlan(RectDp(0.0, 0.0, 1051.0, 480.0), dock)
            val glides = Glides().apply { scale = 0f }
            val strip = Strip(glides).apply { follow(listOf(1), 1, false); zoom.set(1.0) }
            val hand = Carry(glides, PaneContent.App("com.example.music"), music, rules, mapOf(1 to start), 500.0, 100.0, false)
            val empty = plan.at(50.0, plan.cross / 2, 0.0, 0.0)
            hand.move(empty.x, empty.y)
            assertEquals(dock.name, Aim(null), hand.over(strip, plan, emptyList()))
            hand.move(500.0, 30.0)
            assertEquals("no drop in the app list", null, hand.over(strip, plan, emptyList()))
            strip.follow(listOf(1, 2, 3), 1, false)
            val middle = plan.at(50.0, plan.pitch, 0.0, 0.0)
            hand.move(middle.x, middle.y)
            val gap = hand.over(strip, plan, emptyList())!!
            assertEquals("the gap creates a set instead of editing a neighbour", null, gap.set)
            assertEquals("insert before the second set", 2, gap.before)
            strip.roll.set(strip.most(plan, carrying = true))
            assertEquals("the same point after scrolling", 3, hand.over(strip, plan, emptyList())?.before)
            val last = plan.at(50.0, plan.cross - 30, 0.0, 0.0)
            hand.move(last.x, last.y)
            assertEquals("scroll past a full strip", Aim(null), hand.over(strip, plan, emptyList()))
        }
    }

    @Test
    fun aMemberOnlyLeavesItsSetOverTheAppsDropTarget() {
        val glides = Glides().apply { scale = 0f }
        val plan = FarPlan(rules.room.area, DockPosition.START, members = 2)
        val strip = Strip(glides).apply { follow(listOf(1), 1, false); afar(plan) }
        val run = AppRun(plan, emptyList(), emptyList(), sets = true, HEAD_DP)
        val hand = Carry(glides, PaneContent.App("com.example.music"), music, rules, mapOf(1 to start), 430.0, 100.0, false, from = 1)
        hand.move(45.0, 220.0)
        assertEquals("a miss on the rail cancels", null, hand.over(strip, plan, emptyList(), run.view))
        hand.move(run.view.x + 30, run.view.y - 15)
        assertEquals("the header isn't part of the target", null, hand.over(strip, plan, emptyList(), run.view))
        hand.move(run.view.x + 30, run.view.y + 30)
        assertTrue(hand.over(strip, plan, emptyList(), run.view)?.out == true)
    }

    @Test
    fun closingThePickerWhileCarryingAnAppKeepsTheSetUnderTheFinger() {
        val glides = Glides().apply { scale = 0f }
        val plan = FarPlan(rules.room.area, DockPosition.START)
        val strip = Strip(glides).apply { follow(listOf(1, 2), 2, false); afar(plan) }
        val app = PaneId("mail")
        val hand = Carry(glides, PaneContent.App("com.example.mail"), app, rules,
            mapOf(1 to start, 2 to rules.standing(LayoutNode.Leaf(maps))), 870.0, 210.0, false)
        hand.move(195.0, 115.0)
        hand.aim = hand.over(strip, plan, emptyList())
        assertEquals(1, hand.aim?.set)
        strip.near(placingIn = hand.aim?.set)
        assertEquals(Spot(plan.content.x, plan.content.y, 1.0), strip.spot(1, plan))
        hand.move(1110.0, 225.0)
        val full = hand.over(strip, plan, listOf(RectDp(1000.0, 180.0, 150.0, 100.0)))!!
        assertEquals("the hidden New set button and the old set can't take the drop", 1, full.set)
        assertTrue(full.next!!.tree.leaves().containsAll(listOf(maps, music, app)))
        assertEquals("the preview stays up at full size", true, strip.away)
        assertEquals("no visit before the drop", 2, strip.current)
        strip.follow(listOf(1, 2), 1, true)
        assertTrue(!strip.away)
    }

    @Test
    fun aJumpToLastSetShowsOnlyItsTwoEndsEvenWhenReversed() {
        val ids = listOf(1, 2, 3)
        val strip = Strip(Glides()).apply { follow(ids, 1, false) }
        val plan = FarPlan(rules.room.area, DockPosition.START)
        val first = strip.visit(3)!!
        assertEquals("the set in between mustn't flash over the outgoing one", 3, ids.map(strip::stand).distinct().size)
        assertEquals(1.0, strip.stand(3) - strip.stand(1), 0.001)
        strip.drag(strip.focus.value, -plan.far * 0.25, plan)
        strip.sweep()
        assertEquals(1, strip.drop(1.0, 0.0, plan))
        strip.back()
        assertTrue("the first capture finished too late", !strip.pending(first))
        assertEquals("the outgoing set stays under the finger", -0.25, strip.stand(1) - strip.focus.value, 0.001)
        val second = strip.visit(3)!!
        assertTrue(strip.pending(second) && !strip.pending(first))
        strip.back()
        assertTrue(!strip.pending(second))
        strip.follow(ids, 3, true)
        assertEquals("a late visit can't leave the desk between sets", 2.0, strip.focus.target, 0.001)
        repeat(60) { strip.focus.step(16_000_000, 1f) }
        strip.sweep()
        assertTrue(!strip.away)
        assertEquals(listOf(0.0, 1.0, 2.0), ids.map(strip::stand))
    }

    @Test
    fun startingASetFromTheGridDoesNotAlsoSlideItAlongTheStrip() {
        val strip = Strip(Glides()).apply { follow(listOf(1), 1, false); zoom.set(1.0) }
        assertTrue(strip.acceptsPickerInput)
        strip.near()
        assertTrue("the fading close targets are inactive from the first frame", strip.seen && !strip.acceptsPickerInput)
        strip.follow(listOf(1, 2), 2, true)
        assertEquals(1.0, strip.focus.value, 0.001)
        assertTrue(strip.zoom.moving && !strip.focus.moving)
        strip.zoom.set(0.0)
        strip.follow(listOf(1, 2, 3), 3, true, fromPull = true)
        assertTrue("the pull already moved the window", !strip.away)

        val plan = FarPlan(rules.room.area, DockPosition.START)
        strip.opening = Strip.Opening("mail", RectDp(910.0, 320.0, 56.0, 56.0))
        strip.zoom.set(0.45)
        strip.near()
        val halfway = strip.windowSpot("mail", plan.content, plan)
        strip.afar(plan)
        assertTrue("the opening can still be reversed", strip.acceptsPickerInput)
        assertEquals("reopening Apps doesn't teleport the window", halfway, strip.windowSpot("mail", plan.content, plan))
        strip.zoom.set(1.0)
        strip.sweep()
        assertEquals(strip.spot(3, plan), strip.windowSpot("mail", plan.content, plan))
    }

    @Test
    fun goingToAnOpenAppChoosesAnExistingSetWithoutAddingAWindow() {
        val plans = DeskPlans(LayoutSolver(), null)
        val player = Pane(music, PaneContent.App("com.example.music"))
        val a = AppSet(1, ScreenLayout.single(player))
        val b = AppSet(2, ScreenLayout.single(player))
        val doc = ScreenDocument(layout = ScreenLayout.single(Pane(maps, PaneContent.App("com.example.maps"))),
            sets = SetShelf(current = 3, others = listOf(a, b), previous = 2))
        assertEquals(2, plans.existingSet(doc, music))
        assertEquals(3, plans.existingSet(doc, maps))
        assertEquals(null, plans.existingSet(doc, PaneId("resting")))
    }

    @Test
    fun theAppsStayInSightUntilThereIsAWindow() {
        val strip = Strip(Desk().glides)
        strip.follow(listOf(1), 1, animate = false)
        strip.empty(true, animate = false)
        strip.near()
        assertTrue("there is nothing to go back to", strip.open && strip.seen)
        strip.empty(false, animate = true)
        assertTrue("the first window takes their place, and they don't move aside for it", !strip.open && strip.leaving)
    }

    @Test
    fun aWindowAskedForAloneLeavesTheOthersAtTheEdge() {
        val profile = DisplayProfiles.WIDE_CAR
        val panes = listOf(music, maps).map { Pane(it, PaneContent.App("com.example.${it.value}")) }
        val doc = ScreenDocument(revision = 1, layout = ScreenLayout(panes, wide = start.tree), fullscreen = music)
        val plans = DeskPlans(LayoutSolver(), null)
        val desk = plans.rules(doc, profile)
        val alone = DeskMemory().standing(1, plans.standing(doc, doc.allSets.single(), desk, profile)!!)
        assertEquals(listOf(music), alone.tree.leaves())
        val back = desk.rests(alone, desk.lines(alone).single()).map { it.next.tree.leaves().toSet() }
        assertTrue("$back", setOf(music, maps) in back)

        val mapper = RenderModelMapper(LayoutSolver())
        val last = mapper.build(doc.copy(fullscreen = maps), profile).pane(maps)!!
        val hidden = mapper.outOfSight(doc, profile, mapOf(maps to last)).single()
        assertEquals("a hidden app keeps the surface it just had", last.surface, hidden.surface)
        val replacement = doc.copy(layout = doc.layout.withContent(maps, PaneContent.App("com.example.mail")))
        val other = mapper.outOfSight(replacement, profile, mapOf(maps to last)).single()
        assertEquals("never reuse another app's surface", "com.example.mail", (other.kind as PaneKind.App).packageName)
    }
}
