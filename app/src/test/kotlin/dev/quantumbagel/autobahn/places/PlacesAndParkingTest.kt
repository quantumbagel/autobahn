// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.places

import dev.quantumbagel.autobahn.assistant.android.ports.MapApp
import dev.quantumbagel.autobahn.assistant.android.ports.MapLinks
import dev.quantumbagel.autobahn.assistant.port.Avoid
import dev.quantumbagel.autobahn.assistant.port.Here
import dev.quantumbagel.autobahn.assistant.port.NavDestination
import dev.quantumbagel.autobahn.assistant.port.NavigationPort
import dev.quantumbagel.autobahn.assistant.port.NavigationResponse
import dev.quantumbagel.autobahn.assistant.port.NotHere
import dev.quantumbagel.autobahn.assistant.port.ParkedSpot
import dev.quantumbagel.autobahn.assistant.port.PlaceChange
import dev.quantumbagel.autobahn.assistant.port.PlaceRole
import dev.quantumbagel.autobahn.assistant.port.RouteEnd
import dev.quantumbagel.autobahn.assistant.port.RouteLook
import dev.quantumbagel.autobahn.assistant.port.SavedPlace
import dev.quantumbagel.autobahn.assistant.port.Way
import dev.quantumbagel.autobahn.talk.KeptPlaces
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import dev.quantumbagel.autobahn.vehicle.policy.DrivingReason
import dev.quantumbagel.autobahn.vehicle.policy.ParkBasis
import java.io.IOException
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the person could lose or be misled about: their places, their route, and where the car stands. */
class PlacesAndParkingTest {
    private object NoMaps : NavigationPort {
        override val available = false
        override suspend fun navigate(destination: NavDestination, preview: Boolean) = NavigationResponse.Unavailable("no app")
    }

    @Test
    fun aPlaceIsLostOnlyIfItIsStillTheOneThatWasNamed() = runTest {
        val home = Place("Home", saved = true, address = "1 Main Street", pin = PlacePin.HOME)
        val stored = listOf(home, Place("Gym", saved = true, address = "2 Main Street"), Place("Cafe"))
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

        val gym = kept.list()[1]
        assertEquals(PlaceChange.TAKEN, kept.rename(gym, "home"))
        assertEquals(PlaceChange.DONE, kept.rename(gym, "Climbing"))
        assertEquals("2 Main Street", kept.list()[1].address)
        assertEquals("it has another name now", PlaceChange.GONE, kept.forget(gym))
        broken = true
        assertEquals(PlaceChange.NOT_STORED, kept.forget(kept.list()[1]))
        assertEquals("as it was", 2, kept.list().size)
        broken = false
        assertEquals(listOf("Cafe"), kept.recent().map { it.name })
        assertEquals(PlaceChange.DONE, kept.clearRecent())
        assertEquals(listOf("Home", "Climbing"), disk.now.map { it.label })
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

        ahead.update("k", "com.google.android.apps.maps", notice, exit = { true })
        assertEquals("the button was pressed, the route stays", RouteEnd.Told("Maps"), routes.end())
        ahead.update("k", "com.google.android.apps.maps", notice, exit = { ahead.end("k"); true })
        assertEquals(RouteEnd.Ended("Maps"), routes.end())
        assertNull("over", routes.trip())

        // A new route in the same app: the old one's notification goes first.
        ahead.update("k", "com.google.android.apps.maps", notice)
        ahead.started("com.google.android.apps.maps", NavDestination(null, "Work", null, null, null))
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

    @Test
    fun theSpotIsNotedInParkOrAtTheEndAndAWrongOneIsNeverToldAsRight() = runTest {
        var allowed = true
        val store = object : ParkingStore {
            override var spot: ParkedSpot? = null
        }
        val car = MutableStateFlow(false)
        val decision = MutableStateFlow<DrivingDecision>(DrivingDecision.OffTrip)
        var position: Here = Here.At(40.0, -83.0, 5.0, 1)
        val looks = ArrayList<Boolean>()
        val parking = Parking(store, StandardTestDispatcher(testScheduler), { allowed }) { car.value }
        backgroundScope.launch { ParkingWatch(parking, car, decision) { ending -> looks += ending; position }.follow() }
        val park = DrivingDecision.VerifiedPark(ParkBasis.TRUSTED_GEAR_PARK)
        fun now(connected: Boolean, d: DrivingDecision, ms: Long = 5_000) {
            car.value = connected
            decision.value = d
            advanceTimeBy(ms)
            runCurrent()
        }
        now(true, park)
        assertTrue("it only stood there", looks.isEmpty())
        now(true, DrivingDecision.Driving(DrivingReason.SPEED_ABOVE_ZERO))
        now(true, park, ms = 500)
        now(true, DrivingDecision.Driving(DrivingReason.GEAR_NOT_PARK))
        assertTrue("through Park to another gear", looks.isEmpty())
        now(true, park)
        assertEquals(listOf(false), looks)
        now(false, DrivingDecision.OffTrip)
        assertEquals("known already", listOf(false), looks)
        assertTrue(store.spot!!.sure && !store.spot!!.movedOn)

        now(true, DrivingDecision.Driving(DrivingReason.SPEED_ABOVE_ZERO))
        assertTrue("it is not there any more", store.spot!!.movedOn)
        position = Here.Unknown(NotHere.NO_FIX)
        now(false, DrivingDecision.OffTrip)
        assertTrue("and nobody knows where it is", store.spot!!.movedOn)

        now(true, DrivingDecision.Driving(DrivingReason.SPEED_ABOVE_ZERO))
        position = Here.At(41.0, -83.0, 5.0, 2)
        now(false, DrivingDecision.OffTrip)
        assertEquals(41.0 to false, store.spot!!.let { it.latitude to it.sure })
        allowed = false
        looks.clear()
        now(true, DrivingDecision.Driving(DrivingReason.SPEED_ABOVE_ZERO))
        assertNull("taken back, nothing stays", store.spot)
        now(true, park)
        assertFalse(looks.any())
    }
}
