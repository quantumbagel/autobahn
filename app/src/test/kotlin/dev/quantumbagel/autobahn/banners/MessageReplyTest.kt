// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.banners

import dev.quantumbagel.autobahn.assistant.android.audio.FocusPurpose
import dev.quantumbagel.autobahn.assistant.android.audio.MicAnswer
import dev.quantumbagel.autobahn.assistant.android.audio.PcmFormat
import dev.quantumbagel.autobahn.assistant.android.audio.PcmRecognizer
import dev.quantumbagel.autobahn.assistant.android.audio.RecognitionMode
import dev.quantumbagel.autobahn.assistant.android.audio.SpeechError
import dev.quantumbagel.autobahn.assistant.android.audio.SpeechInputListener
import dev.quantumbagel.autobahn.assistant.android.audio.SuppliedAudioSupport
import dev.quantumbagel.autobahn.assistant.android.audio.TalkSounds
import dev.quantumbagel.autobahn.banners.MessageReply.Step
import dev.quantumbagel.autobahn.talk.TalkMicrophone
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MessageReplyTest {
    private class Rig(test: TestScope, sounds: TalkSounds = TalkSounds.NONE) {
        val slot = BannerSlot(test).apply { attach(false) }
        val sent = mutableListOf<String>()
        val talk = MutableStateFlow(TalkActivity.NONE)
        val speech = FakeSpeech()
        val permission = FakePermission()
        val sound = FakeSound()
        val audio = VoiceRig()
        var unlocked = true
        val ear = MessageEar({ Ear(speech) }, permission, { sounds }) { sound }
        val messages = SpokenMessages(
            test, slot, VoiceTurn(talk) { talk.value = TalkActivity.NONE }, audio.voice, ear,
        )

        fun post(text: String = "hello", chat: String? = "Sam", works: Boolean = true) = slot.post(
            "key", "app", true, valid = { unlocked }, readConversation = { chat }, readSpoken = { text },
            readReply = { { reply: String -> works.also { if (it) sent += "$chat: $reply" } } },
        ) { text }

        fun reply() = messages.reply(slot.history.value.first()) { true }
    }

    private val MessageReply.review get() = (step.value as Step.Review).text

    @Test
    fun whatWasSaidIsShownFirstAndOnlySendPassesItOn() = runTest {
        val rig = Rig(this)
        rig.post()
        val reply = rig.reply()
        reply.dictate()
        runCurrent()
        assertEquals(Step.Listening(), reply.step.value)
        assertEquals(TalkMicrophone.PHONE, rig.ear.microphone.value)
        assertEquals("music pauses", listOf(FocusPurpose.CAPTURE), rig.sound.asked)
        rig.speech.listener!!.onSpeechBegin()
        assertEquals(Step.Listening(speaking = true), reply.step.value)
        rig.speech.listener!!.onResult(" on my way ")
        advanceTimeBy(60_000)
        assertEquals("on my way", reply.review)
        assertTrue(rig.sent.isEmpty())
        assertFalse(rig.speech.open)
        assertNull(rig.ear.microphone.value)
        assertFalse(rig.sound.held)
        assertTrue(reply.send())
        assertEquals(listOf("Sam: on my way"), rig.sent)
        assertFalse("sent once", reply.send())
        assertEquals(1, rig.sent.size)
    }

    @Test
    fun theMicrophoneOfAReplyOpensAndClosesWithTalksOwnSounds() = runTest {
        val sounds = FakeSounds()
        val rig = Rig(this, sounds)
        rig.post()
        val reply = rig.reply()
        reply.dictate()
        runCurrent()
        assertEquals(listOf("OPEN"), sounds.heard)
        assertFalse("it would hear the sound", rig.speech.open)
        assertEquals("shown from the start", TalkMicrophone.PHONE, rig.ear.microphone.value)
        sounds.over()
        runCurrent()
        assertTrue(rig.speech.open)
        rig.speech.listener!!.onResult("on my way")
        runCurrent()
        assertEquals("on my way", reply.review)
        assertEquals(listOf("OPEN", "CLOSE"), sounds.heard)

        sounds.heard.clear()
        reply.again()
        reply.dictate()
        runCurrent()
        rig.sound.lose()
        runCurrent()
        assertEquals("a call has the sound: none of ours", listOf("OPEN"), sounds.heard)
        assertFalse(rig.speech.open)

        sounds.heard.clear()
        reply.dictate()
        runCurrent()
        sounds.over()
        runCurrent()
        rig.speech.listener!!.onError(SpeechError.AUDIO)
        runCurrent()
        assertEquals(listOf("OPEN", "FAILURE"), sounds.heard)
        assertEquals(Step.Choose(HearingProblem.MICROPHONE), reply.step.value)
    }

    @Test
    fun aShortAnswerIsReviewedTooAndClosesTheMicrophone() = runTest {
        val rig = Rig(this)
        rig.post()
        val reply = rig.reply()
        reply.dictate()
        runCurrent()
        reply.choose("OK")
        runCurrent()
        assertFalse(rig.speech.open)
        rig.speech.listener!!.onResult("too late")
        runCurrent()
        assertEquals("OK", reply.review)
        assertTrue(rig.sent.isEmpty())
        reply.choose("  ")
        assertEquals("OK", reply.review)
        assertTrue(reply.send())
    }

    @Test
    fun readBackIsHeardAndCanBeStoppedWithoutLosingTheReply() = runTest {
        val rig = Rig(this)
        rig.post()
        val reply = rig.reply()
        reply.choose("OK")
        reply.readBack()
        runCurrent()
        assertTrue((reply.step.value as Step.Review).reading)
        assertEquals(listOf("OK"), rig.audio.engine.spoken)
        reply.cancel()
        runCurrent()
        assertEquals(1, rig.audio.engine.stops)
        assertEquals("OK", reply.review)
        rig.audio.offline = false
        reply.readBack()
        runCurrent()
        assertEquals(Spoken.NO_VOICE, (reply.step.value as Step.Review).unread)
        // Send during the read-back stops it.
        rig.audio.offline = true
        reply.readBack()
        runCurrent()
        assertTrue(reply.send())
        runCurrent()
        assertEquals(2, rig.audio.engine.stops)
    }

    @Test
    fun oneMoreMessageKeepsTheReplyButAnotherConversationNeverGetsIt() = runTest {
        val rig = Rig(this)
        rig.post()
        val reply = rig.reply()
        reply.choose("OK")
        rig.post("are you there?")
        assertTrue(reply.send())
        rig.post()
        val wrong = rig.reply()
        wrong.choose("love you")
        rig.post("Invoice", chat = "Boss")
        assertFalse(wrong.send())
        assertEquals(Step.NotSent, wrong.step.value)
        assertEquals(listOf("Sam: OK"), rig.sent)
        // An app that does not say whose conversation it is gets no benefit of the doubt.
        rig.post(chat = null)
        val unnamed = rig.reply()
        unnamed.choose("OK")
        rig.post(chat = null)
        assertFalse(unnamed.send())
    }

    @Test
    fun lockingRemovingAndARefusalAreNotReportedAsSent() = runTest {
        val rig = Rig(this)
        rig.post()
        val locked = rig.reply().apply { choose("OK") }
        rig.unlocked = false
        assertFalse(locked.send())
        rig.unlocked = true
        val removed = rig.reply().apply { choose("OK") }
        rig.slot.remove("key")
        assertFalse(removed.send())
        rig.post(works = false)
        val refused = rig.reply().apply { choose("OK") }
        assertFalse(refused.send())
        assertEquals(Step.NotSent, refused.step.value)
        assertTrue(rig.sent.isEmpty())
    }

    @Test
    fun everyReasonForHearingNothingIsKeptAndTheMicrophoneIsClosed() = runTest {
        val rig = Rig(this)
        rig.post()
        val reply = rig.reply()
        for ((error, why) in listOf(
            SpeechError.PERMISSION to HearingProblem.PERMISSION,
            SpeechError.NETWORK to HearingProblem.NETWORK,
            SpeechError.AUDIO to HearingProblem.MICROPHONE,
            SpeechError.UNAVAILABLE to HearingProblem.NO_RECOGNIZER,
            SpeechError.OTHER to HearingProblem.FAILED,
        )) {
            reply.dictate()
            runCurrent()
            rig.speech.listener!!.onError(error)
            runCurrent()
            assertEquals(Step.Choose(why), reply.step.value)
            assertFalse(rig.speech.open)
        }
        reply.dictate()
        runCurrent()
        rig.speech.listener!!.onNoSpeech()
        runCurrent()
        assertEquals(Step.Choose(silence = true), reply.step.value)
        reply.dictate()
        runCurrent()
        advanceTimeBy(60_001)
        assertEquals("a recognizer that never ends", Step.Choose(silence = true), reply.step.value)
        assertFalse(rig.speech.open)
    }

    @Test
    fun theMicrophoneOpensOnlyWithPermissionARecognizerAndTheSound() = runTest {
        val rig = Rig(this)
        rig.post()
        val reply = rig.reply()
        fun trying(why: HearingProblem) {
            reply.dictate()
            runCurrent()
            assertEquals(Step.Choose(why), reply.step.value)
            assertEquals(0, rig.speech.starts)
        }
        rig.permission.granted = false
        rig.permission.answer = MicAnswer.NEEDS_PHONE
        trying(HearingProblem.PERMISSION_ON_PHONE)
        rig.permission.answer = MicAnswer.DENIED
        trying(HearingProblem.PERMISSION)
        rig.permission.granted = true
        rig.sound.grant = false
        trying(HearingProblem.SOUND_BUSY)
        rig.sound.grant = true
        rig.speech.mode = RecognitionMode.UNAVAILABLE
        trying(HearingProblem.NO_RECOGNIZER)
        val car = MessageEar({ Ear(null, HearingProblem.NEEDS_ANDROID_13) }, FakePermission()) { FakeSound() }
        assertEquals(Heard.Not(HearingProblem.NEEDS_ANDROID_13), car.listen())
    }

    @Test
    fun dictationAndReadingAndTalkNeverOverlap() = runTest {
        val rig = Rig(this)
        rig.post()
        rig.messages.reader.read(rig.slot.history.value.first())
        runCurrent()
        val reply = rig.reply()
        reply.dictate()
        runCurrent()
        assertEquals("the message falls silent before the microphone opens", 1, rig.audio.engine.stops)
        assertNull(rig.messages.reader.state.value)
        assertTrue(rig.speech.open)
        rig.talk.value = TalkActivity.AUDIBLE
        runCurrent()
        assertFalse(rig.speech.open)
        assertEquals(Step.Choose(), reply.step.value)
    }

    /** A recognizer of supplied audio that keeps what it was given. */
    private class Recognizer(override val support: SuppliedAudioSupport = SuppliedAudioSupport.Supported) : PcmRecognizer {
        var audio: Flow<ByteArray>? = null
        var listener: SpeechInputListener? = null
        override fun start(audio: Flow<ByteArray>, format: PcmFormat, listener: SpeechInputListener) {
            this.audio = audio
            this.listener = listener
        }

        override fun finish() = Unit
        override fun cancel() = Unit
    }

    @Test
    fun theCarsMicrophoneFeedsTheRecognizerAndItsRefusalIsSaid() = runTest {
        val recognizer = Recognizer()
        val frames = flow {
            emit(byteArrayOf(1))
            throw IOException("refused")
        }
        val input = CarSpeechInput(recognizer, { frames }, PcmFormat(16_000, 1))
        val ear = MessageEar({ Ear(input) }, FakePermission()) { FakeSound() }
        val heard = async { ear.listen() }
        runCurrent()
        assertEquals(TalkMicrophone.CAR, ear.microphone.value)
        assertEquals(1, recognizer.audio!!.toList().size)
        assertEquals(Heard.Not(HearingProblem.MICROPHONE), heard.await())
        val old = CarSpeechInput(Recognizer(SuppliedAudioSupport.Unavailable("old")), { frames }, PcmFormat(16_000, 1))
        assertEquals(RecognitionMode.UNAVAILABLE, old.mode)
    }

    @Test
    fun anAppsShortAnswersAreOfferedOnlyWithItsReplyAndNeverCut() = runTest {
        val rig = Rig(this)
        rig.slot.post("a", "app", true, readReply = { { true } }, readChoices = { listOf("Yes") }) { "x" }
        assertEquals(listOf("Yes"), rig.slot.history.value.first().choices)
        rig.slot.post("b", "app", true, readChoices = { error("nothing to answer with") }) { "x" }
        rig.slot.post("c", "app", false, readChoices = { error("private") }) { "x" }
        assertEquals(
            listOf("Yes", "No"),
            BannerPolicy.choices(arrayOf("Yes", "Yes", "x".repeat(41), " ", "No")),
        )
        assertEquals(BannerPolicy.MAX_CHOICES, BannerPolicy.choices(Array(9) { "$it" }).size)
        assertTrue(BannerPolicy.choices(null).isEmpty())
    }
}
