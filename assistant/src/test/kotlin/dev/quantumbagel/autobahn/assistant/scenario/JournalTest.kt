// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.scenario

import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.fake.ScriptedConfirmations
import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.assistant.journal.Entry
import dev.quantumbagel.autobahn.assistant.journal.JournalLines
import dev.quantumbagel.autobahn.assistant.journal.Noted
import dev.quantumbagel.autobahn.assistant.json.AssistantJson
import dev.quantumbagel.autobahn.assistant.json.str
import dev.quantumbagel.autobahn.assistant.port.ConfirmationAnswer
import dev.quantumbagel.autobahn.assistant.provider.ModelProvider
import dev.quantumbagel.autobahn.assistant.provider.ModelRequest
import dev.quantumbagel.autobahn.assistant.provider.ModelSink
import dev.quantumbagel.autobahn.assistant.provider.ModelUsage
import dev.quantumbagel.autobahn.assistant.provider.Move
import dev.quantumbagel.autobahn.assistant.provider.ScriptStep
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import dev.quantumbagel.autobahn.assistant.support.call
import dev.quantumbagel.autobahn.assistant.support.rig
import dev.quantumbagel.autobahn.assistant.support.say
import dev.quantumbagel.autobahn.assistant.support.settle
import dev.quantumbagel.autobahn.assistant.support.step
import dev.quantumbagel.autobahn.assistant.voice.AudioEvent
import dev.quantumbagel.autobahn.core.screen.PaneId
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * What the owner's first test on a tablet left open, from the recording alone: why did it stop, was it a touch, what did the model
 * see, why was the reply empty, what was not set up. The lines also go to `build/reports/journal`, for `tools/assistant_log.py`.
 */
class JournalTest {
    private fun AssistantRig.hears(vararg soFar: String) {
        val mic = session.mic!!
        session.talk()
        mic.onAudio(AudioEvent.PermissionGranted)
        mic.onAudio(AudioEvent.CaptureStarted)
        mic.onAudio(AudioEvent.SpeechStarted)
        soFar.forEach { mic.onAudio(AudioEvent.Hearing(it)) }
        mic.onAudio(AudioEvent.SpeechEnded(soFar.last()))
    }

    private companion object {
        const val STARTED = 1_798_600_000_000
    }

    /** A model that takes its time, on the test's clock. */
    private fun slow(steps: List<ScriptStep>) = object : ModelProvider {
        val script = ScriptedProvider(steps)
        override suspend fun respond(request: ModelRequest, sink: ModelSink) {
            delay(if (request.messages.size % 4 == 0) 2_600 else 1_200)
            sink.usage(ModelUsage(4_000 + request.messages.size * 100L, 40, 3_000))
            script.respond(request, sink)
        }
    }

    private fun act(node: String, action: String = "click", vararg more: Pair<String, Any?>) = step(call("app_action", "op" to "act", "node" to node, "action" to action, *more))
    private fun look(app: String) = step(call("app_action", "op" to "inspect", "app" to app))

    @Test
    fun aRecordingSaysWhyEachTurnWentAsItDid() = runTest {
        val sent = "I opened the chat and pressed Send. Then it showed Delivered. Is there anything else?"
        val r = rig(
            screen = listOf("app:com.example.chatterbox", "app:com.example.podcatch", "app:com.example.shopfast", "app:com.example.tunes"),
            confirmations = ScriptedConfirmations(ConfirmationAnswer.APPROVED, ConfirmationAnswer.APPROVED),
            provider = slow(
                listOf(
                    // It asks before it sends.
                    look("Chatterbox"), act("field_message", "type", "text" to "test"), act("btn_send"), say(sent),
                    // Round in circles, and then nothing more comes.
                    look("Podcatch"), act("tab_queue"), step(call("app_action", "op" to "act", "action" to "back")), act("tab_queue"),
                    step(call("app_action", "op" to "act", "action" to "back")), step(Move.Hang),
                    // Taken over by hand.
                    look("Podcatch"), act("tab_downloads"), say("You took over, so I stopped."),
                    // A page to pay on.
                    look("Shopfast"), act("btn_checkout"), say("That page is for paying, so the rest is yours."),
                    say("I can't search the web, because that isn't set up."),
                    // An app that may be used, but not read.
                    look("Tunes"), say("Tunes shows three controls, and I can't read their names."),
                    say("Passwords are yours to type."),
                ),
            ),
        )
        val lines = JournalLines {
            mapOf(
                "version" to "0.0.0-test", "commit" to "0123456789abcdef", "android" to "16", "device" to "Example Tablet", "display" to "your phone",
                "settings" to mapOf(
                    "service" to "ai.example.test", "model" to "model-x", "web_search" to "off", "places_search" to "off", "assisted_control" to true, "media_access" to true,
                    "apps" to mapOf("com.example.podcatch" to listOf("control", "share_screen"), "com.example.tunes" to listOf("control")),
                ),
                "access" to mapOf("microphone" to "ready", "texting" to "ask", "apps" to "switch"),
            )
        }
        // It may use Tunes, and the person turned off that it reads its screen, some conversations ago.
        r.grant("com.example.tunes", Grant.CONTROL, Grant.SHARE_SCREEN)
        r.permissions.revoke("com.example.tunes", Grant.SHARE_SCREEN)
        r.session.end()
        val written = ArrayList<String>()
        r.metrics.journal.to { e ->
            val entry = Entry(e.what, STARTED + e.upMs, e.upMs, e.conversation.replaceBefore("-", "scenario"), e.turn, e.request, e.call, e.fields)
            if (written.isEmpty()) written += lines.first(entry)
            written += lines.line(entry)
        }
        for (app in listOf("chatterbox", "podcatch", "shopfast")) r.grant("com.example.$app", Grant.CONTROL, Grant.SHARE_SCREEN)
        r.session.localFirst = true

        r.hears("send test", "send test in Chatterbox")
        settle(8_000)
        r.session.mic!!.onAudio(AudioEvent.Heard(sent.indexOf(" Then")))
        r.hears("play", "play episode twelve in Podcatch")
        settle(14_000)
        r.session.stop()
        settle(100)
        // A finger while the app is still answering.
        r.control.onSettle = {
            r.metrics.journal.note(Noted.TOUCH) { mapOf("by" to "accessibility", "signal" to "clicked", "package" to it.packageName, "counts" to true, "since_own_ms" to 4_200) }
            r.session.manualTakeover(PaneId("p2"))
        }
        r.hears("clear the downloads in Podcatch")
        settle(8_000)
        r.control.onSettle = {}
        r.hears("check out in Shopfast")
        settle(8_000)
        r.web.available = false
        r.hears("what was the score of the Gulls game")
        settle(4_000)
        r.hears("what is on the screen of Tunes")
        settle(8_000)
        r.hears("put PodCatch away")
        settle(1_000)
        r.hears("my password for Tunes is swordfish")
        settle(4_000)
        // The script is over, so the model fails.
        r.hears("and now")
        settle(4_000)
        r.session.end()

        File("build/reports/journal").apply { mkdirs() }.resolve("scenario.jsonl").writeText(written.joinToString("\n", postfix = "\n"))
        val all = written.map { AssistantJson.parseToJsonElement(it) as JsonObject }
        fun of(what: Noted, turn: Int? = null) = all.filter { it.str("what") == what.name.lowercase() && (turn == null || it.str("turn") == "$turn") }

        // It asked before sending, said what, and got its answer. The screen before and after is there.
        val order = all.filter { it.str("turn") == "1" || it.str("what") == "screen" }.map { it.str("what") }
        assertTrue("$order", order.indexOf("asks") in 0 until order.indexOf("answered"))
        assertTrue(of(Noted.ASKS, 1).single().str("question")!!, "test" in of(Noted.ASKS, 1).single().str("question")!!)
        assertEquals("approved screen", of(Noted.ANSWERED, 1).single().let { "${it.str("end")} ${it.str("how")}" })
        val screens = of(Noted.SCREEN).map { it.toString() }
        assertTrue("Send" in screens[1] && "Delivered" in screens[2])
        // The person cut the answer short in its second sentence.
        assertEquals("stopped 35", of(Noted.CUT).first { it.str("how") == "reply" }.let { "${it.str("why")} ${it.str("heard")}" })

        // Empty, because they stopped it while the model was asked. The same two screens in turn say that it went in circles.
        val circles = of(Noted.TURN, 2).single()
        assertEquals(listOf(TurnStatus.STOPPED.name.lowercase(), "stop", ""), listOf("status", "cause", "reply").map(circles::str))
        assertEquals("cancelled", of(Noted.ANSWER, 2).last().str("status"))
        val looks = of(Noted.SCREEN).filter { it.toString().contains("podcatch") }.take(5).map { (it["screen"] as JsonObject).str("look") }
        assertEquals("$looks", 2, looks.toSet().size)

        // Which touch, and that the run ended for it.
        assertEquals("clicked", of(Noted.TOUCH).single().str("signal"))
        assertEquals("manual_takeover", of(Noted.RUN_ENDED)[2].str("why"))
        // Nothing of the page to pay on, but that there was one.
        assertFalse(written.any { "Card number" in it })
        assertTrue(screens.any { "not_kept" in it && "payment" in it })
        // What isn't set up is in what the model was told.
        assertTrue(of(Noted.REQUEST, 5).single().toString(), "Off now" in of(Noted.REQUEST, 5).single().toString())
        assertEquals("conversation's end", 1, of(Noted.FORGOTTEN).size)
        // It asked to read that screen, wasn't allowed to, and the model got no names of what is there. The recording has them.
        assertEquals("allow_app declined", "${of(Noted.ASKS, 6).single().str("kind")} ${of(Noted.ANSWERED, 6).single().str("end")}")
        assertTrue("\"screen_shared\":false" in of(Noted.RESULT, 6).single().toString() && "Library" in screens.last())
        assertFalse("Library" in of(Noted.REQUEST, 6).last().toString())
        assertFalse(written.any { "swordfish" in it })
        // The phone did it by itself, and the windows show it.
        assertEquals("phone", of(Noted.TAKEN, 7).single().str("by"))
        assertTrue(of(Noted.REQUEST, 7).isEmpty() && of(Noted.DESK, 7).single().let { it["before"] != it["after"] })
        // The words are gone, what happened is not.
        assertEquals("1", of(Noted.TURN, 8).single().str("requests"))
        assertEquals("script_exhausted", of(Noted.ANSWER, 9).single().str("failure"))
        // The instructions and declarations stand there once, not with every request.
        assertTrue(of(Noted.REQUEST).drop(1).sumOf { it.toString().length } < of(Noted.REQUEST).first().toString().length * 4)
    }
}
