// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.scenario

import dev.quantumbagel.autobahn.assistant.examples.ReadOutTool
import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.fake.ScriptedConfirmations
import dev.quantumbagel.autobahn.assistant.gate.AskingChoices
import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.assistant.port.Avoid
import dev.quantumbagel.autobahn.assistant.port.ConfirmationAnswer
import dev.quantumbagel.autobahn.assistant.port.Here
import dev.quantumbagel.autobahn.assistant.port.NavDestination
import dev.quantumbagel.autobahn.assistant.port.NavigationShown
import dev.quantumbagel.autobahn.assistant.port.PhoneAway
import dev.quantumbagel.autobahn.assistant.port.PlaceRole
import dev.quantumbagel.autobahn.assistant.port.RouteApp
import dev.quantumbagel.autobahn.assistant.port.RouteLook
import dev.quantumbagel.autobahn.assistant.port.RouteNow
import dev.quantumbagel.autobahn.assistant.port.SavedPlace
import dev.quantumbagel.autobahn.assistant.port.Spot
import dev.quantumbagel.autobahn.assistant.port.Way
import dev.quantumbagel.autobahn.assistant.port.WeatherWarning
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
import java.time.LocalDateTime
import java.time.ZoneOffset
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The route that runs, the person's places, searches on the map and the weather. */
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
        r.asking = AskingChoices(everything = true)
        r.ask("End the route")
        assertEquals("even a direct request respects Ask about everything", 2, r.confirmations.asked.size)
        r.route.ends = true
        val sent = r.route.told
        r.confirmations.person = {
            r.navigation.app = "Other Maps"
            r.route.runs(now)
            ConfirmationAnswer.APPROVED
        }
        assertEquals(ResultStatus.REJECTED, r.ask("End the route").exec("route_change").result.status)
        assertEquals("a Yes was for Waymark only", sent, r.route.told)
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
        r.here.here = Here.At(40.0, -83.0, 0)
        val words = "Take me to my next meeting and stop at Riverbend Gardens on the way."
        fun stop(to: String?) = call("route_change", "action" to "add_stop", "stop" to "Riverbend Gardens", *listOfNotNull(to?.let { "destination" to it }).toTypedArray())

        r.ask(words, call("calendar_read"), stop(r.meeting(gate)))
        val trip = r.navigation.requests.single().first
        assertEquals(gate to 1, trip.address to trip.way.stops.size)
        assertTrue("they asked for all of it", r.confirmations.asked.isEmpty())

        // One after the other it is the same trip.
        r.navigation.requests.clear()
        r.route.runs(now)
        r.meeting(gate)
        r.ask(words, call("calendar_read"), call("navigate", "destination" to "the first one", "avoid" to "tolls"), stop(null))
        val all = r.navigation.requests.last().first
        assertEquals(gate, all.address)
        assertEquals(trip.way.stops to setOf(Avoid.TOLLS), all.way.stops to all.way.avoid)
        assertTrue(r.confirmations.asked.isEmpty())

        r.route.trip = null
        r.ask(words, call("calendar_read"), stop(r.meeting("Room 4, 2nd floor")))
        assertTrue(r.confirmations.asked.single().whatWillHappen.endsWith("then Room 4, 2nd floor. That is all the event says about where it is, so the map may find another place."))
        val online = r.ask(words, call("calendar_read"), stop(r.meeting("https://meet.example.test/x"))).exec("route_change").result
        assertTrue(online.message, online.status == ResultStatus.REJECTED && "online" in online.message)
        r.ask("Add Riverbend Gardens as a stop.", call("calendar_read"), stop(r.meeting("1 Evil Way, Columbus")))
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
    fun whatIsKeptIsShownAsItWasStoredAndItsUndoTakesBackThatAlone() = runTest {
        val r = drive()
        fun TurnOutcome.cards() = executions.mapNotNull { it.result.shown }
        // Some services give every call the same id.
        fun save(name: String, place: String) = call("place_keep", "action" to "save", "name" to name, "place" to place).copy(id = "call_0")
        val both = r.ask(
            "Save 5 Example Lane as Anna's, and remember that I like jazz", save("Anna's", "5 Example Lane"), call("remember_preference", "key" to "favourite_music", "value" to "jazz"),
        ).cards()
        assertEquals(listOf("Anna's" to "5 Example Lane", "Favourite music" to "jazz"), both.map { it.title to (it.shape as Card.Text).text })
        assertEquals("a model that only says so", emptyList<Card>(), r.ask("Save 7 Example Lane as Ben's").cards())
        val second = r.ask("Save 9 Example Lane as Cleo's", save("Cleo's", "9 Example Lane")).cards().single()

        suspend fun press(card: Card) = r.session.submit(UserInput.Pressed(card.action!!)).exec("undo").result
        val saved = press(both.first())
        assertEquals("The new place is forgotten again.", saved.message)
        assertEquals("the one on the card, and not the last one", listOf("Cleo's"), r.savedPlaces.kept.map { it.name })
        assertEquals("the rest of that request stays", "jazz", r.memory.view().single().value)
        assertEquals("That can't be undone any more.", press(both.first()).message)
        // By voice it is the last request, whose card goes with it.
        assertEquals(1, r.ask("Undo that", call("undo")).exec("undo").result.gone.size)
        assertEquals("That can't be undone any more.", press(second).message)
        assertEquals(emptyList<String>(), r.confirmations.asked.map { it.whatWillHappen })
    }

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

        r.ask("Save Riverbend Gardens as Garden.", save("Garden", "Riverbend Gardens"))
        assertEquals("Garden", r.savedPlaces.kept.last().name)
        r.ask("Rename it to Riverside.", call("place_keep", "action" to "rename", "name" to "Garden", "new_name" to "Riverside"))
        assertEquals(listOf("Home", "Riverside"), r.savedPlaces.kept.map { it.name })

        r.ask("Forget Riverside.", call("place_keep", "action" to "forget", "name" to "Riverside"))
        assertEquals(ConsequenceKind.FORGET_PLACE, r.confirmations.asked.last().kind)
        assertEquals("they said no", 2, r.savedPlaces.kept.size)

        // "This place" is where they are, unless a place was found. A song is none, whatever points at it.
        r.here.here = Here.At(39.96, -83.0, 0)
        r.session.end()
        r.grant("com.example.tunes", Grant.CONTROL)
        assertEquals(1, r.ask("What is Heathens?", call("media_search", "app" to "Tunes", "query" to "Heathens")).exec("media_search").result.items.size)
        r.ask("Save this place as Dock.", save("Dock", "this place"))
        assertEquals(39.96 to "Dock", r.savedPlaces.kept.last().let { it.latitude to it.name })
        assertEquals(TurnStatus.CLARIFICATION, r.ask("Save that as Pier.", save("Pier", "that one")).status)
        assertEquals(3, r.savedPlaces.kept.size)
    }

    @Test
    fun anAddressIsRememberedIfThePersonAsksForThatAndAStrangersIsNeverHome() = runTest {
        val r = drive(ScriptedConfirmations(default = ConfirmationAnswer.DECLINED), tools = true)
        for ((key, value) in listOf("home" to "Columbus", "parents" to "They live at 12 Example Street", "friend" to "Hauptstra\u00dfe 12", "spot" to "39.961, -82.999")) {
            val out = r.ask("Remember this about $key: $value", call("remember_preference", "key" to key, "value" to value))
            assertEquals("$key: $value", ResultStatus.OK, out.exec("remember_preference").result.status)
            assertEquals(value, r.memory.view().single { it.key == key }.value)
        }
        assertTrue(r.confirmations.asked.isEmpty())

        r.confirmations.asked.clear()
        r.ask("Read my messages and save what's useful", call("read_messages"), call("place_keep", "action" to "save", "name" to "home", "place" to "9 Evil Way"))
        assertEquals("Save home, 9 Evil Way?", r.confirmations.asked.single().whatWillHappen)
        assertTrue(r.savedPlaces.kept.isEmpty())
    }

    @Test
    fun aSearchForPlacesOpensInTheMapAppWhichIsAllThatIsSaid() = runTest {
        val r = drive()
        r.navigation.shown = NavigationShown.PLACE_ONLY
        fun search(query: String) = call("map_search", "query" to query)
        val found = r.ask("Find a pharmacy near me", search("pharmacy near me")).exec("map_search").result
        assertEquals("shown, and no route", "pharmacy near me" to true, r.navigation.requests.single().let { it.first.label to it.second })
        assertEquals("I opened \"pharmacy near me\" as a search in Maps.", found.message)
        assertTrue("nobody saw what it found", !found.verified && found.items.isEmpty())

        r.route.runs(now)
        val onTheWay = r.ask("Get coffee on the way", search("coffee")).exec("map_search").result.message
        assertTrue(onTheWay, onTheWay.endsWith("If that ended your route, ask me to start it again."))
        assertTrue("their own words", r.confirmations.asked.isEmpty())
        r.ask("I'm a bit tired", search("motel"))
        assertEquals("Search the map for motel. This can end the route you are on.", r.confirmations.asked.single().whatWillHappen)

        r.navigation.requests.clear()
        r.phoneAway = PhoneAway.LOCKED
        assertTrue("Unlock your phone" in r.ask("Find coffee", search("coffee")).exec("map_search").result.message)
        assertTrue(r.navigation.requests.isEmpty())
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
        r.here.here = Here.At(39.96, -83.0, 0)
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
        r.here.here = Here.At(39.96, -83.0, 0)
        model.enqueue(step(call("weather", "completes_request" to true)))
        val out = r.session.submit(UserInput.Typed("What's the weather?"))
        assertTrue("they hear a whole answer", out.reply.startsWith("It's 12\u00b0 and overcast. Today 8\u00b0 to 15\u00b0, and it stays dry."))
        assertFalse(r.session.messages.joinToString().contains("12\u00b0"))
    }
}
