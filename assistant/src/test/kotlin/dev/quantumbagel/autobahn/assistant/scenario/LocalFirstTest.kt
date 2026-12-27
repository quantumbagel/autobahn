// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.scenario

import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.assistant.port.ConfirmationAnswer
import dev.quantumbagel.autobahn.assistant.port.InstalledApp
import dev.quantumbagel.autobahn.assistant.port.MediaAction
import dev.quantumbagel.autobahn.assistant.port.PlaybackState
import dev.quantumbagel.autobahn.assistant.port.PlaybackStatus
import dev.quantumbagel.autobahn.assistant.provider.FailureKind
import dev.quantumbagel.autobahn.assistant.provider.ModelEvent
import dev.quantumbagel.autobahn.assistant.provider.ModelMessage
import dev.quantumbagel.autobahn.assistant.provider.ModelProvider
import dev.quantumbagel.autobahn.assistant.provider.ModelRequest
import dev.quantumbagel.autobahn.assistant.provider.ModelSink
import dev.quantumbagel.autobahn.assistant.provider.ToolCallRequest
import dev.quantumbagel.autobahn.assistant.session.LocalCommands
import dev.quantumbagel.autobahn.assistant.session.SessionLimits
import dev.quantumbagel.autobahn.assistant.session.TurnOutcome
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.support.rig
import dev.quantumbagel.autobahn.assistant.support.settle
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Playback controls and undo without a model request, and everything that must still make one. */
class LocalFirstTest {
    /** Says [reply] and does nothing, so every effect in a test is the local path's. */
    private class Model : ModelProvider {
        val requests = ArrayList<ModelRequest>()
        var reply = "From the model."
        var failure: FailureKind? = null
        var call: ToolCallRequest? = null
        var wait: CompletableDeferred<Unit>? = null

        override suspend fun respond(request: ModelRequest, sink: ModelSink) {
            requests += request
            wait?.await()
            failure?.let { return sink.emit(ModelEvent.Failure(it, "synthetic")) }
            val next = call
            call = null
            if (next == null) sink.emit(ModelEvent.TextDelta(reply))
            else sink.emit(ModelEvent.ToolCall(next.id, next.name, next.argumentsJson))
            sink.emit(ModelEvent.EndOfTurn)
        }
    }

    private val tunes = "com.example.tunes"

    private fun TestScope.playing(model: Model, limits: SessionLimits = SessionLimits(), on: Boolean = true): AssistantRig =
        rig(provider = model, limits = limits).also {
            it.media.app(tunes)!!.playback = PlaybackState(PlaybackStatus.PLAYING)
            it.session.localFirst = on
        }

    private suspend fun AssistantRig.say(text: String): TurnOutcome = session.submitAgentTask(text)

    private fun AssistantRig.untouched(why: String) {
        assertTrue(why, player.presses.isEmpty())
        assertTrue(why, media.controlCalls.isEmpty())
    }

    @Test
    fun itIsOffUnlessTheHostTurnsItOn() = runTest {
        val model = Model()
        val r = playing(model, on = false)
        assertFalse(rig().session.localFirst)
        for (said in listOf("pause", "undo that")) assertEquals("From the model.", r.say(said).reply)
        assertEquals(2, model.requests.size)
        r.untouched("off")
    }

    @Test
    fun aWholePlaybackControlAsksNoModel() = runTest {
        val expected = mapOf(
            "Pause." to MediaAction.PAUSE,
            "Hey, can you please pause the music for me" to MediaAction.PAUSE,
            "Stop playing" to MediaAction.PAUSE,
            "Play" to MediaAction.PLAY,
            "Resume the music" to MediaAction.PLAY,
            "Next" to MediaAction.NEXT,
            "Skip this song!" to MediaAction.NEXT,
            "Previous track" to MediaAction.PREVIOUS,
        )
        for ((said, action) in expected) {
            val model = Model()
            val r = playing(model)
            val out = r.say(said)
            assertEquals(said, TurnStatus.COMPLETED, out.status)
            assertEquals(said, listOf(action), r.player.presses)
            assertEquals(said, "media_control", out.executions.single().tool)
            assertEquals(said, out.executions.single().result.message, out.reply)
            assertEquals(said, 0, model.requests.size)
            assertTrue("the person's own words asked for it", r.confirmations.asked.isEmpty())
        }
    }

    @Test
    fun anythingMoreOrLessThanOneWholeCommandIsAllTheModels() = runTest {
        val model = Model()
        val r = playing(model)
        val said = listOf(
            // Partial, or still going on.
            "pause the", "pause,", "pause\u2026", "pause -", "skip to", "next song on", "undo the", "play the",
            // More than one thing.
            "pause and open maps", "pause then undo that", "pause the music and", "undo that and pause", "next next", "undo undo",
            "open maps and pause the music", "pause. Next.",
            // Not, or not now, or not that.
            "don't pause", "do not skip this song", "never mind, pause", "pause in ten minutes", "pause when we arrive",
            "undo the last two changes", "no, undo that", "actually pause", "skip ahead thirty seconds", "next exit", "stop",
            // A question, or a reference to something else.
            "pause?", "should I pause", "play it", "play that one", "pause it", "resume that",
            // A search, not a control.
            "play Stressed Out", "play Tunes", "play my music", "play the next episode of Roadwise",
        )
        for ((i, text) in said.withIndex()) {
            val out = r.say(text)
            assertEquals(text, "From the model.", out.reply)
            assertTrue(text, out.executions.isEmpty())
            assertEquals(text, i + 1, model.requests.size)
            assertEquals("the model gets all of it", text, (model.requests.last().messages.last() as ModelMessage.User).text)
        }
        r.untouched("nothing was done of a part")
    }

    @Test
    fun anAppIsOnlyTakenByItsWholeNameAndWithItsLeave() = runTest {
        val model = Model()
        val r = playing(model)
        for (part in listOf("pause tune", "pause pod", "pause Waymark Maps", "resume it")) r.say(part)
        assertEquals("a part of a name, and an app that plays nothing", 4, model.requests.size)
        r.untouched("no app was guessed")
        assertTrue(r.confirmations.asked.isEmpty())

        val refused = r.say("pause Tunes")
        assertEquals("the gate asks as ever", 1, r.confirmations.asked.size)
        assertEquals(ResultStatus.NOT_PERMITTED, refused.executions.single().result.status)
        assertEquals(TurnStatus.NOT_DONE, refused.status)
        r.untouched("not allowed")

        r.grant(tunes, Grant.CONTROL)
        assertEquals(TurnStatus.COMPLETED, r.say("pause Tunes").status)
        assertEquals(TurnStatus.COMPLETED, r.say("play on Tunes").status)
        assertEquals(listOf(MediaAction.PAUSE, MediaAction.PLAY), r.media.controlCalls.map { it.second })
        assertEquals("a refusal is not taken to the model either", 4, model.requests.size)

        r.apps.install(InstalledApp("com.example.other", "Tunes", emptySet(), mediaBrowsable = false, controlMechanism = null))
        r.say("pause Tunes")
        assertEquals("two apps of one name", 5, model.requests.size)
        assertEquals(2, r.media.controlCalls.size)
    }

    @Test
    fun undoTakesBackTheLastRequestWithoutAModel() = runTest {
        val model = Model()
        val r = playing(model)
        r.say("pause")
        val undone = r.say("undo that")
        assertEquals("Playback is back.", undone.reply)
        assertEquals(listOf(MediaAction.PAUSE, MediaAction.PLAY), r.player.presses)

        val before = r.editor.live.layout
        model.call = ToolCallRequest("c1", "layout_swap", """{"first":"first"}""")
        r.say("swap them")
        assertFalse(before == r.editor.live.layout)
        val asked = model.requests.size
        assertEquals("layout_undo", r.say("Undo").executions.single().tool)
        assertEquals(before, r.editor.live.layout)
        assertEquals(asked, model.requests.size)
    }

    @Test
    fun anAnswerToAQuestionIsNotACommand() = runTest {
        val model = Model().apply { reply = "Do you want the next song, or the one after?" }
        val r = playing(model)
        r.say("skip something")
        r.say("next")
        assertEquals("the model asked", 2, model.requests.size)

        r.session.end()
        model.reply = "Fine."
        model.call = ToolCallRequest("c1", "layout_close", """{"pane":"the weather"}""")
        assertEquals(TurnStatus.CLARIFICATION, r.say("close the weather").status)
        r.say("next")
        assertEquals("Autobahn asked", 4, model.requests.size)

        model.call = ToolCallRequest("c2", "media_control", """{"action":"play"}""")
        r.confirmations.hold = true
        val turn = async { r.say("some music maybe") }
        runCurrent()
        assertEquals(1, r.session.pendingConfirmations)
        val asked = model.requests.size
        r.say("play")
        turn.await()
        assertEquals("a question waited", asked + 1, model.requests.size)
        r.untouched("neither was done")
    }

    @Test
    fun aListMakesPlayAndNextUnclearButNotPause() = runTest {
        val model = Model()
        val r = playing(model)
        r.grant(tunes, Grant.CONTROL)
        model.call = ToolCallRequest("c1", "media_search", """{"app":"Tunes","query":"Lumen Drift"}""")
        r.say("find Lumen Drift")
        val asked = model.requests.size
        for (text in listOf("play", "next", "play the music")) r.say(text)
        assertEquals(asked + 3, model.requests.size)
        r.untouched("the list may be meant")
        r.say("next song")
        r.say("pause")
        assertEquals(asked + 3, model.requests.size)
        assertEquals(listOf(MediaAction.NEXT, MediaAction.PAUSE), r.player.presses)
    }

    @Test
    fun undoAfterACutShortRequestIsTheModels() = runTest {
        val model = Model()
        val r = playing(model)
        r.say("pause")
        model.wait = CompletableDeferred()
        val slow = async { r.say("find a garden") }
        runCurrent()
        model.wait = null
        assertEquals("From the model.", r.say("undo that").reply)
        assertEquals(TurnStatus.INTERRUPTED, slow.await().status)
        assertEquals(2, model.requests.size)
        assertEquals("the pause before it was not taken back", listOf(MediaAction.PAUSE), r.player.presses)
    }

    @Test
    fun whatFailedOnThePhoneIsSaidAndNotTriedAgainByTheModel() = runTest {
        val model = Model()
        val r = playing(model)
        r.player.access = false
        val out = r.say("pause")
        assertEquals(TurnStatus.NOT_DONE, out.status)
        assertEquals(out.executions.single().result.message, out.reply)
        assertEquals(0, model.requests.size)

        r.player.access = true
        r.media.app(tunes)!!.playback = PlaybackState(PlaybackStatus.PAUSED)
        r.say("play")
        assertEquals("nothing to go on with, so the model finds something", 1, model.requests.size)
        r.untouched("nothing was pressed")
    }

    @Test
    fun theModelIsToldWhatThePhoneDidWithoutNamesOrTalkOfAnOutage() = runTest {
        val model = Model()
        val r = playing(model)
        val out = r.say("pause")
        assertFalse(out.reply, LocalCommands.UNREACHABLE in out.reply)
        r.say("what is new")
        val told = model.requests.single().messages.filterIsInstance<ModelMessage.Assistant>().single().text
        assertEquals("(Handled on the phone: It's paused.)", told)
    }

    @Test
    fun anOutageSoundsAsItAlwaysDid() = runTest {
        val model = Model().apply { failure = FailureKind.NETWORK }
        val r = playing(model)
        r.say("find a garden")
        assertTrue("within an outage the limit is said", LocalCommands.UNREACHABLE in r.say("pause").reply)
        assertEquals("Paused.", r.say("pause").reply)
        assertEquals(1, model.requests.size)
        settle(61_000)
        r.media.app(tunes)!!.playback = PlaybackState(PlaybackStatus.PLAYING)
        assertEquals("Paused.", r.say("pause").reply)
        assertEquals("any other command is still tried with the model first", "Layout changed.", r.say("swap").reply)
        assertEquals(2, model.requests.size)
    }

    @Test
    fun aSessionThatMayCallNoToolsCallsNoneHere() = runTest {
        val model = Model()
        val r = playing(model, limits = SessionLimits(maxToolCallsPerTurn = 0))
        r.say("pause")
        assertEquals(1, model.requests.size)
        r.untouched("no calls allowed")
    }

    @Test
    fun typedAndSpokenTurnsAreAlikeAndAYesIsStillAsked() = runTest {
        val model = Model()
        val r = playing(model)
        assertEquals(TurnStatus.COMPLETED, r.session.submit(UserInput.Speech("next song")).status)
        r.confirmations.answer(ConfirmationAnswer.APPROVED)
        assertEquals(TurnStatus.COMPLETED, r.session.submit(UserInput.Typed("pause Tunes")).status)
        assertEquals("allowing the app is asked once", 1, r.confirmations.asked.size)
        assertEquals(0, model.requests.size)
    }
}
