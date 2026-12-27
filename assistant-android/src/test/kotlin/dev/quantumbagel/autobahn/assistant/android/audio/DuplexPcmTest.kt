// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.audio

import android.media.AudioDeviceInfo
import android.media.AudioManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class DuplexPcmTest {
    private val focus = FakeFocus()
    private val route = Route()
    private var allowed = true
    private var muted = false
    private val heard = mutableListOf<ByteArray>()
    private val events = mutableListOf<String>()

    private inner class Route : DuplexRoute {
        var entered = 0
        var left = 0
        var whole = true
        var microphones = 0
        var closedMicrophones = 0
        var refuseEnter = false

        /** Completes when echo cancellation is on; fails when it cannot be turned on. */
        var echo = CompletableDeferred(Unit)
        val voice = Channel<ByteArray>(Channel.UNLIMITED)
        var onStart: () -> Unit = {}
        var onWrite: suspend () -> Unit = {}

        /** How long the microphone takes to close. */
        var closing = 0L

        override fun enter() {
            entered++
            check(!refuseEnter) { "private" }
        }

        override fun leave() {
            left++
        }

        override fun intact() = whole

        override fun capture(echoFree: () -> Unit): Flow<ByteArray> = flow {
            microphones++
            try {
                echo.await()
                echoFree()
                for (chunk in voice) emit(chunk)
            } finally {
                withContext(NonCancellable) { delay(closing) }
                closedMicrophones++
            }
        }

        override fun output() = object : LiveOutput {
            override fun start() {
                events.add("start")
                onStart()
            }

            override suspend fun write(bytes: ByteArray) {
                events.add("write")
                onWrite()
            }

            override suspend fun drain() {
                events.add("drain")
            }

            override fun release(drained: Boolean) {
                events.add("release $drained")
            }
        }
    }

    private fun TestScope.session(sounds: TalkSounds = TalkSounds.NONE): DuplexPcmSession {
        val dispatcher = StandardTestDispatcher(testScheduler)
        return DuplexPcmSession({ allowed }, { null }, focus, route, dispatcher, dispatcher, { muted }, sounds)
    }

    private fun TestScope.listen(pcm: LivePcm): Deferred<Throwable?> = async {
        runCatching { pcm.capture().collect { heard.add(it) } }.exceptionOrNull()
    }

    private fun TestScope.speak(pcm: LivePcm): Deferred<Throwable?> = async {
        runCatching { pcm.play(flow { emit(ByteArray(2)); awaitCancellation() }) }.exceptionOrNull()
    }

    private fun assertReleased() {
        assertNull(focus.held)
        assertEquals(1, focus.requests)
        assertEquals(1, focus.abandons)
        assertEquals(1, route.entered)
        assertEquals(1, route.left)
        assertEquals(route.microphones, route.closedMicrophones)
    }

    @Test
    fun bargeInFlushesTheReplyWhileCaptureGoesOnUnderOneFocus() = runTest {
        val pcm = session()
        val capture = listen(pcm)
        runCurrent()
        val reply = launch { pcm.play(flow { emit(ByteArray(2)); awaitCancellation() }) }
        runCurrent()
        assertEquals(listOf("start", "write"), events)
        route.voice.send(byteArrayOf(1, 2))
        runCurrent()
        assertEquals(1, heard.size)
        reply.cancelAndJoin()
        assertEquals(listOf("start", "write", "release false"), events)
        route.voice.send(byteArrayOf(3, 4))
        runCurrent()
        assertEquals(2, heard.size)
        assertFalse(capture.isCompleted)
        assertEquals(FocusPurpose.CAPTURE, focus.held)
        events.clear()
        pcm.play(flowOf(ByteArray(2)))
        assertEquals(listOf("start", "write", "drain", "release true"), events)
        assertEquals(1, route.microphones)
        assertEquals(0, focus.abandons)
        capture.cancelAndJoin()
        assertReleased()
    }

    @Test
    fun aReplyGoesOnWhenTheMicrophoneClosesAndTheLastOneGivesTheRouteBack() = runTest {
        val pcm = session()
        val capture = listen(pcm)
        runCurrent()
        val reply = speak(pcm)
        runCurrent()
        capture.cancelAndJoin()
        runCurrent()
        assertFalse(reply.isCompleted)
        assertEquals(0, focus.abandons)
        assertEquals(0, route.left)
        reply.cancelAndJoin()
        assertReleased()
        // Neither was a failure: Talk can open the microphone again.
        val again = listen(pcm)
        runCurrent()
        assertFalse(again.isCompleted)
        assertEquals(2, focus.requests)
        again.cancelAndJoin()
        assertEquals(2, route.left)
    }

    @Test
    fun nothingIsPlayedUntilEchoCancellationIsOn() = runTest {
        route.echo = CompletableDeferred()
        val pcm = session()
        val capture = listen(pcm)
        runCurrent()
        val reply = async { pcm.play(flowOf(ByteArray(2))) }
        advanceTimeBy(1_000)
        assertTrue(events.isEmpty())
        route.echo.complete(Unit)
        reply.await()
        assertEquals(listOf("start", "write", "drain", "release true"), events)
        assertFalse(capture.isCompleted)
        capture.cancelAndJoin()
    }

    @Test
    fun failedEchoCancellationPlaysNothingAndEndsTheSession() = runTest {
        route.echo = CompletableDeferred()
        val pcm = session()
        val capture = listen(pcm)
        runCurrent()
        val reply = speak(pcm)
        runCurrent()
        route.echo.completeExceptionally(IllegalStateException("private"))
        for (failure in listOf(capture.await(), reply.await())) {
            assertTrue(failure.toString(), failure is IOException)
            assertFalse(failure.toString().contains("private"))
            assertNull(failure?.cause)
        }
        assertTrue(events.isEmpty())
        assertReleased()
        assertTrue(speak(pcm).await() is IOException)
        assertTrue(listen(pcm).await() is IOException)
        assertTrue(events.isEmpty())
        assertEquals(1, route.microphones)
        assertReleased()
    }

    @Test
    fun echoCancellationLostLaterEndsTheReplyToo() = runTest {
        val pcm = session()
        val capture = listen(pcm)
        val reply = speak(pcm)
        runCurrent()
        assertEquals(listOf("start", "write"), events)
        route.voice.close(IllegalStateException("echo canceller is off"))
        assertTrue(capture.await() is IOException)
        assertTrue(reply.await() is IOException)
        assertEquals(listOf("start", "write", "release false"), events)
        assertReleased()
    }

    @Test
    fun aMicrophoneReopenedDuringAReplyHoldsItUntilEchoCancellationIsOn() = runTest {
        val pcm = session()
        val sound = Channel<ByteArray>(Channel.UNLIMITED)
        val reply = async { runCatching { pcm.play(flow { for (chunk in sound) emit(chunk) }) }.exceptionOrNull() }
        sound.send(ByteArray(2))
        runCurrent()
        route.echo = CompletableDeferred()
        val capture = listen(pcm)
        runCurrent()
        sound.send(ByteArray(2))
        runCurrent()
        assertEquals(listOf("start", "write"), events)
        route.echo.completeExceptionally(IllegalStateException())
        assertTrue(capture.await() is IOException)
        assertTrue(reply.await() is IOException)
        assertEquals(listOf("start", "write", "release false"), events)
        assertReleased()
    }

    private fun endsBoth(why: () -> Unit) = runTest {
        val pcm = session()
        val capture = listen(pcm)
        val reply = speak(pcm)
        runCurrent()
        assertEquals(listOf("start", "write"), events)
        why()
        assertTrue(capture.await() is IOException)
        assertTrue(reply.await() is IOException)
        assertEquals("release false", events.last())
        assertReleased()
        assertTrue(listen(pcm).await() is IOException)
        assertEquals(1, route.microphones)
    }

    @Test
    fun lostFocusEndsBoth() = endsBoth { focus.lose() }

    @Test
    fun aRevokedPermissionEndsBoth() = endsBoth { allowed = false }

    @Test
    fun aMutedMicrophoneEndsBoth() = endsBoth { muted = true }

    @Test
    fun anotherRouteEndsBoth() = endsBoth { route.whole = false }

    @Test
    fun aLateLossOfAFocusGivenBackChangesNothing() = runTest {
        val pcm = session()
        val first = listen(pcm)
        runCurrent()
        val stale = checkNotNull(focus.onLoss)
        first.cancelAndJoin()
        stale()
        val second = listen(pcm)
        runCurrent()
        stale()
        runCurrent()
        assertFalse(second.isCompleted)
        second.cancelAndJoin()
    }

    @Test
    fun refusedFocusOrRouteOpensNothing() = runTest {
        focus.grant = false
        assertTrue(listen(session()).await() is IOException)
        assertEquals(0, route.entered)
        focus.grant = true
        route.refuseEnter = true
        val failure = speak(session()).await()
        assertTrue(failure is IOException)
        assertFalse(failure.toString().contains("private"))
        assertEquals(1, route.left)
        route.refuseEnter = false
        route.whole = false
        assertTrue(listen(session()).await() is IOException) // It never becomes the route that was asked for.
        assertEquals(2, route.left)
        assertEquals(0, route.microphones)
        assertTrue(events.isEmpty())
        assertNull(focus.held)
    }

    @Test
    fun aMutedOrForbiddenMicrophoneTakesNoFocus() = runTest {
        muted = true
        assertTrue(listen(session()).await() is IOException)
        muted = false
        allowed = false
        val pcm = session()
        assertEquals(MicAnswer.NEEDS_PHONE, pcm.permission())
        assertTrue(listen(pcm).await() is IOException)
        assertEquals(0, focus.requests)
        assertEquals(0, route.microphones)
    }

    @Test
    fun closeCancelsBothOnceAndNothingStartsAfterIt() = runTest {
        val pcm = session()
        route.onWrite = { awaitCancellation() }
        val capture = listen(pcm)
        val reply = speak(pcm)
        runCurrent()
        pcm.close()
        pcm.close()
        assertTrue(capture.await() is CancellationException)
        assertTrue(reply.await() is CancellationException)
        assertEquals(listOf("start", "write", "release false"), events)
        assertReleased()
        assertTrue(speak(pcm).await() is CancellationException)
        assertReleased()
    }

    private fun releasedAfterBoth(microphone: Long, speaker: Long) = runTest {
        val pcm = session()
        route.closing = microphone
        route.onWrite = {
            try {
                awaitCancellation()
            } finally {
                withContext(NonCancellable) { delay(speaker) }
            }
        }
        val capture = listen(pcm)
        val reply = speak(pcm)
        runCurrent()
        val released = checkNotNull(pcm.released)
        var whole = false
        released.invokeOnCompletion {
            whole = focus.held == null && focus.abandons == 1 && route.left == 1 && route.closedMicrophones == 1 &&
                events.last() == "release false"
        }
        pcm.close()
        advanceTimeBy(minOf(microphone, speaker) + 1)
        assertTrue(capture.isCompleted != reply.isCompleted)
        assertFalse(released.isCompleted)
        assertEquals(FocusPurpose.CAPTURE, focus.held)
        released.join()
        assertEquals(maxOf(microphone, speaker), testScheduler.currentTime)
        assertTrue("everything was given back first", whole)
        capture.await()
        reply.await()
        assertReleased()
    }

    @Test
    fun releasedWaitsForASlowSpeaker() = releasedAfterBoth(microphone = 100, speaker = 300)

    @Test
    fun releasedWaitsForASlowMicrophone() = releasedAfterBoth(microphone = 300, speaker = 100)

    @Test
    fun onlyCloseReleasesAndAnIdleSessionAtOnce() = runTest {
        val pcm = session()
        val capture = listen(pcm)
        runCurrent()
        focus.lose()
        capture.await()
        assertFalse(pcm.released!!.isCompleted)
        pcm.close()
        assertTrue(pcm.released!!.isCompleted)
        assertReleased()
    }

    /** The phone's mode follows a request only when [settle] is called. */
    private class Phone {
        var mode = AudioManager.MODE_NORMAL
        var asked = AudioManager.MODE_NORMAL
        var time = 0L
        var refuse = false
        val changes = mutableListOf<Boolean>()
        val call = CallMode({ mode }, { on ->
            changes += on
            asked = if (on) AudioManager.MODE_IN_COMMUNICATION else AudioManager.MODE_NORMAL
            check(!(on && refuse))
        }, { time })

        fun settle() {
            mode = asked
        }
    }

    @Test
    fun talkRightAfterStopIsNotTakenForAnotherAppsCall() {
        val phone = Phone()
        phone.call.enter()
        phone.settle()
        assertTrue("still held by the session that stops", phone.call.free())
        phone.call.leave()
        phone.time = 999
        assertEquals(AudioManager.MODE_IN_COMMUNICATION, phone.mode)
        assertTrue("given back, but the platform lags", phone.call.free())
        phone.call.enter()
        assertEquals(AudioManager.MODE_IN_COMMUNICATION, phone.asked)
        phone.call.leave()
        phone.time = 1_999
        assertFalse("by now it is another app's", phone.call.free())
        assertTrue(runCatching { phone.call.enter() }.isFailure)
        assertEquals(listOf(true, false, true, false), phone.changes)
        phone.settle()
        assertTrue(phone.call.free())
    }

    @Test
    fun aLateTeardownDoesNotTakeTheModeFromTheNextSession() {
        val phone = Phone()
        phone.call.enter()
        phone.settle()
        phone.call.enter()
        phone.call.leave()
        assertEquals(listOf(true), phone.changes)
        phone.call.leave()
        assertEquals(listOf(true, false), phone.changes)
    }

    @Test
    fun anotherAppsCallIsLeftAloneAndAFailedChangeIsUndone() {
        val phone = Phone()
        for (mode in listOf(AudioManager.MODE_IN_COMMUNICATION, AudioManager.MODE_IN_CALL, AudioManager.MODE_RINGTONE)) {
            phone.mode = mode
            assertFalse(phone.call.free())
            assertTrue(runCatching { phone.call.enter() }.isFailure)
        }
        assertTrue(phone.changes.isEmpty())
        phone.mode = AudioManager.MODE_NORMAL
        phone.refuse = true
        assertTrue(runCatching { phone.call.enter() }.isFailure)
        assertEquals(listOf(true, false), phone.changes)
        phone.refuse = false
        phone.call.enter()
        phone.mode = AudioManager.MODE_IN_CALL
        assertFalse("a phone call is never ours", phone.call.free())
    }

    @Test
    fun closeWhileTheSpeakerStartsWritesNothing() = runTest {
        val pcm = session()
        route.onStart = pcm::close
        assertTrue(speak(pcm).await() is CancellationException)
        assertEquals(listOf("start", "release false"), events)
        assertReleased()
    }

    @Test
    fun aSecondMicrophoneIsRefusedWithoutEndingTheFirstAndAnEmptyReplyTakesNothing() = runTest {
        val pcm = session()
        pcm.play(emptyFlow())
        assertEquals(0, focus.requests)
        val first = listen(pcm)
        runCurrent()
        assertTrue(listen(pcm).await() is IOException)
        assertEquals(1, route.microphones)
        assertFalse(first.isCompleted)
        assertEquals(FocusPurpose.CAPTURE, focus.held)
        first.cancelAndJoin()
        assertReleased()
    }

    @Test
    fun aMicrophoneThatOpensWhileTheSpeakerStartsHoldsTheFirstSamples() = runTest {
        val quiet = CompletableDeferred<Unit>()
        val pcm = session(object : TalkSounds {
            override fun play(sound: TalkSound, after: Job?): Job? = null
            override suspend fun quiet() = quiet.await()
        })
        val reply = speak(pcm)
        runCurrent()
        route.echo = CompletableDeferred()
        val capture = listen(pcm)
        runCurrent()
        quiet.complete(Unit)
        runCurrent()
        assertEquals(listOf("start"), events)
        route.echo.completeExceptionally(IllegalStateException())
        assertTrue(capture.await() is IOException)
        assertTrue(reply.await() is IOException)
        assertEquals(listOf("start", "release false"), events)
        assertReleased()
    }

    @Test
    fun theOpeningSoundIsNotPlayedIntoAReplyAndAFailureHasNoClosingSound() = runTest {
        val played = mutableListOf<TalkSound>()
        val sounds = object : TalkSounds {
            override fun play(sound: TalkSound, after: Job?): Job? {
                played.add(sound)
                return null
            }

            override suspend fun quiet() = Unit
        }
        val pcm = session(sounds)
        listen(pcm).also { runCurrent() }.cancelAndJoin()
        assertEquals(listOf(TalkSound.OPEN, TalkSound.CLOSE), played)
        played.clear()
        val reply = speak(pcm)
        runCurrent()
        val capture = listen(pcm)
        runCurrent()
        assertTrue(played.isEmpty())
        focus.lose()
        capture.await()
        reply.await()
        pcm.failed()
        assertTrue(played.isEmpty())
    }

    @Test
    fun onlyAPhoneAloneWithItsOwnEchoCancellerQualifies() {
        val phone = DuplexCapabilities(
            audioSettings = true, microphone = true, cancellers = listOf(UUID(1, 2)), modeFree = true,
            outputs = listOf(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_TELEPHONY),
        )
        val opened = object : LivePcm {
            override suspend fun permission() = MicAnswer.GRANTED
            override fun capture() = emptyFlow<ByteArray>()
            override suspend fun play(pcm24: Flow<ByteArray>) = Unit
            override fun close() = Unit
        }
        assertNotNull(duplexOrNull(null, { phone }) { opened })
        assertNull("turn-taking has nothing more to wait for", opened.released)
        val unsupported = listOf(
            phone.copy(audioSettings = false),
            phone.copy(microphone = false),
            phone.copy(cancellers = emptyList()),
            phone.copy(cancellers = listOf(DuplexCapabilities.AOSP_CANCELLER)),
            phone.copy(modeFree = false),
            phone.copy(outputs = listOf(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE)),
            phone.copy(outputs = phone.outputs + AudioDeviceInfo.TYPE_BLUETOOTH_A2DP),
            phone.copy(outputs = phone.outputs + AudioDeviceInfo.TYPE_REMOTE_SUBMIX),
            phone.copy(outputs = phone.outputs + AudioDeviceInfo.TYPE_WIRED_HEADSET),
        )
        for (each in unsupported) {
            assertNull("$each", duplexOrNull(null, { each }) { throw AssertionError("opened") })
        }
        assertNull(duplexOrNull(null, { throw SecurityException() }) { throw AssertionError("opened") })
        val car = CarAudioSeam({ emptyFlow() }, PcmFormat(16_000, 1), object : PcmSink {
            override fun begin(format: PcmFormat) = Unit
            override suspend fun write(chunk: ByteArray) = Unit
            override fun end() = Unit
            override fun abort() = Unit
        })
        assertNull(duplexOrNull(car, { throw AssertionError("asked the phone") }) { throw AssertionError("opened") })
    }
}
