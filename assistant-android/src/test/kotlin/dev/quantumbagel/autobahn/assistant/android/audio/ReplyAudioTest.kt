// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.assistant.android.audio

import dev.quantumbagel.autobahn.assistant.android.poster
import dev.quantumbagel.autobahn.assistant.android.settle
import dev.quantumbagel.autobahn.assistant.voice.AudioEvent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** What is heard of a reply, and of the wait before it, on the phone and through the car's port. Virtual time. */
class ReplyAudioTest {
    @get:Rule
    val temp = TemporaryFolder()

    /** Writes each sentence as a second of sound, whose samples are its number, when told to. */
    private class Engine : SynthesisEngine {
        override val available = true
        override val maxInputLength = 4_000
        val asked = ArrayList<String>()
        val wholes = HashSet<String>()
        var stops = 0
        private var finish: (() -> Unit)? = null

        override fun synthesizeToFile(text: String, voice: String?, file: File, whole: String, onDone: (Boolean) -> Unit): Boolean {
            asked += text
            wholes += whole
            val number = asked.size
            finish = {
                val sound = ByteArray(RATE * 2) { if (it % 2 == 0) number.toByte() else 0 }
                val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
                    .put("RIFF".toByteArray()).putInt(0).put("WAVEfmt ".toByteArray()).putInt(16)
                    .putShort(1).putShort(1).putInt(RATE).putInt(RATE * 2).putShort(2).putShort(16)
                    .put("data".toByteArray()).putInt(sound.size)
                // Some engines write more behind the sound, here an odd number of bytes.
                file.writeBytes(header.array() + sound + ByteArray(7) { 99 })
                onDone(true)
            }
            return true
        }

        fun finish() = finish.also { finish = null }!!.invoke()

        override fun stop() {
            stops++
        }
    }

    private class Speakers : PcmSink {
        val heard = ByteArrayOutputStream()
        var begun = 0
        var aborted = 0
        var interruptAtDrain = false

        override suspend fun drain() {
            if (interruptAtDrain) {
                delay(1_500)
                error("car lost focus")
            }
            end()
        }
        override fun begin(format: PcmFormat) {
            begun++
        }

        override suspend fun write(chunk: ByteArray) = heard.write(chunk)
        override fun end() = Unit
        override fun abort() {
            aborted++
        }

        /** The numbers of the sentences, in the order of their sound. */
        fun sentences() = heard.toByteArray().filterIndexed { i, _ -> i % 2 == 0 }.map { it.toInt() }.distinct()
    }

    private inner class Car(scope: TestScope) {
        val events = ArrayList<AudioEvent>()
        val engine = Engine()
        val speakers = Speakers()
        private val post = scope.backgroundScope.poster()
        val folder: File = temp.newFolder()
        val port = CarAudioPort(
            CarAudioSeam({ emptyFlow() }, SPEECH_PCM, speakers), null,
            FileSynthesizer(engine, { folder }, StandardTestDispatcher(scope.testScheduler)), FakePermission(),
            scope.backgroundScope, post, FakeFocus(), now = { scope.testScheduler.currentTime },
        ).also { it.events = events::add }
        val heardUpTo get() = events.filterIsInstance<AudioEvent.Heard>().map { it.upTo }
    }

    @Test
    fun `in the car the first sentence is heard while the next is made, as one stream, and each is told when it was played`() = runTest {
        val car = Car(this)
        val first = "I found two gardens."
        val reply = "$first Orchid Terrace closes later, at eight."
        car.port.speak(reply, null)
        settle(50)
        assertEquals("a file for one sentence, not for the reply", listOf(first), car.engine.asked)
        assertEquals(0, car.speakers.begun)
        car.engine.finish()
        settle(100)
        assertEquals("the first is on its way to the speakers", listOf(1), car.speakers.sentences())
        assertEquals("and the next is being made", 2, car.engine.asked.size)
        assertTrue("handed over is not heard", car.heardUpTo.isEmpty())
        settle(500)
        car.engine.finish()
        settle(200)
        assertEquals("the speakers got it all long before it was played", listOf(1, 2), car.speakers.sentences())
        assertTrue(car.heardUpTo.isEmpty())
        settle(300)
        assertEquals(listOf(first.length), car.heardUpTo)
        assertFalse(AudioEvent.PlaybackFinished in car.events)
        settle(1_000)
        assertEquals(listOf(first.length, reply.length), car.heardUpTo)
        assertEquals(AudioEvent.PlaybackFinished, car.events.last())
        assertEquals("one reply for the car, without a break", 1, car.speakers.begun)
        assertEquals("only the sound itself", 2 * RATE * 2, car.speakers.heard.size())
        assertEquals("a short sentence is read in the language of the reply", setOf(reply), car.engine.wholes)
        assertTrue(car.folder.list()!!.isEmpty())
    }

    @Test
    fun aLateCarInterruptionDoesNotAcknowledgeTheLastSentence() = runTest {
        val car = Car(this)
        car.speakers.interruptAtDrain = true
        car.port.speak("Call Sam.", null)
        settle(50)
        car.engine.finish()
        settle(2_000)
        assertTrue(car.heardUpTo.isEmpty())
        assertEquals(AudioEvent.PlaybackFinished, car.events.last())
    }

    @Test
    fun `stopping in the first sentence stops the speakers at once and makes no further one`() = runTest {
        val car = Car(this)
        car.port.speak("The first sentence is here. The second one comes after it. And there is a third.", null)
        settle(50)
        car.engine.finish()
        settle(400)
        car.port.stopSpeaking()
        assertEquals("at once", 1, car.speakers.aborted)
        settle(10_000)
        assertEquals(2, car.engine.asked.size)
        assertEquals("the one being made is given up", 1, car.engine.stops)
        assertTrue("nothing was heard to its end, and nothing late is told", car.events.isEmpty())
        assertTrue(car.folder.list()!!.isEmpty())
    }

    @Test
    fun `sentences are cut where they end, and nowhere else`() {
        fun cut(text: String, max: Int = 4_000) = SpeechChunks.sentences(text, max).also { parts ->
            // Where each ends has to be right for what is told as heard.
            var from = 0
            for (p in parts) {
                assertEquals(p.text, text.substring(from, p.end).trim())
                from = p.end
            }
            assertEquals("", text.substring(from).trim())
        }.map { it.text }

        assertEquals(listOf("Maps is on the left now.", "Do you want music too?", "Say so."), cut("Maps is on the left now. Do you want music too? Say so."))
        for (one in listOf(
            "Dr. Kowalczyk lives at 3.5 km from St. Mary, on Oak St. near No. 5 there.",
            "It opens at 9 a.m. on weekdays only, z.B. on Monday", "Paused.", "Yes. It is on.", "nothing ends here",
        )) assertEquals(listOf(one), cut(one))
        assertEquals(listOf("„Das ist der kürzeste Weg.“", "Soll ich ihn starten?"), cut("„Das ist der kürzeste Weg.“ Soll ich ihn starten?"))
        assertEquals(2, cut("今日はとても良い天気ですから、散歩に行きましょう。そのあとで、ゆっくり昼ごはんを食べましょう。").size)
        assertTrue(cut("  \n ").isEmpty())
        assertEquals(listOf("aaaa bbbb", "cccc dddd"), cut("aaaa bbbb cccc dddd", max = 10))
    }

    private class Output(private val log: ArrayList<String>) : SoundOutput {
        override fun start() {
            log += "start"
        }

        override suspend fun write(bytes: ByteArray) {
            if (bytes.any { it != 0.toByte() }) log += "note"
        }

        override suspend fun drain() {
            log += "drained"
        }

        override fun release(drained: Boolean) {
            log += "end"
        }
    }

    @Test
    fun `the sound of work repeats in one piece until something is said, and whoever takes the sound keeps it`() = runTest {
        val log = ArrayList<String>()
        var on = true
        val sounds = RouteSounds(backgroundScope, { on }) { Output(log) }
        val post = backgroundScope.poster()
        val focus = FakeFocus()
        val voice = FakeSpeechOutput()
        val phone = PhoneAudioPort(FakeSpeechInput(), voice, focus, FakePermission(), post, sounds)
        val events = ArrayList<AudioEvent>()
        phone.events = { events += it }

        phone.startWaiting()
        settle(5_000)
        assertEquals("other audio goes quieter once, not with every note", listOf("start", "note", "note", "note"), log)
        assertEquals(FocusPurpose.SPEECH, focus.held)
        phone.speak("Here it is.", null)
        settle(3_000)
        assertEquals(listOf("start", "note", "note", "note", "end"), log)
        assertTrue(voice.speaking)
        phone.stopSpeaking()

        // Stopped before it is heard: the note comes after a moment of silence.
        log.clear()
        phone.startWaiting()
        phone.stopWaiting()
        settle(3_000)
        assertFalse("note" in log)
        assertNull(focus.held)

        // A call, or the music that was asked for.
        phone.startWaiting()
        settle(1_000)
        focus.lose()
        settle(100)
        assertEquals("end", log.last())
        assertFalse("nothing more in this request", phone.fillsWaits)
        phone.requestPermission()
        phone.openCapture()
        settle(100)
        phone.closeCapture()
        assertTrue("the next one has it again", phone.fillsWaits)
        on = false
        assertFalse("the setting", phone.fillsWaits)
    }

    @Test
    fun `names go to nobody but the recognizer on the phone, which is asked again for another language`() = runTest {
        val wanted = SpeechPreferences("de-DE", listOf("Mom's house"))
        assertEquals(listOf("Mom's house"), wanted.namesFor(RecognitionMode.ON_DEVICE))
        assertTrue(wanted.namesFor(RecognitionMode.RECOGNIZER_SERVICE).isEmpty())

        val own = FakeSpeechInput(RecognitionMode.ON_DEVICE)
        val service = FakeSpeechInput(RecognitionMode.RECOGNIZER_SERVICE)
        var language: String? = "pl-PL"
        val input = FallbackSpeechInput(own, service) { language }
        val heard = ArrayList<String>()
        val listener = object : SpeechInputListener {
            override fun onReady() = Unit
            override fun onSpeechBegin() = Unit
            override fun onHearing(words: String) {
                heard += "$words…"
            }

            override fun onResult(text: String, others: List<String>) {
                heard += others + text
            }

            override fun onNoSpeech() = Unit
            override fun onError(error: SpeechError) = Unit
        }
        input.start(listener)
        own.error(SpeechError.UNAVAILABLE)
        assertEquals(1, service.starts)
        assertEquals(RecognitionMode.RECOGNIZER_SERVICE, input.mode)
        language = "en-US"
        assertEquals(RecognitionMode.ON_DEVICE, input.mode)
        input.start(listener)
        own.listener!!.onHearing("open")
        own.listener!!.onResult("open naps", listOf("open maps"))
        assertEquals(listOf("open…", "open maps", "open naps"), heard)
    }

    private object Nobody : SpeechInputListener {
        override fun onReady() = Unit
        override fun onSpeechBegin() = Unit
        override fun onResult(text: String, others: List<String>) = Unit
        override fun onNoSpeech() = Unit
        override fun onError(error: SpeechError) = Unit
    }

    @Test
    fun `a recognizer that fails after Talk was closed opens no other microphone`() {
        val own = FakeSpeechInput(RecognitionMode.ON_DEVICE)
        val service = FakeSpeechInput(RecognitionMode.RECOGNIZER_SERVICE)
        val input = FallbackSpeechInput(own, service)
        input.start(Nobody)
        input.cancel()
        own.error(SpeechError.UNAVAILABLE)
        assertFalse("nobody would close it", service.open)
        input.start(Nobody)
        assertTrue("what was learned is kept", service.open)
    }

    @Test
    fun `the late end of a stopped reply doesn't silence the next one`() {
        val ends = ArrayList<(Boolean) -> Unit>()
        var stops = 0
        val output = ChunkedSpeechOutput(object : ChunkEngine {
            override val available = true
            override val maxInputLength = 4_000
            override fun voices() = emptyList<String>()
            override fun speakChunk(text: String, voice: String?, first: Boolean, whole: String, onDone: (Boolean) -> Unit) = ends.add(onDone)
            override fun stop() {
                stops++
            }

            override fun shutdown() = Unit
        })
        output.speak("The first sentence is here. The second one comes after it.", null) {}
        output.stop()
        val old = ends.toList()
        var done = 0
        output.speak("This is another reply. It has two sentences as well.", null) { done++ }
        old.forEach { it(false) }
        assertEquals("only the one that was asked for", 1, stops)
        ends.drop(old.size).forEach { it(true) }
        assertEquals(1, done)

        val heard = ArrayList<Int>()
        output.speak("This is another reply. It has two sentences as well.", null, onHeard = { heard += it }) {}
        ends.last()(true)
        assertTrue("the last sentence alone doesn't count as hearing both", heard.isEmpty())
    }

    private companion object {
        const val RATE = 22_050
    }
}
