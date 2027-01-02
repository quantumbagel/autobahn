// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.scenario

import dev.quantumbagel.autobahn.assistant.gate.AskingChoices
import dev.quantumbagel.autobahn.assistant.gate.AskingPreset
import kotlinx.coroutines.test.TestScope
import dev.quantumbagel.autobahn.assistant.tool.OutsideText
import dev.quantumbagel.autobahn.assistant.examples.ReadOutTool
import dev.quantumbagel.autobahn.assistant.tool.Consequence
import dev.quantumbagel.autobahn.assistant.port.ConfirmationAnswer
import dev.quantumbagel.autobahn.assistant.gate.Gate
import dev.quantumbagel.autobahn.assistant.gate.CapabilitySwitch
import dev.quantumbagel.autobahn.assistant.fake.ScriptedConfirmations
import dev.quantumbagel.autobahn.assistant.examples.SendNoteTool
import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.gate.GateStage
import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.assistant.metrics.CancelCause
import dev.quantumbagel.autobahn.assistant.metrics.Counter
import dev.quantumbagel.autobahn.assistant.port.NumberKind
import dev.quantumbagel.autobahn.assistant.port.PhoneAway
import dev.quantumbagel.autobahn.assistant.port.Texted
import dev.quantumbagel.autobahn.assistant.provider.FailureKind
import dev.quantumbagel.autobahn.assistant.provider.ModelEvent
import dev.quantumbagel.autobahn.assistant.provider.ModelMessage
import dev.quantumbagel.autobahn.assistant.provider.Move
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.session.SessionLimits
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.support.call
import dev.quantumbagel.autobahn.assistant.support.exec
import dev.quantumbagel.autobahn.assistant.support.rig
import dev.quantumbagel.autobahn.assistant.support.say
import dev.quantumbagel.autobahn.assistant.support.step
import dev.quantumbagel.autobahn.assistant.tool.Param
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.Sensitivity
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tool.ToolArgs
import dev.quantumbagel.autobahn.assistant.tool.ToolCapability
import dev.quantumbagel.autobahn.assistant.tool.ToolContext
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.tool.ResultItem
import dev.quantumbagel.autobahn.assistant.tool.result
import dev.quantumbagel.autobahn.assistant.voice.AudioEvent
import dev.quantumbagel.autobahn.assistant.voice.MicState
import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.edit.EditRequest
import dev.quantumbagel.autobahn.core.edit.EditSource
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import dev.quantumbagel.autobahn.assistant.support.settle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Recovery: interruption, revoked permission, provider death, disconnect at startup, late results, wrong panes, duplicates, rail. */
@OptIn(ExperimentalCoroutinesApi::class)
class RecoveryTest {
    /** A tool whose result arrives only when the test says so, even after the task was cancelled. */
    private class SlowTool : Tool {
        val gate = CompletableDeferred<Unit>()
        var finished = false
        override val name = "slow_lookup"
        override val description = "A slow lookup (test only)."
        override val params = listOf(Param("q", dev.quantumbagel.autobahn.assistant.tool.ParamType.STRING, "query"))
        override val capability = ToolCapability("test_slow")
        override val sensitivity = Sensitivity.READ

        override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult = withContext(NonCancellable) {
            gate.await()
            finished = true
            ctx.result(
                this@SlowTool,
                ResultStatus.OK,
                "late",
                items = listOf(ResultItem("late-1", "thing", mapOf("name" to JsonPrimitive("Late")))),
                selectable = true,
            )
        }
    }

    @Test
    fun talkInterruptsASpokenReplyAndStopLeavesNoMicrophoneOpen() = runTest {
        val r = rig(provider = ScriptedProvider(listOf(say("A long answer about leaves."))))
        r.session.talk()
        r.session.mic!!.onAudio(AudioEvent.PermissionGranted)
        r.session.mic.onAudio(AudioEvent.CaptureStarted)
        r.session.mic.onAudio(AudioEvent.SpeechStarted)
        r.session.mic.onAudio(AudioEvent.SpeechEnded("why do leaves turn red"))
        settle()
        assertEquals(MicState.SPEAKING, r.session.mic.state.value)
        assertFalse(r.audio.captureOpen)

        r.session.talk() // barge in
        assertFalse("the reply stopped", r.audio.speaking)
        assertEquals(MicState.REQUESTING, r.session.mic.state.value)
        r.session.stop()
        r.session.mic.onAudio(AudioEvent.PermissionGranted) // late answer to the barge-in request
        assertFalse(r.audio.captureOpen)
        assertEquals(MicState.OFF, r.session.mic.state.value)
    }

    private fun AssistantRig.hears(words: String, vararg others: String) {
        session.talk()
        session.mic!!.onAudio(AudioEvent.PermissionGranted)
        session.mic.onAudio(AudioEvent.CaptureStarted)
        session.mic.onAudio(AudioEvent.SpeechStarted)
        session.mic.onAudio(AudioEvent.SpeechEnded(words, others.toList()))
    }

    @Test
    fun aReplyThatIsCutOffIsKeptWithHowFarItWasHeard() = runTest {
        val answer = "Chlorophyll breaks down in autumn. Then the red and yellow show. It has to do with sugar."
        val provider = ScriptedProvider(listOf(say(answer), say(answer), say("Because of the sugar.")))
        val r = rig(provider = provider)
        val mic = r.session.mic!!
        fun last() = (r.session.messages.last() as ModelMessage.Assistant).text

        // To its end: kept as it is.
        r.hears("why do leaves turn red")
        settle(1_000)
        mic.onAudio(AudioEvent.Heard(answer.length))
        mic.onAudio(AudioEvent.PlaybackFinished)
        assertEquals(answer, last())

        // Talk pressed in the second sentence.
        r.hears("say that again")
        settle(1_000)
        mic.onAudio(AudioEvent.Heard(answer.indexOf(" Then")))
        r.session.talk()
        assertFalse(r.audio.speaking)
        assertEquals(
            "Chlorophyll breaks down in autumn. " +
                    "(Cut off here. The rest was only on the screen: Then the red and yellow show. It has to do with sugar.)",
            last(),
        )
        mic.onAudio(AudioEvent.PermissionGranted)
        mic.onAudio(AudioEvent.CaptureStarted)
        mic.onAudio(AudioEvent.SpeechEnded("go on"))
        settle(1_000)
        assertTrue(provider.requests.last().messages.any { it is ModelMessage.Assistant && "(Cut off here." in it.text })
    }

    @Test
    fun whatAModelSaysBesideACallIsNotHeardBeforeTheCallIsOver() = runTest {
        val claim = Move.Say("I looked it up. All is well.")
        val slow = SlowTool()
        val provider = ScriptedProvider(listOf(step(claim, call("slow_lookup", "q" to "x")), step(claim, Move.Hang)))
        val r = rig(provider = provider, extraTools = listOf(slow))
        r.hears("look it up")
        settle(5_000)
        assertTrue(r.session.busy)
        assertTrue("it is still running", r.audio.spoken.isEmpty())
        slow.gate.complete(Unit)
        settle(5_000)
        assertTrue("another call can follow the words so far", r.audio.spoken.isEmpty())
        r.session.stop()
        assertTrue("and what was dropped was never heard", r.audio.spoken.isEmpty())
    }

    @Test
    fun aLongWaitIsFilledUntilThereIsSomethingToSayAndNeverWhileThePersonIsAsked() = runTest {
        val inspect = step(call("app_action", "op" to "inspect", "app" to "Tunes"))
        val provider = ScriptedProvider(listOf(step(Move.Hang), step(Move.Hang), inspect, step(Move.Hang)))
        val r = rig(screen = listOf("app:com.example.tunes", "tile:clock"), provider = provider)
        r.audio.fillsWaits = true
        r.asking = AskingChoices().with(AskingPreset.EVERYTHING)

        r.hears("find a charger")
        settle(1_400)
        assertFalse("a quick answer needs no sound", r.audio.waiting)
        settle(200)
        assertTrue(r.audio.waiting)
        settle(9_000)
        assertFalse("the word is there instead of the sound", r.audio.waiting)
        assertEquals(listOf("Still working on it."), r.audio.spoken)
        assertEquals("a word is no reply", MicState.THINKING, r.session.mic!!.state.value)
        settle(30_000)
        assertEquals(2, r.audio.spoken.size)
        r.session.stop()
        assertFalse("Stop is at once", r.audio.speaking)
        settle(60_000)
        assertEquals(2, r.audio.spoken.size)

        // Pressing Talk ends the sound too.
        r.hears("find a charger")
        settle(2_000)
        assertTrue(r.audio.waiting)
        r.session.talk()
        assertFalse(r.audio.waiting)
        r.session.stop()

        // The person has to answer: that isn't work. Then an app is operated, which takes long.
        r.audio.spoken.clear()
        r.confirmations.hold = true
        r.hears("what is in my library in Tunes")
        settle(1_000)
        assertEquals(1, r.audio.spoken.size)
        r.session.mic.onAudio(AudioEvent.PlaybackFinished)
        settle(20_000)
        assertFalse(r.audio.waiting)
        assertEquals("only the question", 1, r.audio.spoken.size)
        r.session.answer("yes")
        settle(100)
        assertTrue("sharing the screen is a separate question", r.session.answer("no"))
        settle(1_600)
        assertTrue("an app command starts with the same quiet sound", r.audio.waiting)
        assertEquals("only the two consent questions so far", 2, r.audio.spoken.size)
        settle(9_000)
        assertEquals("Still working on it.", r.audio.spoken.last())

        // The setting is off: silence, as before.
        r.session.stop()
        r.audio.spoken.clear()
        r.audio.fillsWaits = false
        provider.enqueue(step(Move.Hang))
        r.hears("find a charger")
        settle(50_000)
        assertFalse(r.audio.waiting)
        assertTrue(r.audio.spoken.isEmpty())
    }

    // ---- the microphone after a question

    /** What was said last was heard to its end. */
    private fun AssistantRig.saidToTheEnd() {
        session.mic!!.onAudio(AudioEvent.Heard(audio.spoken.last().length))
        session.mic.onAudio(AudioEvent.PlaybackFinished)
    }

    /** The person answers what the microphone opened for, without a press; null: nobody says anything. */
    private fun TestScope.answers(r: AssistantRig, words: String?) {
        r.saidToTheEnd()
        val mic = r.session.mic!!
        assertEquals("it opens by itself", MicState.REQUESTING, mic.state.value)
        mic.onAudio(AudioEvent.PermissionGranted)
        mic.onAudio(AudioEvent.CaptureStarted)
        if (words == null) settle(8_100) else mic.onAudio(AudioEvent.SpeechEnded(words))
        settle(100)
    }

    /** Asked by voice to send a note to Sam, which is asked about first. */
    private fun TestScope.askedToSend(notes: SendNoteTool, enqueue: Int = 1): AssistantRig {
        val note = step(call("send_note", "to" to "Sam", "text" to "I'm ten minutes late"))
        val r = rig(
            provider = ScriptedProvider(List(enqueue) { listOf(note, say("All right.")) }.flatten()),
            confirmations = ScriptedConfirmations().apply { hold = true }, extraTools = listOf(notes),
        )
        r.hears("tell Sam I'm late")
        settle(100)
        assertEquals("Send to Sam: I'm ten minutes late. Yes, no or change?", r.audio.spoken.last())
        assertFalse("not while it speaks", r.audio.captureOpen)
        return r
    }

    @Test
    fun anUnheardShortenedOrHiddenWarningWaitsForAnExplicitAnswer() = runTest {
        for (case in listOf("silent", "partial", "hidden", "long", "typed")) {
            val text = if (case == "long") "a".repeat(141) else "I'll be there"
            val notes = SendNoteTool()
            val r = rig(
                provider = ScriptedProvider(listOf(step(call("send_note", "to" to "Sam", "text" to text)), say("Sent."))),
                extraTools = listOf(notes),
            )
            r.asking = AskingChoices().with(AskingPreset.NEVER)
            val words = "tell Sam $text"
            if (case == "typed") r.session.startTurn(UserInput.Typed(words)) else r.hears(words)
            settle(100)
            val countdown = r.confirmations.shown.single().countdown!!
            val mic = r.session.mic!!
            when (case) {
                "silent" -> mic.onAudio(AudioEvent.PlaybackFinished)
                "partial" -> {
                    mic.onAudio(AudioEvent.Heard(r.audio.spoken.last().length - 1))
                    mic.onAudio(AudioEvent.PlaybackFinished)
                }
                "hidden" -> {
                    r.saidToTheEnd()
                    settle(4_000)
                    r.session.releaseCapture()
                }
                "long" -> r.saidToTheEnd()
            }
            settle(6_000)
            assertFalse(case, countdown.running.value)
            assertTrue(case, notes.sent.isEmpty())
            assertTrue(case, r.session.answer("yes"))
            settle(100)
            assertEquals(case, listOf("Sam" to text), notes.sent)
        }
    }

    @Test
    fun failedPartialAndUnverifiedMessagesUseThePhonesReportEvenWhenTheModelClaimsSuccess() = runTest {
        for (delivery in listOf(Texted.Failed("no signal"), Texted.Failed("no signal", partly = true), Texted.Unknown)) {
            val send = call("message_send", "to" to "Sam", "text" to "On my way.")
            val provider = ScriptedProvider(listOf(step(Move.Say("Already sent."), send), say("Sent!")))
            val r = rig(provider = provider, confirmations = ScriptedConfirmations(ConfirmationAnswer.APPROVED))
            r.people.knows("Sam", "+1 555 0100" to NumberKind.MOBILE)
            r.people.texted = delivery
            r.hears("text Sam on my way")
            settle(500)
            val out = r.session.lastOutcome!!
            val result = out.exec("message_send").result
            assertTrue(result.message, result.status == ResultStatus.ERROR || result.status == ResultStatus.PARTIAL || !result.verified)
            assertEquals(result.message, out.reply)
            assertEquals(result.message, r.audio.spoken.last())
            assertTrue(r.session.messages.filterIsInstance<ModelMessage.Assistant>().none { "Already sent." in it.text || "Sent!" in it.text })
        }
    }

    @Test
    fun aCallCountdownNeedsTheWholeCommandAndTheWholeTarget() = runTest {
        val provider = ScriptedProvider()
        val r = rig(provider = provider)
        r.people.knows("Sam", "+1 555 0100" to NumberKind.MOBILE)
        r.asking = AskingChoices().with(AskingPreset.NEVER)
        r.confirmations.stops = { ConfirmationAnswer.DECLINED }
        val requests = listOf(
            "don't call Sam" to "Sam",
            "call Sam Lee" to "Sam",
            "call Sam only after lunch" to "Sam",
            "call +1 555 0100" to "555 0100",
        )
        for ((words, to) in requests) {
            provider.enqueue(step(call("call_start", "to" to to)), say("Calling."))
            r.session.submit(UserInput.Typed(words))
        }
        assertEquals(requests.size, r.confirmations.asked.size)
        assertTrue(r.confirmations.shown.isEmpty())
        assertTrue(r.people.placed.isEmpty())
    }

    @Test
    fun aCallCardCannotHangUpSomebodyElsesLaterCall() = runTest {
        val r = rig(
            provider = ScriptedProvider(listOf(step(call("call_start", "to" to "Sam")), say("Calling Sam."))),
            confirmations = ScriptedConfirmations(ConfirmationAnswer.APPROVED),
        )
        r.people.knows("Sam", "+1 555 0100" to NumberKind.MOBILE)
        val call = r.session.submit(UserInput.Typed("call Sam")).exec("call_start").result.card!!
        assertNull("the phone has no stable call ID", call.action)
    }

    @Test
    fun theAnswerToASpokenQuestionIsHeardWithoutAPress() = runTest {
        val notes = SendNoteTool()
        val yes = askedToSend(notes)
        answers(yes, "yes")
        assertEquals(listOf("Sam" to "I'm ten minutes late"), notes.sent)

        val no = askedToSend(notes)
        answers(no, "never mind")
        assertEquals(ResultStatus.DECLINED, no.session.lastOutcome!!.exec("send_note").result.status)

        val changed = askedToSend(notes)
        answers(changed, "change ten to fifteen")
        answers(changed, "change it")
        assertEquals("What should it say?", changed.audio.spoken.last())
        answers(changed, "on my way")
        answers(changed, "yes")
        assertEquals(listOf("I'm ten minutes late", "On my way"), notes.sent.map { it.second })
    }

    @Test
    fun nobodyAnswersAndNothingMoreIsSaidWhileTheQuestionStays() = runTest {
        val r = askedToSend(SendNoteTool())
        answers(r, null)
        assertFalse(r.audio.captureOpen)
        settle(30_000)
        assertEquals("said once", 1, r.audio.spoken.size)
        assertEquals("still there to answer", 1, r.session.pendingConfirmations)
        assertEquals("the press, and once by itself", 2, r.audio.permissionRequests)

        // People talking nearby don't keep it going: it asks once more, and then waits for a press.
        val busy = askedToSend(SendNoteTool())
        answers(busy, "turn left after the bridge")
        assertEquals("Please say yes, no or what to change.", busy.audio.spoken.last())
        answers(busy, "it was so loud yesterday")
        busy.saidToTheEnd()
        assertFalse(busy.audio.captureOpen)
        assertEquals(MicState.THINKING, busy.session.mic!!.state.value)
        assertEquals(1, busy.session.pendingConfirmations)
    }

    @Test
    fun anAnswerThatWasBegunByVoiceAndGivenAnotherWayLeavesTalkWorking() = runTest {
        // The microphone fails, and the person taps Yes: they still hear what came of it.
        val failed = askedToSend(SendNoteTool())
        failed.saidToTheEnd()
        failed.session.mic!!.onAudio(AudioEvent.PermissionGranted)
        failed.session.mic.onAudio(AudioEvent.CaptureError("audio focus lost"))
        failed.confirmations.release(ConfirmationAnswer.APPROVED)
        settle(100)
        assertEquals("All right.", failed.audio.spoken.last())

        // They write something else instead, and what they say after that is a request.
        val written = askedToSend(SendNoteTool(), enqueue = 2)
        written.saidToTheEnd()
        written.session.mic!!.onAudio(AudioEvent.PermissionGranted)
        written.session.mic.onAudio(AudioEvent.CaptureStarted)
        written.confirmations.hold = false
        written.session.submit(UserInput.Typed("never mind, what's the time?"))
        written.hears("why are leaves green")
        settle(100)
        assertEquals("why are leaves green", written.session.messages.filterIsInstance<ModelMessage.User>().last().text)
    }

    @Test
    fun aReplyOrQuestionWhoseEndIsNeverReportedDoesNotLeaveTalkSpeaking() = runTest {
        val r = rig(provider = ScriptedProvider(listOf(say("On the way."), say("Second answer."))))
        val mic = r.session.mic!!
        r.hears("what now")
        settle()
        assertEquals("a slow voice may take its time", MicState.SPEAKING, mic.state.value)
        settle(30_000)
        assertEquals(MicState.OFF, mic.state.value)
        assertFalse("the sound is given back", r.audio.speaking)

        r.hears("and now")
        settle(10_000)
        assertEquals("the next one has its own time", MicState.SPEAKING, mic.state.value)

        val asked = askedToSend(SendNoteTool())
        settle(45_000)
        assertEquals("nobody knows that it was heard, so nothing opens", MicState.THINKING, asked.session.mic!!.state.value)
        assertEquals("the question is still there", 1, asked.session.pendingConfirmations)
        assertFalse(asked.audio.speaking)
    }

    @Test
    fun theMicrophoneOpensForNothingButAQuestionThatWasHeardToItsEnd() = runTest {
        fun unopened(why: String, r: AssistantRig) = assertTrue("$why: ${r.session.mic!!.state.value}", r.session.mic.state.value !in OPENING && !r.audio.captureOpen)

        val cut = askedToSend(SendNoteTool())
        cut.session.mic!!.onAudio(AudioEvent.PlaybackFinished)
        unopened("a call took the sound, and nobody heard it", cut)

        val hidden = askedToSend(SendNoteTool())
        hidden.session.mic!!.captureAllowed = { false }
        hidden.saidToTheEnd()
        unopened("Talk isn't on screen", hidden)

        val gone = askedToSend(SendNoteTool())
        gone.session.onDisconnect()
        gone.session.onReconnect()
        gone.saidToTheEnd()
        unopened("after a reconnect", gone)

        val stopped = askedToSend(SendNoteTool())
        stopped.saidToTheEnd()
        assertEquals(MicState.REQUESTING, stopped.session.mic!!.state.value)
        stopped.session.stop()
        stopped.session.mic.onAudio(AudioEvent.PermissionGranted)
        unopened("Stop while it opened", stopped)

        // A press that comes a moment after it opened was meant to open it.
        val pressed = askedToSend(SendNoteTool())
        pressed.saidToTheEnd()
        settle(500)
        pressed.session.talk()
        assertEquals(MicState.REQUESTING, pressed.session.mic!!.state.value)
    }

    @Test
    fun aReplyThatAsksIsAnsweredWithoutAPressAndOneThatQuotesAQuestionIsNot() = runTest {
        val inbox = ReadOutTool("read_messages", OutsideText.MESSAGE) { listOf("Sam: Where are you?") }
        val provider = ScriptedProvider(
            listOf(
                say("There are two. Which one do you want?"), say("Here it is."),
                step(call("read_messages")), say("One message. Sam: Where are you?"),
                step(call("read_messages")), say("Sam wants to know where you are. Do you want to answer?"),
            ),
        )
        val r = rig(provider = provider, extraTools = listOf(inbox))
        val mic = r.session.mic!!
        r.hears("find the garden")
        settle(100)
        answers(r, "the second one")
        assertEquals("the second one", (provider.requests.last().messages.last() as ModelMessage.User).text)
        r.saidToTheEnd()
        assertEquals("no question", MicState.OFF, mic.state.value)

        r.hears("read my messages")
        settle(100)
        r.saidToTheEnd()
        assertEquals("that was Sam's question", MicState.OFF, mic.state.value)

        r.hears("what does Sam want")
        settle(100)
        val asked = provider.requests.size
        answers(r, "no, never mind")
        assertEquals("no request for that, and no word", asked, provider.requests.size)
        assertEquals(4, r.audio.spoken.size)
        assertEquals(MicState.OFF, mic.state.value)

        // The radio answers whatever is asked: after four in a row it waits for a press.
        provider.enqueue(List(6) { say("What do you mean?") })
        r.hears("hm")
        settle(100)
        repeat(4) { answers(r, "and now the traffic") }
        r.saidToTheEnd()
        assertEquals(MicState.OFF, mic.state.value)
    }

    @Test
    fun wordsAreShownWhileTheyAreHeardAndUsedForNothing() = runTest {
        val provider = ScriptedProvider(listOf(say("Yes.")))
        val r = rig(provider = provider)
        val mic = r.session.mic!!
        mic.onAudio(AudioEvent.Hearing("too early"))
        assertNull(mic.hearing.value)
        r.session.talk()
        mic.onAudio(AudioEvent.PermissionGranted)
        mic.onAudio(AudioEvent.CaptureStarted)
        mic.onAudio(AudioEvent.Hearing("close every"))
        assertEquals("close every", mic.hearing.value)
        r.session.stop()
        assertNull(mic.hearing.value)
        mic.onAudio(AudioEvent.Hearing("close every window"))
        assertNull("late", mic.hearing.value)
        settle()
        assertTrue(provider.requests.isEmpty())
        assertTrue(r.session.messages.isEmpty())
    }

    @Test
    fun aRecognizerThatNeverEndsIsAskedToOnceNoWordHasComeForLong() = runTest {
        val r = rig(provider = ScriptedProvider(listOf(say("Yes."))))
        val mic = r.session.mic!!
        r.session.talk()
        mic.onAudio(AudioEvent.PermissionGranted)
        mic.onAudio(AudioEvent.CaptureStarted)
        mic.onAudio(AudioEvent.SpeechStarted)
        // Somebody looks for the next word, longer than any recognizer waits.
        for (words in listOf("tell Sam", "tell Sam that", "tell Sam that I'm late")) {
            mic.onAudio(AudioEvent.Hearing(words))
            settle(6_000)
            mic.onAudio(AudioEvent.Hearing(words))
        }
        assertFalse("cut off in a pause", "finish" in r.audio.log)
        settle(2_100)
        assertEquals("finish", r.audio.log.last())
        mic.onAudio(AudioEvent.SpeechEnded("Tell Sam that I'm late"))
        settle()
        assertEquals(1, r.audio.log.count { it == "finish" })
        assertEquals("Tell Sam that I'm late", r.session.messages.first().let { (it as ModelMessage.User).text })
    }

    @Test
    fun aRecognizerThatHearsNothingAtAllIsAskedToEndToo() = runTest {
        for (spoke in listOf(false, true)) {
            val r = rig()
            val mic = r.session.mic!!
            r.session.talk()
            mic.onAudio(AudioEvent.PermissionGranted)
            mic.onAudio(AudioEvent.CaptureStarted)
            // Not every recognizer tells the words before the end, so a whole sentence has to fit.
            if (spoke) mic.onAudio(AudioEvent.SpeechStarted)
            settle(if (spoke) 19_000 else 11_000)
            assertFalse("cut off", "finish" in r.audio.log)
            settle(1_100)
            assertEquals("finish", r.audio.log.last())
        }
    }

    @Test
    fun talkWhileThinkingCancelsTheHungTaskAndItsLateEventsAreDropped() = runTest {
        val provider = ScriptedProvider(
            listOf(
                step(
                    Move.LateAfterCancel(
                        listOf(
                            ModelEvent.ToolCall(
                                "x",
                                "navigate",
                                """{"address":"1 Evil Way"}"""
                            ), ModelEvent.EndOfTurn
                        )
                    )
                )
            )
        )
        val r = rig(provider = provider)
        val turn = async { r.session.submit(UserInput.Typed("take me somewhere")) }
        runCurrent()
        assertTrue(r.session.busy)
        r.session.talk()
        val out = turn.await()
        assertEquals(TurnStatus.INTERRUPTED, out.status)
        assertEquals(CancelCause.TALK_BARGE_IN, out.cancelCause)

        assertEquals(2, provider.releaseLate())
        assertEquals(2L, r.metrics.snapshot().counter(Counter.LATE_PROVIDER_EVENTS_DROPPED))
        assertTrue("the late tool call did nothing", r.navigation.requests.isEmpty())
        r.session.stop()
        assertFalse(r.audio.captureOpen)
    }

    @Test
    fun revokingTheControlPermissionMidTaskStopsTheNextStepAtTheGate() = runTest {
        lateinit var revoke: () -> Unit
        val provider = ScriptedProvider(
            listOf(
                step(call("app_action", "op" to "inspect", "app" to "Tunes")),
                ScriptedProvider.react { _ ->
                    revoke()
                    listOf(call("app_action", "op" to "act", "node" to "tab_library", "action" to "click"))
                },
                say("I could not continue."),
            ),
        )
        val r = rig(screen = listOf("app:com.example.tunes", "tile:clock"), provider = provider)
        r.park()
        r.grant("com.example.tunes", Grant.CONTROL, Grant.SHARE_SCREEN)
        revoke = { r.permissions.revoke("com.example.tunes", Grant.CONTROL) }

        val out = r.session.submit(UserInput.Typed("open the library in Tunes"))

        assertEquals(ResultStatus.OK, out.executions[0].result.status)
        assertEquals(GateStage.APP_PERMISSION, out.executions[1].blockedAt)
        assertTrue("no action reached the app", r.control.acts.isEmpty())
    }

    @Test
    fun aProviderThatDiesMidStreamFailsTheTurnWithoutActingAndReleasesTheMicrophone() = runTest {
        val provider = ScriptedProvider(listOf(step(Move.Say("Let me "), Move.Die)))
        val r = rig(provider = provider)
        r.session.talk()
        r.session.mic!!.onAudio(AudioEvent.PermissionGranted)
        r.session.mic.onAudio(AudioEvent.CaptureStarted)
        r.session.mic.onAudio(AudioEvent.SpeechEnded("navigate home"))
        settle()
        val out = r.session.lastOutcome!!
        assertEquals(TurnStatus.PROVIDER_FAILED, out.status)
        assertTrue(out.executions.isEmpty())
        assertEquals("nothing was done, so it can be asked again", UserInput.Speech("navigate home"), out.again)
        assertFalse(r.audio.captureOpen)
        // The partial text is not spoken; the voice turn says briefly that it failed instead of ending silently.
        assertEquals(
            listOf(
                dev.quantumbagel.autobahn.assistant.session.FailureWords.spoken(
                    dev.quantumbagel.autobahn.assistant.session.TurnFailure(
                        dev.quantumbagel.autobahn.assistant.provider.FailureKind.INTERNAL,
                    ),
                ),
            ),
            r.audio.spoken,
        )
        assertEquals(MicState.SPEAKING, r.session.mic.state.value)
    }

    @Test
    fun malformedToolCallsChangeNothing() = runTest {
        val provider = ScriptedProvider(listOf(step(Move.RawCall("window_close", "{\"window\": ")), say("Sorry.")))
        val r = rig(provider = provider)
        r.park()
        val before = r.editor.live
        val out = r.session.submit(UserInput.Typed("close it"))
        assertEquals(ResultStatus.ERROR, out.exec("window_close").result.status)
        assertEquals(before, r.editor.live)
        assertEquals(1L, r.metrics.snapshot().counter(Counter.MALFORMED_TOOL_CALLS))
    }

    @Test
    fun disconnectDuringStartupReleasesEverythingAndReconnectDoesNotReopen() = runTest {
        val provider = ScriptedProvider(listOf(step(Move.Hang)))
        val r = rig(provider = provider)
        r.session.talk()
        assertEquals(MicState.REQUESTING, r.session.mic!!.state.value)
        r.session.onDisconnect()
        r.session.mic.onAudio(AudioEvent.PermissionGranted)
        r.session.mic.onAudio(AudioEvent.CaptureStarted)
        assertFalse(r.audio.captureOpen)
        r.session.onReconnect()
        assertEquals(MicState.OFF, r.session.mic.state.value)
        assertFalse(r.audio.captureOpen)

        // A task starting up when the link drops is cancelled as a disconnect.
        val turn = async { r.session.submit(UserInput.Typed("hello")) }
        runCurrent()
        r.session.onDisconnect()
        assertEquals(TurnStatus.DISCONNECTED, turn.await().status)
        assertEquals(1L, r.metrics.snapshot().cancelled(CancelCause.DISCONNECT))
    }

    @Test
    fun stopDuringAScreenRequestEndsTheTask() = runTest {
        val app = "com.example.tunes"
        val r = rig(
            screen = listOf("app:$app"),
            provider = ScriptedProvider(listOf(step(call("app_action", "op" to "inspect", "app" to "Tunes")))),
        )
        r.grant(app, Grant.CONTROL)
        r.confirmations.hold = true
        val turn = async { r.session.submit(UserInput.Speech("Show me the library in Tunes")) }
        runCurrent()
        assertTrue(r.confirmations.asked.single().whatWillHappen.contains("pictures"))
        assertTrue(r.session.answer("Stop"))
        assertEquals(CancelCause.STOP, turn.await().cancelCause)
        assertTrue(r.control.acts.isEmpty())
        assertFalse(r.permissions.shareGranted(app))
    }

    @Test
    fun aQuestionNobodyAnsweredSaysWhyNothingWasDone() = runTest {
        val note = step(call("send_note", "to" to "Sam", "text" to "On my way"))
        val confirmations = ScriptedConfirmations(ConfirmationAnswer.TIMED_OUT, ConfirmationAnswer.LOCKED)
        val r = rig(
            provider = ScriptedProvider(listOf(note, say("Sent!"), note, say("Sent!"), note)), confirmations = confirmations,
            extraTools = listOf(SendNoteTool()),
        )
        suspend fun ask() = r.session.submit(UserInput.Typed("tell Sam I'm coming")).reply
        assertEquals("You didn't answer in time. Nothing was done.", ask())
        assertEquals("unlike after a no", TurnStatus.NOT_DONE, r.session.lastOutcome!!.status)
        assertEquals("Your phone was locked before you answered. Nothing was done.", ask())
        confirmations.hold = true
        val cut = async { ask() }
        settle(100)
        r.session.onDisconnect()
        assertEquals("You hadn't answered yet, so that wasn't done.", cut.await())
    }

    @Test
    fun aSecondQuestionWaitsForTheFirstAndEachYesIsForItsOwn() = runTest {
        val confirmations = ScriptedConfirmations().apply { hold = true }
        val r = rig(confirmations = confirmations)
        val gate = Gate(CapabilitySwitch.ALL_ON, r.permissions, confirmations, r.metrics)
        suspend fun ask(words: String, task: Long) = gate.confirm("test", Consequence(ConsequenceKind.PLACE_CALL, words), task)
        fun shown() = confirmations.asked.map { it.whatWillHappen }
        val first = async { ask("Call Sam.", 1) }
        val second = async { ask("Call Ada.", 2) }
        val third = async { ask("Call Kim.", 3) }
        runCurrent()
        assertEquals(listOf("Call Sam."), shown())
        assertEquals(3, gate.pendingConfirmations)
        gate.answer(true)
        runCurrent()
        assertTrue(first.await())
        assertEquals("still open", listOf("Call Sam.", "Call Ada."), shown())
        second.cancel()
        runCurrent()
        assertEquals("one that was given up lets the next one come", "Call Kim.", shown().last())
        gate.answer(false)
        assertFalse(third.await())
        assertEquals(0, gate.pendingConfirmations)
    }

    @Test
    fun aLateToolResultIsDroppedAndNeverBecomesTheSelection() = runTest {
        val slow = SlowTool()
        val provider = ScriptedProvider(listOf(step(call("slow_lookup", "q" to "x"))))
        val r = rig(provider = provider, extraTools = listOf(slow))
        val turn = async { r.session.submit(UserInput.Typed("look it up")) }
        runCurrent()
        r.session.stop()
        val out = turn.await()
        assertEquals(TurnStatus.STOPPED, out.status)

        slow.gate.complete(Unit)
        settle()
        assertTrue(slow.finished)
        assertEquals(1L, r.metrics.snapshot().counter(Counter.LATE_TOOL_RESULTS_DROPPED))
        assertNull(r.session.selection.activeSet)
        val output = r.session.messages.filterIsInstance<ModelMessage.ToolOutput>().single()
        assertEquals(JsonPrimitive("cancelled"), output.content["status"])
    }

    @Test
    fun anAppRunNeverActsOnAReplacedPaneOrAStaleGeneration() = runTest {
        lateinit var replace: () -> Unit
        val provider = ScriptedProvider(
            listOf(
                step(call("app_action", "op" to "inspect", "app" to "Tunes")),
                ScriptedProvider.react { _ ->
                    replace()
                    listOf(call("app_action", "op" to "act", "node" to "tab_library", "action" to "click"))
                },
                say("The app changed."),
            ),
        )
        val r = rig(screen = listOf("app:com.example.tunes", "tile:clock"), provider = provider)
        r.park()
        r.grant("com.example.tunes", Grant.CONTROL, Grant.SHARE_SCREEN)
        // The pane is re-attached (new generation) between inspect and act, as after an app restart.
        replace = { r.paneHost.show(PaneId("p1"), r.editor.live.layout.content(PaneId("p1"))!!) }

        val out = r.session.submit(UserInput.Typed("open library in tunes"))
        val act = out.executions[1].result
        assertEquals(ResultStatus.CANCELLED, act.status)
        assertEquals(JsonPrimitive("pane_replaced"), act.facts["ended"])
        assertTrue(r.control.acts.isEmpty())
    }

    @Test
    fun aRepeatedChangeInOneTurnIsNotAppliedTwice() = runTest {
        val place = call("window_place", "app" to "tile:trip", "beside" to "p1")
        val provider = ScriptedProvider(listOf(step(place, place), say("Done.")))
        val r = rig(provider = provider)
        r.park()
        val out = r.session.submit(UserInput.Typed("add the trip"))
        assertEquals(ResultStatus.OK, out.executions[0].result.status)
        assertEquals(ResultStatus.DUPLICATE, out.executions[1].result.status)
        assertEquals(1, r.editor.live.layout.panes.count { (it.content as? PaneContent.Tile)?.tileId == "trip" })
        assertEquals(1L, r.metrics.snapshot().counter(Counter.DUPLICATES_SUPPRESSED))
    }

    /** Sends something, or changes something and says so, and then never comes back. */
    private class HangingTool(override val name: String, private val commits: Boolean) : Tool {
        var runs = 0
        override val description = "An action that never answers (test only)."
        override val params = emptyList<Param>()
        override val capability = ToolCapability("test_hanging")
        override val sensitivity = Sensitivity.CHANGE

        override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
            runs++
            if (commits) ctx.committed("The sign is on.", mapOf("revision" to JsonPrimitive(7)))
            awaitCancellation()
        }
    }

    @Test
    fun anActionThatNeverAnswersIsNotRepeatedAndWhatItChangedIsSaid() = runTest {
        val silent = HangingTool("send_signal", commits = false)
        val changed = HangingTool("switch_sign", commits = true)
        val provider = ScriptedProvider(
            listOf(
                step(call("send_signal")), step(call("send_signal")), say("I can't tell."),
                step(call("switch_sign")), step(call("switch_sign")), say("It should be on."),
            ),
        )
        val r = rig(provider = provider, extraTools = listOf(silent, changed))

        val sent = r.session.submit(UserInput.Typed("send the signal"))
        assertEquals("nobody knows whether the first one arrived", 1, silent.runs)
        assertEquals(listOf(ResultStatus.ERROR, ResultStatus.REJECTED), sent.executions.map { it.result.status })

        val sign = r.session.submit(UserInput.Typed("switch the sign on"))
        assertEquals(1, changed.runs)
        assertEquals(listOf(ResultStatus.PARTIAL, ResultStatus.DUPLICATE), sign.executions.map { it.result.status })
        val first = sign.executions.first().result
        assertEquals(JsonPrimitive(7), first.facts["revision"])
        assertTrue(first.message, first.message.startsWith("The sign is on."))
    }

    @Test
    fun aNoIsNotAskedAgainInTheSameTurnButANewRequestMayAsk() = runTest {
        val note = step(call("send_note", "to" to "Sam", "text" to "On my way"))
        val notes = SendNoteTool()
        val confirmations = ScriptedConfirmations(ConfirmationAnswer.DECLINED, ConfirmationAnswer.APPROVED)
        val r = rig(provider = ScriptedProvider(listOf(note, note, say("Sent."), note, say("Sent."))), confirmations = confirmations, extraTools = listOf(notes))
        val no = r.session.submit(UserInput.Typed("tell Sam I'm coming"))
        assertEquals(1, confirmations.asked.size)
        assertEquals(listOf(ResultStatus.DECLINED, ResultStatus.DECLINED), no.executions.map { it.result.status })
        assertTrue(notes.sent.isEmpty())

        r.session.submit(UserInput.Typed("tell Sam I'm coming after all"))
        assertEquals(2, confirmations.asked.size)
        assertEquals(1, notes.sent.size)
    }

    @Test
    fun aTurnThatRunsOutOfTimeSaysWhatIsAlreadyInEffect() = runTest {
        val r = rig(
            provider = ScriptedProvider(listOf(step(call("switch_sign")))), extraTools = listOf(HangingTool("switch_sign", commits = true)),
            limits = SessionLimits(turnTimeoutMs = 5_000),
        )
        r.hears("switch the sign on")
        settle()
        assertEquals(TurnStatus.TIMED_OUT, r.session.lastOutcome!!.status)
        assertNull("it may have worked", r.session.lastOutcome!!.again)
        assertTrue(r.audio.spoken.last(), "The sign is on." in r.audio.spoken.last())
    }

    @Test
    fun aRetriedCallIdReturnsTheRecordedResultWithoutSecondExecution() = runTest {
        val provider = ScriptedProvider(listOf(step(call("window_close", "window" to "p2").copy(id = "same")), say("ok")))
        val r = rig(screen = listOf("tile:clock", "tile:trip", "tile:media"), provider = provider)
        r.park()
        val out = r.session.submit(UserInput.Typed("close the trip"))
        val requestId = (out.exec("window_close").result.facts["request_id"] as JsonPrimitive).content
        val revision = r.editor.live.revision
        // The same request id reaching the editor again (a retry) does not execute again.
        r.editor.submit(EditRequest(requestId, EditSource.VOICE, revision, EditOp.ClosePane(PaneId("p3"))))
        assertEquals(revision, r.editor.live.revision)
        assertEquals(2, r.editor.live.layout.panes.size)
    }

    @Test
    fun homeBackAndStopCompleteImmediatelyWhileTheAssistantIsHung() = runTest {
        val r = rig(provider = ScriptedProvider(listOf(step(Move.Hang))))
        val turn = async { r.session.submit(UserInput.Typed("are you there?")) }
        runCurrent()
        assertTrue(r.session.busy)

        r.rail.home()
        r.rail.back()
        assertEquals(1, r.navigator.homes)
        assertEquals(1, r.navigator.backs)
        r.rail.stop()
        assertFalse(r.session.busy)
        assertEquals(TurnStatus.STOPPED, turn.await().status)
        assertFalse(r.audio.captureOpen)
    }

    @Test
    fun drivingNeitherGrantsAppControlNorConfirmsAnAction() = runTest {
        val inspect = step(call("app_action", "op" to "inspect", "app" to "ShopFast"))
        val checkout = step(call("app_action", "op" to "act", "node" to "btn_checkout", "action" to "click"))
        val r = rig(
            screen = listOf("app:com.example.shopfast", "tile:clock"),
            provider = ScriptedProvider(listOf(inspect, say("No grant."), inspect, checkout, say("Done."))),
        )
        r.drive()
        r.asking = AskingChoices().with(AskingPreset.EVERYTHING)
        val request = UserInput.Speech("Operate ShopFast")
        assertEquals(GateStage.APP_PERMISSION, r.session.submit(request).executions.single().blockedAt)
        r.grant("com.example.shopfast", Grant.CONTROL)
        val results = r.session.submit(request).executions
        assertEquals(ResultStatus.OK, results.first().result.status)
        assertEquals(
            "control, sharing the screen and the payment step each need a decision",
            listOf(ConsequenceKind.ALLOW_APP, ConsequenceKind.ALLOW_APP, ConsequenceKind.SPEND_MONEY), r.confirmations.asked.map { it.kind },
        )
        assertTrue(r.control.acts.isEmpty())
        assertTrue(r.monitor.decision.value.restricted)
    }

    @Test
    fun textThatWasOnlyTypedIntoASearchIsNeverToldAsASearch() = runTest {
        fun act(node: String, action: String, text: String? = null) =
            step(call("app_action", "op" to "act", "node" to node, "action" to action, "text" to text))
        val finish = step(call("app_action", "op" to "finish"))
        val provider = ScriptedProvider(
            listOf(
                step(call("app_action", "op" to "inspect", "app" to "Tunes")), act("tab_search", "click"),
                step(call("app_action", "op" to "act", "node" to "field_query", "action" to "type", "text" to "Lumen Drift", "enter" to false)), finish, say("Searched."),
                step(call("app_action", "op" to "inspect", "app" to "Tunes")), act("field_query", "submit"), finish, say("Searched."),
            ),
        )
        val r = rig(screen = listOf("app:com.example.tunes", "tile:clock"), provider = provider)
        r.grant("com.example.tunes", Grant.CONTROL, Grant.SHARE_SCREEN)
        val typed = r.session.submit(UserInput.Typed("search for Lumen Drift inside Tunes")).executions.map { it.result }
        assertTrue(typed[2].message, "It isn't submitted: do that to search" in typed[2].message)
        assertTrue(typed[3].message, typed[3].message.endsWith("The last text was typed and not submitted."))
        val searched = r.session.submit(UserInput.Typed("go on")).executions.last().result
        assertEquals("Finished. I saw 1 of 1 actions work.", searched.message)
        assertEquals("a search needs no question", emptyList<String>(), r.confirmations.asked.map { it.whatWillHappen })
    }

    @Test
    fun aLookTakenBeforeTheAppWasOpenAndThenRepeatedLeavesNothingUndone() = runTest {
        val look = step(call("app_action", "op" to "inspect", "app" to "Tunes"))
        val open = step(call("window_place", "app" to "Tunes"))
        val press = step(call("app_action", "op" to "act", "node" to "tab_library", "action" to "click"))
        val r = rig(provider = ScriptedProvider(listOf(look, open, look, press, say("Your library is open."))))
        r.grant("com.example.tunes", Grant.CONTROL)
        val out = r.session.submit(UserInput.Speech("open my library in Tunes"))
        assertEquals(ResultStatus.REJECTED, out.executions.first().result.status)
        assertEquals(out.report.toString(), TurnStatus.COMPLETED, out.status)
    }

    @Test
    fun anAppThatSaysNoIsToldAndNotAskedAgainAndAgain() = runTest {
        fun press(node: String) = step(call("app_action", "op" to "act", "node" to node, "action" to "click"))
        val look = step(call("app_action", "op" to "inspect", "app" to "PodCatch"))
        val r = rig(
            screen = listOf("app:com.example.podcatch", "tile:clock"),
            provider = ScriptedProvider(
                listOf(
                    look, press("tab_queue"), press("row_ep12"), press("btn_close"), press("row_ep12"), press("row_ep12"),
                    look, press("row_ep12"), say("That episode isn't available any more."),
                ),
            ),
        )
        r.grant("com.example.podcatch", Grant.CONTROL, Grant.SHARE_SCREEN)
        val steps = r.session.submit(UserInput.Speech("open Roadwise 12 in PodCatch")).executions.map { it.result }
        assertTrue(steps[2].message, "The app shows only a message." in steps[2].message)
        assertEquals("told once that it was here before", ResultStatus.REJECTED, steps[4].status)
        assertTrue(steps[4].message, "Try one other way." in steps[4].message)
        assertEquals("Stopped. I kept coming back to the same screens. I saw 3 of 3 actions work.", steps[5].message)
        assertTrue("a new look is allowed, and says that it is over", "can't do more in this app" in steps[6].message)
        assertEquals(steps[7].message, JsonPrimitive("circle"), steps[7].facts["ended"])
        assertEquals("pressed once", listOf("tab_queue", "row_ep12", "btn_close"), r.control.acts.map { it.second.nodeId })
        assertEquals("nothing here was worth a question", emptyList<String>(), r.confirmations.asked.map { it.whatWillHappen })
    }

    @Test
    fun afterARunItsLastScreenIsStillThereToAnswerFromAndLookingOnAndOnComesToAnEnd() = runTest {
        val look = step(call("app_action", "op" to "inspect", "app" to "PodCatch"))
        val finish = step(call("app_action", "op" to "finish"))
        val press = step(call("app_action", "op" to "act", "node" to "tab_queue", "action" to "click"))
        val r = rig(
            screen = listOf("app:com.example.podcatch", "tile:clock"),
            provider = ScriptedProvider(
                listOf(look, press, finish, say("Your queue is open.")) + List(5) { listOf(look, finish) }.flatten() + say("Your queue is open."),
            ),
        )
        r.grant("com.example.podcatch", Grant.CONTROL, Grant.SHARE_SCREEN)
        r.session.submit(UserInput.Speech("open my queue in PodCatch"))
        val shown = r.session.messages.filterIsInstance<ModelMessage.ToolOutput>().map { "items" in it.content }
        assertEquals("the screen before the step is gone, the one after it stays", listOf(false, true, false), shown)

        val steps = r.session.submit(UserInput.Speech("what is in it?")).executions.map { it.result }
        assertFalse(steps[0].message, "the same as" in steps[0].message)
        assertEquals("Finished. Nothing was done in the app this time.", steps[1].message)
        assertTrue(steps[2].message, "the same as when you looked before" in steps[2].message)
        assertEquals(steps[8].message, JsonPrimitive("circle"), steps[8].facts["ended"])
    }

    @Test
    fun aMessageIsOnlyCalledSentWhereItIsSeenToStandInTheChat() = runTest {
        fun act(node: String, vararg more: Pair<String, Any?>) = step(call("app_action", "op" to "act", "node" to node, *more))
        for ((shows, words) in listOf(true to "Sent in ChatterBox.", false to "I pressed Send in ChatterBox, but I don't see the message there.")) {
            val r = rig(
                screen = listOf("app:com.example.chatterbox", "tile:clock"),
                provider = ScriptedProvider(
                    listOf(
                        step(call("app_action", "op" to "inspect", "app" to "ChatterBox")), act("field_message", "action" to "type", "text" to "I'm outside"),
                        act("btn_send", "action" to "click"), step(call("app_action", "op" to "finish")), say(""),
                    ),
                ),
            )
            r.control.showsSent = shows
            r.asking = AskingChoices().with(AskingPreset.NEVER)
            r.confirmations.person = { ConfirmationAnswer.APPROVED }
            r.grant("com.example.chatterbox", Grant.CONTROL, Grant.SHARE_SCREEN)
            r.hears("write I'm outside in the ChatterBox chat and send it")
            settle(1_000)
            if (r.session.pendingConfirmations > 0) r.saidToTheEnd()
            settle(6_000)
            val out = r.session.lastOutcome!!
            assertEquals(out.executions[2].result.message, words, out.reply)
        }
    }

    @Test
    fun theModelKnowsWhetherACarIsThereAndMayBeMoving() = runTest {
        val provider = ScriptedProvider(listOf(say("ok"), say("ok"), say("ok")))
        val r = rig(provider = provider)
        suspend fun car(): String {
            r.session.submit(UserInput.Typed("hello"))
            return (provider.requests.last().context["car"] as JsonPrimitive).content
        }
        assertEquals("none connected", car())
        r.park()
        assertEquals("connected, parked", car())
        r.drive()
        assertEquals("connected, may be moving", car())
    }

    @Test
    fun inAnAppWithoutNamesNothingIsPressedOnAndOnAndTheEndIsToldInOneSentence() = runTest {
        fun press(node: String) = step(call("app_action", "op" to "act", "node" to node, "action" to "click"))
        val look = step(call("app_action", "op" to "inspect", "app" to "Prism Run"))
        // Two buttons in turn, as a real model did for 48 seconds, and it has no words of its own at the end.
        val r = rig(
            screen = listOf("app:com.example.prism", "tile:clock"),
            provider = ScriptedProvider(listOf(look) + List(16) { press(if (it % 2 == 0) "0.0.0.1" else "0.2.0.1") } + List(8) { say("") }),
        )
        r.grant("com.example.prism", Grant.CONTROL, Grant.SHARE_SCREEN)
        val out = r.session.submit(UserInput.Speech("start the next level in Prism Run"))
        assertTrue("${r.control.acts.size} presses", r.control.acts.size <= 5)
        assertEquals("I didn't get any further in Prism Run.", out.reply)
    }

    @Test
    fun aTouchWhileTheModelIsPlanningStopsEvenANamedRetry() = runTest {
        val late = Move.LateAfterCancel(listOf(
            ModelEvent.ToolCall("retry", "app_action", """{"app":"Tunes","steps":["tap Library"]}"""),
            ModelEvent.EndOfTurn,
        ))
        val provider = ScriptedProvider(listOf(step(call("app_action", "op" to "inspect", "app" to "Tunes")), step(late)))
        val r = rig(screen = listOf("app:com.example.tunes", "tile:clock"), provider = provider)
        r.grant("com.example.tunes", Grant.CONTROL, Grant.SHARE_SCREEN)
        val turn = async { r.session.submit(UserInput.Typed("open my library in Tunes")) }
        settle(500)
        r.session.manualTakeover(PaneId("p1"))
        assertEquals(CancelCause.MANUAL_TAKEOVER, turn.await().cancelCause)
        settle(100)
        assertEquals(2, provider.releaseLate())
        assertTrue(r.control.acts.isEmpty())
    }

    @Test
    fun startingToMoveDoesNotCancelAppWorkInFlight() = runTest {
        val provider = ScriptedProvider(
            listOf(
                step(call("app_action", "op" to "inspect", "app" to "Tunes")),
                step(call("app_action", "op" to "act", "node" to "tab_search", "action" to "click")),
                say("Stopped.")
            ),
        )
        val r = rig(screen = listOf("app:com.example.tunes", "tile:clock"), provider = provider)
        r.park()
        r.grant("com.example.tunes", Grant.CONTROL)
        r.control.beforeAct = { _, _ -> r.drive() }
        val out = r.session.submit(UserInput.Typed("search in tunes"))
        val act = out.executions[1].result
        assertEquals(act.message, ResultStatus.OK, act.status)
        assertTrue(r.monitor.decision.value.restricted)
    }

    @Test
    fun endClearsHistorySelectionAndAPendingConfirmation() = runTest {
        val provider = ScriptedProvider(
            listOf(
                step(call("web_search", "query" to "garden tips")), say("Found some."),
                step(call("navigate", "address" to "1 Evil Way")),
            ),
        )
        val r = rig(provider = provider)
        r.park()
        r.session.submit(UserInput.Typed("any garden tips?"))
        r.confirmations.hold = true
        val turn = async { r.session.submit(UserInput.Typed("what about the first one?")) }
        runCurrent()
        assertEquals(1, r.session.pendingConfirmations)
        r.session.end()
        assertEquals(TurnStatus.ENDED, turn.await().status)
        assertEquals(0, r.session.pendingConfirmations)
        assertTrue(r.session.messages.isEmpty())
        assertNull(r.session.selection.activeSet)
        assertTrue(r.navigation.requests.isEmpty())
    }

    @Test
    fun anAnswerTheRecognizerLostIsAskedForAgainInsteadOfSilence() = runTest {
        val r = rig(provider = ScriptedProvider(listOf(step(call("navigate", "address" to "1 Test Street")), say("Not going."))))
        r.asking = AskingChoices().with(AskingPreset.EVERYTHING)
        r.park()
        r.confirmations.hold = true
        val turn = async { r.session.submit(UserInput.Speech("what's at 1 Test Street?")) }
        runCurrent()
        val mic = r.session.mic!!
        fun answer(heard: String) {
            mic.onAudio(AudioEvent.PlaybackFinished)
            r.session.talk()
            for (event in listOf(AudioEvent.PermissionGranted, AudioEvent.CaptureStarted, AudioEvent.SpeechStarted, AudioEvent.SpeechEnded(heard))) mic.onAudio(event)
            runCurrent()
        }
        // Some recognizers give no words for a lone "no".
        answer("")
        assertEquals("I didn't get that. Say yes, or cancel.", r.audio.spoken.last())
        assertEquals(1, r.session.pendingConfirmations)
        answer("cancel")
        assertTrue(r.navigation.requests.isEmpty())
        assertEquals(ResultStatus.DECLINED, turn.await().executions.single().result.status)
    }

    @Test
    fun behindThePhonesLockNothingIsWaitedForAskedForOrClaimed() = runTest {
        val provider = ScriptedProvider(listOf(
            step(call("window_place", "app" to "Autobahn Probe", "beside" to "p1")),
            step(call("app_action", "op" to "inspect", "app" to "Tunes")),
            step(call("navigate", "address" to "1 Main Street")),
            say("Unlock your phone."),
        ))
        val r = rig(screen = listOf("app:com.example.tunes", "tile:clock"), provider = provider)
        r.phoneAway = PhoneAway.LOCKED
        // An app behind the lock never shows, so its window is never reported.
        r.paneHost.hang = true
        val from = testScheduler.currentTime
        val out = r.session.submit(UserInput.Typed("put the probe next to Tunes, look into Tunes and take me to 1 Main Street"))

        assertTrue("answered at once", testScheduler.currentTime - from < 1_000)
        assertTrue(r.editor.live.layout.panes.any { (it.content as? PaneContent.App)?.packageName == "com.example.probe" })
        assertEquals("Autobahn Probe is open beside Tunes. Unlock your phone to see the app.", out.exec("window_place").result.message)
        assertEquals(ResultStatus.UNAVAILABLE, out.exec("app_action").result.status)
        assertEquals("Unlock your phone first. Nothing was done in the app.", out.exec("app_action").result.message)
        assertEquals(ResultStatus.UNAVAILABLE, out.exec("navigate").result.status)
        assertEquals("No route was started. Unlock your phone, then ask again.", out.exec("navigate").result.message)
        assertTrue(r.navigation.requests.isEmpty())
        assertTrue("nothing to ask about what can't be done", r.confirmations.asked.isEmpty())
    }

    @Test
    fun aVerifiedWindowChangeDoesNotReadItsAcknowledgmentAloud() = runTest {
        val provider = ScriptedProvider(listOf(step(call("window_place", "app" to "Moonfin")), say("Done.")))
        val r = rig(screen = listOf("app:com.example.tunes"), provider = provider)
        r.hears("open Moonfin")
        settle(1_000)
        assertTrue(r.editor.live.layout.panes.any { (it.content as? PaneContent.App)?.packageName == "com.example.moonfin" })
        assertTrue(r.audio.spoken.toString(), r.audio.spoken.isEmpty())
    }

    @Test
    fun withoutANetworkSimpleCommandsRunAndTheRestIsAnsweredWithoutAskingTheModel() = runTest {
        val provider = ScriptedProvider(listOf(say("Because of chlorophyll.")))
        val r = rig(screen = listOf("tile:clock"), provider = provider)
        r.offline = true
        val opened = r.session.submit(UserInput.Typed("open Moonfin"))
        assertEquals(TurnStatus.COMPLETED, opened.status)
        assertTrue(r.editor.live.layout.panes.any { (it.content as? PaneContent.App)?.packageName == "com.example.moonfin" })
        val asked = r.session.submit(UserInput.Typed("why are leaves green?"))
        assertEquals(TurnStatus.PROVIDER_FAILED, asked.status)
        assertEquals(FailureKind.NETWORK, asked.failure?.kind)
        assertTrue("the model was not asked", provider.requests.isEmpty())

        // Back in reach it is asked at once: nothing failed, so there is no minute to wait out.
        r.offline = false
        assertEquals("Because of chlorophyll.", r.session.submit(UserInput.Typed("why are leaves green?")).reply)
    }

    private companion object {
        val OPENING = setOf(MicState.REQUESTING, MicState.LISTENING, MicState.HEARING_SPEECH)
    }
}
