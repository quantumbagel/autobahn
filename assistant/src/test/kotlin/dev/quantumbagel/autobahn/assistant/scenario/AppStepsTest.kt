// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.scenario

import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.fake.RigCorpus
import dev.quantumbagel.autobahn.assistant.gate.AskingChoices
import dev.quantumbagel.autobahn.assistant.gate.AskingPreset
import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.assistant.port.AppScreen
import dev.quantumbagel.autobahn.assistant.port.ConfirmationAnswer
import dev.quantumbagel.autobahn.assistant.port.PlaybackState
import dev.quantumbagel.autobahn.assistant.port.PlaybackStatus
import dev.quantumbagel.autobahn.assistant.port.UiActionKind
import dev.quantumbagel.autobahn.assistant.port.UiNode
import dev.quantumbagel.autobahn.assistant.provider.ModelProvider
import dev.quantumbagel.autobahn.assistant.provider.ModelRequest
import dev.quantumbagel.autobahn.assistant.provider.ModelSink
import dev.quantumbagel.autobahn.assistant.provider.ScriptStep
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.support.call
import dev.quantumbagel.autobahn.assistant.support.say
import dev.quantumbagel.autobahn.assistant.support.step
import dev.quantumbagel.autobahn.assistant.session.TurnOutcome
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.support.corpus
import dev.quantumbagel.autobahn.assistant.support.rig
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.PrivateData
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.tools.AppChoice
import dev.quantumbagel.autobahn.assistant.tools.AppName
import dev.quantumbagel.autobahn.assistant.tools.AppStep
import dev.quantumbagel.autobahn.assistant.tools.InAppActions
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Several steps in an app in one call: found by name, taken as soon as they can be, judged one by one, and stopped where nothing fits.
 * The pretend media app has the structure of a real one, with everything that led the assistant astray there.
 */
class AppStepsTest {
    private val requests = ScriptedProvider()

    /** What the service took on the tablet, whatever the model. */
    private val slow = object : ModelProvider {
        override suspend fun respond(request: ModelRequest, sink: ModelSink) {
            delay(1_300)
            requests.respond(request, sink)
        }
    }

    private fun TestScope.apps(vararg open: String, grant: Boolean = true): AssistantRig =
        rig(screen = open.map { "app:com.example.$it" } + "tile:clock", provider = slow).also { r ->
            r.control.slowMs = 700
            if (grant) for (app in open) r.grant("com.example.$app", Grant.CONTROL, Grant.SHARE_SCREEN)
        }

    private fun use(app: String, vararg steps: String, then: String? = null) = step(call("app_action", "app" to app, "steps" to steps.toList(), "then" to then))
    private suspend fun AssistantRig.ask(words: String, vararg answers: ScriptStep): TurnOutcome {
        requests.enqueue(*answers)
        return session.submit(UserInput.Speech(words))
    }

    private val TurnOutcome.last: ToolResult get() = executions.last().result
    private fun ToolResult.fact(name: String) = (facts[name] as? JsonPrimitive)?.content
    private val AssistantRig.pressed get() = control.acts.map { it.second.nodeId }

    @Test
    fun anEpisodeTakesTwoRequestsAndLessThanTenSecondsInsteadOfOneRequestATap() = runTest {
        val words = "open Reelhouse, search for Skylark and then open season 2 episode 2"
        fun act(node: String, action: String = "click", text: String? = null) = step(call("app_action", "op" to "act", "node" to node, "action" to action, "text" to text))
        val single = apps("reelhouse")
        var began = currentTime
        val before = single.ask(
            words, step(call("app_action", "op" to "inspect", "app" to "Reelhouse")), act("0.2"), act("0.0.1", "type", "Skylark"), act("0.0.5"), act("0.0.1", "scroll_forward"),
            act("0.0.1.0"), act("0.0.1"), act("0.0.1.1.3"),
            step(call("app_action", "op" to "finish")), say("It plays."),
        )
        val tapByTap = requests.requests.size to currentTime - began
        assertEquals(before.last.message, "S2:E2 - Watch It Go, Skylark", single.media.playback("com.example.reelhouse").title)

        val r = apps("reelhouse")
        began = currentTime
        val out = r.ask(words, use("Reelhouse", "play Skylark season 2 episode 2", then = "plays"), say("Season 2, episode 2 is playing."))
        val atOnce = requests.requests.size - tapByTap.first to currentTime - began
        assertEquals(out.last.message, "S2:E2 - Watch It Go, Skylark", r.media.playback("com.example.reelhouse").title)
        assertEquals("true", out.last.fact("then_holds"))
        assertEquals(
            "its search, the one in its own library, down to the seasons, their list, season 2 and episode 2",
            listOf("0.2", "0.0.1", "0.0.5", "0.0.1", "0.0.1.0", "0.0.1", "0.0.1.1.3"), r.pressed,
        )
        println("requests and ms, tap by tap $tapByTap, in one call $atOnce")
        assertEquals(10 to 2, tapByTap.first to atOnce.first)
        assertTrue("$atOnce", atOnce.second < 10_000 && atOnce.second * 2 < tapByTap.second)
    }

    /** The time and the steps a request may take in an app were counted from the first request of the conversation on, so a later one ended before it began. */
    @Test
    fun whatIsAskedForLaterInTheSameConversationHasTimeOfItsOwn() = runTest {
        val r = apps("reelhouse")
        r.ask("play Skylark season 2 episode 2 in Reelhouse", use("Reelhouse", "play Skylark season 2 episode 2", then = "plays"), say("ok"))
        delay(60_000)
        r.control.ui("com.example.reelhouse")!!.screen = "home"
        val out = r.ask("play Skylark season 1 episode 2 in Reelhouse", use("Reelhouse", "play Skylark season 1 episode 2", then = "plays"), say("ok"))
        assertEquals(out.last.message, "S1:E2 - Low Water, Skylark", r.media.playback("com.example.reelhouse").title)
    }

    @Test
    fun aLongPressASliderAndADragAreStepsAndAskByWhatTheyDo() = runTest {
        val r = apps("reelhouse", "chatterbox")
        fun node(id: String, role: String, label: String?) = UiNode(id, role, label, if (role == "button") setOf(UiActionKind.CLICK) else emptySet())
        fun put(app: String, vararg nodes: UiNode) = r.control.ui("com.example.$app")!!.let { it.screens[it.screen] = it.screens.getValue(it.screen) + nodes }
        fun did() = r.control.acts.map { (_, a) -> listOf(a.kind, a.nodeId, a.text) }.also { r.control.acts.clear() }
        put(
            "reelhouse", node("t1", "text", "Brightness"), node("s1", "slider", null), node("t2", "text", "Volume"), node("s2", "slider", null), node("t3", "text", "Bass"),
            node("n", "button", "Night Ferry"), node("q", "button", "Queue"), node("d", "button", "Delete"), node("p", "button", "Slide to pay"),
        )
        r.ask("sort my films", use("Reelhouse", "press and hold Night Ferry", "set the volume to 40%", "drag Night Ferry to Queue"), say("ok"))
        assertEquals(listOf(listOf(UiActionKind.HOLD, "n", null), listOf(UiActionKind.SET, "s2", "40"), listOf(UiActionKind.DRAG, "n", "q")), did())
        assertEquals(emptyList<Any>(), r.confirmations.asked)
        val out = r.ask("more bass", use("Reelhouse", "set Bass to 80%"), say("It has no slider for that."))
        assertEquals("the slider before it is another one's", "not_there" to emptyList<Any>(), out.last.fact("stopped") to did())

        r.ask("tidy up", use("Reelhouse", "drag Night Ferry to Delete"), say("ok"))
        r.ask("go on", use("Reelhouse", "drag Slide to pay to Queue"), say("ok"))
        put("chatterbox", node("f", InAppActions.MESSAGE_FIELD, "Message"), node("m", "button", "Voice message"))
        r.ask("go on in ChatterBox", use("ChatterBox", "hold Voice message"), say("ok"))
        assertEquals(
            listOf(
                ConsequenceKind.DELETE_CONTENT to "Drag \"Night Ferry\" onto \"Delete\" in Reelhouse.", ConsequenceKind.SPEND_MONEY to "Drag \"Slide to pay\" onto \"Queue\" in Reelhouse.",
                ConsequenceKind.SEND_MESSAGE to "Hold \"Voice message\" in ChatterBox.",
            ),
            r.confirmations.asked.map { it.kind to it.whatWillHappen },
        )
        assertEquals("nobody said yes", emptyList<Any>(), did())
        assertEquals(listOf(AppStep.None("set Volume to 400%"), 30), listOf(AppStep.of("set Volume to 400%"), (AppStep.of("drag the volume slider to 30 percent") as AppStep.Set).percent))
    }

    /** Many apps let others search in them. That skips the way to their own search, and a player that lies over it. */
    @Test
    fun anAppThatTakesASearchFromOutsideIsAskedForItAndOneThatShowsNothingForItOnlyOnce() = runTest {
        val r = apps("reelhouse")
        val ui = r.control.ui("com.example.reelhouse")!!
        suspend fun play(): Long {
            r.control.acts.clear()
            ui.screen = "home"
            r.media.app("com.example.reelhouse")!!.playback = PlaybackState(PlaybackStatus.STOPPED)
            val began = currentTime
            val out = r.ask("play Skylark season 2 episode 2 in Reelhouse", use("Reelhouse", "play Skylark season 2 episode 2", then = "plays"), say("ok"))
            assertEquals(out.last.message.take(300) + r.pressed, "S2:E2 - Watch It Go, Skylark", r.media.playback("com.example.reelhouse").title)
            return currentTime - began
        }
        val itsOwnWay = play()
        val own = r.pressed
        ui.searchedFromOutside = "results"
        val outside = play()
        assertEquals(listOf(UiActionKind.SEARCH to "Skylark", UiActionKind.CLICK to null), r.control.acts.take(2).map { it.second.kind to it.second.text })
        assertTrue("$outside of $itsOwnWay", outside < itsOwnWay && UiActionKind.TYPE !in r.control.acts.map { it.second.kind })

        ui.searchedFromOutside = "home"
        val inVain = play()
        assertEquals(listOf(null) + own, r.pressed)
        assertTrue("$inVain", inVain in itsOwnWay + 1_500..itsOwnWay + 2_500)
        assertEquals("it isn't waited for again", itsOwnWay, play())
        r.apps.versions = mapOf("com.example.reelhouse" to 2)
        ui.searchedFromOutside = "results"
        assertEquals("another version may show something", outside, play())
    }

    /** On a tablet the answer to "play it on YouTube" began with why the app's library had refused, while the video was playing. */
    @Test
    fun aLibraryThatRefusesIsNotWorthAWordOnceItPlaysInTheAppsWindow() = runTest {
        val r = apps("reelhouse")
        r.media.app("com.example.reelhouse")!!.searchable = false
        val byName = step(call("media_control", "app" to "Reelhouse", "action" to "play", "item" to "Skylark season 2 episode 2"))
        val out = r.ask("play Skylark season 2 episode 2 in Reelhouse", byName, use("Reelhouse", "play Skylark season 2 episode 2", then = "plays"), say("Season 2, episode 2 is playing."))
        assertEquals(ResultStatus.UNSUPPORTED, out.executions.first().result.status)
        assertEquals("Season 2, episode 2 is playing.", out.reply)
        assertEquals("I can't play something by name in that app from here.", r.ask("play Skylark in Reelhouse", byName, say("It plays.")).reply)
    }

    @Test
    fun whatStandsThereFromBeforeIsNotTakenForWhatComes() = runTest {
        val r = apps("reelhouse")
        // The row of episodes on the page of the series runs into season 2 already, and its episode 2 is there before season 1 opens.
        val out = r.ask("open episode 2 of season 1 of Skylark in Reelhouse", use("Reelhouse", "tap Search", "type Skylark", "tap Skylark", "tap Season 1", "tap Episode 2"), say("ok"))
        assertEquals(out.last.message, "S1:E2 - Low Water, Skylark", r.media.playback("com.example.reelhouse").title)
        assertEquals(ResultStatus.OK, out.last.status)
    }

    @Test
    fun aPressThatAnAppJustStartedDidNotNoticeIsDoneOnceMoreButNothingThatCountsTwice() = runTest {
        val r = apps("reelhouse", "chatterbox")
        r.control.deaf = 1
        r.ask("play Skylark season 2 episode 2 in Reelhouse", use("Reelhouse", "play Skylark season 2 episode 2", then = "plays Skylark season 2 episode 2"), say("ok"))
        assertEquals("S2:E2 - Watch It Go, Skylark", r.media.playback("com.example.reelhouse").title)
        assertEquals("its search twice, and never again after the title was typed", listOf("0.2", "0.2", "0.0.1", "0.0.5"), r.pressed.take(4))

        r.control.acts.clear()
        r.confirmations.person = { ConfirmationAnswer.APPROVED }
        r.control.beforeAct = { _, action -> if (action.nodeId == "btn_send") r.control.deaf = 1 }
        r.ask("write hello in ChatterBox and send it", use("ChatterBox", "type hello", "tap Send", then = "sent"), say("ok"))
        assertEquals("a message isn't sent twice", 1, r.pressed.count { it == "btn_send" })
    }

    @Test
    fun ofSeveralWithThatNameTheFirstThatNobodyPaidForPlaysAndIsNamedButATapStillAsksWhich() = runTest {
        val r = apps("reelhouse")
        val played = r.ask("play Low Tide in Reelhouse", use("Reelhouse", "play Low Tide", then = "plays"), say("ok"))
        assertEquals("Low Tide", r.media.playback("com.example.reelhouse").title)
        assertEquals("Low Tide \u00b7 The Placeholders", (played.last.dataFacts["picked"] as JsonPrimitive).content)

        r.control.ui("com.example.reelhouse")!!.screen = "results"
        val tapped = r.ask("open Low Tide in Reelhouse", use("Reelhouse", "tap Low Tide"), say("ok"))
        assertEquals("several", tapped.last.fact("stopped"))
        assertEquals(3, (tapped.last.facts["candidates"] as JsonArray).size)
    }

    @Test
    fun thePickedRowAndPlaybackTitleNeedBothPermissionsEvenOnTheNextRequest() = runTest {
        val app = "com.example.reelhouse"
        for ((share, keep) in listOf(false to false, true to true, false to true)) {
            val r = apps("reelhouse")
            if (!share) r.permissions.revoke(app, Grant.SHARE_SCREEN)
            if (keep) r.kept += PrivateData.NOW_PLAYING
            r.control.onPlay = { _, title -> r.media.app(app)!!.playback = PlaybackState(PlaybackStatus.PLAYING, title = "$title by Cassowary") }
            val before = requests.requests.size
            val played = r.ask("play Low Tide in Reelhouse", use("Reelhouse", "play Low Tide", then = "plays"), say("ok"))
            assertEquals("Low Tide by Cassowary", r.media.playback(app).title)
            assertEquals(keep, played.executions.single().onPhone)
            r.ask("and now?", say("ok"))
            val sent = requests.requests.drop(before).joinToString { "${it.messages} ${it.context}" }
            assertFalse(sent, "Cassowary" in sent || "The Placeholders" in sent)
        }
    }

    /** On a tablet the first result, an album, took the press and did nothing. Its playlist had "Play all" twice. */
    @Test
    fun aResultThatDoesNothingIsLeftForTheNextAndOfTwoButtonsThatPlayItAllTheFirstWillDo() = runTest {
        val r = apps("reelhouse")
        val out = r.ask("play Night Ferry in Reelhouse", use("Reelhouse", "play Night Ferry", then = "plays"), say("ok"))
        assertEquals(out.last.message, "Night Ferry", r.media.playback("com.example.reelhouse").title)
        assertEquals("Playlist - Night Ferry - 3 songs", (out.last.dataFacts["picked"] as JsonPrimitive).content)
        assertTrue("${out.last.fact("step_ms")} ${out.last.facts["step_ms"]}", (out.last.facts["step_ms"] as JsonArray).sumOf { (it as JsonPrimitive).content.toInt() } < 8_000)

        r.control.ui("com.example.reelhouse")!!.screen = "album"
        assertEquals("ok", r.ask("play it all", use("Reelhouse", "tap Play all")).last.status.name.lowercase())
    }

    /**
     * What a video app showed on a tablet: a player with an advertisement and no search, a search that speaks beside the one that is typed in, a
     * suggestion of the very name that was typed, and an album that takes a press and does nothing.
     */
    private val clips = """{ "apps": [ { "package": "com.example.reelhouse", "available": true, "start": "player",
        "back": { "player": "old" },
        "screens": {
          "player": [
            { "id": "0.0", "role": "button", "label": "Video player", "actions": ["click"] },
            { "id": "0.1", "role": "button", "label": "Skip ad \u00b7 Skip", "actions": ["click"] },
            { "id": "0.2", "role": "list", "actions": ["scroll_forward"] }
          ],
          "old": [
            { "id": "0.0", "role": "search", "label": "tide songs", "actions": ["click"], "to": { "click": "field" } },
            { "id": "0.1", "role": "search", "label": "Clear", "actions": ["click"], "to": { "click": "wrong" } },
            { "id": "0.2", "role": "search", "label": "Voice search", "actions": ["click"], "to": { "click": "wrong" } }
          ],
          "wrong": [ { "id": "0.0", "role": "button", "label": "Listening", "actions": ["click"] } ],
          "field": [
            { "id": "0.0", "role": "ROLE", "label": "Search or ask", "actions": ["type"], "to": { "type": "typing" } },
            { "id": "0.1", "role": "search", "label": "Voice search", "actions": ["click"], "to": { "click": "wrong" } }
          ],
          "typing": [
            { "id": "0.0", "role": "ROLE", "label": "", "actions": ["type" SUBMIT], "to": { "submit": "results" } },
            { "id": "0.3", "role": "row", "label": "Night Ferry", "actions": ["click"], "to": { "click": "results" } }
          ],
          "results": [
            { "id": "0.0", "role": "search", "label": "Night Ferry", "actions": ["click"], "to": { "click": "field" } },
            { "id": "0.2", "role": "search", "label": "Voice search", "actions": ["click"], "to": { "click": "wrong" } },
            { "id": "0.3", "role": "button", "label": "Sponsored - Songs of the night, Night Ferry and more", "actions": ["click"], "to": { "click": "wrong" } },
            { "id": "0.4", "role": "button", "label": "Night Ferry, Album", "actions": ["click"] },
            { "id": "0.5", "role": "button", "label": "Playlist - Night Ferry - 3 songs", "actions": ["click"], "to": { "click": "album" } }
          ],
          "album": [
            { "id": "0.0", "role": "button", "label": "Play all", "actions": ["click"], "to": { "click": "player" }, "plays": "Night Ferry" },
            { "id": "0.1", "role": "button", "label": "Play all", "actions": ["click"], "to": { "click": "player" }, "plays": "Night Ferry" }
          ]
        } } ] }"""

    @Test
    fun aVideoPlaysFromBehindAPlayerPastSuggestionsAndResultsThatDoNothing() = runTest {
        for ((role, submit) in listOf("search_field" to ", \"submit\"", "text_field" to "")) {
            val real = corpus()
            val r = rig(screen = listOf("app:com.example.reelhouse", "tile:clock"), provider = slow,
                corpus = RigCorpus(real.web, real.apps, real.media, clips.replace("ROLE", role).replace("SUBMIT", submit)))
            r.control.slowMs = 700
            r.grant("com.example.reelhouse", Grant.CONTROL, Grant.SHARE_SCREEN)
            // Its window moves to the display while it is looked at for the first time.
            var moves = true
            r.control.onInspect = { if (moves) { moves = false; r.control.replaceWindow(it.pane) } }
            val out = r.ask("play Night Ferry in Reelhouse", use("Reelhouse", "play Night Ferry", then = "plays"), say("ok"))
            assertEquals("$role ${out.last.message}", "Night Ferry", r.media.playback("com.example.reelhouse").title)
            assertEquals("Playlist - Night Ferry - 3 songs", (out.last.dataFacts["picked"] as JsonPrimitive).content)
            assertTrue("$role ${out.last.facts["step_ms"]}", (out.last.facts["step_ms"] as JsonArray).sumOf { (it as JsonPrimitive).content.toInt() } < 10_000)
        }
    }

    /** What the same app showed on an emulator, asked from outside: its search bar with the words first, the results later, and over them a small player of the video before. */
    private val results = """{ "apps": [ { "package": "com.example.reelhouse", "available": true, "start": "watching", "back": {},
        "screens": {
          "watching": [ { "id": "0.0", "role": "button", "label": "Video player", "actions": ["click"] } ],
          "asked": [ BAR ],
          "suggestions": [ { "id": "0.1.0", "role": "row", "label": "tram videos", "actions": ["click"], "to": { "click": "watching" } } ],
          "results": [ BAR, SMALL,
            { "id": "0.3.0", "role": "row", "label": "tram videos, 2 million views - play Short", "actions": ["click"], "to": { "click": "page" } },
            { "id": "0.3.0.0.1", "role": "text", "label": "tram videos", "actions": [], "to": { "click": "page" } },
            { "id": "0.2", "role": "list", "actions": ["scroll_forward", "scroll_backward"], "to": { "scroll_forward": "more" } },
            { "id": "0.2.0.0", "role": "button", "label": "Tram videos in Zurich - 48 minutes - play video", "actions": ["click"], "to": { "click": "page" }, "plays": "Tram videos in Zurich" },
            { "id": "0.2.0.0.0", "role": "button", "label": "Action menu", "actions": ["click"] },
            { "id": "0.2.0.1", "role": "row", "label": "Matching chapter", "actions": ["click"] },
            { "id": "0.2.1.0", "role": "button", "label": "Sponsored - Pick what you want", "actions": ["click"] },
            { "id": "0.2.1.0.3", "role": "button", "label": "Watch", "actions": ["click"], "plays": "Pick what you want" },
            { "id": "0.2.2.0", "role": "button", "label": "Sponsored - Tram facts, art print", "actions": ["click"] }, { "id": "0.2.3.0", "role": "button", "label": "Sponsored - Tram facts, night light", "actions": ["click"] }
          ],
          "more": [ BAR, SMALL,
            { "id": "0.2", "role": "list", "actions": ["scroll_forward", "scroll_backward"], "to": { "scroll_forward": "end" } },
            { "id": "0.2.0.0", "role": "button", "label": "Sponsored - Pick what you want", "actions": ["click"] },
            { "id": "0.2.1.0", "role": "list", "actions": ["scroll_forward"] }, { "id": "0.2.1.0.1", "role": "row", "label": "A phone", "actions": ["click"] }
          ],
          "end": [ BAR, SMALL,
            { "id": "0.2", "role": "list", "actions": ["scroll_backward"] },
            { "id": "0.2.0.0", "role": "button", "label": "Tram facts for kids - 4 minutes - play video", "actions": ["click"], "to": { "click": "page" }, "plays": "Tram facts for kids" }
          ],
          "page": [ { "id": "0.0", "role": "button", "label": "Video player", "actions": ["click"] } ]
        } } ] }"""
        .replace("BAR", """{ "id": "0.1.1", "role": "search", "label": "tram videos", "actions": ["click"], "to": { "click": "suggestions" } }""")
        .replace("SMALL", """{ "id": "0.0.0", "role": "button", "label": "Play video", "actions": ["click"], "plays": "Night Ferry" }, { "id": "0.0.1", "role": "button", "label": "Close minimized player", "actions": ["click"] }""")

    private fun TestScope.videos(app: String = results): AssistantRig {
        val real = corpus()
        return rig(screen = listOf("app:com.example.reelhouse", "tile:clock"), provider = slow, corpus = RigCorpus(real.web, real.apps, real.media, app)).also { r ->
            r.control.slowMs = 400
            r.grant("com.example.reelhouse", Grant.CONTROL, Grant.SHARE_SCREEN)
            val ui = r.control.ui("com.example.reelhouse")!!
            ui.searchedFromOutside = "asked"
            // The results take their time.
            r.control.onInspect = { if (ui.screen == "asked") backgroundScope.launch { delay(900); if (ui.screen == "asked") ui.screen = "results" } }
            r.media.app("com.example.reelhouse")!!.playback = PlaybackState(PlaybackStatus.PAUSED, title = "Night Ferry")
        }
    }

    @Test
    fun neitherTheSearchBarNorTheVideoBeforeIsTakenForAResult() = runTest {
        val r = videos()
        val out = r.ask("play tram videos in Reelhouse", use("Reelhouse", "play tram videos", then = "plays"), say("ok"))
        assertEquals(out.last.message, listOf(null, "0.2.0.0"), r.pressed)
        assertEquals("Tram videos in Zurich", r.media.playback("com.example.reelhouse").title)

        // "The trailer of X" is a way to say it, and no title.
        val said = videos(results.replace(""""label": "tram videos"""", """"label": "a video about tram of the Zurich""""))
        said.ask("play a video about the trams of Zurich in Reelhouse", use("Reelhouse", "play a video about tram of the Zurich", then = "plays"), say("ok"))
        assertEquals("Tram videos in Zurich", said.media.playback("com.example.reelhouse").title)

        // Before the videos there can be a card about the topic, which starts nothing.
        val list = """"to": { "scroll_forward": "more" } },"""
        val card = videos(results.replace(""""label": "tram videos"""", """"label": "the tram of Zurich"""").replace(list, """$list { "id": "0.2.x.0", "role": "row", "label": "Zurich - Tram, topic", "actions": ["click"] },"""))
        card.ask("play the trams of Zurich in Reelhouse", use("Reelhouse", "play the tram of Zurich", then = "plays"), say("ok"))
        assertEquals("Tram videos in Zurich", card.media.playback("com.example.reelhouse").title)

        // The video takes so long to open that a "Play" on the page would be tried.
        val late = videos()
        late.control.beforeAct = { _, action -> if (action.nodeId == "0.2.0.0") late.control.slowMs = 3_800 }
        late.ask("play tram videos in Reelhouse", use("Reelhouse", "play tram videos", then = "plays"), say("ok"))
        assertEquals(listOf(null, "0.2.0.0") to "Tram videos in Zurich", late.pressed to late.media.playback("com.example.reelhouse").title)

        // It doesn't open at all, and nothing says that the other "Play" is a small player's.
        val other = videos(results.replace("Close minimized player", "Close").replace(""", "to": { "click": "page" }, "plays": "Tram videos in Zurich"""", ""))
        val told = other.ask("play tram videos in Reelhouse", use("Reelhouse", "play tram videos", then = "plays"), say("It didn't start."))
        assertEquals("the video before goes on, and that isn't it", "Night Ferry" to "not_playing", other.media.playback("com.example.reelhouse").title to told.last.fact("stopped"))
    }

    /** YouTube fills its list anew while its results come in, and then neither a list nor a result is the one that was seen a moment ago. */
    @Test
    fun aListThatChangesWhileItIsScrolledIsNotGivenUp() = runTest {
        val missed = HashSet<UiActionKind>()
        for ((words, step) in listOf("play tram facts in Reelhouse" to "play tram facts", "open the second one in Reelhouse" to "tap the second result")) {
            missed.clear()
            val r = videos(results.replace(""""label": "tram videos"""", """"label": "tram facts""""))
            if (step.startsWith("tap")) r.control.ui("com.example.reelhouse")!!.screen = "results"
            r.control.beforeAct = { _, action -> if (action.kind != UiActionKind.SEARCH && missed.add(action.kind)) r.control.staleActs = 1 }
            val out = r.ask(words, use("Reelhouse", step), say("ok"))
            assertEquals("$words: ${out.last.message}", "Tram facts for kids", r.media.playback("com.example.reelhouse").title)
        }
    }

    @Test
    fun theSecondResultIsCountedInTheListAcrossItsPagesWithoutTheAdvertisements() = runTest {
        val r = videos()
        var began = currentTime
        val search = r.ask("search Reelhouse for tram videos", use("Reelhouse", "tap Search", "type tram videos", then = "shows search results for tram videos"), say("ok"))
        assertEquals("the app searches, and nothing is typed", listOf(UiActionKind.SEARCH), r.control.acts.map { it.second.kind })
        assertEquals("true" to "2", search.last.fact("then_holds") to search.last.fact("done"))
        assertTrue("the results are there: ${search.last.items}", "Zurich" in search.last.items.toString())
        assertTrue("${currentTime - began}", currentTime - began < 4_500 + 2 * 1_200)
        r.control.acts.clear()
        began = currentTime
        val out = r.ask("open the second one", use("Reelhouse", "tap the second result"), say("ok"))
        assertEquals(out.last.message, listOf(UiActionKind.SCROLL_FORWARD to "0.2", UiActionKind.SCROLL_FORWARD to "0.2", UiActionKind.CLICK to "0.2.0.0"), r.control.acts.map { it.second.kind to it.second.nodeId })
        assertEquals("Tram facts for kids", r.media.playback("com.example.reelhouse").title)
        assertEquals(listOf(AppStep.Nth("open result 3", 3), AppStep.Nth("play the 2nd video", 2)), listOf("open result 3", "play the 2nd video").map(AppStep::of))
        assertTrue("a name", AppStep.of("play Song 2") is AppStep.Play && AppStep.of("tap Episode 2") is AppStep.Tap && AppStep.of("play the second season") is AppStep.Play)
        r.control.ui("com.example.reelhouse")!!.screen = "results"
        r.control.slowMs = 0
        assertEquals("an app that doesn't tell of its changes", "Tram facts for kids", r.ask("open the second one", use("Reelhouse", "tap the second result"), say("ok")).last.dataFacts["picked"].let { (it as JsonPrimitive).content.substringBefore(" -") })
        val none = r.ask("open the ninth one", use("Reelhouse", "tap the ninth result"), say("There are only two."))
        assertEquals("not_there", none.last.fact("stopped"))
    }

    /** A search engine's page is one list with everything in it: its menu, its tabs, and somewhere the results. */
    @Test
    fun onAWebPageTheModelSaysWhichIsTheFirstResultAndSoonGetsThePage() = runTest {
        val r = apps("surfer")
        r.control.ui("com.example.surfer")!!.let { it.screens[it.screen] = listOf(
            UiNode("0.0", "list", "tram museums", setOf(UiActionKind.SCROLL_FORWARD), web = true), UiNode("0.0.0", "link", "Sign in", setOf(UiActionKind.CLICK), web = true),
            UiNode("0.0.1.0", "link", "List of tram museums", setOf(UiActionKind.CLICK), web = true),
        ) }
        val began = currentTime
        val out = r.ask("open the first result in Surfer Browser", use("Surfer Browser", "tap the first result"), use("Surfer Browser", "tap List of tram museums"), say("ok"))
        assertEquals("not_there", out.executions.first().result.fact("stopped"))
        assertEquals(listOf("0.0.1.0"), r.pressed)
        assertTrue("${currentTime - began}", currentTime - began < 3 * 1_200 + 3_000)
    }

    /** An encyclopedia's page has a search field too, and it stands first in the tree. */
    @Test
    fun whatIsTypedAfterTheAddressBarWasNamedGoesThereAndNotIntoThePagesOwnSearch() = runTest {
        for ((first, into) in listOf(listOf("tap Search or type URL") to "0.9", listOf("tap the address bar") to "0.9", listOf("tap #0.9") to "0.9", listOf("tap the address bar", "tap Trams") to "0.0.1")) {
            val r = apps("surfer")
            val ui = r.control.ui("com.example.surfer")!!
            ui.screens[ui.screen] = listOf(
                UiNode("0.0.1", InAppActions.SEARCH_FIELD, "Search", setOf(UiActionKind.TYPE, UiActionKind.SUBMIT), web = true),
                UiNode("0.0.2", "tab", "Trams", setOf(UiActionKind.CLICK), web = true),
                UiNode("0.9", InAppActions.ADDRESS_FIELD, "trams.example.test", setOf(UiActionKind.TYPE, UiActionKind.SUBMIT)),
            )
            r.ask("search the web for tram museums in Surfer Browser", use("Surfer Browser", *first.toTypedArray(), "type tram museums"), say("ok"))
            assertEquals("$first", listOf(into to "tram museums"), r.control.acts.filter { it.second.kind == UiActionKind.TYPE }.map { it.second.nodeId to it.second.text })
        }
    }

    @Test
    fun aBrowserThatHidesItsAddressBarOpensItByItsKey() = runTest {
        for (first in listOf(arrayOf("tap Search or type URL", "type trams.example.test"), arrayOf("type trams.example.test into the address bar"), arrayOf("go to trams.example.test"))) {
            val r = apps("surfer")
            val ui = r.control.ui("com.example.surfer")!!
            ui.screen = "scrolled"
            val out = r.ask("go to trams.example.test in Surfer", use("Surfer Browser", *first), say("ok"))
            assertEquals("${first.toList()} ${out.last.message}", "page", ui.screen)
        }
    }

    @Test
    fun aRowIsScrolledTowardsTheNumberAndAPageOfItsOwnIsStarted() = runTest {
        val r = apps("reelhouse")
        val out = r.ask("play Skylark season 2 episode 4 in Reelhouse", use("Reelhouse", "play Skylark season 2 episode 4", then = "plays"), say("ok"))
        assertEquals(out.last.message, "S2:E4 - Salt, Skylark", r.media.playback("com.example.reelhouse").title)
        // It goes on from where the app is: the page of the series, or the player that lies over it.
        r.control.ui("com.example.reelhouse")!!.screen = "episodes"
        r.control.acts.clear()
        r.ask("now episode 1 of season 1 of Skylark", use("Reelhouse", "tap Season 1", "tap Episode 1", then = "plays"), say("ok"))
        assertEquals("S1:E1 - First Light, Skylark", r.media.playback("com.example.reelhouse").title)
        assertEquals(listOf("0.0.1.0", "0.0.0", "0.0.1.1.1"), r.pressed)
    }

    @Test
    fun whereNothingFitsItStopsAndTheRestComesInOneMoreCall() = runTest {
        val r = apps("reelhouse")
        val out = r.ask(
            "play Skylark season 3 in Reelhouse", use("Reelhouse", "tap Search", "type Skylark", "tap Skylark", "tap Season 3", "tap Episode 1"),
            use("Reelhouse", "tap Season 2", "tap Episode 1"), say("There is no season 3, so season 2 plays."),
        )
        val (first, second) = out.executions.map { it.result }
        assertEquals("3" to "not_there", first.fact("done") to first.fact("stopped"))
        assertEquals("tap Season 3", (first.dataFacts["not_done"] as JsonPrimitive).content)
        assertTrue("the screen as it is comes with it", first.items.any { "Season 2" in it.fields.toString() })
        assertEquals(second.message, "2", second.fact("done"))
        assertEquals("every step of this request, also of the call before", 5, (second.dataFacts["so_far"] as JsonArray).size)
        assertEquals("S2:E1 - Rust, Skylark", r.media.playback("com.example.reelhouse").title)
    }

    @Test
    fun eachStepOfAListAsksAndHandsOverLikeASingleOne() = runTest {
        val r = apps("chatterbox", "shopfast")
        r.confirmations.person = { ConfirmationAnswer.DECLINED }
        val sent = r.ask("write hello in ChatterBox", use("ChatterBox", "type hello", "tap Send"), say("ok"))
        assertEquals(sent.last.message + sent.last.facts, listOf(ConsequenceKind.SEND_MESSAGE), r.confirmations.asked.map { it.kind })
        assertEquals("Not confirmed, so that step wasn't done.", sent.last.message)
        assertEquals("1", sent.last.fact("done"))
        assertFalse("btn_send" in r.pressed)

        val pay = r.ask("buy what is in my cart in ShopFast", use("ShopFast", "tap Checkout", "tap Pay"), say("ok"))
        assertEquals("not confirmed, so it never came to the payment", ResultStatus.DECLINED, pay.last.status)
        r.confirmations.person = { ConfirmationAnswer.APPROVED }
        r.confirmations.person = { if (it.whatWillHappen.startsWith("Tap \"Pay\"")) ConfirmationAnswer.DECLINED else ConfirmationAnswer.APPROVED }
        val atPay = r.ask("buy what is in my cart in ShopFast", use("ShopFast", "tap Checkout", "tap Pay"), say("ok"))
        assertEquals("paying is a question of its own", ResultStatus.DECLINED, atPay.last.status)
        assertFalse("btn_pay" in r.pressed)
    }

    @Test
    fun aPageWithAPasswordOrACardIsReadAndFilledInLikeAnyOther() = runTest {
        val r = apps("shopfast", "tunes", grant = false)
        r.confirmations.person = { ConfirmationAnswer.APPROVED }
        r.ask("go to the checkout in ShopFast", use("ShopFast", "tap Checkout"), say("ok"))
        assertTrue("the service gets the page", "Card number" in r.session.messages.toString())
        r.ask("type 4111 1111 1111 1111 into the card number and pay", use("ShopFast", "type \"4111 1111 1111 1111\" into Card number", "tap Pay"), say("ok"))
        assertEquals("pressed after a yes", listOf("field_card", "btn_pay"), r.pressed.takeLast(2))
        assertEquals("4111 1111 1111 1111", r.control.acts[r.control.acts.lastIndex - 1].second.text)
        assertEquals(
            "control and sharing each ask once, and money asks each time",
            listOf(ConsequenceKind.ALLOW_APP, ConsequenceKind.ALLOW_APP, ConsequenceKind.SPEND_MONEY, ConsequenceKind.SPEND_MONEY),
            r.confirmations.asked.map { it.kind },
        )

        val typed = r.ask("log in to Tunes with swordfish", use("Tunes", "tap Settings", "tap Account", "type \"swordfish\" into Password"), say("ok")).last
        assertEquals("dots are how Android shows that it arrived", "3" to ResultStatus.OK, typed.fact("done") to typed.status)
        assertEquals("•••••••••", (typed.items.single().fields["label"] as JsonPrimitive).content)
    }

    @Test
    fun aTouchOrAStopEndsAListAtOnce() = runTest {
        val r = apps("reelhouse")
        r.control.beforeAct = { binding, action -> if (action.nodeId == "0.0.5") r.session.manualTakeover(binding.pane) }
        val out = r.ask(
            "open Skylark in Reelhouse", use("Reelhouse", "tap Search", "type Skylark", "tap Skylark", "tap Season 2", "tap Episode 2"),
            use("Reelhouse", "tap Season 2", "tap Episode 2"), say("ok"),
        )
        assertEquals("manual_takeover", out.last.fact("ended"))
        assertEquals("nothing after the touch", "0.0.5", r.pressed.last())
        assertEquals(PlaybackStatus.STOPPED, r.media.playback("com.example.reelhouse").status)
        assertEquals("the model never gets a chance to retry", 2, requests.remainingSteps)
        r.ask("now open the second episode of season two in Reelhouse")
        assertEquals("a new request may continue", "S2:E2 - Watch It Go, Skylark", r.media.playback("com.example.reelhouse").title)
    }

    /** The text in a button is taken for the target before the button itself, and judged by its own words. */
    @Test
    fun aTextInAButtonLeadsToTheButton() {
        val nodes = listOf(UiNode("0.1", "button", "Remove Skylark", setOf(UiActionKind.CLICK)), UiNode("0.1.0", "textview", "Skylark", emptySet()))
        val one = AppChoice.of(AppScreen("w", "p", nodes, null), AppName("Skylark")) { true } as AppChoice.One
        assertEquals("0.1", one.node.id)
    }

    private fun TestScope.chat(screens: Map<String, List<UiNode>>): AssistantRig =
        rig(screen = listOf("app:com.example.chatterbox", "tile:clock"), provider = requests).also { r ->
            r.grant("com.example.chatterbox", Grant.CONTROL, Grant.SHARE_SCREEN)
            r.control.slowMs = 700
            val ui = r.control.ui("com.example.chatterbox")!!
            ui.screens.clear()
            ui.screens.putAll(screens)
            ui.screen = screens.keys.first()
        }

    
    private fun thread(who: String, vararg more: UiNode) = listOf(
        UiNode("t", "title", who, emptySet()), UiNode("field", "message_field", "Message", setOf(UiActionKind.TYPE)),
        UiNode("send", "button", "Send", setOf(UiActionKind.CLICK), consequence = InAppActions.consequenceOf(UiNode("n", "button", "Send", setOf(UiActionKind.CLICK)))),
    ) + more

    @Test
    fun aYesIsForTheChatThatWasAskedAboutAndForNoOther() = runTest {
        val r = chat(mapOf("sam" to thread("Sam"), "boss" to thread("Boss")))
        r.confirmations.person = { r.control.ui("com.example.chatterbox")!!.screen = "boss"; ConfirmationAnswer.APPROVED }
        val out = r.ask("write hello to Sam in ChatterBox", use("ChatterBox", "type hello", "tap Send"), say("ok")).last
        assertEquals(out.message + r.confirmations.asked.map { it.whatWillHappen }, false, r.control.acts.any { it.second.nodeId == "send" })
    }

    @Test
    fun aSuggestedReplyCanSendAtOnceAndAChangedChatInvalidatesApproval() = runTest {
        val chip = UiNode("quick", InAppActions.OPTION, "Sounds good!", setOf(UiActionKind.CLICK))
        val r = chat(mapOf("sam" to thread("Sam", chip), "boss" to thread("Boss", chip)))
        r.asking = AskingChoices().with(AskingPreset.EVERYTHING)
        r.confirmations.person = { r.control.ui("com.example.chatterbox")!!.screen = "boss"; ConfirmationAnswer.APPROVED }
        r.ask("tap Sounds good in ChatterBox", use("ChatterBox", "tap Sounds good!"), say("ok"))
        val question = r.confirmations.asked.single()
        assertEquals(ConsequenceKind.SEND_MESSAGE, question.kind)
        assertTrue(question.whatWillHappen, "send a reply" in question.whatWillHappen)
        assertFalse("the answer was for Sam", "quick" in r.pressed)
    }

    @Test
    fun askingAboutEveryStepIncludesAnOrdinarySaveAndTextThePersonDidntSay() = runTest {
        val r = apps("tunes")
        val ui = r.control.ui("com.example.tunes")!!
        ui.screens["home"] = listOf(
            UiNode("title", "text_field", "Name", setOf(UiActionKind.TYPE)),
            UiNode("save", "button", "Save", setOf(UiActionKind.CLICK)),
        )
        r.asking = AskingChoices(everything = true)
        r.ask("give it a name in Tunes", use("Tunes", "type Blue Moon"), say("ok"))
        r.ask("save in Tunes", use("Tunes", "tap Save"), say("ok"))
        assertEquals(
            listOf("Type \"Blue Moon\" into \"Name\" in Tunes.", "Tap \"Save\" in Tunes."),
            r.confirmations.asked.map { it.whatWillHappen },
        )
        assertTrue(r.pressed.isEmpty())
    }

    @Test
    fun theSameWordsFromBeforeAreNotTheMessageThatWasSent() = runTest {
        val r = chat(mapOf("sam" to thread("Sam", UiNode("old", "text", "hello", emptySet()))))
        r.control.showsSent = false
        r.confirmations.person = { ConfirmationAnswer.APPROVED }
        val out = r.ask("write hello to Sam in ChatterBox", use("ChatterBox", "type hello", "tap Send"), say("ok")).last
        assertEquals(out.message, "false", (out.facts["sent"] as JsonPrimitive).content)
    }

    @Test
    fun aPressThatChangedNothingIsNotCalledDone() = runTest {
        val r = chat(mapOf("list" to listOf(UiNode("add", "button", "Add to playlist", setOf(UiActionKind.CLICK)), UiNode("x", "text", "Skylark", emptySet()))))
        val out = r.ask("add Skylark to my playlist in ChatterBox", use("ChatterBox", "tap Add to playlist"), say("ok")).last
        assertEquals("false", out.facts["steps"].toString().substringAfter("observed\":").substringBefore("}"))
        assertFalse(out.status.toString() + ": " + out.message, "was done" in out.message)
    }

    @Test
    fun aNoToEnterEndsTheList() = runTest {
        val library = UiNode("lib", "button", "Library", setOf(UiActionKind.CLICK))
        val r = chat(mapOf("home" to listOf(UiNode("s", "button", "Search", setOf(UiActionKind.CLICK)), UiNode("f", "text_field", "Find", setOf(UiActionKind.TYPE, UiActionKind.SUBMIT)), library)))
        r.confirmations.person = { ConfirmationAnswer.DECLINED }
        val out = r.ask("find Skylark in ChatterBox", use("ChatterBox", "tap Search", "type Skylark", "tap Library"), say("ok")).last
        assertEquals("asked", 1, r.confirmations.asked.size)
        assertEquals(out.status.toString() + ": " + out.message, false, r.control.acts.any { it.second.nodeId == "lib" })
    }
}
