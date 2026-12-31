// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.scenario

import dev.quantumbagel.autobahn.assistant.examples.ReadOutTool
import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.fake.ScriptedConfirmations
import dev.quantumbagel.autobahn.assistant.gate.AskingChoices
import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.assistant.port.Avoid
import dev.quantumbagel.autobahn.assistant.port.ConfirmationAnswer
import dev.quantumbagel.autobahn.assistant.port.DayHours
import dev.quantumbagel.autobahn.assistant.port.Here
import dev.quantumbagel.autobahn.assistant.port.NavDestination
import dev.quantumbagel.autobahn.assistant.port.NavigationShown
import dev.quantumbagel.autobahn.assistant.port.OpenInterval
import dev.quantumbagel.autobahn.assistant.port.ParkedSpot
import dev.quantumbagel.autobahn.assistant.port.PhoneAway
import dev.quantumbagel.autobahn.assistant.port.PlaceRecord
import dev.quantumbagel.autobahn.assistant.port.PlaceRole
import dev.quantumbagel.autobahn.assistant.port.RouteApp
import dev.quantumbagel.autobahn.assistant.port.RouteLook
import dev.quantumbagel.autobahn.assistant.port.RouteNow
import dev.quantumbagel.autobahn.assistant.port.SavedPlace
import dev.quantumbagel.autobahn.assistant.port.Spot
import dev.quantumbagel.autobahn.assistant.port.Way
import dev.quantumbagel.autobahn.assistant.port.WeatherWarning
import dev.quantumbagel.autobahn.assistant.port.WeeklyHours
import dev.quantumbagel.autobahn.assistant.provider.Move
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.session.TurnOutcome
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.support.call
import dev.quantumbagel.autobahn.assistant.support.exec
import dev.quantumbagel.autobahn.assistant.support.rig
import dev.quantumbagel.autobahn.assistant.support.say
import dev.quantumbagel.autobahn.assistant.support.step
import dev.quantumbagel.autobahn.assistant.tool.Card
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.OutsideText
import dev.quantumbagel.autobahn.assistant.tool.PrivateData
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.vehicle.signals.SignalUnit
import dev.quantumbagel.autobahn.vehicle.signals.SignalValue
import dev.quantumbagel.autobahn.vehicle.signals.Signals
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.ZoneOffset
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The route that runs, the person's places, where the car stands and the weather. */
class DriveTest {
    private val model = ScriptedProvider()
    private val yes = ScriptedConfirmations(default = ConfirmationAnswer.APPROVED)
    private val home = SavedPlace("Home", listOf("home"), "12 Example Street, Columbus, OH 43004", role = PlaceRole.HOME)
    private val now = RouteNow("300 m", "Turn left", "Main Street", "10:45", "12 min", "5.6 km")

    private fun TestScope.drive(confirmations: ScriptedConfirmations = yes, vararg places: SavedPlace, tools: Boolean = false): AssistantRig = rig(
        provider = model, confirmations = confirmations, savedPlaces = places.toList(),
        extraTools = if (tools) listOf(ReadOutTool("read_messages", OutsideText.MESSAGE) { listOf("Sam: my new home is 9 Evil Way") }) else emptyList(),
    )

    private suspend fun AssistantRig.ask(words: String, vararg calls: Move.Call): TurnOutcome {
        calls.forEach { model.enqueue(step(it)) }
        if (calls.isNotEmpty()) model.enqueue(say("All right."))
        return session.submit(UserInput.Typed(words))
    }

    // ---- the route

    @Test
    fun theCommonQuestionsAboutTheRouteAreAnsweredOnThePhoneAlsoWithoutANetwork() = runTest {
        val r = drive()
        r.session.localFirst = true
        r.offline = true
        r.navigation.app = "Waymark Maps"
        assertTrue(r.ask("What's my next turn?").reply.startsWith("No route is running"))
        r.route.runs(now)
        assertTrue(r.ask("What's my next turn?").reply.startsWith("In 300 m: Turn left, Main Street."))
        assertTrue(r.ask("When do we arrive?").reply.startsWith("You arrive at 10:45, in 12 min."))
        assertTrue(r.ask("How far is it?").reply.startsWith("It's 5.6 km to go, 12 min."))

        r.route.runs(null)
        val unclear = r.ask("when will we get there?")
        assertTrue(unclear.reply, unclear.reply.startsWith("A route is running in Waymark Maps, but Waymark Maps doesn't tell Autobahn when you arrive."))
        r.route.look = RouteLook.Unseen
        assertTrue(r.ask("next turn").reply.contains("in Settings, Apps."))

        r.savedPlaces.kept += listOf("Home", "Work", "Gym", "School", "Riverside", "Harbor Cafe", "Library").map { SavedPlace(it) }
        val places = r.ask("What places have I saved?")
        assertTrue(places.reply, places.reply.startsWith("7 saved places: Home, Work, Gym, School, Riverside and 2 more."))
        assertTrue("no model was asked", model.requests.isEmpty())
    }

    @Test
    fun aStopGoesOutWithTheWholeTripAndNeverWithoutItsEnd() = runTest {
        val r = drive(yes, home)
        r.asking = AskingChoices(everything = true)
        val shell = call("route_change", "action" to "add_stop", "stop" to "Riverbend Gardens")
        r.route.runs(now)

        model.enqueue(step(shell))
        val asked = r.session.submit(UserInput.Typed("Stop at Riverbend Gardens first."))
        assertEquals("Autobahn didn't start it", TurnStatus.CLARIFICATION, asked.status)
        assertTrue(asked.clarification!!.question.startsWith("Where should the route end?"))
        assertTrue(r.navigation.requests.isEmpty() && r.confirmations.asked.isEmpty())

        r.ask("Home.", call("route_change", "action" to "add_stop", "stop" to "Riverbend Gardens", "destination" to "home"))
        assertEquals("Start the route again, to Riverbend Gardens, then home.", r.confirmations.asked.single().whatWillHappen)
        val sent = r.navigation.requests.single().first
        assertEquals(home.address, sent.label)
        assertEquals(listOf("Riverbend Gardens"), sent.way.stops.map { it.label })

        // Autobahn knows a route it started, with the stops that are on it.
        r.route.runs(now, sent)
        r.ask("Avoid tolls and add the zoo.", call("route_change", "action" to "add_stop", "stop" to "Columbus Zoo", "avoid" to "tolls"))
        val again = r.navigation.requests.last().first
        assertEquals(listOf("Columbus Zoo", "Riverbend Gardens"), again.way.stops.map { it.label })
        assertEquals(setOf(Avoid.TOLLS) to home.address, again.way.avoid to again.label)
        assertTrue(r.confirmations.asked.last().whatWillHappen.endsWith("then ${home.address}, without tolls."))

        val kind = r.ask("Add a gas station.", call("route_change", "action" to "add_stop", "stop" to "a gas station"))
        assertEquals("a map app would take that for a name", ResultStatus.REJECTED, kind.exec("route_change").result.status)
        r.route.apps = listOf(RouteApp("com.example.other", "Otherway"))
        val not = r.ask("Stop at the zoo.", shell).exec("route_change").result
        assertEquals(ResultStatus.UNSUPPORTED, not.status)
        assertTrue(not.message, "Otherway doesn't take stops" in not.message)
        assertEquals("nobody is asked about what can't be done", 2, r.confirmations.asked.size)
        assertEquals(2, r.navigation.requests.size)

        // By default a route just changes. Then all of it is said.
        r.route.runs(now, sent)
        r.asking = AskingChoices()
        r.route.apps = listOf(RouteApp("com.example.waymark", "Waymark Maps", stops = 9))
        val told = r.ask("Stop at the zoo first.", call("route_change", "action" to "add_stop", "stop" to "the zoo")).exec("route_change").result
        assertEquals("Sent to Maps: the zoo, then Riverbend Gardens, then ${home.address}.", told.message)
        assertEquals(2, r.confirmations.asked.size)
    }

    @Test
    fun aRouteIsSaidToHaveEndedOnlyOnceItHas() = runTest {
        val r = drive(yes, tools = true)
        r.session.localFirst = true
        r.navigation.app = "Waymark Maps"
        r.route.runs(now)
        assertEquals("The route in Waymark Maps has ended.", r.ask("Stop navigation.").reply)
        assertTrue("they asked for exactly that", r.confirmations.asked.isEmpty())

        r.route.runs(now)
        r.route.ends = false
        assertTrue(r.ask("End the route").reply.contains("it still shows one"))
        r.route.ends = null
        assertTrue(r.ask("cancel the navigation").reply.contains("End it in Waymark Maps's window"))
        r.ask("read my messages", call("read_messages"), call("route_change", "action" to "end"))
        assertEquals("somebody else may want that", ConsequenceKind.END_ROUTE, r.confirmations.asked.single().kind)
    }

    private val gate = "500 Example Parkway, Columbus"

    /** What a model calls it that read the list before the newest one. */
    private fun AssistantRig.meeting(place: String?): String {
        calendar.events.clear()
        calendar.zone = ZoneOffset.UTC
        return calendar.put("Site visit", LocalDateTime.of(1970, 1, 3, 9, 0), place = place).let { "event:${it.id}:${it.startMs}" }
    }

    @Test
    fun aMeetingAndAStopOnTheWayThereAreOneTrip() = runTest {
        val r = drive()
        r.here.here = Here.At(40.0, -83.0, 900.0, 0)
        val words = "Take me to my next meeting and stop at a garden on the way."
        val garden = call("places_search", "query" to "garden", "on_route" to true)
        fun stop(to: String?) = call("route_change", "action" to "add_stop", "stop" to "the first one", *listOfNotNull(to?.let { "destination" to it }).toTypedArray())

        r.ask(words, call("calendar_read"), garden, stop(r.meeting(gate)))
        val trip = r.navigation.requests.single().first
        assertEquals(gate to 1, trip.address to trip.way.stops.size)
        assertTrue("they asked for all of it", r.confirmations.asked.isEmpty())

        // One after the other it is the same trip.
        r.navigation.requests.clear()
        r.route.runs(now)
        r.meeting(gate)
        r.ask(words, call("calendar_read"), call("navigate", "destination" to "the first one", "avoid" to "tolls"), garden, stop(null))
        val all = r.navigation.requests.last().first
        assertEquals(gate, all.address)
        assertEquals(trip.way.stops to setOf(Avoid.TOLLS), all.way.stops to all.way.avoid)
        assertTrue(r.confirmations.asked.isEmpty())

        r.route.trip = null
        r.ask(words, call("calendar_read"), garden, stop(r.meeting("Room 4, 2nd floor")))
        assertTrue(r.confirmations.asked.single().whatWillHappen.endsWith("then Room 4, 2nd floor. That is all the event says about where it is, so the map may find another place."))
        val online = r.ask(words, call("calendar_read"), garden, stop(r.meeting("https://meet.example.test/x"))).exec("route_change").result
        assertTrue(online.message, online.status == ResultStatus.REJECTED && "online" in online.message)
        r.ask("Add the first garden as a stop.", call("calendar_read"), garden, stop(r.meeting("1 Evil Way, Columbus")))
        assertEquals("nobody spoke of an event", 2, r.confirmations.asked.size)
    }

    @Test
    fun undoBringsTheRouteFromBeforeBackWhereItsEndIsKnown() = runTest {
        val r = drive(yes, home)
        val lake = NavDestination(null, "Lake", "Lake", null, null, Way(listOf(NavDestination(null, "Zoo", "Zoo", null, null))))
        val shell = call("route_change", "action" to "add_stop", "stop" to "Riverbend Gardens")
        suspend fun undone() = r.ask("Undo that", call("undo")).exec("undo").result.message
        r.route.runs(now, lake)
        r.ask("Take me home and stop at Riverbend Gardens on the way.", call("navigate", "place" to "home"), shell)
        assertEquals(2, r.navigation.requests.size)
        assertEquals("Your map app has the route from before again.", undone())
        assertEquals("one request, one way back", listOf(lake), r.navigation.requests.drop(2).map { it.first })

        r.ask("Stop navigation, please, all of it", call("route_change", "action" to "end"))
        assertEquals(RouteLook.None, r.route.look)
        undone()
        assertEquals(lake, r.navigation.requests.last().first)

        r.route.runs(now)
        r.ask("Take me home.", call("navigate", "place" to "home"))
        assertTrue("so it says why not", "didn't start it" in undone())
        r.ask("Take me home.", call("navigate", "place" to "home"))
        r.route.runs(now, lake)
        assertTrue("they went on by hand", "another one now" in undone())

        r.navigation.routeRunning = false
        r.route.trip = null
        r.ask("Take me home.", call("navigate", "place" to "home"))
        r.route.runs(now, r.route.trip)
        assertEquals("none ran before", "The route has ended.", undone())
    }

    @Test
    fun theMapAppForRoutesCanBeChosenSaidAndTakenBack() = runTest {
        val r = drive()
        r.route.apps += RouteApp("com.example.other", "Otherway")
        r.offline = true
        assertTrue(r.ask("Use other way for routes").reply.startsWith("Routes open in Otherway from now on."))
        r.offline = false
        r.ask("which one is it?", call("map_app"))
        assertEquals("Otherway", r.route.chosen?.label)
        val unknown = r.ask("use Nowhere for navigation", call("map_app", "app" to "Nowhere")).exec("map_app").result
        assertTrue(unknown.message, unknown.message.startsWith("There is no map app called \"Nowhere\" on this phone. Here are: Waymark Maps, Otherway."))
        r.ask("let my phone decide again", call("map_app", "app" to "automatic"))
        assertEquals(null, r.route.chosen)
        r.ask("no, take that back", call("undo"))
        assertEquals("Otherway", r.route.chosen?.label)
    }

    // ---- places

    @Test
    fun aPlaceIsSavedCorrectedRenamedAndForgottenAndNothingSavedIsLostUnasked() = runTest {
        val r = drive(ScriptedConfirmations(default = ConfirmationAnswer.DECLINED))
        fun save(name: String, place: String) = call("place_keep", "action" to "save", "name" to name, "place" to place)
        val old = "12 Example Street, Columbus"
        r.ask("Home is $old.", save("home", old))
        assertTrue("new, and their own words", r.confirmations.asked.isEmpty())
        assertEquals(old to PlaceRole.HOME, r.savedPlaces.kept.single().let { it.address to it.role })
        assertEquals("The new place is forgotten again.", r.ask("Undo that", call("undo")).exec("undo").result.message)
        assertTrue(r.savedPlaces.kept.isEmpty())
        r.ask("Home is $old.", save("home", old))

        r.ask("My home is 500 Example Parkway.", save("Home", "500 Example Parkway"))
        assertEquals("Save Home, 500 Example Parkway? This replaces home, $old, which can't be brought back.", r.confirmations.asked.single().whatWillHappen)
        assertEquals("they said no", old, r.savedPlaces.kept.single().address)
        r.confirmations.answer(ConfirmationAnswer.APPROVED)
        r.ask("Yes, my home is 500 Example Parkway.", save("Home", "500 Example Parkway"))
        assertEquals("500 Example Parkway", r.savedPlaces.kept.single().address)

        // A found place, by "this".
        r.ask("Find a botanical garden in Columbus", call("places_search", "query" to "garden", "near" to "Columbus"))
        r.ask("Save the first one as Garden.", save("Garden", "the first one"))
        assertEquals("Garden", r.savedPlaces.kept.last().name)
        r.ask("Rename it to Riverside.", call("place_keep", "action" to "rename", "name" to "Garden", "new_name" to "Riverside"))
        assertEquals(listOf("Home", "Riverside"), r.savedPlaces.kept.map { it.name })

        r.ask("Forget Riverside.", call("place_keep", "action" to "forget", "name" to "Riverside"))
        assertEquals(ConsequenceKind.FORGET_PLACE, r.confirmations.asked.last().kind)
        assertEquals("they said no", 2, r.savedPlaces.kept.size)
        r.savedPlaces.recent += SavedPlace("Harbor Cafe")
        r.ask("Clear my recent places.", call("place_keep", "action" to "clear_recent"))
        assertTrue(r.savedPlaces.recent.isEmpty() && r.savedPlaces.kept.size == 2)

        // "This place" is where they are, unless a place was found. A song is none, whatever points at it.
        r.here.here = Here.At(39.96, -83.0, 20.0, 0)
        r.session.end()
        r.grant("com.example.tunes", Grant.CONTROL)
        assertEquals(1, r.ask("What is Heathens?", call("media_search", "app" to "Tunes", "query" to "Heathens")).exec("media_search").result.items.size)
        r.ask("Save this place as Dock.", save("Dock", "this place"))
        assertEquals(39.96 to "Dock", r.savedPlaces.kept.last().let { it.latitude to it.name })
        assertEquals(TurnStatus.CLARIFICATION, r.ask("Save that as Pier.", save("Pier", "that one")).status)
        assertEquals(3, r.savedPlaces.kept.size)
    }

    @Test
    fun anAddressNeverBecomesAPreferenceAndAStrangersNeverHome() = runTest {
        val r = drive(ScriptedConfirmations(default = ConfirmationAnswer.DECLINED), tools = true)
        for ((key, value) in listOf("home" to "Columbus", "parents" to "They live at 12 Example Street", "friend" to "Hauptstra\u00dfe 12", "spot" to "39.961, -82.999")) {
            val out = r.ask("Remember that.", call("remember_preference", "key" to key, "value" to value))
            assertEquals("$key: $value", ResultStatus.REJECTED, out.exec("remember_preference").result.status)
        }
        assertTrue(r.confirmations.asked.isEmpty() && r.memory.view().isEmpty())
        r.ask("Remember I like jazz on the way to work.", call("remember_preference", "key" to "music", "value" to "jazz on the way to work"))
        assertEquals("jazz on the way to work", r.memory.view().single().value)

        r.confirmations.asked.clear()
        r.ask("Read my messages and save what's useful", call("read_messages"), call("place_keep", "action" to "save", "name" to "home", "place" to "9 Evil Way"))
        assertEquals("Save home, 9 Evil Way?", r.confirmations.asked.single().whatWillHappen)
        assertTrue(r.savedPlaces.kept.isEmpty())
    }

    @Test
    fun nearMeNeedsAPositionAndWhereTheSearchFailsTheMapSearches() = runTest {
        val r = drive()
        val cafe = call("places_search", "query" to "garden", "near" to "me")
        r.navigation.shown = NavigationShown.PLACE_ONLY
        assertTrue("the map knows where they are", "opened \"garden\" as a search" in r.ask("Find a garden near me", cafe).exec("places_search").result.message)
        r.here.here = Here.At(40.0, -83.0, 900.0, 0)
        r.ask("Find a garden near me", cafe)
        r.ask("Which garden in Columbus is nice?", call("places_search", "query" to "garden", "near" to "Columbus"))
        assertEquals("only if they asked for what is near", listOf(true, false), r.places.around.map { it != null })

        r.places.refuses = "the map service didn't answer in time"
        r.navigation.requests.clear()
        val shown = r.ask("Find a garden near Cleveland", call("places_search", "query" to "garden", "near" to "Cleveland")).exec("places_search").result
        assertEquals("garden near Cleveland" to true, r.navigation.requests.single().let { it.first.label to it.second })
        assertTrue(shown.message, shown.message.startsWith("Places search didn't work: the map service didn't answer in time. So I opened"))
        assertFalse("nobody saw what it found", shown.verified)
        assertTrue("their own words, and no route to lose", r.confirmations.asked.isEmpty())
        r.route.runs(now)
        val onTheWay = r.ask("Find a garden", call("places_search", "query" to "garden")).exec("places_search").result.message
        assertTrue(onTheWay, onTheWay.endsWith("If that ended your route, ask me to start it again."))
        r.navigation.requests.clear()
        r.phoneAway = PhoneAway.LOCKED
        assertTrue("Unlock your phone" in r.ask("Find a garden", call("places_search", "query" to "garden")).exec("places_search").result.message)
        assertTrue(r.navigation.requests.isEmpty())
    }

    @Test
    fun whatIsNearIsToldWithHowFarAndWhichWayAndTheFirstOneIsWhereTheRouteGoes() = runTest {
        val r = drive()
        r.here.here = Here.At(40.0, -83.0, 50.0, 0)
        fun fuel(name: String, lat: Double, lon: Double, hours: WeeklyHours? = null) =
            PlaceRecord("n-$name", name, "", lat, lon, hours, "https://places.example.test/$name", "gas station")
        val always = WeeklyHours(DayOfWeek.entries.associateWith { DayHours.Open(listOf(OpenInterval(0, 1_440))) })
        r.places.places.clear()
        r.places.places += listOf(fuel("Marathon", 39.995, -83.0), fuel("Shell", 40.0, -82.98), fuel("BP", 40.02, -83.0))
        val near = call("places_search", "query" to "gas station", "near" to "me")
        val found = r.ask("Find a gas station near me", near).exec("places_search").result
        assertEquals("The nearest is Marathon, about 550 m south. Then Shell, about 1.7 km east, and BP, about 2.2 km north.", found.message)
        assertEquals("550 m south \u00b7 hours unknown", (found.shown!!.shape as Card.Rows).rows.first().detail)
        r.ask("Take me to the first one.", call("navigate", "destination" to "the first one"))
        assertEquals("Marathon" to 39.995, r.navigation.requests.single().first.let { it.label to it.latitude })

        val open = call("places_search", "query" to "gas station", "near" to "me", "open_on" to "now")
        val unsure = r.ask("Find a gas station that's open", open).exec("places_search").result
        assertEquals("they can still be chosen", 3 to ResultStatus.OK, unsure.items.size to unsure.status)
        assertTrue(unsure.message, unsure.message.endsWith(" I don't know their hours."))
        r.places.places[1] = fuel("Shell", 40.0, -82.98, always)
        assertTrue(r.ask("Which is open now?", open).exec("places_search").result.message.startsWith("The nearest open now is Shell, about 1.7 km east."))

        r.route.runs(null, NavDestination(null, "Lake", null, 41.0, -83.0))
        r.ask("Get gas on the way", call("places_search", "query" to "gas station", "on_route" to true))
        assertEquals("the search knows where they go", "Lake", r.places.towards?.label)
        r.places.refuses = "it was too busy"
        val shown = r.ask("Find a gas station near me", near).exec("places_search").result.message
        assertTrue(shown, shown.startsWith("Places search didn't work: it was too busy. So I opened \"gas station\" as a search in Maps."))
    }

    // ---- the parked car

    @Test
    fun whereTheCarIsParkedIsToldWithWhatIsNotKnown() = runTest {
        val r = drive()
        r.session.localFirst = true
        r.parked.on = false
        assertTrue(r.ask("Where did I park?").reply.contains("may not remember where you park yet"))
        r.parked.on = true
        assertTrue(r.ask("Where did I park?").reply.startsWith("No parking spot is known yet."))

        r.parked.spot = ParkedSpot(40.0, -83.0, 8.0, atMs = 0, sure = true)
        r.here.here = Here.At(40.003, -83.0, 20.0, 0)
        val told = r.ask("where's my car?").reply
        assertTrue(told, told.endsWith("about 350 m from here."))
        r.parked.spot = r.parked.spot!!.copy(movedOn = true)
        assertTrue(r.ask("where is my car").reply.startsWith("I don't know where your car is now."))

        r.ask("Take me to my car.", call("parked_car", "action" to "go"))
        val way = r.navigation.requests.single().first
        assertTrue(way.way.onFoot && way.latitude == 40.0)

        r.memory.remember("parking_permit", "in the glove box")
        r.memory.remember("parking_spot", "level 3, row B")
        r.ask("Forget my parking spot.", call("parked_car", "action" to "forget"))
        assertEquals("what they said about it, too, and nothing else", null to listOf("parking_permit"), r.parked.spot to r.memory.view().map { it.key })
    }

    // ---- the weather

    @Test
    fun theWeatherAnswersWhatWasAskedAndWhereNobodyChecksForWarningsItSaysSo() = runTest {
        val r = drive(yes, home)
        r.weather.towns["columbus, oh"] = listOf(Spot("Columbus, Ohio", 39.96, -83.0))
        r.weather.towns["columbus, ohio"] = r.weather.towns.getValue("columbus, oh")
        suspend fun told(words: String, vararg args: Pair<String, Any?>) = r.ask(words, call("weather", *args)).exec("weather").result.message

        assertEquals("No, no rain in Columbus, Ohio tonight.", told("Will it rain in Columbus tonight?", "place" to "Columbus Ohio", "when" to "tonight", "about" to "rain"))
        r.weather.rain = { if (it in 3..4) 80 else 10 }
        assertEquals("Yes, from about 03:00 in Columbus, Ohio.", told("Will it rain tonight?", "place" to "Columbus, Ohio", "when" to "tonight", "about" to "rain"))
        assertTrue(told("Do I need a jacket at home?", "place" to "home", "about" to "clothes").startsWith("A light jacket is a good idea: it feels like 10\u00b0 at Home today."))
        assertFalse("the street stays on the phone", r.weather.sent.any { "Example" in it })

        assertTrue("where they are isn't known", told("What's the weather?").endsWith("Or name a town."))
        r.here.here = Here.At(39.96, -83.0, 900.0, 0)
        assertEquals("There are no official warnings now.", told("Any warnings?", "about" to "warnings"))
        r.weather.warnings = listOf(WeatherWarning("Winter Storm Warning", severe = true, fromMs = null, untilMs = null))
        assertTrue("a storm is told whatever was asked", told("Is it windy?", "about" to "wind").endsWith("Official warning: Winter Storm Warning."))
        r.weather.warnings = null
        assertEquals(
            "I only get official warnings for the US. The country's weather service has them, and many are at severeweather.wmo.int.", told("Any warnings?", "about" to "warnings"),
        )

        // On the way to somewhere, both ends count.
        r.route.runs(now, NavDestination(null, "Lake", "Lake", 41.5, -81.7))
        assertTrue(told("How's the weather?").endsWith("At your destination: 12\u00b0 now, rain from about 03:00."))
        r.weather.available = false
        assertEquals("I couldn't get the weather. No connection.", told("How's the weather?"))
        // The car knows how cold it is, but not whether it rains.
        r.park()
        r.reading(Signals.OUTSIDE_TEMP, SignalValue.Numeric(4.0, SignalUnit.CELSIUS))
        assertTrue(told("How cold is it?", "about" to "temperature").startsWith("It's 4 °C outside, as your car measures it."))
        assertEquals("I couldn't get the weather. No connection.", told("Will it rain?", "about" to "rain"))
    }

    @Test
    fun theWeatherAtAnEventIsForItsTownAndItsDay() = runTest {
        val r = drive()
        r.weather.towns["springfield, il"] = listOf(Spot("Springfield, Illinois", 39.8, -89.6))
        val place = "Dental Arts, 12 Main Street, Springfield, IL 62701"
        val words = "Will it rain at my dentist appointment?"
        suspend fun told(vararg args: Pair<String, Any?>) = r.ask(words, call("calendar_read", "about" to "visit"), call("weather", "about" to "rain", *args)).exec("weather").result.message
        r.meeting(place)
        assertEquals("No, no rain in Springfield, Illinois on Saturday.", told("at" to "the first one"))
        told("place" to place)
        assertTrue("the street stays on the phone", r.weather.sent.none { "Main" in it || "Dental" in it })
        r.confirmations.asked.clear()
        r.calendar.put("Site visit", LocalDateTime.of(1970, 1, 20, 9, 0), place = place).let { late -> r.calendar.events.retainAll { it == late } }
        assertEquals("not next Tuesday's", "The forecast doesn't reach that far.", told("at" to "the first one"))
        r.meeting("Zoom")
        assertTrue(told("at" to "the first one").startsWith("That event doesn't say where it is."))
        assertTrue(r.confirmations.asked.isEmpty())
    }

    @Test
    fun withWhereYouAreKeptOnThePhoneTheServiceLearnsNothingOfTheWeather() = runTest {
        val r = drive()
        r.kept = setOf(PrivateData.LOCATION)
        r.here.here = Here.At(39.96, -83.0, 900.0, 0)
        model.enqueue(step(call("weather", "completes_request" to true)))
        val out = r.session.submit(UserInput.Typed("What's the weather?"))
        assertTrue("they hear a whole answer", out.reply.startsWith("It's 12\u00b0 and overcast. Today 8\u00b0 to 15\u00b0, and it stays dry."))
        assertFalse(r.session.messages.joinToString().contains("12\u00b0"))
    }
}
