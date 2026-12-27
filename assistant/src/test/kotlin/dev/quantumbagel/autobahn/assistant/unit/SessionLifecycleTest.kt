// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.unit

import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.assistant.provider.ReplySettings
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.provider.Verbosity
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.support.call
import dev.quantumbagel.autobahn.assistant.support.rig
import dev.quantumbagel.autobahn.assistant.support.say
import dev.quantumbagel.autobahn.assistant.support.settle
import dev.quantumbagel.autobahn.assistant.support.step
import dev.quantumbagel.autobahn.assistant.provider.ModelMessage
import dev.quantumbagel.autobahn.assistant.voice.AudioEvent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionLifecycleTest {
    @Test
    fun speechAndTypedTurnsShareOneConversationAndSettingsReachPromptAndVoice() = runTest {
        val provider = ScriptedProvider(listOf(say("Hello."), say("Short answer.")))
        val r = rig(provider = provider)
        r.session.settings = ReplySettings(voice = "calm", verbosity = Verbosity.BRIEF)

        r.session.talk()
        r.session.mic!!.onAudio(AudioEvent.PermissionGranted)
        r.session.mic!!.onAudio(AudioEvent.CaptureStarted)
        r.session.mic!!.onAudio(AudioEvent.SpeechEnded("hi there"))
        settle()
        r.session.submit(UserInput.Typed("and in one sentence?"))

        val second = provider.requests.last()
        assertEquals(
            listOf("hi there", "and in one sentence?"),
            second.messages.filterIsInstance<ModelMessage.User>().map { it.text })
        assertTrue(second.system.contains("one short sentence"))
        assertEquals(listOf<String?>("calm"), r.audio.voices)
        assertEquals("only the speech turn is spoken", listOf("Hello."), r.audio.spoken)
    }

    @Test
    fun stopAndDisconnectEndAnAppRunEvenBetweenTurns() = runTest {
        val inspect = step(call("app_action", "op" to "inspect", "app" to "Tunes"))
        val act = step(call("app_action", "op" to "act", "node" to "tab_library", "action" to "click"))
        val provider = ScriptedProvider(
            listOf(
                inspect,
                say("Ready."),
                act,
                say("Stopped."),
                inspect,
                say("Ready."),
                act,
                say("Disconnected.")
            )
        )
        val r = rig(screen = listOf("app:com.example.tunes", "tile:clock"), provider = provider)
        r.park()
        r.grant("com.example.tunes", Grant.CONTROL)

        r.session.submit(UserInput.Typed("look at tunes"))
        r.session.stop()
        val afterStop = r.session.submit(UserInput.Typed("open the library"))
        assertEquals(JsonPrimitive("stopped"), afterStop.executions.single().result.facts["ended"])

        r.session.submit(UserInput.Typed("look at tunes again"))
        r.session.onDisconnect()
        r.session.onReconnect()
        r.park()
        val afterDisconnect = r.session.submit(UserInput.Typed("open the library"))
        assertEquals(JsonPrimitive("disconnected"), afterDisconnect.executions.single().result.facts["ended"])
        assertTrue(r.control.acts.isEmpty())
    }
}
