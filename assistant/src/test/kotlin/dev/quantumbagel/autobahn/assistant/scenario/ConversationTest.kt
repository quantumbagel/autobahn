// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.scenario

import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.assistant.metrics.Counter
import dev.quantumbagel.autobahn.assistant.port.InstalledApp
import dev.quantumbagel.autobahn.assistant.port.PlaybackState
import dev.quantumbagel.autobahn.assistant.port.PlaybackStatus
import dev.quantumbagel.autobahn.assistant.provider.ModelMessage
import dev.quantumbagel.autobahn.assistant.provider.Move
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
import dev.quantumbagel.autobahn.assistant.support.step
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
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
                step(call("layout_place", "content" to "that one", "beside" to "my trip")),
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
        val placed = r.session.submit(UserInput.Speech("Put that one beside my trip.")).exec("layout_place").result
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
    fun aLongAppListIsCutShortAndEveryAppIsStillFoundByName() = runTest {
        val provider = ScriptedProvider(listOf(
            step(call("installed_apps")), step(call("layout_place", "content" to "the second one")), say("There."),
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
        assertEquals("app:com.example.number1.application", out.fact("layout_place", "content"))

        val some = r.session.submit(UserInput.Typed("which are called app 1?")).exec("installed_apps").result
        assertEquals("an exact name comes first", "app:com.example.number1.application", some.items.first().id)
        val last = r.session.submit(UserInput.Typed("and app 149?")).exec("installed_apps").result
        assertEquals("app:com.example.number149.application", last.items.single().id)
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
    }
}
