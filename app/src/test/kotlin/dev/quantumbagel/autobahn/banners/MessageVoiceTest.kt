// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.banners

import dev.quantumbagel.autobahn.assistant.android.audio.FocusPurpose
import dev.quantumbagel.autobahn.assistant.android.audio.TalkSound
import dev.quantumbagel.autobahn.car.audio.InterruptReason
import dev.quantumbagel.autobahn.car.audio.ReplyOutcome
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MessageVoiceTest {
    @Test
    fun onThePhoneOtherSoundDucksWhileEveryPartIsReadInOrder() = runTest {
        val rig = VoiceRig(engine = FakeEngine(maxInputLength = 12))
        val reading = async { rig.voice.speak("First part. Second part.") }
        runCurrent()
        assertEquals(listOf(FocusPurpose.SPEECH), rig.sound.asked)
        assertTrue(rig.sound.held)
        rig.engine.finish()
        runCurrent()
        rig.engine.finish()
        assertEquals(Spoken.DONE, reading.await())
        assertEquals(listOf("First part.", "Second part."), rig.engine.spoken)
        assertFalse(rig.sound.held)
        assertTrue(rig.engine.closed)
    }

    @Test
    fun throughTheCarNothingPlaysOnThePhoneAndItsEndIsTheCars() = runTest {
        val car = FakeCar()
        val rig = VoiceRig(car)
        val text = "Sam: " + "word ".repeat(100).trim()
        val reading = async { rig.voice.speak(text) }
        runCurrent()
        assertEquals(listOf(text), car.played)
        assertTrue("phone music ducks too: it may be playing in the car over Bluetooth", rig.sound.held)
        assertFalse("still playing in the car", reading.isCompleted)
        car.end.complete(ReplyOutcome.Completed(1))
        assertEquals(Spoken.DONE, reading.await())
        assertTrue(rig.engine.spoken.isEmpty())
    }

    @Test
    fun stoppingEndsTheCarsPlaybackAndGivesTheSoundBack() = runTest {
        val car = FakeCar()
        val rig = VoiceRig(car)
        val reading = async { rig.voice.speak("hello") }
        runCurrent()
        reading.cancelAndJoin()
        assertTrue(car.stopped)
        assertFalse(rig.sound.held)
        assertTrue(rig.engine.closed)
    }

    @Test
    fun aSoundOfTalksIsOverBeforeAMessageIsRead() = runTest {
        val car = FakeCar()
        val sounds = FakeSounds()
        val rig = VoiceRig(car, sounds = sounds)
        sounds.play(TalkSound.CLOSE)
        val reading = async { rig.voice.speak("hello") }
        runCurrent()
        assertEquals(listOf("CLOSE", "quiet"), sounds.heard)
        assertEquals(listOf("hello"), car.played)
        reading.cancelAndJoin()
    }

    @Test
    fun losingTheSoundStopsTheReading() = runTest {
        val rig = VoiceRig()
        val reading = async { rig.voice.speak("hello") }
        runCurrent()
        rig.sound.lose()
        assertEquals(Spoken.STOPPED, reading.await())
        assertEquals(1, rig.engine.stops)
    }

    @Test
    fun everyFailureIsNamedAndNoneFallsBackToANetworkVoiceOrThePhone() = runTest {
        assertEquals(Spoken.NO_VOICE, VoiceRig().apply { offline = false }.voice.speak("x"))
        assertEquals(Spoken.SOUND_BUSY, VoiceRig(sound = FakeSound(grant = false)).voice.speak("x"))
        assertEquals(Spoken.STOPPED, VoiceRig().voice.speak("x") { false })
        val deaf = VoiceRig(FakeCar(accepts = false))
        assertEquals(Spoken.CAR_REFUSED, deaf.voice.speak("x"))
        assertTrue(deaf.engine.spoken.isEmpty())
        for ((outcome, spoken) in listOf(
            ReplyOutcome.Refused to Spoken.CAR_REFUSED,
            ReplyOutcome.NoSession to Spoken.CAR_REFUSED,
            ReplyOutcome.Interrupted(InterruptReason.SESSION_ENDED, 0) to Spoken.CAR_REFUSED,
            ReplyOutcome.Interrupted(InterruptReason.NEWER_REPLY, 0) to Spoken.STOPPED,
        )) {
            val car = FakeCar().apply { end.complete(outcome) }
            assertEquals(spoken, VoiceRig(car).voice.speak("x"))
        }
        val broken = VoiceRig()
        val reading = async { broken.voice.speak("x") }
        runCurrent()
        broken.engine.finish(completed = false)
        assertEquals(Spoken.FAILED, reading.await())
    }

    @Test
    fun talkIsQuietedFirstAndTakesTheTurnBackWhenPressed() = runTest {
        val talk = MutableStateFlow(TalkActivity.AUDIBLE)
        var quieted = 0
        val turn = VoiceTurn(talk) {
            if (talk.value != TalkActivity.NONE) quieted++
            talk.value = TalkActivity.NONE
        }
        assertEquals("read", turn.take("busy") { "read" })
        assertEquals(1, quieted)
        val reading = async { turn.take("busy") { awaitCancellation() } }
        runCurrent()
        talk.value = TalkActivity.WORKING
        runCurrent()
        assertFalse(reading.isCompleted)
        talk.value = TalkActivity.AUDIBLE
        assertNull(reading.await())
        assertEquals(1, quieted)
    }

    @Test
    fun aTalkThatDoesNotFallSilentKeepsTheTurn() = runTest {
        val turn = VoiceTurn(MutableStateFlow(TalkActivity.WORKING)) {}
        assertEquals("busy", turn.take("busy") { error("two voices at once") })
    }
}
