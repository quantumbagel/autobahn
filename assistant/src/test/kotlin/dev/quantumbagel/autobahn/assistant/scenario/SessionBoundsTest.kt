// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.scenario

import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.assistant.metrics.CancelCause
import dev.quantumbagel.autobahn.assistant.port.ConfirmationAnswer
import dev.quantumbagel.autobahn.assistant.provider.FailureKind
import dev.quantumbagel.autobahn.assistant.provider.ModelEvent
import dev.quantumbagel.autobahn.assistant.provider.ModelMessage
import dev.quantumbagel.autobahn.assistant.provider.ModelProvider
import dev.quantumbagel.autobahn.assistant.provider.ModelRequest
import dev.quantumbagel.autobahn.assistant.provider.ModelSink
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.session.FailureWords
import dev.quantumbagel.autobahn.assistant.session.SessionLimits
import dev.quantumbagel.autobahn.assistant.session.TurnFailure
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.support.call
import dev.quantumbagel.autobahn.assistant.support.rig
import dev.quantumbagel.autobahn.assistant.support.say
import dev.quantumbagel.autobahn.assistant.support.step
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.voice.AudioEvent
import dev.quantumbagel.autobahn.assistant.voice.MicState
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** F-18 (turn bound), F-19 (confirmations inside a tool are not cut by its timeout), F-20 (Stop after a commit). */
class SessionBoundsTest {
    /** Every round takes [ms] and asks for one more read-only call: a loop only a bound can end. */
    private class SlowLooper(private val ms: Long) : ModelProvider {
        var rounds = 0

        override suspend fun respond(request: ModelRequest, sink: ModelSink) {
            rounds++
            delay(ms)
            sink.emit(ModelEvent.ToolCall("c$rounds", "layout_describe", "{}"))
            sink.emit(ModelEvent.EndOfTurn)
        }
    }

    @Test
    fun aTurnEndsAtItsTotalTimeBoundAsATimeout() = runTest {
        val provider = SlowLooper(2_000)
        val r = rig(provider = provider, limits = SessionLimits(providerTimeoutMs = 3_000, turnTimeoutMs = 5_000))
        val started = testScheduler.currentTime
        val out = r.session.submit(UserInput.Typed("describe it again and again"))
        assertEquals(TurnStatus.TIMED_OUT, out.status)
        assertEquals(TurnFailure(FailureKind.TIMEOUT), out.failure)
        assertEquals(CancelCause.TIMEOUT, out.cancelCause)
        assertEquals("ended at the turn bound", 5_000L, testScheduler.currentTime - started)
        assertEquals(3, provider.rounds)
        assertEquals("the indicator does not stay on thinking", MicState.OFF, r.session.mic!!.state.value)
        assertEquals(false, r.session.busy)
    }

    private val inspect = step(call("app_action", "op" to "inspect", "app" to "Tunes"))
    private fun click(node: String) = step(call("app_action", "op" to "act", "node" to node, "action" to "click"))
    private val back = step(call("app_action", "op" to "act", "action" to "back"))

    @Test
    fun operatingAnAppHasRoundsOfItsOwn() = runTest {
        // Two rounds of layout work, then nine in the app: far more than the six rounds everything else gets.
        val steps = listOf(
            step(call("layout_describe")), step(call("layout_place", "content" to "tile:trip", "beside" to "p2")), inspect,
        ) + List(4) { listOf(click("tab_library"), back) }.flatten() + say("All done.")
        val r = rig(screen = listOf("app:com.example.tunes", "tile:clock"), provider = ScriptedProvider(steps))
        r.park()
        r.grant("com.example.tunes", Grant.CONTROL, Grant.SHARE_SCREEN)
        val out = r.session.submit(UserInput.Typed("add the trip, then look around in Tunes"))
        assertEquals(TurnStatus.COMPLETED, out.status)
        assertEquals("All done.", out.reply)
        assertEquals(8, r.control.acts.size)
    }

    @Test
    fun aUsedUpBudgetLeavesOneReplyAndNoMoreTools() = runTest {
        val provider = ScriptedProvider(
            List(2) { step(call("layout_describe")) } + step(
                dev.quantumbagel.autobahn.assistant.provider.Move.Say("I looked twice and changed nothing."),
                call("layout_undo"),
            ),
        )
        val r = rig(provider = provider, limits = SessionLimits(maxToolRounds = 2))
        val out = r.session.submit(UserInput.Speech("keep looking"))
        assertEquals(TurnStatus.BOUNDED, out.status)
        assertEquals("I looked twice and changed nothing.", out.reply)
        assertEquals("a call in the last round is not run", 2, out.executions.size)
        assertEquals(listOf(false, false, true), provider.requests.map { it.answerOnly })
        assertTrue(provider.requests.last().system.contains("Answer now"))
    }

    @Test
    fun withoutThatReplyTheTurnStillSaysThatItStopped() = runTest {
        val provider = ScriptedProvider(List(2) { step(call("layout_describe")) })
        val r = rig(provider = provider, limits = SessionLimits(maxToolRounds = 2))
        r.session.mic!!.talk()
        r.session.mic!!.onAudio(AudioEvent.PermissionGranted)
        r.session.mic!!.onAudio(AudioEvent.CaptureStarted)
        r.session.mic!!.onAudio(AudioEvent.SpeechEnded("keep looking"))
        testScheduler.advanceUntilIdle()
        runCurrent()
        assertEquals(TurnStatus.BOUNDED, r.session.lastOutcome!!.status)
        assertEquals(listOf(FailureWords.BOUNDED), r.audio.spoken)
    }

    @Test
    fun onlyTheNewestScreenOfAnAppStaysInTheHistory() = runTest {
        val r = rig(
            screen = listOf("app:com.example.tunes", "tile:clock"),
            provider = ScriptedProvider(listOf(inspect, click("tab_library"), click("row_favourites"), say("There."))),
        )
        r.park()
        r.grant("com.example.tunes", Grant.CONTROL, Grant.SHARE_SCREEN)
        r.session.submit(UserInput.Typed("open my favourites"))
        val outputs = r.session.messages.filterIsInstance<ModelMessage.ToolOutput>()
        assertEquals(3, outputs.size)
        assertEquals(listOf(false, false, true), outputs.map { "items" in it.content })
        assertEquals("how each step ended is kept", JsonPrimitive("ok"), outputs[1].content["status"])
        assertEquals(JsonPrimitive(true), outputs[0].content["superseded"])
    }

    @Test
    fun aTurnThatOperatesAnAppGetsMoreTime() = runTest {
        var rounds = 0
        val slow = object : ModelProvider {
            override suspend fun respond(request: ModelRequest, sink: ModelSink) {
                delay(4_000)
                val args = if (++rounds == 1) """{"op":"inspect","app":"Tunes"}""" else """{"op":"inspect"}"""
                sink.emit(ModelEvent.ToolCall("c$rounds", "app_action", args))
                sink.emit(ModelEvent.EndOfTurn)
            }
        }
        val r = rig(
            screen = listOf("app:com.example.tunes", "tile:clock"), provider = slow,
            limits = SessionLimits(turnTimeoutMs = 10_000, appTurnExtraMs = 10_000),
        )
        r.park()
        r.grant("com.example.tunes", Grant.CONTROL)
        val started = testScheduler.currentTime
        assertEquals(TurnStatus.TIMED_OUT, r.session.submit(UserInput.Typed("look at Tunes")).status)
        assertEquals(20_000L, testScheduler.currentTime - started)
    }

    @Test
    fun timeWaitingForAConfirmationDoesNotCountAgainstTheTurnBound() = runTest {
        val provider = ScriptedProvider(
            listOf(
                step(call("places_search", "query" to "garden", "near" to "Columbus")), say("Found some."),
                step(call("navigate", "destination" to "first")), say("Going."),
            ),
        )
        val r = rig(provider = provider, limits = SessionLimits(turnTimeoutMs = 20_000))
        r.park()
        r.session.submit(UserInput.Typed("gardens in columbus"))
        r.confirmations.hold = true
        val turn = async { r.session.submit(UserInput.Typed("what about the first one?")) }
        runCurrent()
        testScheduler.advanceTimeBy(45_000)
        runCurrent()
        r.confirmations.release(ConfirmationAnswer.APPROVED)
        val out = turn.await()
        assertEquals(TurnStatus.COMPLETED, out.status)
        assertEquals(1, r.navigation.requests.size)
    }

    @Test
    fun anInAppConfirmationIsNotCutByTheToolTimeoutAndNamesTheControl() = runTest {
        val provider = ScriptedProvider(
            listOf(
                step(call("app_action", "op" to "inspect", "app" to "ChatterBox")),
                step(call("app_action", "op" to "act", "node" to "btn_send", "action" to "click")),
                say("Sent."),
            ),
        )
        val r = rig(screen = listOf("app:com.example.chatterbox", "tile:clock"), provider = provider)
        r.park()
        r.grant("com.example.chatterbox", Grant.CONTROL) // screen sharing stays off
        r.confirmations.hold = true
        val turn = async { r.session.submit(UserInput.Typed("send it")) }
        runCurrent()
        assertTrue("screen" in r.confirmations.asked.single().whatWillHappen)
        r.confirmations.release(ConfirmationAnswer.DECLINED)
        runCurrent()
        testScheduler.advanceTimeBy(30_000) // longer than the 20 s tool timeout, inside the dialog's 60 s
        runCurrent()
        assertEquals(2, r.confirmations.asked.size)
        val asked = r.confirmations.asked.last().whatWillHappen
        assertTrue("the local dialog names the control: $asked", asked.contains("\"Send\""))
        assertTrue("and the app: $asked", asked.contains("ChatterBox"))
        r.confirmations.release(ConfirmationAnswer.APPROVED)
        val out = turn.await()
        assertEquals(ResultStatus.OK, out.executions[1].result.status)
        assertEquals(1, r.control.acts.size)
    }

    @Test
    fun stopAfterACommittedEditTellsTheModelItWasCommitted() = runTest {
        val provider =
            ScriptedProvider(listOf(step(call("layout_place", "content" to "tile:trip", "beside" to "p1")), say("ok")))
        val r = rig(provider = provider)
        r.park()
        r.paneHost.hang = true // the panes are never reported, so the tool waits after committing
        val turn = async { r.session.submit(UserInput.Typed("add the trip")) }
        runCurrent()
        assertEquals(3, r.editor.live.layout.panes.size)
        r.session.stop()
        val out = turn.await()
        assertEquals(TurnStatus.STOPPED, out.status)
        val output = r.session.messages.filterIsInstance<ModelMessage.ToolOutput>().single()
        assertEquals(JsonPrimitive("committed"), output.content["status"])
        assertEquals(JsonPrimitive(r.editor.live.revision), output.content["revision"])
        assertTrue(
            "the turn's report says it is done: ${out.report}",
            out.report.single().startsWith("layout_place: committed")
        )
    }
}
