// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ui

import org.junit.Assert.assertFalse
import dev.quantumbagel.autobahn.assistant.voice.AudioEvent
import dev.quantumbagel.autobahn.assistant.android.settle
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.memory.InMemoryPreferenceStore
import dev.quantumbagel.autobahn.assistant.memory.LongTermMemory
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.session.AssistantSession
import dev.quantumbagel.autobahn.assistant.tools.StandardPorts
import dev.quantumbagel.autobahn.assistant.tools.StandardTools
import dev.quantumbagel.autobahn.assistant.fake.FakeAudio
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalStore
import dev.quantumbagel.autobahn.vehicle.time.VehicleClock
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F-06 (minimal) on the Talk surface: Talk during a pending confirmation says why it did nothing; closing Talk, or
 * Talk going off screen, answers the question No at once instead of leaving it unseen for 60 s.
 */
class PendingConfirmationUiTest {
    private class Live(scope: TestScope) {
        val clock = Clock { scope.testScheduler.currentTime }
        private val vclock = VehicleClock { scope.testScheduler.currentTime }
        val memory = LongTermMemory(InMemoryPreferenceStore(), clock)
        val audio = FakeAudio()
        lateinit var controller: TalkController
        val confirmations = UiConfirmationPort { controller.confirmationChanged(it) }
        private val monitor = DrivingMonitor(SignalStore(SignalRegistry.standard(), vclock), vclock)
        val session = AssistantSession(
            ScriptedProvider().enqueue(
                ScriptedProvider.call("remember_preference", obj("key" to "screen", "value" to "wide")),
                ScriptedProvider.say("Done."),
            ),
            StandardTools.registry(StandardPorts(today = dev.quantumbagel.autobahn.assistant.fake.FixedToday(java.time.DayOfWeek.SATURDAY)), clock, monitor, null, null, memory),
            monitor, confirmations, clock, scope.backgroundScope, audio = audio, memory = memory,
        )

        init {
            controller = TalkController(session, confirmations, null, scope.backgroundScope)
        }

        val state get() = controller.state.value
    }

    private fun TestScope.asking(): Live {
        val live = Live(this)
        live.controller.onIntent(TalkIntent.Send("remember the wide screen"))
        settle()
        assertNotNull(live.state.confirmation)
        return live
    }

    @Test
    fun `talk while a confirmation waits listens for the answer and a spoken yes gives it`() = runTest {
        val live = asking()
        live.controller.onIntent(TalkIntent.Talk)
        settle()
        assertNull(live.state.notice)
        assertNotNull("the question is still there", live.state.confirmation)
        val mic = live.session.mic!!
        mic.onAudio(AudioEvent.PermissionGranted)
        mic.onAudio(AudioEvent.CaptureStarted)
        assertTrue(live.audio.captureOpen)
        mic.onAudio(AudioEvent.SpeechEnded("Yes, please"))
        settle()
        assertNull(live.state.confirmation)
        assertEquals("wide", live.memory.view().single().value)
        assertFalse(live.audio.captureOpen)
    }

    @Test
    fun `talk that cannot listen says why and keeps the question`() = runTest {
        val live = asking()
        live.session.mic!!.captureAllowed = { false }
        live.controller.onIntent(TalkIntent.Talk)
        settle()
        assertEquals(TalkNotice.CONFIRMATION_PENDING, live.state.notice)
        assertNotNull("the question is still there", live.state.confirmation)
        assertEquals(0, live.audio.permissionRequests)
        live.controller.onIntent(TalkIntent.Answer(live.state.confirmation!!.id, approved = true))
        settle()
        assertEquals("wide", live.memory.view().single().value)
    }

    @Test
    fun `in duplex talk never listens for the answer and a touch gives it`() = runTest {
        val live = asking()
        live.controller.voiceMode(true, true)
        live.controller.onIntent(TalkIntent.Talk)
        settle()
        assertEquals(TalkNotice.CONFIRMATION_PENDING, live.state.notice)
        assertEquals(0, live.audio.permissionRequests)
        assertFalse(live.audio.captureOpen)
        assertTrue(live.memory.view().isEmpty())
        live.controller.onIntent(TalkIntent.Answer(live.state.confirmation!!.id, approved = true))
        settle()
        assertNull(live.state.confirmation)
        assertEquals("wide", live.memory.view().single().value)
    }

    @Test
    fun `the voice mode is live alone unless duplex is asked for and a change drops the old notice`() = runTest {
        val live = Live(this)
        fun mode() = live.state.geminiLive to live.state.duplex
        assertEquals(false to false, mode())
        live.controller.voiceMode(true)
        assertEquals(true to false, mode())
        live.controller.liveNotice(TalkNotice.LIVE_CONNECTION)
        live.controller.voiceMode(true)
        assertEquals("nothing changed", TalkNotice.LIVE_CONNECTION, live.state.notice)
        live.controller.voiceMode(true, true)
        assertEquals(true to true, mode())
        assertNull(live.state.notice)
        live.controller.voiceMode(true)
        assertEquals(true to false, mode())
        live.controller.voiceMode(false, true)
        assertEquals("no duplex without live", false to false, mode())
    }

    @Test
    fun `a typed yes cannot replace a pending action or approve it and a stale answer does nothing`() = runTest {
        val live = asking()
        val id = live.state.confirmation!!.id
        live.controller.onIntent(TalkIntent.Send("yes"))
        live.controller.onIntent(TalkIntent.Answer(id + 1, approved = true))
        settle()
        assertEquals(id, live.state.confirmation?.id)
        assertEquals(1, live.state.entries.size)
        assertTrue(live.memory.view().isEmpty())
        live.controller.onIntent(TalkIntent.Answer(id, approved = false))
        settle()
        assertNull(live.state.notice)
        assertNull(live.state.confirmation)
        assertTrue(live.memory.view().isEmpty())
        assertEquals(0, live.audio.permissionRequests)
    }

    @Test
    fun `closing talk answers a waiting confirmation no at once`() = runTest {
        val live = asking()
        live.controller.onIntent(TalkIntent.Close)
        settle(1)
        assertNull(live.state.confirmation)
        assertEquals(0, live.session.pendingConfirmations)
        assertTrue(live.memory.view().isEmpty())
    }

    @Test
    fun `talk going off screen answers a waiting confirmation no at once and the turn finishes`() = runTest {
        val live = asking()
        live.controller.hidden()
        settle(1)
        assertNull(live.state.confirmation)
        assertEquals(0, live.session.pendingConfirmations)
        assertTrue(live.memory.view().isEmpty())
        assertEquals(
            "the explicit refusal replaces the model’s false success claim",
            "Not confirmed. Nothing was done.",
            (live.state.entries.last() as ConversationEntry.Reply).text
        )
    }
}
