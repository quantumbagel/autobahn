// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.scenario

import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.metrics.Counter
import dev.quantumbagel.autobahn.assistant.provider.FailureKind
import dev.quantumbagel.autobahn.assistant.provider.ModelEvent
import dev.quantumbagel.autobahn.assistant.provider.ModelMessage
import dev.quantumbagel.autobahn.assistant.provider.ModelProvider
import dev.quantumbagel.autobahn.assistant.provider.ModelRequest
import dev.quantumbagel.autobahn.assistant.provider.ModelSink
import dev.quantumbagel.autobahn.assistant.provider.ScriptStep
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.support.call
import dev.quantumbagel.autobahn.assistant.support.rig
import dev.quantumbagel.autobahn.assistant.support.say
import dev.quantumbagel.autobahn.assistant.support.settle
import dev.quantumbagel.autobahn.assistant.support.step
import dev.quantumbagel.autobahn.assistant.voice.AudioEvent
import dev.quantumbagel.autobahn.assistant.voice.SameWords
import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.edit.EditRequest
import dev.quantumbagel.autobahn.core.edit.EditSource
import dev.quantumbagel.autobahn.core.screen.ThemeMode
import dev.quantumbagel.autobahn.core.screen.ThemeRef
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The first request of a spoken turn, sent while the recognizer isn't sure yet. Times are what the owner's tablet took, on the test's clock. */
class EarlyRequestTest {
    /** Answers [takes] ms after it was asked, by script. */
    private class Slow(private val takes: Long, steps: List<ScriptStep>) : ModelProvider {
        val script = ScriptedProvider(steps)
        val askedAt = ArrayList<Long>()
        var refuses = false
        lateinit var now: () -> Long
        override suspend fun respond(request: ModelRequest, sink: ModelSink) {
            askedAt += now()
            if (refuses) return sink.emit(ModelEvent.Failure(FailureKind.RATE_LIMITED, "HTTP 429", 429))
            delay(takes)
            script.respond(request, sink)
        }

        /** What the person had said last, in each request. */
        val asked get() = script.requests.map { (it.messages.last { m -> m is ModelMessage.User } as ModelMessage.User).text }
    }

    private fun TestScope.talk(vararg steps: ScriptStep, takes: Long = 1_500): Pair<AssistantRig, Slow> {
        val provider = Slow(takes, steps.toList())
        return rig(provider = provider).also {
            provider.now = it.now
            it.session.localFirst = true
            it.session.earlyRequests = true
        } to provider
    }

    private fun AssistantRig.opens() {
        session.talk()
        for (e in listOf(AudioEvent.PermissionGranted, AudioEvent.CaptureStarted, AudioEvent.SpeechStarted)) session.mic!!.onAudio(e)
    }

    private fun AssistantRig.counted(c: Counter) = metrics.snapshot().counter(c)

    /** [words] come, then silence for [quietMs], of which the port tells after 400 ms. */
    private fun TestScope.pause(r: AssistantRig, words: String, quietMs: Long) {
        val mic = r.session.mic!!
        mic.onAudio(AudioEvent.Quiet(false))
        mic.onAudio(AudioEvent.Hearing(words))
        settle(400)
        mic.onAudio(AudioEvent.Quiet(true))
        // It says the same again, with another capital.
        mic.onAudio(AudioEvent.Hearing(words.replaceFirstChar(Char::uppercase)))
        settle(quietMs - 400)
    }

    @Test
    fun onlyFinalWordsLeaveThePhoneByDefault() = runTest {
        val provider = ScriptedProvider(listOf(say("All right.")))
        val r = rig(provider = provider)
        r.opens()
        pause(r, "ask about the private appointment", 2_000)
        assertTrue(provider.requests.isEmpty())
        r.session.mic!!.onAudio(AudioEvent.SpeechEnded("what time is it"))
        settle(500)
        assertEquals("what time is it", (provider.requests.single().messages.last() as ModelMessage.User).text)
    }

    @Test
    fun theAnswerToWordsThatWereFinalAfterAllComesSooner() = runTest {
        val rows = ArrayList<List<Any>>()
        for (takes in listOf(1_100L, 1_500, 2_200)) for (early in listOf(false, true)) {
            val (r, provider) = talk(say("About five hundred."), takes = takes)
            r.opens()
            val lastWord = r.now()
            if (early) pause(r, "how many windows does the castle have", 1_300) else settle(1_300)
            assertEquals("said before the words were final", emptyList<String>(), r.audio.spoken)
            assertTrue(r.session.messages.isEmpty())
            r.session.mic!!.onAudio(AudioEvent.SpeechEnded("How many windows does the castle have?"))
            var word = r.now()
            while (r.audio.spoken.isEmpty()) {
                settle(10)
                word = r.now()
            }
            rows += listOf(takes, if (early) "after" else "before", provider.askedAt.single() - lastWord, word - lastWord)
            assertEquals(1, provider.script.requests.size)
            // The conversation has the final words.
            assertEquals("How many windows does the castle have?", (r.session.messages.first() as ModelMessage.User).text)
            assertEquals(if (early) 1L else 0L, r.counted(Counter.EARLY_REQUESTS_USED))
        }
        println("service ms | build | last word to request | to first word\n" + rows.joinToString("\n") { it.joinToString(" | ") })
        assertEquals(listOf(1_300L, 400L, 1_300L, 400L, 1_300L, 400L), rows.map { it[2] })
        val waits = rows.map { it[3] as Long }.chunked(2)
        assertTrue("$waits", waits.all { (before, after) -> before - after in 880..920 })
    }

    @Test
    fun nothingComesOfWordsThatWereNotAll() = runTest {
        val open = step(call("window_place", "app" to "Tunes"))
        val (r, provider) = talk(open, open, say("Arcane it is."), takes = 200)
        val shown = ArrayList<String>()
        r.session.addReplyTextListener { shown += it }
        val before = r.editor.live
        r.opens()
        // The answer to the first two is there already when the person goes on.
        pause(r, "find something to play tonight", 1_000)
        pause(r, "find something to play tonight, episode six", 1_000)
        assertEquals(2, provider.script.requests.size)
        // Somebody who goes on thinking aloud gets no third.
        pause(r, "find something to play tonight, episode six, no, Arcane", 1_000)
        assertEquals(2, provider.script.requests.size)
        assertEquals(before, r.editor.live)
        assertTrue(r.session.messages.isEmpty() && shown.isEmpty() && r.audio.spoken.isEmpty() && r.confirmations.asked.isEmpty())

        r.session.mic!!.onAudio(AudioEvent.SpeechEnded("find something to play tonight, episode six, no, Arcane"))
        settle(1_000)
        assertEquals("Arcane it is.", r.session.lastOutcome!!.reply)
        assertEquals(before, r.editor.live)
        assertEquals(1, r.session.messages.count { it is ModelMessage.User })
        assertEquals("2 sent, 2 thrown away, 0 used", listOf(2L, 2L, 0L), listOf(Counter.EARLY_REQUESTS, Counter.EARLY_REQUESTS_THROWN_AWAY, Counter.EARLY_REQUESTS_USED).map { r.counted(it) })

        // The last word was another one, or Stop came, or a window changed under it.
        val (s, second) = talk(open, say("Six."), open, open, say("Seven."), takes = 200)
        s.opens()
        pause(s, "tell me about episode five", 1_000)
        s.session.mic!!.onAudio(AudioEvent.SpeechEnded("tell me about episode six"))
        settle(1_000)
        assertEquals("Six.", s.session.lastOutcome!!.reply)
        s.session.stop()
        s.opens()
        pause(s, "tell me about episode five", 1_000)
        s.session.stop()
        settle(1_000)
        s.opens()
        pause(s, "tell me about episode seven", 1_000)
        s.editor.submit(EditRequest("save", EditSource.TOUCH, s.editor.live.revision, EditOp.SetTheme(ThemeRef(ThemeMode.NIGHT))))
        s.session.mic.onAudio(AudioEvent.SpeechEnded("tell me about episode seven"))
        settle(1_000)
        assertEquals("Seven.", s.session.lastOutcome!!.reply)
        assertEquals(second.asked.toString(), 5, second.asked.size)
        assertEquals(0L, s.counted(Counter.EARLY_REQUESTS_USED))
    }

    @Test
    fun whatStaysOnThePhoneIsNotSentEarlyEither() = runTest {
        val (r, provider) = talk(say("Which one?"), say("Fine."))
        fun hears(words: String) {
            r.opens()
            pause(r, words, 1_300)
        }
        // Commands the phone takes itself, and a sentence that goes on.
        for (words in listOf("undo that", "never mind", "call Sam and", "play")) {
            hears(words)
            r.session.stop()
        }
        r.offline = true
        hears("how tall is the lighthouse")
        r.session.stop()
        r.offline = false
        assertEquals(emptyList<String>(), provider.asked)

        // A refusal for the limit: nothing goes out for nothing in the next minute.
        provider.refuses = true
        hears("how tall is the lighthouse")
        r.session.mic!!.onAudio(AudioEvent.SpeechEnded("how tall is the lighthouse"))
        settle(3_000)
        assertEquals("the turn asks by itself", 2, provider.askedAt.size)
        provider.refuses = false
        r.session.stop()
        hears("how tall is the lighthouse")
        assertEquals(2, provider.askedAt.size)
        r.session.mic.onAudio(AudioEvent.SpeechEnded("how tall is the lighthouse"))
        settle(3_000)
        assertEquals(3, provider.askedAt.size)
        r.session.stop()
        settle(60_000)
        // Where the port can't tell silence, the words have to stand still for longer.
        r.opens()
        r.session.mic.onAudio(AudioEvent.Hearing("the one at the harbor"))
        settle(650)
        assertEquals(3, provider.askedAt.size)
        settle(100)
        assertEquals(4, provider.askedAt.size)
    }

    @Test
    fun readingsOfOneUtteranceAreComparedAsPeopleWould() {
        for ((a, b) in listOf("open moon fin" to "Open Moonfin.", "season 2, episode 2" to "Season 2 episode 2?", "it's cold" to "It’s cold")) {
            assertTrue("$a = $b", SameWords.same(a, b))
        }
        for ((a, b) in listOf("wait 1.5 hours" to "wait 15 hours", "is it -5" to "is it 5", "volume 50%" to "volume 50", "call Sam" to "call Pam", "room 3 4" to "room 34")) {
            assertFalse("$a ≠ $b", SameWords.same(a, b))
        }
    }

    @Test
    fun aTypedRequestTakesNoneOfIt() = runTest {
        val (r, provider) = talk(say("Spoken."), say("Typed."), takes = 200)
        r.opens()
        pause(r, "how tall is the lighthouse", 1_000)
        assertEquals("Typed.", r.session.submit(UserInput.Typed("how tall is the lighthouse")).reply)
        assertEquals(2, provider.askedAt.size)
    }
}
