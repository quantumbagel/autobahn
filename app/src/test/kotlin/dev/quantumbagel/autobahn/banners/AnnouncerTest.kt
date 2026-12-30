// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.banners

import dev.quantumbagel.autobahn.assistant.android.audio.FocusPurpose
import dev.quantumbagel.autobahn.car.audio.ReplyOutcome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What Autobahn says by itself, among everything else that has a voice or a microphone. */
class AnnouncerTest {
    private class Rig(val scope: TestScope, car: FakeCar? = null) {
        val sounds = FakeSounds()
        val phone = VoiceRig(car, sounds = sounds)
        val talk = MutableStateFlow(TalkActivity.NONE)
        val call = MutableStateFlow(false)
        var talkStopped = 0
        val turn = VoiceTurn(talk) { talkStopped++ }
        val announcer = Announcer(turn, phone.voice, call) { scope.currentTime }
        val spoken get() = phone.engine.spoken

        fun say(urgency: Urgency = Urgency.DUE): Deferred<Spoken> =
            scope.async { announcer.say("Your timer is up.", urgency) }.also { scope.runCurrent() }

        /** The sound before the sentence is over. */
        fun soundOver() {
            sounds.over()
            scope.runCurrent()
        }

        fun after(ms: Long) {
            scope.advanceTimeBy(ms)
            scope.runCurrent()
        }
    }

    @Test
    fun `it is said after its sound, over quieter music, and touches no microphone`() = runTest {
        val r = Rig(this)
        val said = r.say()
        assertEquals(listOf("NOTICE"), r.sounds.heard)
        assertTrue("the sentence waits for the sound", r.spoken.isEmpty())
        r.soundOver()
        assertEquals(listOf("Your timer is up."), r.spoken)
        assertEquals("music goes quieter, and isn't paused for a microphone", listOf(FocusPurpose.SPEECH), r.phone.sound.asked)
        r.phone.engine.finish()
        assertEquals(Spoken.DONE, said.await())
        assertFalse(r.phone.sound.held)
        assertEquals("Talk was left alone", 0, r.talkStopped)
    }

    @Test
    fun `it waits for Talk, for a message being read and for a call, and interrupts none of them`() = runTest {
        for (busy in listOf(TalkActivity.AUDIBLE, TalkActivity.WORKING)) {
            val r = Rig(this)
            r.talk.value = busy
            val said = r.say()
            r.after(60_000)
            assertTrue("$busy", r.sounds.heard.isEmpty())
            r.talk.value = TalkActivity.NONE
            runCurrent()
            r.soundOver()
            r.phone.engine.finish()
            assertEquals(Spoken.DONE, said.await())
            assertEquals("$busy", 0, r.talkStopped)
        }

        val r = Rig(this)
        val read = CompletableDeferred<Unit>()
        val reading = launch { r.turn.take(Unit) { read.await() } }
        runCurrent()
        val said = r.say()
        r.after(30_000)
        assertTrue(reading.isActive)
        assertTrue(r.sounds.heard.isEmpty())
        r.call.value = true
        read.complete(Unit)
        r.after(10_000)
        assertTrue("not into a call", r.sounds.heard.isEmpty())
        r.call.value = false
        runCurrent()
        r.soundOver()
        r.phone.engine.finish()
        assertEquals(Spoken.DONE, said.await())
    }

    @Test
    fun `what is only of use now is dropped, and what is due is still said`() = runTest {
        val r = Rig(this)
        r.talk.value = TalkActivity.AUDIBLE
        val passing = r.say(Urgency.PASSING)
        val due = r.say(Urgency.DUE)
        r.after(Urgency.PASSING.patienceMs)
        assertEquals(Spoken.SOUND_BUSY, passing.await())
        r.talk.value = TalkActivity.NONE
        runCurrent()
        r.soundOver()
        r.phone.engine.finish()
        assertEquals(Spoken.DONE, due.await())
        assertEquals(1, r.spoken.size)
    }

    @Test
    fun `Talk ends it for good, and a call only until it is over`() = runTest {
        val pressed = Rig(this)
        val cut = pressed.say()
        pressed.soundOver()
        // As Talk does before it listens: it returns once nothing is heard here.
        launch { pressed.turn.giveWay() }
        runCurrent()
        assertFalse("silent at once", pressed.phone.sound.held)
        assertEquals(1, pressed.phone.engine.stops)
        pressed.talk.value = TalkActivity.AUDIBLE
        pressed.after(5_000)
        assertEquals(Spoken.STOPPED, cut.await())
        assertEquals(1, pressed.spoken.size)

        val rung = Rig(this)
        val again = rung.say()
        rung.soundOver()
        rung.phone.sound.lose()
        runCurrent()
        rung.after(500)
        rung.call.value = true
        rung.after(60_000)
        assertEquals(1, rung.spoken.size)
        rung.call.value = false
        runCurrent()
        rung.soundOver()
        assertEquals("from the beginning", 2, rung.spoken.size)
        rung.phone.engine.finish()
        assertEquals(Spoken.DONE, again.await())
    }

    @Test
    fun `it is heard in the car, and here once the car is gone`() = runTest {
        val car = FakeCar()
        val r = Rig(this, car)
        val said = r.say()
        r.soundOver()
        assertEquals(listOf("Your timer is up."), car.played)
        assertTrue(r.spoken.isEmpty())
        car.end.complete(ReplyOutcome.NoSession)
        runCurrent()
        r.phone.car = null
        r.after(3_000)
        r.soundOver()
        assertEquals(listOf("Your timer is up."), r.spoken)
        r.phone.engine.finish()
        assertEquals(Spoken.DONE, said.await())
    }

    @Test
    fun `sound that Android keeps for something else is asked for again, for as long as it matters`() = runTest {
        val r = Rig(this)
        r.phone.sound.grant = false
        val passing = r.say(Urgency.PASSING)
        r.after(20_000)
        assertEquals(Spoken.SOUND_BUSY, passing.await())
        assertTrue(r.phone.sound.asked.size in 2..5)
        assertTrue("no sound of ours either", r.sounds.heard.isEmpty())
    }
}
