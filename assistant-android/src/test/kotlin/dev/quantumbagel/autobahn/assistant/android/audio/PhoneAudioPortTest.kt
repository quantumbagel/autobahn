// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.audio

import dev.quantumbagel.autobahn.assistant.android.poster
import dev.quantumbagel.autobahn.assistant.fake.ScriptedConfirmations
import dev.quantumbagel.autobahn.assistant.provider.InputMode
import dev.quantumbagel.autobahn.assistant.provider.ModelMessage
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.session.AssistantSession
import dev.quantumbagel.autobahn.assistant.session.TurnOutcome
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.tool.ToolRegistry
import dev.quantumbagel.autobahn.assistant.voice.AudioEvent
import dev.quantumbagel.autobahn.assistant.voice.MicState
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalStore
import dev.quantumbagel.autobahn.vehicle.time.VehicleClock
import kotlinx.coroutines.test.TestScope
import dev.quantumbagel.autobahn.assistant.android.settle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The phone AudioPort driven by `:assistant`'s real Microphone inside a real AssistantSession, on virtual time. */
class PhoneAudioPortTest {
    private class Rig(scope: TestScope, provider: ScriptedProvider, permission: FakePermission = FakePermission()) {
        val input = FakeSpeechInput()
        val output = FakeSpeechOutput()
        val focus = FakeFocus()
        val permission = permission
        val port = PhoneAudioPort(input, output, focus, permission, scope.backgroundScope.poster())
        private val vclock = VehicleClock { scope.testScheduler.currentTime }
        val session = AssistantSession(
            provider,
            ToolRegistry.of(emptyList()),
            DrivingMonitor(SignalStore(SignalRegistry.standard(), vclock), vclock),
            ScriptedConfirmations(),
            Clock { scope.testScheduler.currentTime },
            scope.backgroundScope,
            audio = port,
        )
        val turns = ArrayList<TurnOutcome>()
        val mic get() = session.mic!!

        init {
            port.events = { mic.onAudio(it) }
            session.onTurn = { turns += it }
        }

        /** Nothing is capturing or speaking and no focus is held. */
        fun released() {
            assertFalse("recognizer open", input.open)
            assertFalse(port.capturing)
            assertFalse(port.speaking)
            assertNull("focus held", focus.held)
        }
    }

    @Test
    fun `talk, listen, reply and barge in with talk`() = runTest {
        val r = Rig(this, ScriptedProvider().enqueue(ScriptedProvider.say("Leaves turn red because of anthocyanins.")))
        assertTrue(r.session.talk())
        assertEquals(MicState.REQUESTING, r.mic.state.value)
        assertEquals("the microphone is not opened inside the Talk call", 0, r.input.starts)
        settle()
        assertEquals(1, r.input.starts)
        assertEquals(FocusPurpose.CAPTURE, r.focus.held)
        r.input.ready()
        settle()
        assertEquals(MicState.LISTENING, r.mic.state.value)
        r.input.begin()
        settle()
        assertEquals(MicState.HEARING_SPEECH, r.mic.state.value)
        r.input.result("why do leaves turn red")
        settle()
        assertEquals(1, r.turns.size)
        assertEquals(ModelMessage.User("why do leaves turn red", InputMode.SPEECH), r.session.messages.first())
        assertEquals(MicState.SPEAKING, r.mic.state.value)
        assertEquals("Leaves turn red because of anthocyanins.", r.output.spoken.single().first)
        assertEquals(FocusPurpose.SPEECH, r.focus.held)

        // Talk while speaking interrupts the reply and starts a new capture request.
        assertTrue(r.session.talk())
        assertEquals(1, r.output.stops)
        assertFalse(r.port.speaking)
        assertEquals(MicState.REQUESTING, r.mic.state.value)
        settle()
        assertEquals(2, r.input.starts)
        r.session.stop()
        settle()
        r.released()
    }

    @Test
    fun `a finished reply releases focus and returns to off`() = runTest {
        val r = Rig(this, ScriptedProvider().enqueue(ScriptedProvider.say("Two gardens.")))
        r.session.talk()
        settle()
        r.input.ready()
        r.input.result("find gardens")
        settle()
        assertEquals(MicState.SPEAKING, r.mic.state.value)
        r.output.finish()
        settle()
        assertEquals(MicState.OFF, r.mic.state.value)
        r.released()
    }

    @Test
    fun `permission denied explains itself and typed conversation still works`() = runTest {
        val r = Rig(
            this,
            ScriptedProvider().enqueue(ScriptedProvider.say("Typed works.")),
            FakePermission(isGranted = false, answer = false)
        )
        r.session.talk()
        settle()
        assertEquals(1, r.permission.prompts)
        assertEquals(MicState.ERROR, r.mic.state.value)
        assertEquals(AudioProblem.PERMISSION_DENIED, r.port.problem.value)
        assertEquals(0, r.input.starts)
        val outcome = r.session.submit(UserInput.Typed("hello"))
        assertEquals("Typed works.", outcome.reply)
        assertTrue("typed replies are not spoken", r.output.spoken.isEmpty())
        r.released()
    }

    @Test
    fun `the permission prompt appears only on the first talk`() = runTest {
        val r = Rig(this, ScriptedProvider(), FakePermission(isGranted = false, answer = true))
        r.session.talk()
        settle()
        r.session.stop()
        r.session.talk()
        settle()
        assertEquals(1, r.permission.prompts)
        assertEquals(2, r.input.starts)
    }

    @Test
    fun `a recognizer error releases everything and talk tries again`() = runTest {
        val r = Rig(this, ScriptedProvider())
        r.session.talk()
        settle()
        r.input.ready()
        r.input.error(SpeechError.NETWORK)
        settle()
        assertEquals(MicState.ERROR, r.mic.state.value)
        assertEquals(AudioProblem.RECOGNIZER_ERROR, r.port.problem.value)
        r.released()
        r.session.talk()
        settle()
        assertEquals(2, r.input.starts)
    }

    @Test
    fun `stop, end and disconnect each release the recognizer and speech output`() = runTest {
        for (how in listOf("stop", "end", "disconnect")) {
            val r = Rig(this, ScriptedProvider().enqueue(ScriptedProvider.say("A reply.")))
            // While listening.
            r.session.talk()
            settle()
            r.input.ready()
            settle()
            assertTrue(r.input.open)
            when (how) {
                "stop" -> r.session.stop()
                "end" -> r.session.end()
                else -> r.session.onDisconnect()
            }
            settle()
            assertEquals(how, 1, r.input.cancels)
            r.released()
            // While speaking.
            r.session.talk()
            settle()
            r.input.ready()
            r.input.result("question")
            settle()
            assertTrue(r.output.speaking)
            when (how) {
                "stop" -> r.session.stop()
                "end" -> r.session.end()
                else -> r.session.onDisconnect()
            }
            settle()
            assertEquals(how, 1, r.output.stops)
            r.released()
            assertEquals(MicState.OFF, r.mic.state.value)
        }
    }

    @Test
    fun `reconnect never reopens the microphone and late callbacks are dropped`() = runTest {
        val r = Rig(this, ScriptedProvider())
        r.session.talk()
        settle()
        val stale = r.input.listener!!
        r.session.onDisconnect()
        settle()
        r.session.onReconnect()
        settle()
        stale.onReady()
        stale.onResult("late words")
        settle()
        assertEquals(1, r.input.starts)
        assertEquals(MicState.OFF, r.mic.state.value)
        assertTrue(r.turns.isEmpty())
        r.released()
    }

    @Test
    fun `capture is refused unless a talk asked for it`() = runTest {
        val r = Rig(this, ScriptedProvider())
        val events = ArrayList<AudioEvent>()
        r.port.events = { events += it }
        r.port.openCapture()
        settle()
        assertEquals(0, r.input.starts)
        assertTrue(events.single() is AudioEvent.CaptureError)
    }

    @Test
    fun `focus refused or lost closes the microphone with a reason`() = runTest {
        val r = Rig(this, ScriptedProvider())
        r.focus.grant = false
        r.session.talk()
        settle()
        assertEquals(0, r.input.starts)
        assertEquals(AudioProblem.FOCUS_DENIED, r.port.problem.value)
        assertEquals(MicState.ERROR, r.mic.state.value)

        r.focus.grant = true
        r.session.talk()
        settle()
        r.input.ready()
        settle()
        r.focus.lose()
        settle()
        assertEquals(AudioProblem.FOCUS_LOST, r.port.problem.value)
        assertEquals(MicState.ERROR, r.mic.state.value)
        r.released()
    }

    @Test
    fun `permission revoked while listening interrupts and releases`() = runTest {
        val r = Rig(this, ScriptedProvider())
        r.session.talk()
        settle()
        r.input.ready()
        settle()
        r.permission.isGranted = false
        r.port.onPermissionRevoked()
        settle()
        assertEquals(MicState.ERROR, r.mic.state.value)
        assertEquals(AudioProblem.PERMISSION_REVOKED, r.port.problem.value)
        r.released()
    }

    @Test
    fun `close shuts the speech engine and nothing opens afterwards`() = runTest {
        val r = Rig(this, ScriptedProvider())
        r.port.close()
        assertEquals(1, r.output.shutdowns)
        r.session.talk()
        settle()
        assertEquals(0, r.input.starts)
    }
}
