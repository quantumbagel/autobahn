// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.ui

import dev.quantumbagel.autobahn.core.compat.CompatProfiles
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.screen.DefaultScreens
import dev.quantumbagel.autobahn.core.screen.DisplayShape
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.swapped
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.HomeFixture
import dev.quantumbagel.autobahn.home.HomeUiState
import dev.quantumbagel.autobahn.guest.Stage
import dev.quantumbagel.autobahn.home.LaunchableApp
import dev.quantumbagel.autobahn.home.Sheet
import dev.quantumbagel.autobahn.home.ShellIntent
import dev.quantumbagel.autobahn.render.RenderModelMapper
import dev.quantumbagel.autobahn.vehicle.policy.LinkEvent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OverviewTest {
    private val p1 = PaneId("p1")
    private val p2 = PaneId("p2")
    private val p3 = PaneId("p3")
    private val solver = LayoutSolver(CompatProfiles.builtIn())
    private val music = PaneContent.App("test.music", HostingMode.EMBEDDED, "Old name")
    private val doc = DefaultScreens.builtIn().let { it.copy(layout = it.layout.withContent(p1, music)) }
    private val ui = HomeUiState(DisplayProfiles.TABLET, document = doc)

    private fun minimized(pane: PaneId) = doc.copy(layout = doc.layout.copy(minimized = pane))

    @Test
    fun aPictureHasTheRealWindowsInTheirRealPlacesOnEveryDisplay() {
        val mapper = RenderModelMapper(solver)
        val swapped = doc.copy(layout = doc.layout.mapArrangements { it.swapped(p1, p3) })
        for (shown in listOf(doc, swapped, minimized(p2))) {
            for (profile in DisplayProfiles.ALL) for (dock in DockPosition.entries) {
                val live = shown.copy(rail = shown.rail.copy(dock = dock, autoDock = false))
                val model = mapper.build(live, profile)
                val picture = live.layout.picture(live.rail, solver, profile)!!
                val area = model.content
                assertEquals(area.width / area.height, picture.ratio.toDouble(), 1e-3)
                assertEquals(model.panes.map { it.id }, picture.slots.map { it.pane.id })
                model.panes.zip(picture.slots).forEach { (pane, slot) ->
                    assertEquals(live.layout.content(pane.id), slot.pane.content)
                    assertEquals(pane.bounds.x, area.x + slot.x * area.width, 0.01)
                    assertEquals(pane.bounds.y, area.y + slot.y * area.height, 0.01)
                    assertEquals(pane.bounds.width, slot.width * area.width, 0.01)
                    assertEquals(pane.bounds.height, slot.height * area.height, 0.01)
                }
            }
        }
    }

    @Test
    fun swappingWindowsMovesWhatThePictureShowsNotOnlyItsIds() {
        val profile = DisplayProfiles.WIDE_CAR
        fun first(layout: dev.quantumbagel.autobahn.core.screen.ScreenLayout) =
            layout.picture(doc.rail, solver, profile)!!.slots.first().pane

        val swapped = doc.layout.mapArrangements { it.swapped(p1, p3) }
        assertEquals(music, first(doc.layout).content)
        assertEquals(p3, first(swapped).id)
        assertEquals(doc.layout.content(p3), first(swapped).content)
    }

    @Test
    fun openWindowsAreTheShownOnesInScreenOrder() {
        val swapped = doc.layout.mapArrangements { it.swapped(p1, p3) }
        assertEquals(listOf(p1, p2, p3), openWindows(doc.layout, DisplayShape.WIDE).map { it.id })
        assertEquals(listOf(p3, p2, p1), openWindows(swapped, DisplayShape.WIDE).map { it.id })
        assertFalse(p2 in openWindows(minimized(p2).layout, DisplayShape.WIDE).map { it.id })
        val empty = doc.layout.withContent(p2, PaneContent.Empty)
        assertEquals(listOf(p1, p3), openWindows(empty, DisplayShape.WIDE).map { it.id })
    }

    @Test
    fun anyMinimizedWindowIsRestoredByItsOwnId() {
        val contents = listOf(music, music.copy(mode = HostingMode.SHORTCUT), doc.layout.content(p2)!!, PaneContent.Empty)
        for (content in contents) {
            val hidden = ui.copy(document = minimized(p2).let { it.copy(layout = it.layout.withContent(p2, content)) })
            assertEquals(content, hidden.minimized!!.content)
            assertEquals(
                listOf(EditIntent.RestorePane(hidden.document!!.layout.minimized!!)),
                windowIntents(hidden, hidden.minimized!!.pane),
            )
        }
    }

    @Test
    fun aShownWindowFillsTheScreenAndNeverLeavesFullScreenByMistake() {
        val named = ui.copy(pinCandidates = listOf(LaunchableApp("test.music", "Music")))
        assertEquals(listOf(ShellIntent.OpenApp("test.music", "Music")), windowIntents(named, p1))
        assertEquals(listOf(ShellIntent.OpenApp("test.music", "Old name")), windowIntents(ui, p1))
        assertEquals(listOf(EditIntent.Fullscreen(p2), ShellIntent.CloseSheet), windowIntents(ui, p2))
        for (pane in listOf(p1, p2)) {
            val full = ui.copy(document = doc.copy(fullscreen = pane))
            assertEquals(listOf(ShellIntent.CloseSheet), windowIntents(full, pane))
        }
        assertEquals(emptyList<Any>(), windowIntents(ui, PaneId("gone")))
        assertEquals(emptyList<Any>(), windowIntents(ui.copy(document = null), p1))
    }

    @Test
    fun recentAppsSayWhenTheirWindowIsMinimized() {
        val hidden = ui.copy(document = minimized(p1))
        assertEquals(DesktopTask(LaunchableApp("test.music", "Old name"), p1, null, minimized = true),
            desktopTasks(hidden, emptyList(), null).single())
        assertFalse(desktopTasks(ui, emptyList(), null).single().minimized)
    }

    @Test
    fun recentAppsAreOfferedOnlyWhenTheyAddToTheWindows() {
        assertFalse(offersRecents(emptyList(), null))
        assertFalse("a temporary window that is gone", offersRecents(emptyList(), Stage.FAILED))
        assertTrue("also to forget them", offersRecents(listOf("test.music"), null))
        assertTrue(offersRecents(emptyList(), Stage.LIVE))
        assertTrue(offersRecents(emptyList(), Stage.HIDDEN))
    }

    @Test
    fun cardsUseTheRoomThereIs() {
        fun columns(width: Float, least: Float = 148f, cards: Int = 5) = cardColumns(width, least, 8f, cards)
        assertEquals("a narrow phone", 2, columns(312f))
        assertEquals("the compact car's panel", 2, columns(352f, least = 164f))
        assertEquals("a phone with twice the text size", 1, columns(312f, least = 296f))
        assertEquals("a settings page", 3, columns(592f))
        assertEquals("two layouts share a wide display", 2, columns(1000f, cards = 2))
        assertEquals("one layout is not stretched across it", 2, columns(1000f, cards = 1))
        assertEquals(1, columns(40f))
    }

    /** Overview's plan on [profile], with the room [SheetFrame] leaves beside or above the rail. */
    private fun plan(
        profile: DisplayProfile, cards: Int, saved: Boolean = true, car: Boolean = false, text: Float = 1f,
        windows: Boolean = true, starters: Boolean = true,
    ): Pair<OverviewRoom, OverviewPlan> {
        val content = RenderModelMapper(solver).build(doc, profile).content
        val target = if (car) 76f else 56f
        val room = overviewRoom(
            width = content.width.toFloat() - 48f, height = content.height.toFloat() - 36f - target, target, text,
            minCard = (if (car) 164f else 148f) * text, saved, hint = car, windows, starters, cards,
        )
        return room to overviewPlan(room, (content.width / content.height).toFloat(), cards)
    }

    @Test
    fun oneLayoutInLandscapeHasTheWindowsBesideItAndNothingLeftOver() {
        for (saved in listOf(false, true)) {
            for ((profile, car) in listOf(DisplayProfiles.WIDE_CAR to false, DisplayProfiles.WIDE_CAR to true,
                DisplayProfiles.COMPACT to false, DisplayProfiles.COMPACT to true, DisplayProfiles.TABLET to false)) {
                val (room, plan) = plan(profile, cards = 1, saved, car)
                val side = plan.sideWidth
                assertNotNull("${profile.name} car=$car", side)
                assertEquals("the columns fill the width", room.width, plan.width + 16f + side!!, 0.5f)
                assertTrue("${profile.name} card and name fit", plan.pictureHeight + room.caption <= room.height + 0.5f)
                assertTrue("${profile.name} ${plan.pictureHeight}", plan.pictureHeight >= 180f)
            }
        }
    }

    @Test
    fun theWindowsAreOnTheFirstScreenHoweverManyLayoutsThereAre() {
        for (profile in DisplayProfiles.ALL) for (cards in 1..16) for (car in listOf(false, true)) {
            if (car && profile.isPortrait) continue
            val (room, plan) = plan(profile, cards, car = car)
            val name = "${profile.name} cards=$cards car=$car $plan"
            assertTrue(name, plan.columns in 1..cards)
            assertTrue(name, plan.width <= room.width + 0.5f)
            // Only a phone held upright runs out of room both beside and under them.
            if (!profile.isPortrait || cards <= 4) assertFalse(name, plan.windowsFirst)
            if (cards > 1) assertTrue("no column of single cards: $name", plan.columns > 1)
            if (!plan.windowsFirst && plan.sideWidth == null) {
                val rows = (cards + plan.columns - 1) / plan.columns
                val high = rows * (plan.pictureHeight + room.caption) + (rows - 1) * 16f + room.windows
                assertTrue("$name $high in ${room.height}", high <= room.height + 0.5f)
            }
        }
    }

    @Test
    fun aFewLayoutsAreARowAsInTheStudyAndManyScrollPastTheWindows() {
        assertEquals(2, plan(DisplayProfiles.WIDE_CAR, 2).second.columns)
        val three = plan(DisplayProfiles.WIDE_CAR, 3).second
        assertEquals(3, three.columns)
        assertNull("the windows are under a full row", three.sideWidth)
        assertEquals(2, plan(DisplayProfiles.PORTRAIT_PHONE, 2).second.columns)
        assertNotNull(plan(DisplayProfiles.WIDE_CAR, 8).second.sideWidth)
    }

    @Test
    fun twoLayoutsNeverLeaveAHoleBetweenThem() {
        val phone = DisplayProfile("Phone on its side", 2400, 1080, 420)
        for (profile in DisplayProfiles.ALL + phone) for (car in listOf(false, true)) {
            if (car && profile.isPortrait) continue
            val (room, plan) = plan(profile, cards = 2, car = car)
            val gap = 16f + room.width - plan.width
            assertTrue("${profile.name} car=$car $plan", plan.sideWidth != null || gap <= plan.cardWidth * 0.4f)
        }
        assertNotNull("larger beside the windows than above them", plan(phone, 2).second.sideWidth)
    }

    @Test
    fun withoutWindowsAStarterTakesTheRoomBesideOneLayout() {
        assertNotNull(plan(DisplayProfiles.WIDE_CAR, 1, windows = false).second.sideWidth)
        assertNull(plan(DisplayProfiles.WIDE_CAR, 1, windows = false, starters = false).second.sideWidth)
        assertNull("no room for a starter's name", plan(DisplayProfiles.PORTRAIT_PHONE, 1, windows = false).second.sideWidth)
    }

    @Test
    fun largeTextNeverMakesACardWiderThanItsRoom() {
        for (profile in DisplayProfiles.ALL) for (cards in 1..6) for (text in listOf(1.3f, 1.5f, 2f)) {
            val (room, plan) = plan(profile, cards, text = text)
            assertTrue("${profile.name} $cards $text $plan", plan.width <= room.width + 0.5f && plan.pictureHeight > 0f)
            plan.sideWidth?.let { assertTrue(it >= room.minSide!!) }
        }
    }

    @Test
    fun renameAndDeleteStackUnderANarrowCard() {
        assertTrue(OverviewPlan(1, 157f, 300f).stacksActions(1f))
        assertFalse(OverviewPlan(2, 148f, 200f).stacksActions(1f))
        assertTrue(OverviewPlan(2, 148f, 200f).stacksActions(1.5f))
    }

    @Test
    fun restoringATileFromOverviewPutsItBackAndClosesTheSheet() = runTest {
        val f = HomeFixture(this)
        f.controller.start()
        runCurrent()
        val before = f.state.document!!.layout
        f.send(EditIntent.MinimizePane(p2), ShellIntent.OpenSheet(Sheet.Screens))
        runCurrent()
        assertNotEquals(before, f.state.document!!.layout)

        windowIntents(f.state, f.state.minimized!!.pane).forEach { f.send(it) }
        runCurrent()
        assertEquals(before, f.state.document!!.layout)
        assertNull(f.state.sheet)
    }

    @Test
    fun aWindowIsRestoredFromOverviewWhileParkIsUnknown() = runTest {
        val f = HomeFixture(this)
        f.controller.start()
        f.send(EditIntent.MinimizePane(p2), ShellIntent.OpenSheet(Sheet.Screens))
        runCurrent()
        f.localMonitor.onLink(LinkEvent.LinkUp("trip"))
        runCurrent()
        assertTrue(f.state.drive.restricted)

        windowIntents(f.state, p2).forEach { f.send(it) }
        runCurrent()
        assertNull(f.state.document!!.layout.minimized)
    }

    @Test
    fun theCurrentCardSaysThatItIsNotAsSaved() {
        val saved = listOf(
            dev.quantumbagel.autobahn.core.screen.NamedScreen("Weekend", DefaultScreens.builtIn().layout),
            dev.quantumbagel.autobahn.core.screen.NamedScreen("Work", doc.layout),
        )
        val changed = overviewLayouts(doc.copy(activeScreen = "Weekend"), saved)
        assertEquals(listOf("Weekend" to true, "Work" to false), changed.map { it.name to it.changed })
        assertEquals(doc.layout, changed.first().layout)
        assertFalse(overviewLayouts(doc.copy(activeScreen = "Work"), saved).first().changed)
        assertFalse(overviewLayouts(doc, saved).first().changed)
    }

    @Test
    fun updateAndRevertTakeTheirRoomFromThePictures() {
        for (profile in DisplayProfiles.ALL) for (target in listOf(56f, 76f)) for (text in listOf(1f, 1.3f, 2f)) {
            fun room(changed: Boolean) = overviewRoom(
                profile.widthDp.toFloat() - 130f, profile.heightDp.toFloat() - 90f, target, text, 164f,
                saved = true, hint = false, windows = true, starters = true, cards = 3, changed = changed,
            )
            val less = room(false).height - room(true).height
            assertTrue("${profile.name} $target $text: $less", less >= target)
            // The plan still has a card to draw whatever is left.
            assertTrue(overviewPlan(room(true), 1.6f, 3).cardWidth > 0f)
        }
    }

    @Test
    fun thereIsSomethingToSaveUntilASavedLayoutHoldsWhatIsOnScreen() {
        val saved = listOf(dev.quantumbagel.autobahn.core.screen.NamedScreen("Weekend", doc.layout))
        assertTrue("never saved", layoutUnsaved(ui.copy(savedScreens = saved)))
        val current = ui.copy(document = doc.copy(activeScreen = "Weekend"), savedScreens = saved)
        assertFalse(layoutUnsaved(current))
        val changed = doc.copy(activeScreen = "Weekend", layout = doc.layout.withContent(p1, PaneContent.Empty))
        assertTrue(layoutUnsaved(current.copy(document = changed)))
        assertTrue("its copy is gone", layoutUnsaved(current.copy(savedScreens = emptyList())))
    }
}
