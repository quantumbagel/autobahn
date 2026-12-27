// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.places

import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.screen.Axis
import dev.quantumbagel.autobahn.core.screen.DefaultScreens
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.Pane
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import dev.quantumbagel.autobahn.home.HomeUiState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every notification here is synthetic: written for these tests from how the apps are understood to word them, not
 * recorded from a device.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NextTurnTest {
    private val google = "com.google.android.apps.maps"

    private fun parse(title: String?, text: String? = null, sub: String? = null, app: String = google) =
        RouteNotices.parse(RouteNotice(app, title, text, sub))

    @Test
    fun theDistanceLeadsAndTheRestIsTheTurnAndTheRoad() {
        assertEquals(
            NextTurn(google, "300 m", "Turn left", "Example Street", eta = "10:45", left = "12 min"),
            parse("300 m \u2013 Turn left", "Example Street", "12 min \u00b7 5.6 km \u00b7 10:45 ETA"),
        )
        assertEquals(
            NextTurn(google, "0.4 mi", null, "Turn right onto Example Avenue", eta = "3:07 PM", left = "1 hr 5 min"),
            parse("0.4 mi", "Turn right onto Example Avenue", "1 hr 5 min \u00b7 52 mi \u00b7 3:07 PM ETA"),
        )
        assertEquals(
            NextTurn("net.osmand.plus", "1.2 km", "Keep right", "Example Road", eta = "18:20", left = "25 min"),
            parse("1.2 km \u2022 Keep right", "Example Road|21 km \u2022 25 min \u2022 18:20", app = "net.osmand.plus"),
        )
        assertEquals(
            NextTurn("app.organicmaps", "200 m", null, "Example Lane", null, null),
            parse("200 m", "Example Lane", app = "app.organicmaps"),
        )
        assertEquals("1,5 km", parse("1,5\u00a0km", "Beispielstra\u00dfe", "10:45 Ankunft")?.distance)
    }

    @Test
    fun whatIsNotUnderstoodShowsNothing() {
        for (title in listOf(
            null, "", "Rerouting\u2026", "Searching for GPS", "Arriving", "Turn left", "Turn left in 300 m", "300",
            "Downloading 300 m of maps", "300 parsecs", "5 stars \u2013 great", "10:45", "\u0663\u0660\u0660 m",
        )) assertNull("$title", parse(title, "Example Street", "12 min"))
        assertNull("a distance alone says nothing to do", parse("300 m"))
        assertNull(parse("300 m", "12 min \u00b7 5.6 km"))
        assertNull("another app", parse("300 m \u2013 Turn left", app = "com.example.music"))
        assertNull(parse("300 m \u2013 Turn left", app = "com.wazeling"))
        assertTrue(RouteNotices.known("app.organicmaps.web"))
    }

    @Test
    fun aRoadWithNumbersInItsNameIsNoFigure() {
        assertEquals("5 Mile Road", parse("300 m", "5 Mile Road")?.road)
        assertNull("not a time of arrival", parse("300 m", "Exit 10:45 B towards Town")?.eta)
        assertNull(parse("300 m", "Example Street", "99:99")?.eta)
    }

    @Test
    fun whereSomeoneDrivesIsNotInLogs() {
        assertFalse("Example" in parse("300 m", "Example Street").toString())
    }

    @Test
    fun oldAndUnreadableDataDisappearsButTheRouteIsStillKnownToRun() = runTest {
        val ahead = RouteAhead(this)
        val turn = parse("300 m", "Example Street")
        ahead.update("k", google, turn)
        assertEquals(turn, ahead.turn.value)
        advanceTimeBy(RouteAhead.STALE_MS - 1_000)
        ahead.update("k", google, turn)
        advanceTimeBy(RouteAhead.STALE_MS - 1_000)
        assertEquals("each post counts anew", turn, ahead.turn.value)
        advanceTimeBy(1_001)
        assertNull(ahead.turn.value)
        assertEquals(google, ahead.running.value)
        ahead.update("k", google, turn)
        ahead.update("k", google, null)
        assertNull("rerouting: the last turn no longer holds", ahead.turn.value)
        ahead.end("another")
        assertEquals(google, ahead.running.value)
        ahead.end("k")
        assertNull(ahead.running.value)
    }

    @Test
    fun theLineShowsOnlyWhereOneWindowHidesTheTurn() {
        val panes = listOf(
            PaneContent.App(google, HostingMode.EMBEDDED), PaneContent.Tile("places"), PaneContent.Tile("clock"),
        ).mapIndexed { i, content -> Pane(PaneId("p$i"), content) }
        val document = DefaultScreens.builtIn().copy(
            layout = ScreenLayout(panes, LayoutNode.Split(Axis.ROW, panes.map { LayoutNode.Leaf(it.id) })),
        )
        fun hidden(large: Int?, front: String? = null) = turnHidden(
            HomeUiState(DisplayProfiles.TABLET, document = document.copy(fullscreen = large?.let { document.layout.panes[it].id })),
            guest = null, front = front, onCar = false, guide = google,
        )
        assertFalse("nothing is large", hidden(null))
        assertFalse("the map itself", hidden(0))
        assertFalse("the Navigation tile", hidden(1))
        assertTrue(hidden(2))
        assertTrue("an app brought to the front", hidden(null, front = "com.example.music"))
        assertFalse(hidden(null, front = google))
    }

    @Test
    fun theQuestionAboutARouteIsTheTilesWhereItIsOnScreenAndElsewhereAPanels() {
        val panes = listOf(PaneContent.Tile("places"), PaneContent.App("music", HostingMode.EMBEDDED))
            .mapIndexed { i, content -> Pane(PaneId("p$i"), content) }
        val document = DefaultScreens.builtIn().copy(
            layout = ScreenLayout(panes, LayoutNode.Split(Axis.ROW, panes.map { LayoutNode.Leaf(it.id) })),
        )
        val ui = HomeUiState(DisplayProfiles.TABLET, document = document)
        assertTrue(placesTileShown(ui, front = null))
        assertTrue(placesTileShown(ui.copy(document = document.copy(fullscreen = PaneId("p0"))), front = null))
        assertFalse("behind an app", placesTileShown(ui, front = "music"))
        assertFalse(placesTileShown(ui.copy(document = document.copy(fullscreen = PaneId("p1"))), front = null))
        assertFalse("while windows are arranged a tile answers nothing", placesTileShown(ui.copy(editing = true), front = null))
        assertFalse(placesTileShown(ui.copy(document = null), front = null))
        assertFalse(placesTileShown(ui.copy(document = document.copy(layout = document.layout.copy(panes = panes.drop(1)))), front = null))
    }
}
