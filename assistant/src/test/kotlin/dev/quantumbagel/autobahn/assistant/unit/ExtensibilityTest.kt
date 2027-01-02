// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.unit

import dev.quantumbagel.autobahn.assistant.examples.SendNoteTool
import dev.quantumbagel.autobahn.assistant.examples.TimerTool
import dev.quantumbagel.autobahn.assistant.examples.TripCostTool
import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.fake.ScriptedConfirmations
import dev.quantumbagel.autobahn.assistant.port.ConfirmationAnswer
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.session.PlainResults
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.support.call
import dev.quantumbagel.autobahn.assistant.support.exec
import dev.quantumbagel.autobahn.assistant.support.rig
import dev.quantumbagel.autobahn.assistant.support.say
import dev.quantumbagel.autobahn.assistant.support.settle
import dev.quantumbagel.autobahn.assistant.support.step
import dev.quantumbagel.autobahn.assistant.tool.Availability
import dev.quantumbagel.autobahn.assistant.tool.Card
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tool.ToolGroup
import dev.quantumbagel.autobahn.assistant.tool.ToolRegistry
import dev.quantumbagel.autobahn.assistant.tool.WhatToSay
import dev.quantumbagel.autobahn.assistant.voice.AudioEvent
import dev.quantumbagel.autobahn.vehicle.policy.inMemoryGearDelivery
import dev.quantumbagel.autobahn.vehicle.signals.SignalDescriptor
import dev.quantumbagel.autobahn.vehicle.signals.SignalId
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalUnit
import dev.quantumbagel.autobahn.vehicle.signals.SignalValue
import dev.quantumbagel.autobahn.vehicle.signals.Signals
import dev.quantumbagel.autobahn.vehicle.signals.ValueKind
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A brand-new tool is a class and its registration, and a car reading a descriptor: nothing in the session or the prompt builder is edited. */
class ExtensibilityTest {
    @Test
    fun aNewToolReachesTheDeclarationsAndAConversation() = runTest {
        val provider = ScriptedProvider(
            listOf(
                step(call("trip_cost", "price_per_litre" to 1.8, "litres_per_100km" to 6.0)),
                say("About that much.")
            )
        )
        lateinit var r: dev.quantumbagel.autobahn.assistant.fake.AssistantRig
        r = rig(provider = provider, extraTools = listOf(TripCostTool { r.monitor }))
        r.park()
        r.reading(Signals.TRIP_DISTANCE, SignalValue.Numeric(150.0, SignalUnit.KM))
        val said = WhatToSay.byTopic(r.registry.all).last()
        assertEquals("a topic of its own on \"What can I say?\"", "Trip costs" to "What did this trip cost?", said.topic.title to said.sayings.single().words)

        val out = r.session.submit(UserInput.Typed("what has this trip cost in fuel so far?"))

        assertEquals(TurnStatus.COMPLETED, out.status)
        // Its own group, one line in the class, and "cost" is a word of it.
        val request = provider.requests.first()
        val declaration = request.tools.single { it.name == "trip_cost" }
        assertTrue(declaration.description.startsWith("Estimate the fuel cost"))
        assertEquals(
            setOf("distance_km", "price_per_litre", "litres_per_100km"),
            (declaration.parameters["properties"] as JsonObject).keys
        )
        val result = out.exec("trip_cost").result
        assertEquals(ResultStatus.OK, result.status)
        assertEquals(JsonPrimitive(true), result.facts["distance_from_trip"])
        assertEquals("told without its details, it still says what it was", listOf("Done: trip cost."), PlainResults.of(out.executions))
    }

    @Test
    fun aNewCarReadingIsADescriptorAndTheAssistantReadsItOrSaysThatItIsUnknown() = runTest {
        val oil = SignalDescriptor(SignalId("oil_temp"), "Oil temperature", ValueKind.NUMBER, SignalUnit.CELSIUS, freshnessMs = 60_000)
        val ask = listOf(step(call("vehicle_reading", "signal" to "oil_temp")), say("There you are."))
        val r = rig(provider = ScriptedProvider(ask + ask), signals = SignalRegistry.standard().with(oil))
        r.park()
        suspend fun read() = r.session.submit(UserInput.Typed("how hot is the oil?")).exec("vehicle_reading").result.items.single().fields

        assertEquals(JsonPrimitive("missing"), read()["unknown_reason"])
        r.reading(oil.id, SignalValue.Numeric(92.0, SignalUnit.CELSIUS))
        val now = read()
        assertEquals(listOf("Oil temperature", "92.0", "°C"), listOf("label", "value", "unit").map { (now[it] as JsonPrimitive).content })
    }

    /** Presses Talk and says [words]: a request, or the answer to the question that waits. */
    private fun TestScope.hear(r: AssistantRig, words: String) {
        r.session.mic!!.onAudio(AudioEvent.PlaybackFinished)
        r.session.talk()
        for (e in listOf(AudioEvent.PermissionGranted, AudioEvent.CaptureStarted, AudioEvent.SpeechEnded(words))) r.session.mic!!.onAudio(e)
        settle(100)
    }

    @Test
    fun aMessageGoesOutExactlyAsThePersonLastSawItHoweverTheyChangedIt() = runTest {
        val notes = SendNoteTool()
        val confirmations = ScriptedConfirmations().apply { hold = true }
        val send = step(call("send_note", "to" to "Sam", "text" to "I'm ten minutes late"))
        val declines = listOf("no", "don't send it", "No, send it", "Wait, send it")
        val r = rig(
            provider = ScriptedProvider(List(2 + declines.size) { listOf(send, say("All right.")) }.flatten()), confirmations = confirmations,
            extraTools = listOf(notes),
        )
        fun shown() = confirmations.asked.last().draft!!.words.value.text

        hear(r, "tell Sam I'm late")
        assertEquals("Send to Sam: I'm ten minutes late. Yes, no or change?", r.audio.spoken.last())
        hear(r, "what's the weather")
        assertEquals("not an answer", "Please say yes, no or what to change.", r.audio.spoken.last())
        hear(r, "no, change ten to fifteen")
        assertEquals("Send to Sam: I'm fifteen minutes late. Yes, no or change?", r.audio.spoken.last())
        hear(r, "add see you soon")
        assertEquals("I'm fifteen minutes late. See you soon", shown())
        hear(r, "change it")
        assertEquals("What should it say?", r.audio.spoken.last())
        hear(r, "change twenty to thirty")
        assertEquals("nothing to change there, and no message either", "I'm fifteen minutes late. See you soon", shown())
        for (replacement in listOf("Send it", "No, send it", "Wait, send it")) {
            hear(r, replacement)
            assertTrue("dictating a replacement never sends the old draft", notes.sent.isEmpty())
            assertEquals(replacement, shown())
            hear(r, "change it")
        }
        hear(r, "no worries, take your time")
        assertEquals("a new text may begin with a no", "No worries, take your time", shown())
        assertEquals("nothing is sent before a yes", emptyList<Any>(), notes.sent)
        hear(r, "yes, send it")
        val result = r.session.lastOutcome!!.exec("send_note")
        assertEquals(listOf("Sam" to "No worries, take your time"), notes.sent)
        assertEquals("the model reads what was sent", JsonPrimitive("No worries, take your time"), result.result.facts["text"])

        // Typed over on the screen, and the answer brings the words that stood there.
        val typed = async { r.session.submit(UserInput.Typed("tell Sam I'm late")) }
        settle(100)
        confirmations.asked.last().draft!!.typed("On my w")
        confirmations.release(ConfirmationAnswer.APPROVED.copy(text = "On my way"))
        typed.await()
        assertEquals("Sam" to "On my way", notes.sent.last())

        for (no in declines) {
            hear(r, "tell Sam I'm late")
            hear(r, no)
            assertEquals(ResultStatus.DECLINED, r.session.lastOutcome!!.exec("send_note").result.status)
        }
        assertEquals(2, notes.sent.size)
    }

    @Test
    fun aButtonOnACardRunsItsToolWithoutTheModelWhichReadsOfItLater() = runTest {
        val provider = ScriptedProvider(listOf(step(call("example_timer", "minutes" to 10)), say("Ten minutes."), say("You stopped it.")))
        val r = rig(provider = provider, extraTools = listOf(TimerTool()))
        val card = r.session.submit(UserInput.Typed("timer for ten minutes")).exec("example_timer").result.shown!!
        assertEquals("10 minutes", (card.shape as Card.Facts).large.single().value)
        assertFalse("cards are for the person", "10 minutes" in provider.requests.last().toString())

        val asked = provider.requests.size
        val stopped = r.session.submit(UserInput.Pressed(card.action!!))
        assertEquals("Timer stopped.", stopped.reply)
        assertEquals("takes the old card's place", card.about, stopped.exec("example_timer").result.shown!!.about)
        assertEquals(asked, provider.requests.size)
        r.session.submit(UserInput.Typed("is it still running?"))
        assertTrue("Handled on the phone" in provider.requests.last().messages.toString())
    }

    @Test
    fun aNewToolThatIsOffIsNotDeclaredAndTheModelIsToldWhy() = runTest {
        val provider = ScriptedProvider(listOf(say("Prices are off."), say("Hello.")))
        var why: String? = "No price service is set up. One can be added in Settings, Prices."
        val tool = object : Tool by TripCostTool({ error("not run") }) {
            override val group = ToolGroup.CORE
            override fun availability() = why?.let(Availability::Unavailable) ?: Availability.Available
        }
        val r = rig(provider = provider, extraTools = listOf(tool))
        r.session.submit(UserInput.Typed("what has this trip cost?"))
        why = null
        r.session.submit(UserInput.Typed("and now?"))
        val (off, on) = provider.requests
        assertTrue(off.tools.none { it.name == "trip_cost" })
        assertTrue(off.system, off.system.endsWith("\n- trip cost: No price service is set up. One can be added in Settings, Prices."))
        assertTrue(on.tools.any { it.name == "trip_cost" })
        assertFalse(on.system, "price service" in on.system)
    }

    @Test(expected = IllegalArgumentException::class)
    fun twoToolsCannotShareAName() {
        val monitor = rigMonitor()
        ToolRegistry.EMPTY.with(TripCostTool { monitor }).with(TripCostTool { monitor })
    }

    private fun rigMonitor(): dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor {
        val clock = dev.quantumbagel.autobahn.vehicle.time.ManualClock(0)
        val store = dev.quantumbagel.autobahn.vehicle.signals.SignalStore(
            dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry.standard(),
            clock
        )
        return dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor(store, clock, gearDelivery = inMemoryGearDelivery())
    }
}
