// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.unit

import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.assistant.memory.JsonFilePreferenceStore
import dev.quantumbagel.autobahn.assistant.metrics.Buckets
import dev.quantumbagel.autobahn.assistant.metrics.CancelCause
import dev.quantumbagel.autobahn.assistant.metrics.Counter
import dev.quantumbagel.autobahn.assistant.metrics.Histogram
import dev.quantumbagel.autobahn.assistant.port.ConfirmationAnswer
import dev.quantumbagel.autobahn.assistant.fake.ScriptedConfirmations
import dev.quantumbagel.autobahn.assistant.provider.Move
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.support.call
import dev.quantumbagel.autobahn.assistant.support.rig
import dev.quantumbagel.autobahn.assistant.support.say
import dev.quantumbagel.autobahn.assistant.support.settle
import dev.quantumbagel.autobahn.assistant.support.step
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.voice.AudioEvent
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MetricsAndMemoryTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun metricsCarryNoTextOnlyEnumNamesAndNumbers() = runTest {
        val provider = ScriptedProvider(
            listOf(
                step(call("media_search", "app" to "Tunes", "query" to "Twenty One Pilots")), say("Found them."),
                step(
                    call(
                        "places_search",
                        "query" to "botanical garden",
                        "near" to "Columbus",
                        "open_on" to "saturday"
                    )
                ),
                say("Riverbend Botanical Garden and Orchid Terrace Gardens are open."),
                step(call("navigate", "destination" to "first")), say("Not navigating."),
                step(Move.Hang),
            ),
        )
        val r = rig(provider = provider, confirmations = ScriptedConfirmations(ConfirmationAnswer.DECLINED))
        r.park()
        r.grant("com.example.tunes", Grant.CONTROL)
        r.session.submit(UserInput.Typed("search Tunes for Twenty One Pilots"))
        r.session.talk()
        r.session.mic!!.onAudio(AudioEvent.PermissionGranted)
        r.session.mic!!.onAudio(AudioEvent.CaptureStarted)
        r.session.mic!!.onAudio(AudioEvent.SpeechEnded("gardens in Columbus open Saturday"))
        settle()
        r.session.submit(UserInput.Typed("what about the first garden?"))
        val hung = async { r.session.submit(UserInput.Typed("hello?")) }
        runCurrent()
        r.session.stop()
        hung.await()

        val snapshot = r.metrics.snapshot()
        assertTrue(snapshot.histograms.getValue(Histogram.TALK_TO_MIC_MS).count == 1L)
        assertTrue(snapshot.histograms.getValue(Histogram.SPEECH_END_TO_FIRST_REPLY_MS).count == 1L)
        assertEquals(2L, snapshot.histograms.getValue(Histogram.SEARCH_LATENCY_MS).count)
        assertTrue(snapshot.histograms.getValue(Histogram.SEARCH_LATENCY_MS).minMs > 0)
        assertEquals(1L, snapshot.confirmationsByKind[ConsequenceKind.START_NAVIGATION])
        assertEquals(1L, snapshot.counter(Counter.CONFIRMATIONS_DECLINED))
        assertEquals(1L, snapshot.cancelled(CancelCause.STOP))

        val allowed =
            (Counter.entries + CancelCause.entries + Histogram.entries + ConsequenceKind.entries).map { it.name }
                .toSet() +
                    setOf(
                        "counters",
                        "cancellations",
                        "confirmations_by_kind",
                        "histograms",
                        "count",
                        "sum_ms",
                        "min_ms",
                        "max_ms",
                        "buckets",
                        "bucket_upper_bounds_ms"
                    )

        fun walk(e: JsonElement) {
            when (e) {
                is JsonObject -> e.forEach { (k, v) ->
                    assertTrue("unexpected key $k", k in allowed)
                    walk(v)
                }

                is JsonArray -> e.forEach(::walk)
                is JsonPrimitive -> assertFalse("a string value leaked into metrics: $e", e.isString)
            }
        }

        val exported = snapshot.toJson()
        walk(exported)
        val text = exported.toString()
        for (secret in listOf("Columbus", "Riverbend", "Twenty", "garden", "hello")) assertFalse(text.contains(secret))
        assertEquals(Buckets.UPPER_BOUNDS_MS.size, (exported["bucket_upper_bounds_ms"] as JsonArray).size)
    }

    @Test
    fun preferencesAreKeptOnlyByConfirmedChoiceSurviveEndAndAFileReopenAndCanBeForgotten() = runTest {
        val file = folder.root.toPath().resolve("prefs/preferences.json")
        val remember =
            step(call("remember_preference", "key" to "weekend screen", "value" to "Weekend layout on Saturdays"))
        val provider = ScriptedProvider(
            listOf(
                remember,
                say("No."),
                remember,
                say("Kept."),
                step(call("forget_preference", "key" to "weekend_screen")),
            )
        )
        val r = rig(
            provider = provider,
            confirmations = ScriptedConfirmations(ConfirmationAnswer.DECLINED, ConfirmationAnswer.APPROVED),
            preferences = JsonFilePreferenceStore(file)
        )

        r.session.submit(UserInput.Typed("remember I like the weekend screen on Saturdays"))
        assertTrue("declined: nothing kept", r.memory.view().isEmpty())
        r.session.submit(UserInput.Typed("yes, remember it"))
        assertEquals(listOf("weekend_screen"), r.memory.view().map { it.key })
        assertTrue(r.confirmations.asked.last().whatWillHappen.contains("Weekend layout on Saturdays"))

        r.session.end()
        assertEquals("End does not touch long-term memory", 1, r.memory.view().size)
        assertEquals(1, JsonFilePreferenceStore(file).load().size)
        assertTrue(r.memory.edit("weekend_screen", "Weekend on Sundays"))
        assertEquals("Weekend on Sundays", JsonFilePreferenceStore(file).load().single().value)

        // Kept preferences reach the provider as data in the context message.
        r.session.submit(UserInput.Typed("forget that"))
        val requests = (r.provider as ScriptedProvider).requests
        assertTrue(r.session.messages.isEmpty())
        val sent = requests.last().context
        assertTrue(sent["preferences"].toString().contains("Weekend on Sundays"))
        assertTrue(r.memory.view().isEmpty())
        assertTrue(JsonFilePreferenceStore(file).load().isEmpty())
    }
}
