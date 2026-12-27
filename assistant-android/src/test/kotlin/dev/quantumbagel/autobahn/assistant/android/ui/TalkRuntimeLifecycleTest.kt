// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ui

import dev.quantumbagel.autobahn.assistant.android.AssistantDeps
import dev.quantumbagel.autobahn.assistant.android.AssistantRuntime
import dev.quantumbagel.autobahn.assistant.android.AssistantRuntimeTest
import dev.quantumbagel.autobahn.assistant.android.TEST_KEY
import dev.quantumbagel.autobahn.assistant.android.audio.FakeFocus
import dev.quantumbagel.autobahn.assistant.android.audio.FakePermission
import dev.quantumbagel.autobahn.assistant.android.audio.FakeSpeechInput
import dev.quantumbagel.autobahn.assistant.android.audio.FakeSpeechOutput
import dev.quantumbagel.autobahn.assistant.android.audio.PhoneAudioPort
import dev.quantumbagel.autobahn.assistant.android.settings.AssistantSettingsStore
import dev.quantumbagel.autobahn.assistant.android.settings.CredentialField
import dev.quantumbagel.autobahn.assistant.android.settings.EndpointField
import dev.quantumbagel.autobahn.assistant.android.settings.InMemoryKeyValueStore
import dev.quantumbagel.autobahn.assistant.android.settings.SettingsIntent
import dev.quantumbagel.autobahn.assistant.android.settle
import dev.quantumbagel.autobahn.assistant.bridge.VehicleBridge
import dev.quantumbagel.autobahn.assistant.fake.FakeRailNavigator
import dev.quantumbagel.autobahn.assistant.fake.Screens
import dev.quantumbagel.autobahn.assistant.voice.MicState
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpResponse
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.edit.ScreenEditor
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.store.InMemoryScreenStore
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalStore
import dev.quantumbagel.autobahn.vehicle.time.VehicleClock
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Talk controller's lifecycle on a live runtime with the real phone port over fakes of the platform. */
class TalkRuntimeLifecycleTest {
    private class Live(
        val runtime: AssistantRuntime,
        val platform: AssistantRuntimeTest.CountingPlatform,
        val input: FakeSpeechInput
    )

    private fun TestScope.ready(captureAllowed: () -> Boolean = { true }): Live {
        val kv = InMemoryKeyValueStore()
        AssistantSettingsStore(kv).update { it.copy(enabled = true) }
        val input = FakeSpeechInput()
        val platform = AssistantRuntimeTest.CountingPlatform(backgroundScope, kv) { poster ->
            PhoneAudioPort(input, FakeSpeechOutput(), FakeFocus(), FakePermission(), poster)
        }
        val runtime = build(platform, captureAllowed)
        runtime.onSettingsIntent(
            SettingsIntent.SetEndpoint(
                EndpointField.PROVIDER,
                "https://llm.example.test/v1/chat/completions"
            )
        )
        runtime.onSettingsIntent(SettingsIntent.SetModel("model-x"))
        runtime.onSettingsIntent(SettingsIntent.SetCredential(CredentialField.PROVIDER_KEY, TEST_KEY))
        settle()
        assertEquals(TalkAvailability.READY, runtime.talk.value.availability)
        return Live(runtime, platform, input)
    }

    private fun TestScope.build(
        platform: AssistantRuntimeTest.CountingPlatform,
        captureAllowed: () -> Boolean = { true },
    ): AssistantRuntime {
        val clock = Clock { testScheduler.currentTime }
        val vclock = VehicleClock { testScheduler.currentTime }
        val monitor = DrivingMonitor(SignalStore(SignalRegistry.standard(), vclock), vclock)
        val tiles = TileRegistry.builtIn()
        val editor = ScreenEditor(
            InMemoryScreenStore(Screens.row(listOf("tile:clock", "tile:media")), clock), tiles, clock,
            { DisplayProfiles.WIDE_CAR }, VehicleBridge.parkGate { monitor },
        )
        return AssistantRuntime(
            platform, backgroundScope,
            AssistantDeps(
                editor = { editor }, tiles = tiles, profile = { DisplayProfiles.WIDE_CAR }, monitor = monitor,
                rail = FakeRailNavigator(), captureAllowed = captureAllowed, clock = clock,
            ),
        )
    }

    private fun TestScope.listening(l: Live) {
        l.runtime.onTalkIntent(TalkIntent.Talk)
        settle()
        l.input.ready()
        settle()
        assertEquals(MicState.LISTENING, l.runtime.talk.value.mic)
    }

    @Test
    fun `removing the provider while listening closes the microphone, which the surface would no longer show`() =
        runTest {
            val l = ready()
            listening(l)
            l.runtime.onSettingsIntent(SettingsIntent.RemoveCredential(CredentialField.PROVIDER_KEY))
            settle()
            assertEquals(TalkAvailability.NEEDS_PROVIDER, l.runtime.talk.value.availability)
            assertTrue("capture is still open while the surface hides the indicator", l.runtime.audioClosed)
            assertFalse(l.input.open)
            assertEquals(MicState.OFF, l.runtime.talk.value.mic)
        }

    @Test
    fun `close is stop - capture released, the conversation kept`() = runTest {
        val l = ready()
        l.runtime.onTalkIntent(TalkIntent.Send("put the clock left"))
        settle()
        listening(l)
        l.runtime.onTalkIntent(TalkIntent.Close)
        settle()
        assertTrue(l.runtime.audioClosed)
        assertFalse(l.input.open)
        assertEquals(MicState.OFF, l.runtime.talk.value.mic)
        assertFalse(l.runtime.talk.value.busy)
        assertTrue("the conversation stays", l.runtime.talk.value.entries.isNotEmpty())
    }

    @Test
    fun `going off screen releases capture and a new talk is refused until capture is allowed again`() = runTest {
        var allowed = true
        val l = ready(captureAllowed = { allowed })
        listening(l)
        allowed = false
        l.runtime.onTalkHidden()
        settle()
        assertTrue(l.runtime.audioClosed)
        assertEquals(MicState.OFF, l.runtime.talk.value.mic)
        l.runtime.onTalkIntent(TalkIntent.Talk)
        settle()
        assertEquals("refused while off screen", 1, l.input.starts)
        allowed = true
        listening(l)
        assertEquals(2, l.input.starts)
    }

    @Test
    fun `closing talk while the assistant is off leaves no notice behind`() = runTest {
        val platform = AssistantRuntimeTest.CountingPlatform(backgroundScope)
        val runtime = build(platform)
        runtime.onTalkIntent(TalkIntent.Talk)
        settle()
        assertEquals(TalkNotice.ASSISTANT_OFF, runtime.talk.value.notice)
        runtime.onTalkIntent(TalkIntent.Close)
        settle()
        assertEquals(null, runtime.talk.value.notice)
        assertTrue("created: ${platform.created}", platform.created.isEmpty())
    }

    @Test
    fun `a typed message sent just before Stop or End never reaches the provider`() = runTest {
        for (release in listOf(TalkIntent.Stop, TalkIntent.End)) {
            val l = ready()
            l.runtime.onTalkIntent(TalkIntent.Send("put the clock left"))
            l.runtime.onTalkIntent(release)
            settle()
            assertTrue("$release: request sent after it", l.platform.http.requests.isEmpty())
            assertFalse("$release: busy", l.runtime.talk.value.busy)
        }
    }

    @Test
    fun `typed replacement releases listening and late speech cannot start a second turn`() = runTest {
        val l = ready()
        listening(l)
        l.runtime.onTalkIntent(TalkIntent.Send("typed replacement"))
        settle()
        assertTrue(l.runtime.audioClosed)
        assertFalse(l.input.open)
        l.input.result("late")
        settle()
        assertEquals(1, l.platform.http.requests.size)
        assertEquals(1, l.input.starts)
    }

    @Test
    fun `silencing a spoken reply keeps the recording, Stop discards it`() = runTest {
        val l = ready()
        listening(l)
        l.input.result("Start recording workflow Workbench")
        settle()
        assertEquals(0, l.runtime.talk.value.recordedSteps)
        assertEquals(TalkButton.STOP_SPEAKING, talkButton(l.runtime.talk.value))
        l.runtime.onTalkIntent(talkButton(l.runtime.talk.value).intent())
        settle()
        assertEquals(MicState.OFF, l.runtime.talk.value.mic)
        assertEquals("only the voice stopped", 0, l.runtime.talk.value.recordedSteps)
        assertTrue(l.runtime.audioClosed)
        assertEquals("nothing is listened for", 1, l.input.starts)
        l.runtime.onTalkIntent(TalkIntent.Stop)
        settle()
        assertEquals(null, l.runtime.talk.value.recordedSteps)
    }

    @Test
    fun `silence is said and gone with the next Talk, a press that ends listening is not silence`() = runTest {
        val l = ready()
        listening(l)
        l.input.open = false
        l.input.listener!!.onNoSpeech()
        settle()
        assertEquals(MicState.OFF, l.runtime.talk.value.mic)
        assertEquals(TalkNotice.LIVE_NO_SPEECH, l.runtime.talk.value.notice)
        listening(l)
        assertEquals(null, l.runtime.talk.value.notice)
        l.runtime.onTalkIntent(TalkIntent.Talk)
        settle()
        assertEquals(MicState.OFF, l.runtime.talk.value.mic)
        assertEquals(null, l.runtime.talk.value.notice)
        listening(l)
        l.runtime.onTalkHidden()
        settle()
        assertEquals(null, l.runtime.talk.value.notice)
    }

    @Test
    fun `interrupt is an explicit Talk while speaking, Stop never reopens capture`() = runTest {
        val l = ready()
        l.runtime.onSettingsIntent(SettingsIntent.SetStreaming(false))
        l.platform.http.respond = {
            HttpResponse(200, """{"choices":[{"finish_reason":"stop","message":{"role":"assistant","content":"Hello."}}]}""")
        }
        listening(l)
        l.input.result("hi")
        settle()
        assertTrue(canInterruptReply(l.runtime.talk.value))
        assertEquals(TalkButton.STOP_SPEAKING, talkButton(l.runtime.talk.value))
        assertEquals(1, l.input.starts)
        l.runtime.onTalkIntent(TalkIntent.Talk)
        settle()
        assertEquals(2, l.input.starts)
        assertFalse(canInterruptReply(l.runtime.talk.value))
        l.runtime.onTalkIntent(TalkIntent.Stop)
        settle()
        assertTrue(l.runtime.audioClosed)
        assertEquals(2, l.input.starts)
    }
}
