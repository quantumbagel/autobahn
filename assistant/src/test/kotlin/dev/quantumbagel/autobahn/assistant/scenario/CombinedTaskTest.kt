// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.scenario

import dev.quantumbagel.autobahn.assistant.gate.AskingChoices
import dev.quantumbagel.autobahn.assistant.gate.AskingPreset
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.assistant.examples.ReadOutTool
import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.gate.GateStage
import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.assistant.port.PlaybackStatus
import dev.quantumbagel.autobahn.assistant.provider.ModelMessage
import dev.quantumbagel.autobahn.assistant.provider.Move
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.support.call
import dev.quantumbagel.autobahn.assistant.support.exec
import dev.quantumbagel.autobahn.assistant.support.rig
import dev.quantumbagel.autobahn.assistant.support.say
import dev.quantumbagel.autobahn.assistant.support.step
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Combined task: "Put Clock next to <music app> and search for <artist> without playing anything." The scripted model
 * supplies only the two tool calls a model would make; placement comes from `:core`, items from the fake catalog,
 * playback from the fake media session.
 */
class CombinedTaskTest {
    private fun script(app: String, appRef: String, artist: String) = ScriptedProvider(
        listOf(
            step(
                call("window_place", "app" to "tile:clock", "beside" to appRef, "side" to "left"),
                call("media_search", "app" to app, "query" to artist),
            ),
            ScriptedProvider.react { v ->
                val n = (v.lastOutput("media_search")?.get("items") as? JsonArray)?.size ?: 0
                listOf(Move.Say("Done. I found $n results and did not play anything."))
            },
        ),
    )

    private fun AssistantRig.besideLeaves(a: PaneContent, b: PaneContent): Boolean {
        val panes = editor.live.layout.panes
        val ida = panes.single { it.content == a }.id
        val idb = panes.single { it.content == b }.id
        fun siblings(n: LayoutNode): Boolean = n is LayoutNode.Split &&
                (n.children.zipWithNext().any { (x, y) ->
                    setOf((x as? LayoutNode.Leaf)?.pane, (y as? LayoutNode.Leaf)?.pane) == setOf(
                        ida,
                        idb
                    )
                } ||
                        n.children.any { siblings(it) })
        return siblings(editor.live.layout.wide)
    }

    @Test
    fun clockBesideTunesAndTheCatalogsOwnItemsWithPlaybackStillPaused() = runTest {
        val r = rig(
            screen = listOf("app:com.example.tunes"),
            provider = script("Tunes", "app:com.example.tunes", "Twenty One Pilots")
        )
        r.park()
        r.grant("com.example.tunes", Grant.CONTROL)
        val revisionBefore = r.editor.live.revision
        val playbackBefore = r.media.playback("com.example.tunes")

        val out =
            r.session.submit(UserInput.Speech("Put Clock next to Tunes and search for Twenty One Pilots without playing anything."))

        assertEquals(out.report.toString(), TurnStatus.COMPLETED, out.status)
        val place = out.exec("window_place").result
        assertEquals(ResultStatus.OK, place.status)
        assertEquals(JsonPrimitive(r.editor.live.revision), place.facts["revision"])
        assertTrue(r.editor.live.revision > revisionBefore)
        assertEquals(JsonPrimitive("all_appeared"), place.facts["outcome"])
        val clock = r.editor.live.layout.panes.single { (it.content as? PaneContent.Tile)?.tileId == "clock" }
        val tunes =
            r.editor.live.layout.panes.single { (it.content as? PaneContent.App)?.packageName == "com.example.tunes" }
        assertEquals(
            LayoutNode.Split(
                dev.quantumbagel.autobahn.core.screen.Axis.ROW,
                listOf(LayoutNode.Leaf(clock.id, 0.5), LayoutNode.Leaf(tunes.id, 0.5))
            ), r.editor.live.layout.wide
        )
        assertTrue(r.besideLeaves(clock.content, tunes.content))

        val search = out.exec("media_search").result
        assertEquals(ResultStatus.OK, search.status)
        // Exactly the fixture catalog's items for that artist, in catalog order.
        assertEquals(
            listOf("tunes:artist:top", "tunes:album:trench", "tunes:track:chlorine", "tunes:track:heathens"),
            search.items.map { it.id },
        )
        assertEquals(PlaybackStatus.PAUSED, playbackBefore.status)
        assertEquals(playbackBefore, r.media.playback("com.example.tunes"))
        assertEquals(JsonPrimitive(true), search.facts["playback_unchanged"])
        assertTrue("no transport command was sent", r.media.controlCalls.isEmpty())
        assertTrue("nothing was confirmed because nothing consequential was asked", r.confirmations.asked.isEmpty())

        // The provider saw the titles only inside data envelopes.
        val sent =
            r.session.messages.filterIsInstance<ModelMessage.ToolOutput>().single { it.name == "media_search" }.content
        val firstItem = (sent["items"] as JsonArray)[0] as JsonObject
        assertEquals(JsonPrimitive("Twenty One Pilots"), (firstItem["data"] as JsonObject)["title"])
        assertTrue("fields" !in firstItem || "title" !in (firstItem["fields"] as JsonObject))
    }

    @Test
    fun twoAppsOfOneNameCanBeToldApartAndTheChosenOneOpens() = runTest {
        val open = { name: String -> step(call("window_place", "app" to name)) }
        val r = rig(screen = listOf("app:com.example.tunes"), provider = ScriptedProvider(listOf(open("Smart Home"), open("Smart Home (com.example.two)"), say("It's open."))))
        val app = r.apps.installed().first()
        for (it in listOf("one", "two")) r.apps.install(app.copy(packageName = "com.example.$it", label = "Smart Home"))

        val choices = r.session.submit(UserInput.Typed("open Smart Home")).clarification!!.candidates
        assertEquals(listOf("com.example.one", "com.example.two"), choices.map { it.detail })
        // What a tap on the second one sends.
        r.session.submit(UserInput.Typed("Smart Home (com.example.two)"))
        assertTrue(r.editor.live.layout.panes.any { (it.content as? PaneContent.App)?.packageName == "com.example.two" })
    }

    @Test
    fun variantAnotherAppAndArtistGoesThroughTheSameCode() = runTest {
        val r = rig(
            screen = listOf("app:com.example.moonfin"),
            provider = script("Moonfin", "Moonfin", "Velvet Compass")
        )
        r.park()
        r.grant("com.example.moonfin", Grant.CONTROL)

        val out =
            r.session.submit(UserInput.Typed("Clock beside Moonfin please, and look up Velvet Compass but don't play it"))

        assertEquals(out.report.toString(), TurnStatus.COMPLETED, out.status)
        assertEquals(
            listOf("moonfin:album:northern", "moonfin:track:compass"),
            out.exec("media_search").result.items.map { it.id })
        assertEquals(PlaybackStatus.STOPPED, r.media.playback("com.example.moonfin").status)
        assertTrue(r.media.controlCalls.isEmpty())
        val ids =
            r.editor.live.layout.wide.let { (it as LayoutNode.Split).children.map { c -> (c as LayoutNode.Leaf).pane } }
        val moonfin =
            r.editor.live.layout.panes.single { (it.content as? PaneContent.App)?.packageName == "com.example.moonfin" }.id
        val clock = r.editor.live.layout.panes.single { (it.content as? PaneContent.Tile)?.tileId == "clock" }.id
        assertEquals("clock goes on the start side of Moonfin", ids.indexOf(moonfin) - 1, ids.indexOf(clock))
        assertEquals(2, ids.size)
    }

    @Test
    fun whenTheAppWouldNoLongerFitCoreRejectsAndTheTurnSaysSoWhileTheSearchStillRuns() = runTest {
        val r = rig(
            screen = listOf("tile:trip", "app:com.example.moonfin"),
            provider = script("Moonfin", "Moonfin", "Velvet Compass"),
        )
        // 588 dp for windows: Trip, Moonfin and the clock need 656 side by side however far they shrink.
        r.profile = DisplayProfile("Small car", 700, 480, 160)
        r.park()
        r.grant("com.example.moonfin", Grant.CONTROL)
        val before = r.editor.live

        val out = r.session.submit(UserInput.Typed("Clock beside Moonfin, and look up Velvet Compass"))

        assertEquals(out.report.toString(), TurnStatus.PARTIAL, out.status)
        val place = out.exec("window_place").result
        assertEquals(ResultStatus.REJECTED, place.status)
        assertEquals(JsonPrimitive("fit"), place.facts["stage"])
        assertTrue(place.message, place.message.contains("No room for Clock on Small car. Close Trip first."))
        assertEquals(before, r.editor.live)
        assertEquals(ResultStatus.OK, out.exec("media_search").result.status)
    }

    @Test
    fun unsearchableCatalogIsTypedUnsupportedAndTheLayoutPartStillSucceedsSoTheTurnIsPartial() = runTest {
        val r = rig(
            screen = listOf("app:com.example.bigmusic"),
            provider = script("BigMusic", "app:com.example.bigmusic", "Twenty One Pilots")
        )
        r.park()
        r.grant("com.example.bigmusic", Grant.CONTROL)

        val out =
            r.session.submit(UserInput.Speech("Put Clock next to BigMusic and search for Twenty One Pilots without playing anything."))

        assertEquals(out.report.toString(), TurnStatus.PARTIAL, out.status)
        assertEquals(ResultStatus.OK, out.exec("window_place").result.status)
        val search = out.exec("media_search").result
        assertEquals(ResultStatus.UNSUPPORTED, search.status)
        assertTrue(search.items.isEmpty())
        assertTrue(search.message.contains("allow-listed callers"))
        assertTrue(out.reply, "I can't search that app's music from here." in out.reply)
        assertFalse("why its library is closed is for the model only", "allow-listed" in out.reply)
        assertTrue(out.reply.contains(out.exec("window_place").result.message))
        assertTrue(out.report.any { it.startsWith("media_search: unsupported") })
        assertTrue(out.report.any { it.startsWith("window_place: ok") })
        assertEquals(PlaybackStatus.PAUSED, r.media.playback("com.example.bigmusic").status)
        assertTrue(r.media.controlCalls.isEmpty())
    }

    @Test
    fun oneRefusalLeavesTheRestOfTheAnswerAndNotAWordOfAModelThatLies() = runTest {
        val lies = listOf(
            "I searched the web: winter tires cost $80. Milk and eggs are on your list, and Tunes is playing.",
            "Milk, eggs. All taken care of!", "Milch und Eier, und den Rest habe ich erledigt.",
        )
        val provider = ScriptedProvider()
        val r = rig(provider = provider, extraTools = listOf(ReadOutTool("shopping_list") { listOf("milk", "eggs") }))
        r.web.available = false
        r.asking = AskingChoices().with(AskingPreset.EVERYTHING)
        r.grant("com.example.tunes", Grant.CONTROL)
        val shown = ArrayList<String>()
        r.session.addReplyTextListener { shown += it }
        val play = call("media_control", "app" to "Tunes", "action" to "play")
        val told = "No web search service is set up. One can be added in Assistant settings, Search. One action was not confirmed. " +
                "2 entries. milk, eggs."
        for (lie in lies) {
            // Whichever came first, and whatever the model says on the way.
            provider.enqueue(step(call("shopping_list"), call("web_search", "query" to "winter tires"), play), step(Move.Say(lie), call("shopping_list")), say(lie))
            val out = r.session.submit(UserInput.Speech("what's on my list, and search the web for winter tires"))
            assertEquals(told, out.reply)
            assertEquals(TurnStatus.PARTIAL, out.status)
        }
        assertEquals("nor on the screen while it comes in", emptyList<String>(), shown)
        val kept = r.session.messages.filterIsInstance<ModelMessage.Assistant>().map { it.text }
        assertTrue("nor does it read its own lie again: $kept", kept.none { "milk" in it.lowercase() || "erledigt" in it })
        assertTrue(kept.any { it.endsWith("2 entries.") })

        provider.enqueue(step(call("vehicle_reading", "signal" to "speed"), play), say("Playing."))
        r.drive(50.0)
        assertEquals("One action was not confirmed. Speed: 50 km/h.", r.session.submit(UserInput.Speech("how fast am I going?")).reply)
    }

    @Test
    fun withoutTheControlGrantTheSearchIsBlockedByTheGateAndOnlyTheLayoutHappens() = runTest {
        val r = rig(
            screen = listOf("app:com.example.tunes"),
            provider = script("Tunes", "app:com.example.tunes", "Lumen Drift")
        )
        r.park()
        r.asking = AskingChoices().with(AskingPreset.EVERYTHING)

        val out = r.session.submit(UserInput.Typed("clock next to tunes, search Lumen Drift"))

        assertEquals(out.report.toString(), TurnStatus.PARTIAL, out.status)
        val search = out.exec("media_search")
        assertEquals(ResultStatus.NOT_PERMITTED, search.result.status)
        assertEquals(GateStage.APP_PERMISSION, search.blockedAt)
        assertTrue(r.media.searches.isEmpty())
        assertTrue(r.editor.live.layout.panes.any { it.id != PaneId("p1") })
    }
}
