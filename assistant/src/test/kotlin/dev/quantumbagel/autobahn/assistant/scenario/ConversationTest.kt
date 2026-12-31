// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.scenario

import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.assistant.metrics.Counter
import dev.quantumbagel.autobahn.assistant.port.AppKind
import dev.quantumbagel.autobahn.assistant.port.InstalledApp
import dev.quantumbagel.autobahn.assistant.port.MediaItem
import dev.quantumbagel.autobahn.assistant.port.MediaKind
import dev.quantumbagel.autobahn.assistant.port.PlaybackState
import dev.quantumbagel.autobahn.assistant.port.PlaybackStatus
import dev.quantumbagel.autobahn.assistant.port.SavedPlace
import dev.quantumbagel.autobahn.assistant.provider.ModelMessage
import dev.quantumbagel.autobahn.assistant.provider.Move
import dev.quantumbagel.autobahn.assistant.provider.ScriptStep
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.select.SelectedBy
import dev.quantumbagel.autobahn.assistant.select.Selection
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.support.call
import dev.quantumbagel.autobahn.assistant.support.exec
import dev.quantumbagel.autobahn.assistant.support.fact
import dev.quantumbagel.autobahn.assistant.support.rig
import dev.quantumbagel.autobahn.assistant.support.say
import dev.quantumbagel.autobahn.assistant.support.settle
import dev.quantumbagel.autobahn.assistant.support.step
import dev.quantumbagel.autobahn.assistant.tool.Card
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.voice.AudioEvent
import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.edit.EditRequest
import dev.quantumbagel.autobahn.core.edit.EditSource
import dev.quantumbagel.autobahn.core.screen.Axis
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.Pane
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek

/**
 * Conversation: a direct answer, a places query filtered to a weekday, "which closes later", and "take me to that one".
 * Repeated with a tap changing the selection, and with another city and day. A place has no window to be put in.
 */
class ConversationTest {
    /** A trip pane given twice the room of the clock, so a new pane beside the trip would fit. */
    private fun tripAndClock(): ScreenDocument = ScreenDocument(
        revision = 1,
        layout = ScreenLayout(
            listOf(Pane(PaneId("p1"), PaneContent.Tile("trip")), Pane(PaneId("p2"), PaneContent.Tile("clock"))),
            LayoutNode.Split(Axis.ROW, listOf(LayoutNode.Leaf(PaneId("p1"), 2.0), LayoutNode.Leaf(PaneId("p2"), 1.0))),
        ),
    )

    private fun TestScope.conversationRig(
        provider: ScriptedProvider,
        today: DayOfWeek = DayOfWeek.SATURDAY
    ): AssistantRig =
        rig(provider = provider, today = today, initial = { tripAndClock() }).also { it.park() }

    private fun search(city: String, day: String) = step(
        call("places_search", "query" to "botanical gardens", "near" to city, "open_on" to day, "limit" to 2),
    )

    private val goToThatOne = step(call("navigate", "destination" to "that one"))

    private fun wentTo(r: AssistantRig): String? = r.navigation.requests.single().first.placeId

    @Test
    fun directAnswerThenWeekdayFilteredPlacesThenWhichClosesLaterThenTheWayToThatOne() = runTest {
        val provider = ScriptedProvider(
            listOf(
                say("Shorter days stop chlorophyll, and red pigments called anthocyanins show through."),
                search("Columbus, Ohio", "saturday"),
                ScriptedProvider.react { v -> listOf(Move.Say("I found ${(v.lastOutput("places_search")!!["items"] as JsonArray).size} gardens open on Saturday.")) },
                step(call("places_compare", "by" to "closes_latest")),
                say("That one closes later."),
                step(call("window_place", "app" to "that one", "beside" to "my trip")),
                say("A place has no window."),
                goToThatOne,
                say("On the way."),
            ),
        )
        val r = conversationRig(provider)

        val q = r.session.submit(UserInput.Speech("Why do leaves turn red?"))
        assertEquals(TurnStatus.COMPLETED, q.status)
        assertTrue("answered directly, no tool", q.executions.isEmpty())
        assertEquals(1, r.metrics.snapshot().counter(Counter.REPLIES_DIRECT))

        val found = r.session.submit(UserInput.Speech("Find two botanical gardens in Columbus, Ohio, open Saturday."))
        val search = found.exec("places_search").result
        assertEquals(ResultStatus.OK, search.status)
        assertEquals(listOf("place:cmh-riverbend", "place:cmh-orchid"), search.items.map { it.id })
        assertEquals(JsonPrimitive("saturday"), search.facts["open_on"])
        assertEquals(JsonArray(listOf(JsonPrimitive("place:cmh-maple"))), search.facts["excluded_closed_ids"])
        assertEquals(JsonArray(listOf(JsonPrimitive("place:cmh-prairie"))), search.facts["hours_unknown_ids"])
        assertTrue(search.message.contains("unknown hours"))
        assertEquals(
            listOf("https://places.example.test/cmh-riverbend", "https://places.example.test/cmh-orchid"),
            search.sources.map { it.url },
        )
        assertTrue(search.verified)
        assertEquals(listOf("17:00", "20:00"), search.items.map { (it.fields["closes_at"] as JsonPrimitive).content })
        assertEquals(search.resultId, r.session.selection.activeSet?.resultId)

        val later = r.session.submit(UserInput.Speech("Which closes later?"))
        val compare = later.exec("places_compare").result
        assertEquals(JsonPrimitive("place:cmh-orchid"), compare.facts["winner_id"])
        assertEquals(Selection.Item(search.resultId, "place:cmh-orchid"), r.session.selection.selected)

        val before = r.editor.live
        val placed = r.session.submit(UserInput.Speech("Put that one beside my trip.")).exec("window_place").result
        assertEquals(ResultStatus.REJECTED, placed.status)
        assertEquals("That can't be shown in a window.", placed.message)
        assertEquals(before, r.editor.live)

        val gone = r.session.submit(UserInput.Speech("Then take me to that one."))
        assertEquals(TurnStatus.COMPLETED, gone.status)
        assertEquals(ResultStatus.OK, gone.exec("navigate").result.status)
        assertEquals("place:cmh-orchid", wentTo(r))
    }

    @Test
    fun aTapChangesTheSelectionSoTheWayGoesToTheOtherGarden() = runTest {
        val provider = ScriptedProvider(
            listOf(
                search("Columbus, OH", "saturday"), say("Two gardens."),
                step(call("places_compare", "by" to "closes_latest")), say("Orchid Terrace closes later."),
                goToThatOne, say("Done."),
            ),
        )
        val r = conversationRig(provider)
        val search = r.session.submit(UserInput.Typed("botanical gardens in Columbus open Saturday"))
            .exec("places_search").result
        r.session.submit(UserInput.Typed("which closes later"))
        assertEquals("place:cmh-orchid", (r.session.selection.selected as Selection.Item).itemId)

        // The person taps the other garden in the list: the same selection API the voice path uses.
        r.session.tapResult(search.resultId, "place:cmh-riverbend")
        assertEquals(
            SelectedBy.TAP,
            (r.session.selection as dev.quantumbagel.autobahn.assistant.select.SelectionContext).changes.last().second
        )

        r.session.submit(UserInput.Speech("Take me to that one"))
        assertEquals("place:cmh-riverbend", wentTo(r))
    }

    @Test
    fun variantAnotherCityAndDayAndTheOtherOne() = runTest {
        val provider = ScriptedProvider(
            listOf(
                search("Dayton", "sunday"), say("Two gardens are open Sunday."),
                step(call("places_compare", "by" to "closes_latest")), say("Cedar Lantern closes later."),
                step(call("navigate", "destination" to "the other one")), say("On the way."),
            ),
        )
        val r = conversationRig(provider, today = DayOfWeek.SUNDAY)
        val search = r.session.submit(UserInput.Speech("Any botanical gardens in Dayton open on Sunday?"))
            .exec("places_search").result
        assertEquals(listOf("place:day-wren", "place:day-cedar"), search.items.map { it.id })
        assertEquals(JsonArray(listOf(JsonPrimitive("place:day-millrace"))), search.facts["excluded_closed_ids"])
        assertEquals(JsonArray(listOf(JsonPrimitive("place:day-fernway"))), search.facts["hours_unknown_ids"])

        val later = r.session.submit(UserInput.Speech("Which one closes later?"))
        assertEquals(JsonPrimitive("place:day-cedar"), later.exec("places_compare").result.facts["winner_id"])

        r.session.submit(UserInput.Speech("Take me to the other one"))
        assertEquals("place:day-wren", wentTo(r))
    }

    @Test
    fun withoutASelectionThatOneIsAmbiguousAndTheAssistantAsksInsteadOfGuessing() = runTest {
        val provider = ScriptedProvider(listOf(search("Columbus", "saturday"), say("Two."), goToThatOne))
        val r = conversationRig(provider)
        r.session.submit(UserInput.Typed("gardens in Columbus open saturday"))
        val revision = r.editor.live.revision

        val out = r.session.submit(UserInput.Speech("take me to that one"))

        assertEquals(TurnStatus.CLARIFICATION, out.status)
        val c = assertNotNull(out.clarification).let { out.clarification!! }
        assertEquals(listOf("place:cmh-riverbend", "place:cmh-orchid"), c.candidates.map { it.ref })
        assertEquals(revision, r.editor.live.revision)
        assertTrue(r.navigation.requests.isEmpty())
    }

    @Test
    fun aSupersededResultSetMakesThatOneStaleSoItAsks() = runTest {
        val provider = ScriptedProvider(
            listOf(
                search("Columbus", "saturday"),
                say("Two."),
                step(call("places_compare", "by" to "closes_latest")),
                say("Orchid."),
                step(call("places_search", "query" to "park", "near" to "Cleveland", "open_on" to "saturday")),
                say("Parks."),
                goToThatOne,
            ),
        )
        val r = conversationRig(provider)
        r.session.submit(UserInput.Typed("gardens in Columbus open saturday"))
        r.session.submit(UserInput.Typed("which closes later"))
        r.session.submit(UserInput.Typed("and parks in Cleveland?"))

        val out = r.session.submit(UserInput.Typed("take me to that one"))

        assertEquals(TurnStatus.CLARIFICATION, out.status)
        assertTrue(out.clarification!!.stale)
        assertEquals("place:cmh-orchid", out.clarification!!.candidates.first().ref)
        assertTrue(out.clarification!!.candidates.any { it.ref == "place:cle-shore" })
    }

    @Test
    fun unknownHoursAndMissingResultIdsNeverSelectAWinner() = runTest {
        val provider = ScriptedProvider(listOf(
            step(call("places_search", "query" to "botanical gardens", "near" to "Columbus")), say("Found."),
            step(call("places_compare", "by" to "closes_latest", "result_id" to "missing")), say("No list."),
            step(call("places_compare", "by" to "closes_latest", "day" to "saturday")), say("Not sure."),
            step(call("place_hours", "place" to "place:cmh-prairie", "day" to "saturday")), say("Unknown."),
        ))
        val r = conversationRig(provider)
        r.session.submit(UserInput.Typed("gardens in Columbus"))
        val missing = r.session.submit(UserInput.Typed("compare an older list")).exec("places_compare").result
        assertEquals(ResultStatus.REJECTED, missing.status)
        val comparison = r.session.submit(UserInput.Typed("which closes latest Saturday?")).exec("places_compare").result
        assertFalse(comparison.verified)
        assertFalse(comparison.facts.containsKey("winner_id"))
        assertEquals(null, r.session.selection.selected)
        val hours = r.session.submit(UserInput.Typed("Prairie Glass on Saturday?")).exec("place_hours").result
        assertFalse(hours.verified)
        assertEquals(ResultStatus.EMPTY, hours.status)
        assertEquals("place:cmh-prairie", (r.session.selection.selected as Selection.Item).itemId)
    }

    @Test
    fun aNamedPlayerIsGivenAMomentAndOneThatPlaysOnIsNotCalledPaused() = runTest {
        val pause = step(call("media_control", "app" to "Tunes", "action" to "pause"))
        val r = rig(provider = ScriptedProvider(listOf(pause, say("ok"), pause, say("ok"))))
        r.grant("com.example.tunes", Grant.CONTROL)
        val tunes = r.media.app("com.example.tunes")!!

        tunes.playback = PlaybackState(PlaybackStatus.PLAYING)
        r.media.looksBehind = 3
        val paused = r.session.submit(UserInput.Typed("pause Tunes")).exec("media_control").result
        assertTrue(paused.message, paused.verified)
        assertEquals("Paused.", paused.message)

        tunes.playback = PlaybackState(PlaybackStatus.PLAYING)
        r.media.looksBehind = 1_000
        val from = testScheduler.currentTime
        val deaf = r.session.submit(UserInput.Typed("pause Tunes")).exec("media_control").result
        assertFalse(deaf.verified)
        assertEquals("Asked Tunes to pause, but it's still playing.", deaf.message)
        assertTrue("the wait is bounded", testScheduler.currentTime - from <= 1_000)
    }

    @Test
    fun aSongIsPlayedByItsNameInOneCallWhereItIsClearAndIsChosenByThePersonWhereItIsNot() = runTest {
        fun play(name: String) = step(call("media_control", "app" to "Tunes", "action" to "play", "item" to name))
        val provider = ScriptedProvider()
        val r = rig(provider = provider)
        r.grant("com.example.tunes", Grant.CONTROL)
        val tunes = r.media.app("com.example.tunes")!!
        tunes.items += listOf("Adele", "Lionel Richie").map { MediaItem("hello:$it", "Hello", it, MediaKind.TRACK) } +
                MediaItem("single", "Heathens (Live)", "Twenty One Pilots", MediaKind.TRACK)
        suspend fun ask(words: String, vararg steps: ScriptStep) = provider.enqueue(*steps).let { r.session.submit(UserInput.Typed(words)) }

        // A list of something else is no reason to ask which one of it was meant.
        val out = ask("play Chlorine in Tunes", step(call("installed_apps")), play("Chlorine"), say("Playing Chlorine."))
        assertEquals("Playing \"Chlorine\" in Tunes.", out.exec("media_control").result.message)
        assertTrue(out.exec("media_control").result.verified)
        for ((name, id) in listOf("the album Trench" to "tunes:album:trench", "heathens by twenty one pilots" to "tunes:track:heathens",
            "lumen drift" to "tunes:artist:lumen", "glass" to "tunes:track:lumen-glass")) {
            ask("play $name in Tunes", play(name), say("ok"))
            assertEquals(name, id, r.media.controlCalls.last().third)
        }

        val played = r.media.controlCalls.size
        val unclear = ask("play Hello in Tunes", play("Hello"))
        assertEquals(TurnStatus.CLARIFICATION, unclear.status)
        assertEquals(listOf("Hello, Adele", "Hello, Lionel Richie"), unclear.clarification!!.candidates.map { it.label })
        assertNull("the choices are what is shown, not a list beside them", unclear.exec("media_control").result.shown)
        assertEquals("nothing plays by a guess", played, r.media.controlCalls.size)
        ask("Hello, Lionel Richie", play("hello:Lionel Richie"), say("ok"))
        assertEquals("hello:Lionel Richie", r.media.controlCalls.last().third)
        assertTrue("the choice is the answer, not a new wish to ask about", r.confirmations.asked.isEmpty())
        ask("what a nice day", play("hello:Adele"), say("ok"))
        assertEquals("but only a choice is", 1, r.confirmations.asked.size)
        ask("open the album Trench in Tunes", play("the album Trench"), say("ok"))
        assertEquals("nor who names what they want, whatever the verb", 1, r.confirmations.asked.size)

        val none = ask("play Nothing Such in Tunes", play("Nothing Such"), say("ok")).exec("media_control").result
        assertEquals(ResultStatus.REJECTED, none.status)
        val before = r.media.controlCalls.size
        val quiet = ask("find Chlorine in Tunes but don't play it", play("Chlorine"), say("It's there.")).exec("media_control").result
        assertEquals("tunes:track:chlorine", quiet.items.single().id)
        assertEquals("Found 1. Nothing was played.", quiet.message)
        assertEquals(before, r.media.controlCalls.size)
        assertEquals(1, r.confirmations.asked.size)
    }

    /** Asked what plays, a model that had no way to look pressed play. */
    @Test
    fun withoutAnAppItPlaysWhereTheyListenAndAsksOnlyWhereNothingTells() = runTest {
        val provider = ScriptedProvider()
        val some = step(call("media_control", "action" to "play", "item" to "heathens", "any" to true))
        suspend fun AssistantRig.ask(vararg more: ScriptStep) = provider.enqueue(some, *more).let { session.submit(UserInput.Typed("play some heathens")) }
        fun fresh(vararg screen: String) = rig(provider = provider, screen = screen.toList().ifEmpty { listOf("tile:clock") })
                .also { r -> r.media.app("com.example.tunes")!!.items += MediaItem("live", "Heathens tonight", "Somebody Else", MediaKind.TRACK) }

        val last = fresh()
        last.player.last = "com.example.tunes"
        assertEquals("Playing \"Heathens\" in Tunes.", last.ask(say("ok")).exec("media_control").result.message)
        provider.enqueue(step(call("media_control", "app" to "Tunes", "action" to "play", "item" to "chlorine")), say("ok"))
        last.session.submit(UserInput.Typed("play chlorine"))
        assertTrue("their player for what they asked for is no question, also where the model names it", last.confirmations.asked.isEmpty())
        assertEquals("the only one on screen", "com.example.tunes", fresh("app:com.example.tunes", "app:com.example.waymark").ask(say("ok")).fact("media_control", "app"))

        // It played last, but nobody can tell that it is a music app: a browser plays, too.
        val unknown = fresh()
        val tunes = unknown.apps.installed().single { it.packageName == "com.example.tunes" }
        unknown.apps.install(tunes.copy(kind = null))
        unknown.player.last = "com.example.tunes"
        unknown.ask(say("ok"))
        assertEquals(listOf(ConsequenceKind.ALLOW_APP), unknown.confirmations.asked.map { it.kind })

        // Where it plays nothing by name, the model goes on in the same app.
        val closed = fresh()
        closed.player.last = "com.example.bigmusic"
        assertEquals("I can't play something by name in BigMusic from here.", closed.ask(say("ok")).reply)

        val unclear = fresh().ask()
        assertEquals("In which app?", unclear.clarification!!.question)
        assertEquals(listOf("Tunes", "BigMusic", "PodCatch"), unclear.clarification.candidates.map { it.label })
    }

    @Test
    fun askingWhatPlaysChangesNothingAndNeedsNoModel() = runTest {
        val r = rig(provider = ScriptedProvider())
        r.session.localFirst = true
        val tunes = r.media.app("com.example.tunes")!!
        r.player.last = "com.example.tunes"
        tunes.playback = PlaybackState(PlaybackStatus.PLAYING, "x", "Chlorine", "Twenty One Pilots")
        for (words in listOf("What's playing right now?", "what song is this")) {
            assertEquals("\"Chlorine\" by Twenty One Pilots is playing in Tunes.", r.session.submit(UserInput.Speech(words)).reply)
        }
        tunes.playback = tunes.playback.copy(status = PlaybackStatus.PAUSED)
        assertEquals("Nothing is playing. Tunes is paused at \"Chlorine\" by Twenty One Pilots.", r.session.submit(UserInput.Speech("what's playing")).reply)
        assertTrue(r.player.presses.isEmpty() && r.media.controlCalls.isEmpty())
    }

    @Test
    fun anAppThatPlaysSomethingElseIsNeverSaidToPlayWhatWasAskedFor() = runTest {
        val r = rig(provider = ScriptedProvider(List(5) {
            listOf(step(call("media_control", "app" to "Tunes", "action" to "play", "item" to "Chlorine")), say("Playing Chlorine."))
        }.flatten()))
        r.grant("com.example.tunes", Grant.CONTROL)
        val tunes = r.media.app("com.example.tunes")!!
        val old = PlaybackState(PlaybackStatus.PLAYING, "x1", "Morning Static")
        suspend fun play(before: PlaybackState, told: PlaybackState): Pair<ToolResult, String> {
            tunes.playback = before
            tunes.told = { told }
            val out = r.session.submit(UserInput.Typed("play Chlorine in Tunes"))
            return out.exec("media_control").result to out.reply
        }

        val (deaf, reply) = play(old, old)
        assertEquals(ResultStatus.UNSUPPORTED, deaf.status)
        assertEquals("Asked Tunes to play \"Chlorine\", but it goes on with what it had before.", deaf.message)
        assertEquals("not even in the model's words", deaf.message, reply)
        assertEquals(ResultStatus.PARTIAL, play(old.copy(status = PlaybackStatus.PAUSED), old).first.status)

        val (other, _) = play(old, PlaybackState(PlaybackStatus.PLAYING, "x2", "Jumpsuit"))
        assertFalse(other.verified)
        assertTrue(other.message, "It's playing \"Jumpsuit\" now" in other.message)
        val (unnamed, _) = play(old, PlaybackState(PlaybackStatus.PLAYING))
        assertEquals("Asked Tunes to play \"Chlorine\". It's playing, but I can't see what.", unnamed.message)
        // Its library and its player don't have the same ids.
        assertTrue(play(old, PlaybackState(PlaybackStatus.PLAYING, "x3", "CHLORINE", "Twenty One Pilots")).first.verified)
    }

    @Test
    fun aNameTheRecognizerGotWrongIsTakenFromItsOtherGuessWhereThatFitsOneThing() = runTest {
        val r = rig(savedPlaces = listOf(SavedPlace("Kowalczyk's, Main Street", listOf("work"))))
        r.editor.submit(EditRequest("save", EditSource.TOUCH, r.editor.live.revision, EditOp.SaveAs("Weekend")))
        val heard = ArrayList<String>()
        r.session.addTranscriptListener { heard += it }
        suspend fun hear(vararg guesses: String): String {
            r.session.stop()
            r.session.talk()
            r.session.mic!!.onAudio(AudioEvent.PermissionGranted)
            r.session.mic!!.onAudio(AudioEvent.CaptureStarted)
            r.session.mic!!.onAudio(AudioEvent.SpeechEnded(guesses.first(), guesses.drop(1)))
            settle(100)
            return heard.last()
        }

        assertEquals("open Waymark Maps", hear("open way mark naps", "open way marked maps", "open Waymark Maps"))
        assertEquals("Put Notely next to Tunes.", hear("Put notably next to Tunes.", "Put Notely next to Tunes."))
        assertEquals("take me to Kowalczyk's", hear("take me to cobble checks", "take me to Kowalczyk's"))
        assertEquals("switch to weekend please", hear("switch to weak end please", "switch to weekend please"))

        val first = "the first choice stays"
        assertEquals("$first: it fits", "open Tunes", hear("open Tunes", "open Notely"))
        assertEquals("$first: nothing fits", "open the pod bay", hear("open the pod bay", "open the pot bay"))
        assertEquals("$first: two things would fit", "open tomes", hear("open tomes", "open Tunes", "open Notely"))
        assertEquals("$first: no name follows", "notably cold today", hear("notably cold today", "Notely cold today"))
        assertEquals("$first: a new name", "save this as weak end", hear("save this as weak end", "save this as Weekend"))
        assertEquals("$first: more than the name differs", "open tomes and pause", hear("open tomes and pause", "close Tunes and pause"))
    }

    @Test
    fun aLongAppListIsCutShortAndEveryAppIsStillFoundByName() = runTest {
        val provider = ScriptedProvider(listOf(
            step(call("installed_apps")), step(call("window_place", "app" to "the second one")), say("There."),
            step(call("installed_apps", "query" to "app 1")), say("Many."),
            step(call("installed_apps", "query" to "APP 149")), say("That one."),
        ))
        val r = rig(screen = listOf("tile:clock"), provider = provider)
        r.apps.installed().forEach { r.apps.uninstall(it.packageName) }
        (0 until 150).forEach {
            r.apps.install(InstalledApp("com.example.number$it.application", "App $it", setOf(HostingMode.EMBEDDED, HostingMode.SHORTCUT), false, null))
        }

        val out = r.session.submit(UserInput.Typed("open the second of my apps"))
        val sent = provider.requests[1].messages.filterIsInstance<ModelMessage.ToolOutput>().single().content.toString()
        assertTrue("${sent.length} characters for the model", sent.length < 10_000)
        assertTrue(sent, "110 more" in sent)
        assertEquals("app:com.example.number1.application", out.fact("window_place", "app"))

        val some = r.session.submit(UserInput.Typed("which are called app 1?")).exec("installed_apps").result
        assertEquals("an exact name comes first", "app:com.example.number1.application", some.items.first().id)
        val last = r.session.submit(UserInput.Typed("and app 149?")).exec("installed_apps").result
        assertEquals("app:com.example.number149.application", last.items.single().id)

        // What they are for is not what they are called.
        r.apps.install(InstalledApp("com.example.tunes", "Tunes", setOf(HostingMode.EMBEDDED), false, null, AppKind.MUSIC))
        for (args in listOf("kind" to "music", "query" to "music")) {
            provider.enqueue(step(call("installed_apps", args)), say("Tunes."))
            assertEquals("Tunes", r.session.submit(UserInput.Typed("which music apps do I have?")).exec("installed_apps").result.card!!.let { (it.shape as Card.Rows).rows.single().title })
        }
    }

    @Test
    fun aReadingNoCarGivesIsRefusedByNameAndLeftOutOfTheRest() = runTest {
        val r = rig(provider = ScriptedProvider(listOf(
            step(call("vehicle_reading", "signal" to "all")), say("Those."),
            step(call("vehicle_reading", "signal" to "fuel_range")), say("No."),
        )))
        r.park()
        val all = r.session.submit(UserInput.Typed("what does the car say?")).exec("vehicle_reading").result
        assertTrue(all.items.isNotEmpty())
        assertTrue(all.items.none { it.id in setOf("fuel_range", "battery_level", "ignition") })
        val range = r.session.submit(UserInput.Typed("how far can I go?")).exec("vehicle_reading").result
        assertEquals(ResultStatus.UNSUPPORTED, range.status)
        assertEquals("Autobahn can't read the fuel range from cars yet.", range.message)
        r.kept = emptySet()
        val cold = all.copy(items = all.items.filter { it.id == "outside_temp" })
        assertEquals("Your car doesn't tell the outside temperature right now.", r.registry["vehicle_reading"]!!.told(cold))
    }
}
