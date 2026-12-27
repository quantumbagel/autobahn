// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.scenario

import dev.quantumbagel.autobahn.assistant.provider.ModelMessage
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.support.call
import dev.quantumbagel.autobahn.assistant.support.rig
import dev.quantumbagel.autobahn.assistant.support.say
import dev.quantumbagel.autobahn.assistant.support.step
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.core.screen.PaneContent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** F-14: `:core` request ids are unique per turn and call position whatever ids the provider sends. */
class ToolCallIdTest {
    private fun tiles(r: dev.quantumbagel.autobahn.assistant.fake.AssistantRig) =
        r.editor.live.layout.panes.mapNotNull { (it.content as? PaneContent.Tile)?.tileId }

    private fun requestIds(out: dev.quantumbagel.autobahn.assistant.session.TurnOutcome) =
        out.executions.map { (it.result.facts["request_id"] as JsonPrimitive).content }

    @Test
    fun twoEditsWithBlankIdsBothApply() = runTest {
        val provider = ScriptedProvider(
            listOf(
                step(
                    call("layout_place", "content" to "tile:trip", "beside" to "p1").copy(id = ""),
                    call("layout_place", "content" to "tile:clock", "beside" to "p2").copy(id = ""),
                ),
                say("Done."),
            ),
        )
        val r = rig(screen = listOf("tile:media", "tile:weather"), provider = provider)
        r.park()
        val out = r.session.submit(UserInput.Typed("add the trip and the clock"))
        assertEquals(listOf(ResultStatus.OK, ResultStatus.OK), out.executions.map { it.result.status })
        assertEquals(4, r.editor.live.layout.panes.size)
        assertEquals(setOf("media", "weather", "trip", "clock"), tiles(r).toSet())
        assertNotEquals(requestIds(out)[0], requestIds(out)[1])
        // The history the next request carries has unique, matching ids for both calls.
        val calls = r.session.messages.filterIsInstance<ModelMessage.Assistant>().flatMap { it.toolCalls }.map { it.id }
        val outputs = r.session.messages.filterIsInstance<ModelMessage.ToolOutput>().map { it.callId }
        assertEquals(2, calls.toSet().size)
        assertEquals(calls, outputs)
        assertEquals(true, calls.none { it.isBlank() })
    }

    @Test
    fun aDuplicateIdForADifferentCallInALaterRoundStillApplies() = runTest {
        val provider = ScriptedProvider(
            listOf(
                step(call("layout_place", "content" to "tile:trip", "beside" to "p1").copy(id = "call_0")),
                step(call("layout_place", "content" to "tile:clock", "beside" to "p1").copy(id = "call_0")),
                say("Done."),
            ),
        )
        val r = rig(screen = listOf("tile:media", "tile:weather"), provider = provider)
        r.park()
        val out = r.session.submit(UserInput.Typed("add two"))
        assertEquals(4, r.editor.live.layout.panes.size)
        assertNotEquals(requestIds(out)[0], requestIds(out)[1])
    }

    @Test
    fun aTrueReplayOfTheSameCallIsNotAppliedTwice() = runTest {
        val place = call("layout_place", "content" to "tile:trip", "beside" to "p1").copy(id = "call_7")
        val provider = ScriptedProvider(listOf(step(place), step(place), say("Done.")))
        val r = rig(screen = listOf("tile:media", "tile:weather"), provider = provider)
        r.park()
        val out = r.session.submit(UserInput.Typed("add the trip"))
        assertEquals(3, r.editor.live.layout.panes.size)
        assertEquals(ResultStatus.DUPLICATE, out.executions[1].result.status)
    }
}
