// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.render

import androidx.compose.runtime.MonotonicFrameClock
import dev.quantumbagel.autobahn.core.compat.CompatProfiles
import dev.quantumbagel.autobahn.core.edit.DividerSpans
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.geometry.DividerRef
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.geometry.RectDp
import dev.quantumbagel.autobahn.core.screen.DefaultScreens
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.Side
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import dev.quantumbagel.autobahn.panes.AppPaneRender
import dev.quantumbagel.autobahn.panes.AppPaneShow
import dev.quantumbagel.autobahn.theme.ThemeResolver
import dev.quantumbagel.autobahn.windows.pane.AppLeftReason
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** How windows are drawn on the way to a new place, and what stays running while it cannot be seen. */
class WindowMotionTest {
    private val p1 = PaneId("p1")
    private val p2 = PaneId("p2")
    private val p3 = PaneId("p3")
    private val compat = CompatProfiles.builtIn()
    private val solver = LayoutSolver(compat)
    private val mapper = RenderModelMapper(solver)
    private val wide = DisplayProfiles.WIDE_CAR
    private val tiles = DefaultScreens.builtIn()

    private fun app(name: String) = PaneContent.App("test.$name", HostingMode.EMBEDDED, name)

    /** One tile and two apps. */
    private val doc = tiles.copy(layout = tiles.layout.withContent(p1, app("one")).withContent(p2, app("two")))

    private fun scene(doc: ScreenDocument, profile: DisplayProfile = wide, front: PaneId? = null): WindowScene {
        val base = mapper.build(doc, profile)
        val content = front?.let { doc.layout.content(it) as PaneContent.App }
        val model = if (content == null) base else mapper.switchTo(base, front, content.packageName, immersive = false)
        return model.scene(front)
    }

    private fun ScreenDocument.dropped(drop: Drop, pane: PaneId, profile: DisplayProfile = wide) = after(drop, pane, profile) { true }
    private fun ScreenDocument.minimized(pane: PaneId?) = copy(layout = layout.copy(minimized = pane))
    private fun WindowScene.bounds(pane: PaneId) = panes.single { it.id == pane }.bounds

    // ---------------------------------------------------------------- what moves, and from where to where

    @Test
    fun swappedAndDockedWindowsLeaveFromWhereTheyWere() {
        for (profile in DisplayProfiles.ALL) {
            val before = scene(doc, profile)
            for (drop in listOf(Drop.Swap(p1), Drop.Dock(if (profile.isPortrait) Side.TOP else Side.START))) {
                val after = scene(doc.dropped(drop, p3, profile), profile)
                val motion = travel(before, after)!!
                assertEquals(REFLOW_MILLIS, motion.millis)
                assertNull(motion.front)
                assertTrue(motion.held.isEmpty())
                for (pane in after.panes) {
                    val moved = !before.bounds(pane.id).approximately(pane.bounds, 0.5)
                    assertEquals("${profile.name} $drop ${pane.id}", moved, motion.moves(pane.id))
                    // Nothing has run: the first frame shows the old arrangement.
                    if (moved) assertEquals(Pose(before.bounds(pane.id)), motion.pose(pane.id))
                }
                assertTrue(motion.moves(p3))
            }
        }
    }

    @Test
    fun aWindowGrowsToFullScreenOverTheOthersAndBackWithoutThemMoving() {
        val dashboard = scene(doc)
        for ((full, name) in listOf(
            scene(doc.copy(fullscreen = p1)) to "full screen", scene(doc, front = p1) to "switched to",
        )) {
            assertEquals(name, p1, full.full)
            val grows = travel(dashboard, full)!!
            assertEquals(EXPAND_MILLIS, grows.millis)
            assertEquals(p1, grows.front)
            assertEquals(Pose(dashboard.bounds(p1)), grows.pose(p1))
            assertEquals("the others are still there under it", listOf(p2, p3), grows.held.map { it.id })
            for (other in grows.held) assertEquals(Pose(other.bounds), grows.pose(other.id))

            val back = travel(full, dashboard)!!
            assertEquals(SHRINK_MILLIS, back.millis)
            assertEquals(p1, back.front)
            assertEquals(Pose(full.bounds(p1)), back.pose(p1))
            assertTrue(back.held.isEmpty())
            assertFalse("already in place", back.moves(p2) || back.moves(p3))
        }
    }

    @Test
    fun aRestoredWindowComesUpInItsPlaceWhileTheOthersMakeRoom() {
        val without = scene(doc.minimized(p2))
        val with = scene(doc)
        val motion = travel(without, with)!!
        val start = motion.pose(p2)!!
        assertEquals(0f, start.alpha)
        val cell = with.bounds(p2)
        assertTrue(start.rect.x > cell.x && start.rect.right < cell.right && start.rect.y > cell.y && start.rect.bottom < cell.bottom)
        assertEquals(Pose(without.bounds(p3)), motion.pose(p3))

        val away = travel(with, without)!!
        assertFalse("nothing of a minimized window is drawn again", away.moves(p2))
        assertTrue(away.moves(p3) && away.held.isEmpty())
    }

    @Test
    fun aPoseIsBetweenItsEndsAndExactAtBoth() {
        val a = Pose(RectDp(0.0, 0.0, 100.0, 50.0), 0f)
        val b = Pose(RectDp(200.0, 10.0, 300.0, 250.0))
        assertEquals(a, between(a, b, 0f))
        assertEquals(b, between(a, b, 1f))
        assertEquals(Pose(RectDp(100.0, 5.0, 200.0, 150.0), 0.5f), between(a, b, 0.5f))
    }

    @Test
    fun onlyTheSameWindowsInOtherPlacesMove() {
        val before = scene(doc)
        val swapped = doc.dropped(Drop.Swap(p1), p3)
        assertNotNull(travel(before, scene(swapped)))
        fun still(why: String, after: WindowScene, from: WindowScene = before) = assertNull(why, travel(from, after))
        still("nothing changed", scene(doc.copy(revision = 9)))
        still("other content", scene(swapped.copy(layout = swapped.layout.withContent(p2, PaneContent.Empty))))
        still("another display", scene(swapped, DisplayProfiles.COMPACT))
        still("the rail moved", scene(swapped.copy(rail = swapped.rail.copy(autoDock = false, dock = DockPosition.END))))
        still("one full screen window for another", scene(doc.copy(fullscreen = p2)), scene(doc.copy(fullscreen = p1)))
        still("minimized from full screen", scene(doc.minimized(p1)), scene(doc.copy(fullscreen = p1)))
    }

    // ---------------------------------------------------------------- another layout

    /** A saved layout has ids of its own: here the two apps change ids and places, and the tile is another one. */
    private fun weekend(first: PaneContent = app("two"), last: PaneContent = app("one")) = doc.copy(
        activeScreen = "Weekend",
        layout = doc.layout.withContent(p1, first).withContent(p2, PaneContent.Tile("weather", emptyMap())).withContent(p3, last),
    )

    @Test
    fun switchingLayoutsMovesTheWindowsBothHaveWhateverTheirIdsAre() {
        for (profile in DisplayProfiles.ALL) {
            val before = scene(doc, profile)
            val after = scene(weekend(), profile)
            val motion = travel(before, after)!!
            assertEquals(REFLOW_MILLIS, motion.millis)
            assertEquals("two was p2 and is p1", Pose(before.bounds(p2)), motion.pose(p1))
            assertEquals("one was p1 and is p3", Pose(before.bounds(p1)), motion.pose(p3))
            val new = motion.pose(p2)!!
            assertEquals("what was not there comes up in its own place", 0f, new.alpha)
            val cell = after.bounds(p2)
            assertTrue(new.rect.x >= cell.x && new.rect.right <= cell.right && new.rect.y >= cell.y && new.rect.bottom <= cell.bottom)
            assertTrue("nothing of the old layout is drawn again", motion.held.isEmpty())
        }
    }

    @Test
    fun ofTwoAlikeTheOneWithTheSameSettingsIsTheSameWindow() {
        val plain = PaneContent.Tile("clock", emptyMap())
        val seconds = PaneContent.Tile("clock", mapOf("seconds" to "true"))
        val before = doc.copy(layout = doc.layout.withContent(p1, plain).withContent(p3, seconds))
        val after = weekend(first = seconds, last = plain)
        val motion = travel(scene(before), scene(after))!!
        assertEquals(Pose(scene(before).bounds(p3)), motion.pose(p1))
        assertEquals(Pose(scene(before).bounds(p1)), motion.pose(p3))
        // With only one of them left, any clock is the clock.
        val one = travel(scene(before), scene(weekend(first = PaneContent.Tile("clock", mapOf("zone" to "UTC")))))!!
        assertFalse("already in its place", one.moves(p1))
    }

    @Test
    fun twoEmptyWindowsAreNotTheSameWindow() {
        val before = doc.copy(layout = doc.layout.withContent(p1, PaneContent.Empty))
        val motion = travel(scene(before), scene(weekend(first = PaneContent.Empty)))!!
        assertEquals(0f, motion.pose(p1)!!.alpha)
    }

    @Test
    fun aLayoutThatOnlyGotAnotherNameStaysStill() {
        assertNull(travel(scene(doc), scene(doc.copy(activeScreen = "Weekend"))))
    }

    @Test
    fun aLayoutWithAFullScreenAppGrowsFromWhereThatAppWas() {
        val before = scene(doc)
        val after = scene(weekend().copy(fullscreen = p3))
        val motion = travel(before, after)!!
        assertEquals(EXPAND_MILLIS, motion.millis)
        assertEquals(p3, motion.front)
        assertEquals(Pose(before.bounds(p1)), motion.pose(p3))
        val back = travel(after, before)!!
        assertEquals(Pose(after.bounds(p3)), back.pose(p1))
        assertEquals("the others come up around it", 0f, back.pose(p3)!!.alpha)
    }

    @Test
    fun aSwitchDuringASwitchGoesOnFromWhatIsDrawnAndNoneMovesWithoutAnimations() = runTest {
        withContext(Frames()) {
            val stage = MotionStage()
            stage.drawn(scene(doc), null, still = false)
            val there = scene(weekend())
            val motion = stage.next(there, still = false)!!
            stage.drawn(there, motion, still = false)
            val run = launch { motion.run() }
            delay(80)
            run.cancel()
            val at = motion.pose(p1)!!
            val back = stage.next(scene(doc), still = false)!!
            assertEquals("the app that is p2 again, from where it was on the way", at, back.pose(p2))
            assertNull(stage.next(scene(doc), still = true))
        }
    }

    // ---------------------------------------------------------------- when, and what ends it

    @Test
    fun aDividerThatWasPreviewedIsSavedWithoutAnyMovement() {
        val spans = DividerSpans(TileRegistry.builtIn(), compat)
        val move = spans.of(doc, wide, DividerRef(emptyList(), 0))!!.dragged(70.0, 8.0)
        val saved = scene(doc.with(move, wide))
        val stage = MotionStage()
        // While the finger is down the surface records the preview it draws.
        stage.drawn(scene(doc).copy(panes = saved.panes), null, still = false)
        assertNull(stage.next(saved, still = false))
        stage.drawn(scene(doc), null, still = false)
        assertNotNull("moved from elsewhere, it is a change to show", stage.next(saved, still = false))
    }

    @Test
    fun nothingMovesFirstOrWhileOrJustAfterMovementIsNotAllowed() {
        val swapped = scene(doc.dropped(Drop.Swap(p1), p3))
        assertNull("the first thing drawn", MotionStage().next(swapped, still = false))
        val stage = MotionStage()
        stage.drawn(scene(doc), null, still = false)
        assertNull("restricted or animations off", stage.next(swapped, still = true))
        stage.drawn(scene(doc), null, still = true)
        assertNull("the change that comes with Park", stage.next(swapped, still = false))
        stage.drawn(scene(doc), null, still = false)
        assertNotNull(stage.next(swapped, still = false))
    }

    @Test
    fun aChangeHalfwayGoesOnFromWhatIsDrawn() = runTest {
        withContext(Frames()) {
            val stage = MotionStage()
            val start = scene(doc)
            stage.drawn(start, null, still = false)
            val full = scene(doc.copy(fullscreen = p1))
            val grows = stage.next(full, still = false)!!
            stage.drawn(full, grows, still = false)
            val run = launch { grows.run() }
            delay(80)
            run.cancel()
            val at = grows.pose(p1)!!
            assertTrue("$at", at.rect.width > start.bounds(p1).width && at.rect.width < full.bounds(p1).width)

            val back = stage.next(start, still = false)!!
            assertEquals("no jump", at, back.pose(p1))
            launch { back.run() }
            delay(600)
            assertTrue(back.done)
            assertEquals(Pose(start.bounds(p1)), back.pose(p1))
        }
    }

    @Test
    fun aTouchEndsAMovementAndTheNextStartsFromTheRealPlaces() = runTest {
        val stage = MotionStage()
        val before = scene(doc)
        val swapped = scene(doc.dropped(Drop.Swap(p1), p3))
        stage.drawn(before, null, still = false)
        val motion = stage.next(swapped, still = false)!!
        motion.finish()
        assertTrue(motion.done)
        // The surface no longer draws a finished movement.
        stage.drawn(swapped, null, still = false)
        assertEquals(Pose(swapped.bounds(p1)), stage.next(before, still = false)!!.pose(p1))
    }

    // ---------------------------------------------------------------- what cannot be seen

    @Test
    fun everyAppStaysComposedOnceWhateverIsInFront() {
        val all = doc.copy(layout = doc.layout.withContent(p3, app("three")))
        for (start in listOf(doc, all)) for (profile in DisplayProfiles.ALL) {
            val cells = mapper.build(start, profile).panes.associateBy { it.id }
            for (full in listOf(null, p1, p2, p3)) for (hidden in listOf(null, p1, p2)) for (front in listOf(null, p1, p2)) {
                if (full != null && full == hidden) continue
                val now = start.minimized(hidden).copy(fullscreen = full)
                val base = mapper.build(now, profile)
                val pkg = front?.let { (now.layout.content(it) as PaneContent.App).packageName }
                val model = if (front == null) base else mapper.switchTo(base, front, pkg!!, immersive = false)
                val parked = mapper.parkedApps(now, profile).filter { p -> model.panes.none { it.id == p.id } }
                val info = "${profile.name}: full $full, minimized $hidden, front $front"
                val apps = (parked + model.panes).filter { it.kind is PaneKind.App }.map { it.id }
                val expected = start.layout.panes.filter { it.content is PaneContent.App }.map { it.id }
                assertEquals(info, expected.sortedBy { it.value }, apps.sortedBy { it.value })
                assertTrue(info, parked.all { it.kind is PaneKind.App })
                assertEquals(info, listOfNotNull(front ?: full), model.scene(front).let { s -> if (s.full == null) emptyList() else s.panes.map { it.id } })
                // Behind a full screen window an app keeps its cell, so it is not resized on the way there and back.
                if (hidden == null) for (p in parked) assertEquals(info, cells[p.id], p)
            }
        }
    }

    @Test
    fun aParkedAppStaysBoundButCannotBeOperated() {
        val live = AppPaneRender(
            p1, "test.one", "one", AppPaneShow.LIVE, number = 4, generation = 7, interactionAllowed = true,
            offerOpenOnPhone = false, covered = AppLeftReason.COVERED,
        )
        val parked = live.withoutInput()
        assertEquals(live.number to live.generation, parked.number to parked.generation)
        // Still one of the two forms that keep `:windows`' view composed.
        assertEquals(AppPaneShow.OFF, parked.show)
        assertFalse(parked.interactionAllowed)
        assertNull(parked.covered)
        for (show in AppPaneShow.entries - AppPaneShow.LIVE) assertEquals(show, live.copy(show = show).withoutInput().show)
    }

    // ---------------------------------------------------------------- the temporary app's room

    @Test
    fun aTemporaryAppHasTheSameRoomWhateverTheWindowsShow() {
        for (profile in DisplayProfiles.ALL) for (dock in DockPosition.entries) {
            fun ScreenDocument.docked() = copy(rail = rail.copy(autoDock = false, dock = dock))
            val room = mapper.guestRoom(tiles.docked(), profile, "test.guest", full = false, immersive = false)
            val info = "${profile.name} $dock"
            for (other in listOf(doc, doc.minimized(p1), tiles.copy(fullscreen = p3), doc.copy(fullscreen = p1))) {
                assertEquals(info, room, mapper.guestRoom(other.docked(), profile, "test.guest", full = true, immersive = false))
            }
            assertEquals("$info, as an app in a window", mapper.build(doc.docked(), profile).content, room)
            assertNull(info, mapper.build(doc.docked(), profile).content.beyond(room))

            // Beside tiles the windows reach further; exactly the rest is the strip.
            val content = mapper.build(tiles.docked(), profile).content
            val strip = content.beyond(room)!!
            assertEquals(info, content.width * content.height, room.width * room.height + strip.width * strip.height, 0.1)
        }
    }

    @Test
    fun aTemporaryAppThatFillsTheRoomGetsItsCompatInsets() {
        val music = "com.amazon.mp3"
        val compact = DisplayProfiles.COMPACT
        fun room(pkg: String?, full: Boolean, immersive: Boolean, profile: DisplayProfile = compact) =
            mapper.guestRoom(tiles, profile, pkg, full, immersive)
        assertEquals(RectDp(112.0, 1.0, 688.0, 478.0), room(music, full = true, immersive = false))
        assertEquals(RectDp(0.0, 1.0, 800.0, 478.0), room(music, full = true, immersive = true))
        assertEquals("a card is inset by its own margin", RectDp(112.0, 0.0, 688.0, 480.0), room(music, full = false, immersive = false))
        assertEquals(RectDp(112.0, 0.0, 688.0, 480.0), room("test.guest", full = true, immersive = false))
        assertEquals(RectDp(0.0, 0.0, 800.0, 480.0), room("test.guest", full = true, immersive = true))
        assertEquals("no guest yet", RectDp(112.0, 0.0, 688.0, 480.0), room(null, full = false, immersive = false))
        assertEquals(480.0, room(music, full = true, immersive = false, wide).height, 0.01)
    }

    // ---------------------------------------------------------------- under a sheet or Talk

    @Test
    fun nothingIsArrangedUnderASheetTalkOrAnotherApp() {
        val palette = ThemeResolver.resolve(doc.theme, hostDark = true)
        val states = listOf(DashboardState(doc, palette, editing = true), DashboardState(doc, palette, resizable = true))
        for (state in states) {
            assertTrue(state.arrangeable(overlaid = false))
            assertFalse(state.arrangeable(overlaid = true))
            for (rail in listOf(RailStatus(homeOpen = true), RailStatus(talkOpen = true))) {
                assertFalse("$rail", state.copy(rail = rail).arrangeable(overlaid = false))
                assertTrue(state.copy(rail = rail).covered(overlaid = false))
            }
            assertFalse("choosing the other window of a swap", state.copy(swapSource = p1).arrangeable(overlaid = false))
        }
        assertFalse(DashboardState(doc, palette).arrangeable(overlaid = false))
        assertFalse("hosts opt in", DashboardState(doc, palette).motionAllowed)
    }

    /** A frame every 10 ms of the test's virtual time. */
    private class Frames : MonotonicFrameClock {
        private var count = 0

        override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
            delay(10)
            count++
            return onFrame(count * 10_000_000L)
        }
    }
}
