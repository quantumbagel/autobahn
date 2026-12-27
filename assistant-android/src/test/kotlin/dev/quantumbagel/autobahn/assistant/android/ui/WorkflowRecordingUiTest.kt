// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ui

import dev.quantumbagel.autobahn.assistant.android.settle
import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.port.ConfirmationAnswer
import dev.quantumbagel.autobahn.assistant.provider.Move
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.voice.MicState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** A workflow being recorded, on the Talk surface: its count, Finish and Cancel, and that none of it is the microphone's. */
@OptIn(ExperimentalCoroutinesApi::class)
class WorkflowRecordingUiTest {
    private class Desk(private val scope: TestScope) {
        val provider = ScriptedProvider()
        val rig = AssistantRig(
            now = { scope.testScheduler.currentTime }, scope = scope.backgroundScope, provider = provider,
        )
        val controller = TalkController(rig.session, UiConfirmationPort {}, null, scope.backgroundScope)
        val state get() = controller.state.value
        val saved get() = rig.session.workflows.view()

        fun send(text: String) {
            controller.onIntent(TalkIntent.Send(text))
            scope.settle()
        }

        fun arm() {
            scope.settle()
            assertNull(state.recordedSteps)
            send("Start recording workflow Workbench")
            assertEquals("armed", 0, state.recordedSteps)
        }

        fun arrange() {
            provider.enqueue(
                ScriptedProvider.calls(
                    Move.Call("layout_swap", obj("first" to "p1", "second" to "p2")),
                    Move.Call("layout_resize", obj("pane" to "p1", "direction" to "bigger")),
                ),
                ScriptedProvider.say("Done."),
            )
            send("Set it up")
            assertEquals(2, state.recordedSteps)
        }
    }

    private val ready = TalkUiState(availability = TalkAvailability.READY)
    private val recording = ready.copy(recordedSteps = 2)
    private val question = ConfirmationUi(1, ConsequenceKind.PLACE_CALL, "Call Sam?")

    private val source =
        File("src/main/kotlin/dev/quantumbagel/autobahn/assistant/android/ui/TalkSurface.kt").readText()

    private fun body(function: String): String {
        val start = source.indexOf("fun $function(")
        assertTrue("$function not found", start >= 0)
        val next = source.indexOf("\n@Composable", start)
        return if (next < 0) source.substring(start) else source.substring(start, next)
    }

    @Test
    fun `pressing finish twice asks once and the answer keeps the workflow without model or microphone`() = runTest {
        val desk = Desk(this)
        desk.arm()
        desk.arrange()
        val requests = desk.provider.requests.size
        desk.rig.confirmations.hold = true

        desk.controller.onIntent(TalkIntent.Send(FINISH_RECORDING))
        desk.controller.onIntent(TalkIntent.Send(FINISH_RECORDING))
        settle()
        assertNull("no longer recording while the question waits", desk.state.recordedSteps)
        assertEquals(1, desk.rig.session.pendingConfirmations)
        assertEquals(1, desk.rig.confirmations.asked.size)

        desk.send("something else")
        assertEquals(TalkNotice.CONFIRMATION_PENDING, desk.state.notice)
        assertEquals("the question stays", 1, desk.rig.session.pendingConfirmations)

        desk.rig.confirmations.release(ConfirmationAnswer.APPROVED)
        settle()
        assertEquals(listOf("Workbench"), desk.saved.map { it.name })
        assertEquals(2, desk.saved.single().steps.size)
        assertEquals("the model is not asked", requests, desk.provider.requests.size)
        assertEquals(0, desk.rig.audio.permissionRequests)
        assertFalse(desk.rig.audio.captureOpen)
    }

    @Test
    fun `cancel discards the steps without a question or a model request`() = runTest {
        val desk = Desk(this)
        desk.arm()
        desk.arrange()
        val requests = desk.provider.requests.size
        desk.send(CANCEL_RECORDING)
        assertNull(desk.state.recordedSteps)
        assertTrue(desk.rig.confirmations.asked.isEmpty())
        assertTrue(desk.saved.isEmpty())
        assertEquals(requests, desk.provider.requests.size)
        assertEquals(0, desk.rig.audio.permissionRequests)
    }

    @Test
    fun `stop and start over take the indicator away`() = runTest {
        for (intent in listOf(TalkIntent.Stop, TalkIntent.Close, TalkIntent.End)) {
            val desk = Desk(this)
            desk.arm()
            desk.controller.onIntent(intent)
            settle()
            // End clears a recording only through the session, so this also holds the note under the buttons to its word.
            assertNull("$intent", desk.state.recordedSteps)
        }
    }

    @Test
    fun `the indicator needs a recording and a usable Talk`() {
        assertNull(recordingSteps(ready))
        assertEquals("armed is shown too", 0, recordingSteps(ready.copy(recordedSteps = 0)))
        assertEquals(2, recordingSteps(recording))
        assertNull(recordingSteps(recording.copy(availability = TalkAvailability.OFF)))
        assertNull(recordingSteps(recording.copy(availability = TalkAvailability.NEEDS_PROVIDER)))
    }

    @Test
    fun `finish and cancel wait for whatever they would cut short`() {
        assertTrue(canFinishRecording(recording))
        assertTrue(canCancelRecording(recording))
        val working = listOf(
            recording.copy(busy = true), recording.copy(agentWorking = true),
            recording.copy(mic = MicState.THINKING), recording.copy(confirmation = question), ready,
        )
        for (state in working) {
            assertFalse("$state", canFinishRecording(state))
            assertFalse("$state", canCancelRecording(state))
        }
        val armed = ready.copy(recordedSteps = 0)
        assertFalse("nothing to finish", canFinishRecording(armed))
        assertTrue(canCancelRecording(armed))
        val asked = recording.copy(clarification = ClarificationUi("Which one?", emptyList()))
        assertFalse(canFinishRecording(asked))
        assertTrue(canCancelRecording(asked))
        assertTrue("an app run between requests", canFinishRecording(recording.copy(controlling = "Tunes")))
    }

    @Test
    fun `recording changes no word or control of the microphone`() {
        for (mic in MicState.entries) for (live in listOf(false, true)) for (busy in listOf(false, true)) {
            val without = ready.copy(mic = mic, geminiLive = live, busy = busy)
            val with = without.copy(recordedSteps = 3)
            assertEquals(stateWord(without), stateWord(with))
            assertEquals(talkButton(without), talkButton(with))
            assertEquals(secondaryButton(without), secondaryButton(with))
            assertEquals(voiceNote(without, true, minimized = true), voiceNote(with, true, minimized = true))
        }
    }

    @Test
    fun `every form of Talk shows the indicator and only the full ones the buttons`() {
        for (form in listOf("TalkBar", "TalkSurface", "CompactTalkSurface")) {
            assertTrue(form, body(form).contains("RecordingStatus(state"))
        }
        assertFalse(body("TalkBar").contains("RecordingControls("))
        assertTrue(body("Conversation").contains("RecordingControls("))
        assertTrue(body("CompactTalkSurface").contains("RecordingControls("))
        val strings = File("src/main/res/values/strings_workflow_status.xml").readText()
        assertFalse("no place for a name", strings.contains("\$s"))
    }

    @Test
    fun `a long question is never cut and scrolls on both surfaces`() {
        for (part in listOf("Confirmation", "QuestionLine", "RecordingStatus")) {
            assertFalse(part, body(part).contains("maxLines"))
            assertFalse(part, body(part).contains("Ellipsis"))
        }
        assertTrue("the knob stops at every line", body("QuestionLine").contains(".focusable("))
        for (surface in listOf("TalkSurface", "CompactTalkSurface")) {
            assertTrue(surface, body(surface).contains("verticalScroll("))
        }
    }
}
