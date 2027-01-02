// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.places

import dev.quantumbagel.autobahn.assistant.android.ports.MapApp
import dev.quantumbagel.autobahn.assistant.android.ports.MapLinks
import dev.quantumbagel.autobahn.assistant.port.Avoid
import dev.quantumbagel.autobahn.assistant.port.NavDestination
import dev.quantumbagel.autobahn.assistant.port.NavigationPort
import dev.quantumbagel.autobahn.assistant.port.NavigationResponse
import dev.quantumbagel.autobahn.assistant.port.PlaceChange
import dev.quantumbagel.autobahn.assistant.port.PlaceRole
import dev.quantumbagel.autobahn.assistant.port.RouteEnd
import dev.quantumbagel.autobahn.assistant.port.RouteLook
import dev.quantumbagel.autobahn.assistant.port.SavedPlace
import dev.quantumbagel.autobahn.assistant.port.Way
import dev.quantumbagel.autobahn.carlink.CarStatusFeed
import dev.quantumbagel.autobahn.link.message.CarStatus
import dev.quantumbagel.autobahn.link.message.DistanceUnit
import dev.quantumbagel.autobahn.link.message.Maneuver
import dev.quantumbagel.autobahn.link.message.RouteNow
import dev.quantumbagel.autobahn.media.MediaConsent
import dev.quantumbagel.autobahn.media.MediaSession
import dev.quantumbagel.autobahn.media.MediaSnapshot
import dev.quantumbagel.autobahn.media.Playback
import dev.quantumbagel.autobahn.media.PlayedTo
import dev.quantumbagel.autobahn.talk.KeptPlaces
import java.io.IOException
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the person could lose or be misled about: their places and their route. */
class PlacesTest {
    private object NoMaps : NavigationPort {
        override val available = false
        override suspend fun navigate(destination: NavDestination, preview: Boolean) = NavigationResponse.Unavailable("no app")
    }

    @Test
    fun aPlaceIsLostOnlyIfItIsStillTheOneThatWasNamed() = runTest {
        val home = Place("Home", address = "1 Main Street", pin = PlacePin.HOME)
        val stored = listOf(home, Place("Gym", address = "2 Main Street"))
        var broken = false
        val disk = object : PlacesPersistence {
            var now = stored
            override fun load() = now
            override fun save(places: List<Place>) = if (broken) throw IOException("full") else now = places
            override fun keepAside() = "x"
        }
        val service = PlacesService(disk, NoMaps, backgroundScope, StandardTestDispatcher(testScheduler))
        val kept = KeptPlaces(service, { if (it == PlacePin.HOME) "Home" else "Work" }) { false }
        val new = SavedPlace("zuhause", address = "9 New Road", role = PlaceRole.HOME)

        val losing = kept.losing(new)
        assertEquals(listOf("1 Main Street"), losing.map { it.address })
        assertEquals("nobody was asked about it", PlaceChange.GONE, kept.keep(new, emptyList()))
        assertEquals(PlaceChange.DONE, kept.keep(new, losing))
        assertEquals("a yes to the old one is no yes to this one", PlaceChange.GONE, kept.keep(new.copy(address = "3 Other Road"), losing))
        assertEquals("Home" to "9 New Road", kept.list().first().let { it.name to it.address })

        assertNull("no search for a replaced place", service.navigateSaved(home.automationId, false) { true })
        val gym = kept.list()[1]
        assertEquals(PlaceChange.TAKEN, kept.rename(gym, "home"))
        assertEquals(PlaceChange.DONE, kept.rename(gym, "Climbing"))
        assertEquals("2 Main Street", kept.list()[1].address)
        assertEquals(stored[1].automationId, service.kept()[1].automationId)
        assertNull("paused before launch", service.navigateSaved(stored[1].automationId, false) { false })
        assertEquals("it has another name now", PlaceChange.GONE, kept.forget(gym))
        broken = true
        assertEquals(PlaceChange.NOT_STORED, kept.forget(kept.list()[1]))
        assertEquals("as it was", 2, kept.list().size)
        broken = false
        assertEquals(PlaceChange.DONE, kept.forget(kept.list()[1]))
        assertEquals(listOf("Home"), disk.now.map { it.label })
    }

    @Test
    fun aRouteThatWasSaidYesToAndDidNotStartIsToldWhereItWasPressed() = runTest {
        val disk = object : PlacesPersistence {
            override fun load() = emptyList<Place>()
            override fun save(places: List<Place>) = Unit
            override fun keepAside() = "x"
        }
        val told = mutableListOf<Pair<String, Boolean>>()
        val service = PlacesService(
            disk, NoMaps, backgroundScope, StandardTestDispatcher(testScheduler), routing = { true }, unheard = { place, onCar -> told += place to onCar },
        )
        for (onCar in listOf(true, false)) {
            assertEquals(NavOutcome.Waiting("Library"), service.navigate("Library"))
            // The second is another press on the same Go.
            repeat(2) {
                service.replaceRoute(onCar)
                testScheduler.runCurrent()
            }
        }
        assertEquals(listOf("Library" to true, "Library" to false), told)
        assertTrue("who waits for it says it in their own words", service.navigate("Museum", replace = true) is NavOutcome.Failed)
        assertEquals(2, told.size)
    }

    /** Google's link is the one a map app gets with a stop. Without it nothing goes out, never a route that lost its stops. */
    @Test
    fun aRouteWithStopsIsOneWholeLinkOrNone() {
        val google = "com.google.android.apps.maps"
        val home = NavDestination(null, "Home", "1 Main Street", null, null)
        val trip = home.copy(way = Way(listOf(NavDestination(null, "Garden", null, 40.0, -83.0), NavDestination(null, "A|B", null, null, null)), setOf(Avoid.TOLLS, Avoid.FERRIES)))
        assertEquals(
            listOf(
                "https://www.google.com/maps/dir/?api=1&destination=Home%2C%201%20Main%20Street&waypoints=40.0%2C-83.0%7CA%20B" +
                        "&travelmode=driving&dir_action=navigate&avoid=tolls%2Cferries",
            ),
            MapLinks.of(google, trip).map { it.uri },
        )
        for (other in listOf(null, "com.waze", "net.osmand", "app.organicmaps")) assertTrue("$other", MapLinks.of(other, trip).isEmpty())
        assertTrue(MapLinks.of(google, home.copy(way = Way(avoid = setOf(Avoid.TOLLS)))).first().uri.endsWith("&avoid=t"))
        assertTrue(MapLinks.of("com.waze", home.copy(latitude = 40.0, longitude = -83.0, way = Way(avoid = setOf(Avoid.HIGHWAYS)))).first().uri.endsWith("&navigate=yes&avoid_freeways=true"))
    }

    @Test
    fun aTripIsKnownWhileItsAppGuidesAndEndedOnlyWhenTheAppShowsIt() = runTest {
        val maps = listOf(MapApp("com.google.android.apps.maps", "Maps", true), MapApp("com.waze", "Waze", true))
        var time = 0L
        val ahead = RouteAhead(backgroundScope) { time }
        var chosen: String? = "com.gone"
        val choice = object : MapChoice {
            override fun read() = chosen
            override fun write(packageName: String?) = true.also { chosen = packageName }
        }
        val routes = AppRoutes(ahead, { maps }, choice, { it.first() }, { true }, { _, _ -> false }, EmptyCoroutineContext)
        assertEquals("an app that is gone traps nobody", "Maps", routes.app()?.label)
        assertEquals(RouteLook.None, routes.look())

        val notice = RouteNotices.parse(RouteNotice("com.google.android.apps.maps", "300 m \u2013 Turn left", "Main Street", "12 min \u00b7 5.6 km \u00b7 10:45 ETA"))
        ahead.started("com.google.android.apps.maps", NavDestination(null, "Home", null, null, null))
        ahead.update("k", "com.google.android.apps.maps", notice)
        assertEquals("5.6 km", (routes.look() as RouteLook.Running).now?.distanceLeft)
        assertEquals("Home", routes.trip()?.label)
        assertEquals(RouteEnd.NoWay("Maps"), routes.end())

        val same = routes.activeRoute()
        ahead.update("k", "com.google.android.apps.maps", notice, exit = { true })
        assertEquals("the button was pressed, the route stays", RouteEnd.Told("Maps"), routes.end(same))
        ahead.update("k", "com.google.android.apps.maps", notice, exit = { ahead.end("k"); true })
        assertEquals(RouteEnd.Ended("Maps"), routes.end())
        assertNull("over", routes.trip())

        // A new route in the same app: the old one's notification goes first.
        ahead.update("k", "com.google.android.apps.maps", notice)
        val old = routes.activeRoute()
        ahead.started("com.google.android.apps.maps", NavDestination(null, "Work", null, null, null))
        assertEquals(RouteEnd.Changed, routes.end(old))
        time += 2_000
        ahead.end("k")
        ahead.update("k", "com.google.android.apps.maps", notice)
        assertEquals("Work", routes.trip()?.label)
        time += 60_000
        ahead.end("k")
        assertNull("they arrived, or ended it", routes.trip())

        ahead.started("com.google.android.apps.maps", NavDestination(null, "Home", null, null, null))
        ahead.update("w", "com.waze", null)
        assertNull("another app guides now", routes.trip())
        ahead.end("w")
        ahead.started("com.waze", NavDestination(null, "Home", null, null, null))
        assertEquals("it may be about to begin", "Home", routes.trip()?.label)
        time += 4 * 60_000
        assertNull("it never began", routes.trip())
        assertTrue(RouteExit.ends("Exit navigation") && !RouteExit.ends("Exit and report") && !RouteExit.ends("Mute"))
    }

    /** The arrow on the car's own display. None is fine, a wrong one isn't. */
    @Test
    fun aTurnBecomesTheRightArrowOrNone() {
        val arrows = mapOf(
            "Turn left" to Maneuver.LEFT, "Turn right onto Left Bank Road" to Maneuver.RIGHT, "Slight right" to Maneuver.SLIGHT_RIGHT,
            "Make a U-turn" to Maneuver.U_TURN_LEFT, "Keep left at the fork" to Maneuver.KEEP_LEFT, "Take exit 12B" to Maneuver.OFF_RAMP_RIGHT,
            "Take the ramp on the left" to Maneuver.ON_RAMP_LEFT, "Merge onto I-40 W" to Maneuver.MERGE, "Head toward Left Lane" to Maneuver.DEPART,
            "At the roundabout, take the 2nd exit" to Maneuver.ROUNDABOUT, "Continue straight" to Maneuver.STRAIGHT,
            "Your destination is on the right" to Maneuver.ARRIVE_RIGHT,
            // Not English, and a road alone.
            "Take the exit to the left" to Maneuver.OFF_RAMP_LEFT, "Keep to the left" to Maneuver.KEEP_LEFT,
            "Turn right, then turn left" to Maneuver.RIGHT, "Keep right then turn left" to Maneuver.KEEP_RIGHT,
            "Turn right onto Roundabout Road" to Maneuver.RIGHT, "Turn left or right" to Maneuver.UNKNOWN,
            "Continue straight, then take the exit" to Maneuver.STRAIGHT, "Return to Right Street" to Maneuver.UNKNOWN,
            "Links abbiegen" to Maneuver.UNKNOWN, "Right Street" to Maneuver.UNKNOWN,
        )
        assertEquals(arrows, arrows.mapValues { (words, _) -> Maneuvers.of(words) })
        assertEquals(Maneuver.ROUNDABOUT_CLOCKWISE, Maneuvers.of("At the roundabout, take the 2nd exit", clockwise = true))

        val lengths = mapOf("300 m" to 300, "1,000 ft" to 305, "0.5 mi" to 805, "1,5 km" to 1_500, "soon" to null)
        assertEquals(lengths, lengths.mapValues { (words, _) -> Maneuvers.distance(words)?.meters })
        val units = mapOf(
            "0.2 mi" to DistanceUnit.MILE_TENTHS, "12 mi" to DistanceUnit.MILES, "1,5 km" to DistanceUnit.KILOMETER_TENTHS,
            "3 km" to DistanceUnit.KILOMETERS, "1,000 ft" to DistanceUnit.FEET,
        )
        assertEquals("a car shows no tenths of a whole mile", units, units.mapValues { (words, _) -> Maneuvers.distance(words)?.unit })

        val notice = RouteNotice("com.google.android.apps.maps", "200 m \u2013 At the roundabout, take the 2nd exit", "First Street", "1 h 12 min \u00b7 5.6 km \u00b7 10:45 ETA")
        // As Google Maps said it on a tablet in January 2027.
        val seen = RouteNotice("com.google.android.apps.maps", "Turn left onto First Street", null, "Arrive 3:00 AM", short = "300 ft")
        val now = Maneuvers.route(RouteNotices.parse(seen)!!)
        assertEquals(listOf(Maneuver.LEFT, 91, "First Street", "3:00 AM"), listOf(now.step?.maneuver, now.step?.distance?.meters, now.step?.road, now.arrival?.at))
        assertNull("nothing says how far", RouteNotices.parse(seen.copy(short = null)))

        val route = Maneuvers.route(RouteNotices.parse(notice)!!)
        assertEquals(listOf(200, 2, "First Street"), route.step!!.let { listOf(it.distance?.meters, it.exit, it.road) })
        assertEquals(listOf(5_600, "10:45", 4_320L), route.arrival!!.let { listOf(it.distance?.meters, it.at, it.seconds) })
    }

    @Test
    fun aCarThatMayNotBeUsedYetIsToldNothing() = runTest {
        val open = MutableStateFlow(false)
        val playing = MediaSession("player", "Player", "Song", Playback.PLAYING, lengthMs = 60_000, played = PlayedTo(10_000, 0, 1f))
        val feed = CarStatusFeed(
            flowOf(MediaSnapshot(MediaConsent.GRANTED, listOf(playing))), flowOf(null), flowOf("maps"), flowOf(null), flowOf(null), open,
            elapsed = { testScheduler.currentTime },
        )
        val told = mutableListOf<CarStatus>()
        backgroundScope.launch { feed.status().collect { told += it } }
        delay(3_500)
        assertEquals(listOf(CarStatus()), told)
        open.value = true
        delay(1_000)
        assertEquals("the time goes on", listOf(13, 14), told.drop(1).map { it.playing?.atSeconds })
        assertEquals(RouteNow(null), told.last().route)
        open.value = false
        delay(100)
        assertEquals(CarStatus(), told.last())
    }
}
