// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.scenario

import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.assistant.memory.InMemoryPreferenceStore
import dev.quantumbagel.autobahn.assistant.port.ConfirmationAnswer
import dev.quantumbagel.autobahn.assistant.port.PlaybackState
import dev.quantumbagel.autobahn.assistant.port.PlaybackStatus
import dev.quantumbagel.autobahn.assistant.provider.ModelMessage
import dev.quantumbagel.autobahn.assistant.provider.ScriptStep
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.session.TurnOutcome
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.support.call
import dev.quantumbagel.autobahn.assistant.support.rig
import dev.quantumbagel.autobahn.assistant.support.say
import dev.quantumbagel.autobahn.assistant.support.step
import dev.quantumbagel.autobahn.assistant.tool.PrivateData
import dev.quantumbagel.autobahn.assistant.ways.Way
import dev.quantumbagel.autobahn.assistant.ways.WayBook
import dev.quantumbagel.autobahn.assistant.ways.WayWords
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A way through an app that a model found is gone without one the next time, and holds nothing that anybody said. */
class KnownWaysTest {
    private val requests = ScriptedProvider()
    private val store = InMemoryPreferenceStore()
    private val book = WayBook(store)

    private fun TestScope.apps(vararg open: String): AssistantRig =
        rig(screen = open.map { "app:com.example.$it" } + "tile:clock", provider = requests, ways = book).also { r ->
            r.control.slowMs = 300
            for (app in listOf("reelhouse", "tunes", "chatterbox", "surfer")) r.grant("com.example.$app", Grant.CONTROL, Grant.SHARE_SCREEN)
        }

    private fun use(app: String, vararg steps: String, then: String? = null) = step(call("app_action", "app" to app, "steps" to steps.toList(), "then" to then))
    private suspend fun AssistantRig.ask(words: String, vararg answers: ScriptStep): TurnOutcome = requests.enqueue(*answers).let { session.submit(UserInput.Speech(words)) }
    private val asked get() = requests.requests.size
    private fun AssistantRig.plays() = media.playback("com.example.reelhouse").title
    private fun ways() = book.view().map { it.said to it.steps }

    @Test
    fun theSecondTimeNoModelIsAskedHoweverItIsSaidAndNothingThatWasSaidIsKept() = runTest {
        val r = apps("reelhouse")
        r.ask("play Skylark season 2 episode 2 in Reelhouse", use("Reelhouse", "play Skylark season 2 episode 2", then = "Skylark season 2 episode 2 plays"), say("It plays."))
        assertEquals(2, asked)
        assertEquals(listOf("play {1} season {#2} episode {#3} in {app}" to listOf("play {1} season {#2} episode {#3}")), ways())
        assertFalse(store.load().toString(), Regex("skylark|reelhouse \\d+ .*2", RegexOption.IGNORE_CASE).containsMatchIn(store.load().joinToString { it.value }))

        for ((words, title) in listOf(
            "Can you open Reelhouse and search for Skylark and then open season 1 episode 2" to "S1:E2 - Low Water, Skylark",
            "please play season two episode two of sky lark in reelhouse" to "S2:E2 - Watch It Go, Skylark",
            "watch Low Tide on Reelhouse" to "Low Tide",
        )) {
            r.session.end()
            r.control.ui("com.example.reelhouse")!!.screen = "home"
            val out = r.ask(words)
            assertEquals("$words: ${out.executions.map { it.arguments to it.result.message }}", title, r.plays())
            assertEquals(TurnStatus.COMPLETED to "Playing \"$title\" in Reelhouse.", out.status to out.reply)
        }
        assertEquals("not once", 2, asked)
        r.ask("what's that about?", say("Two brothers and a boat."))
        assertTrue("the model knows of it afterwards", requests.requests.last().messages.filterIsInstance<ModelMessage.ToolOutput>().isNotEmpty())

        r.session.end()
        r.kept += PrivateData.NOW_PLAYING
        r.control.ui("com.example.reelhouse")!!.screen = "home"
        val local = r.ask("play Skylark season 2 episode 2 in Reelhouse")
        assertTrue("the phone still knows the title", "Watch It Go" in local.reply)
        r.ask("what's that about?", say("ok"))
        val followUp = requests.requests.last()
        assertFalse("the learned way keeps both its result and reply local", "Watch It Go" in "${followUp.messages} ${followUp.context}")
    }

    @Test
    fun anAppThatIsNotOnTheScreenIsOpenedFirst() = runTest {
        val r = apps("tunes")
        val both = listOf(call("window_place", "app" to "Reelhouse"), call("app_action", "app" to "Reelhouse", "steps" to listOf("play Low Tide"), "then" to "plays")).toTypedArray()
        r.ask("open Reelhouse and play Low Tide", step(*both), say("ok"))
        assertEquals("Low Tide", r.plays())
        r.ask("close Reelhouse", step(call("window_close", "window" to "Reelhouse")), say("Closed."))
        val before = asked
        r.control.ui("com.example.reelhouse")!!.screen = "home"
        val out = r.ask("open Reelhouse and play Skylark season 2 episode 2")
        assertEquals(listOf("window_place", "app_action"), out.executions.map { it.tool })
        assertEquals("S2:E2 - Watch It Go, Skylark" to before, r.plays() to asked)
    }

    @Test
    fun aWayThatDoesNotFitAnyMoreIsForgottenAndTheModelGoesOnFromThere() = runTest {
        val r = apps("tunes")
        val ui = r.control.ui("com.example.tunes")!!
        r.ask("open the library in Tunes", use("Tunes", "tap Library"), say("ok"))
        assertEquals(listOf("open {1} in {app}" to listOf("tap {1}")), ways())
        ui.screen = "home"
        val known = asked
        r.ask("open the library in Tunes")
        assertEquals("library" to known, ui.screen to asked)

        ui.screen = "home"
        ui.screens["home"] = ui.screens.getValue("home").map { if (it.label == "Library") it.copy(label = "Collection") else it }
        val out = r.ask("open the library in Tunes", use("Tunes", "tap Collection"), say("Your collection is open."))
        assertEquals("Your collection is open.", out.reply)
        assertTrue("the model saw what was there", requests.requests[known].messages.filterIsInstance<ModelMessage.ToolOutput>().any { "Collection" in it.content.toString() })
        assertEquals("and the new one has a word nobody said", emptyList<Any>(), ways())
    }

    @Test
    fun whatAsksOrHasWordsOfItsOwnIsNeverKept() = runTest {
        val r = apps("chatterbox", "surfer", "reelhouse")
        r.confirmations.person = { ConfirmationAnswer.APPROVED }
        r.ask("write hello in ChatterBox and send it", use("ChatterBox", "type hello", "tap Send"), say("Sent."))
        r.ask("open the address in Surfer Browser", use("Surfer Browser", "go to trams.example.test"), say("ok"))
        r.control.ui("com.example.reelhouse")!!.screen = "results"
        r.ask("show me Skylark in Reelhouse", use("Reelhouse", "tap #0.0.5"), say("ok"))
        r.control.ui("com.example.reelhouse")!!.screen = "results"
        r.ask("open something nice in Reelhouse", use("Reelhouse", "tap Skylark"), say("ok"))
        assertEquals(emptyList<Any>(), ways())
        r.ask("open trams.example.test in Surfer Browser", use("Surfer Browser", "go to trams.example.test"), say("ok"))
        assertEquals(listOf("open {1} in {app}" to listOf("type \"{1}\" into address bar")), ways())
        assertEquals("I went to trams.example.test in Surfer Browser.", r.ask("open trams.example.test in Surfer Browser").reply)
        val before = asked
        r.ask("open my mail in Surfer Browser", say("Which site is that?"))
        assertEquals("that is no address", before + 1, asked)
    }

    @Test
    fun aSearchThatIsKnownSaysWhatItLookedUp() = runTest {
        val r = apps("reelhouse")
        r.ask("search Reelhouse for Low Tide", use("Reelhouse", "tap Search", "type Low Tide"), say("ok"))
        r.control.ui("com.example.reelhouse")!!.screen = "home"
        assertEquals(listOf("search {app} {1}"), ways().map { it.first })
        assertEquals("Here is what Reelhouse has for \"Skylark\"." to 2, r.ask("search Reelhouse for Skylark").reply to asked)
    }

    /** On the results page "Skylark" is the series. On the home page the card to go on with another episode is called that too. */
    @Test
    fun aWayThatBeganWhereTheAppHappenedToBeIsNotKept() = runTest {
        val r = apps("reelhouse")
        val ui = r.control.ui("com.example.reelhouse")!!
        for (words in listOf("play Skylark season 2 episode 2 in Reelhouse", "open Skylark season 2 episode 2 in Reelhouse")) {
            ui.screen = "results"
            r.media.app("com.example.reelhouse")!!.playback = PlaybackState(PlaybackStatus.STOPPED)
            r.ask(words, use("Reelhouse", "tap Skylark", "tap Season 2", "tap Episode 2", then = "plays"), say("ok"))
            assertEquals("S2:E2 - Watch It Go, Skylark", r.plays())
            assertEquals(words, emptyList<Any>(), ways())
        }
        ui.screen = "home"
        r.ask("open Skylark in Reelhouse", use("Reelhouse", "tap Search", "type Skylark", "tap Skylark"), say("ok"))
        assertEquals("from its search on it is the same everywhere", listOf("tap search", "type \"{1}\"", "tap {1}"), ways().single().second.map { it.replace("Search", "search") })
    }

    @Test
    fun anotherVersionAnotherAppAWithdrawnPermissionOrAnotherKindOfRequestGoesToTheModel() = runTest {
        val r = apps("reelhouse")
        fun learned() = book.learn("play Skylark in Reelhouse", "com.example.reelhouse", "Reelhouse", 1, listOf("play Skylark"), "plays")
        learned()
        val before = asked
        r.permissions.revoke("com.example.reelhouse", Grant.CONTROL)
        r.ask("play Low Tide in Reelhouse", say("no"))
        r.grant("com.example.reelhouse", Grant.CONTROL, Grant.SHARE_SCREEN)
        r.apps.versions = mapOf("com.example.reelhouse" to 2)
        r.ask("play Low Tide in Reelhouse", say("no"))
        assertEquals(before + 2, asked)
        assertEquals("nothing was done", null, r.plays())
        r.apps.versions = emptyMap()
        r.ask("play Low Tide in Reelhouse")
        assertEquals("Low Tide" to before + 2, r.plays() to asked)
    }

    @Test
    fun aSentenceIsOnlyTakenIfAllOfItIsUnderstood() {
        val play = Way("a", 1, "play {1} in {app}", listOf("play {1}"), "plays")
        fun steps(words: String) = WayWords.fill(play, "Moon Player", words)?.first?.single()
        for ((words, step) in listOf(
            "play Skylark in Moon Player" to "play Skylark", "hey can you play The Office on moonplayer please" to "play The Office",
            "Open Moon Player and start playing Lost in Space" to "play Lost in Space", "watch episode 3 of season 2 of Skylark in Moon Player" to "play Skylark season 2 episode 3",
            "play Skylark s2e3 in Moon Player" to "play Skylark season 2 episode 3", "spiele Skylark Staffel zwei Folge drei auf Moon Player" to "play Skylark season 2 episode 3",
            "in Moon Player play Tom and Jerry" to "play Tom and Jerry", "play me For All Mankind in Moon Player" to "play For All Mankind",
            "open Moon Player and search for Skylark and then open season 2 episode 3" to "play Skylark season 2 episode 3",
        )) assertEquals(words, step, steps(words))
        for (words in listOf(
            "play Skylark", "play it in Moon Player", "play the last one in Moon Player", "play my favorite song in Moon Player", "play the movie Skylark in Moon Player",
            "play Skylark in Moon Player but don't start it yet", "play Skylark in Moon Player and tell me who is in it", "open Moon Player and play Skylark and open Maps",
            "don't play Skylark in Moon Player", "play Skylark in Moon Player after this", "who plays in Skylark in Moon Player", "Moon Player",
        )) assertEquals(words, null, steps(words))
        val search = Way("a", 1, "search {app} {1}", listOf("tap Search", "type \"{1}\""))
        assertEquals("type \"tram videos\"", WayWords.fill(search, "Moon Player", "Can you search Moon Player for tram videos please")?.first?.last())
        val tap = Way("a", 1, "open {1} in {app}", listOf("tap {1}"))
        assertEquals(listOf("tap downloads"), WayWords.fill(tap, "Moon Player", "open the downloads in Moon Player")?.first)
        assertEquals("the model may think about that", null, WayWords.fill(tap, "Moon Player", "open delete account in Moon Player"))
        assertFalse("nor can a file bring words of its own", WayWords.clean(Way("a", 1, "play {1} in {app}", listOf("tap Anna Example"))))
    }
}
