// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.audio

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class LivePcmTest {
    private val focus = FakeFocus()
    private var allowed = true
    private var muted = false
    private val callbacks = mutableListOf<(Boolean) -> Unit>()
    private var requester: MicPermissionRequester? = MicPermissionRequester { callbacks.add(it) }
    private val events = mutableListOf<String>()
    private val written = mutableListOf<ByteArray>()
    private var onWrite: suspend () -> Unit = {}
    private val sink = object : PcmSink {
        override fun begin(format: PcmFormat) {
            assertEquals(PcmFormat(24_000, 1, 16), format)
            events.add("begin")
        }

        override suspend fun write(chunk: ByteArray) {
            written.add(chunk)
            onWrite()
        }

        override fun end() {
            events.add("end")
        }

        override fun abort() {
            events.add("abort")
        }
    }

    private fun TestScope.session(
        format: PcmFormat = PcmFormat(16_000, 1),
        output: LiveOutput? = null,
        source: () -> Flow<ByteArray> = { flow { awaitCancellation() } },
    ): LivePcm {
        val dispatcher = StandardTestDispatcher(testScheduler)
        return LivePcmSession(
            { allowed }, { requester }, focus,
            if (output == null) CarAudioSeam(source, format, sink) else null,
            { throw AssertionError("phone mic opened") }, { output ?: throw AssertionError("phone speaker opened") },
            dispatcher, dispatcher, muted = { muted },
        )
    }

    @Test
    fun coldAndPermissionCallbacksCannotArmOrReviveCapture() = runTest {
        allowed = false
        var opens = 0
        val pcm = session { opens++; flowOf(byteArrayOf(1, 2)) }
        val capture = pcm.capture()
        assertEquals(0, opens)
        assertTrue(callbacks.isEmpty())
        assertTrue(runCatching { capture.first() }.exceptionOrNull() is IOException)
        assertEquals(0, opens)
        assertTrue(callbacks.isEmpty())
        val old = async { pcm.permission() }
        testScheduler.runCurrent()
        old.cancelAndJoin()
        val next = async { pcm.permission() }
        testScheduler.runCurrent()
        callbacks.first()(true)
        assertFalse(next.isCompleted)
        callbacks.last()(false)
        callbacks.last()(true)
        assertEquals(MicAnswer.DENIED, next.await())
        requester = null
        assertEquals(MicAnswer.NEEDS_PHONE, pcm.permission())
        allowed = true
        assertEquals(MicAnswer.GRANTED, pcm.permission())
        assertEquals(0, opens)
        assertArrayEquals(byteArrayOf(1, 2), capture.first())
        assertEquals(1, opens)
        assertNull(focus.held)
        pcm.close()
        assertTrue(runCatching { capture.first() }.exceptionOrNull() is CancellationException)
        assertEquals(1, opens)
    }

    @Test
    fun promptFailureIsSanitizedAndMuteBlocksCarBeforeFocus() = runTest {
        val pcm = session { throw AssertionError("muted mic opened") }
        allowed = false
        requester = MicPermissionRequester { error("private") }
        val failure = runCatching { pcm.permission() }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertFalse(failure.toString().contains("private"))
        assertNull(failure?.cause)
        allowed = true
        muted = true
        assertTrue(runCatching { pcm.capture().collect() }.exceptionOrNull() is IOException)
        assertEquals(0, focus.requests)
    }

    @Test
    fun closeDuringStartReleasesWithoutWritingOrDraining() = runTest {
        lateinit var pcm: LivePcm
        pcm = session(output = object : LiveOutput {
            override fun start() = pcm.close()
            override suspend fun write(bytes: ByteArray) = throw AssertionError("write after close")
            override suspend fun drain() = throw AssertionError("drain after close")
            override fun release(drained: Boolean) {
                events.add("release $drained")
            }
        })
        assertTrue(runCatching { pcm.play(flowOf(ByteArray(2))) }.exceptionOrNull() is CancellationException)
        assertEquals(listOf("release false"), events)
        assertNull(focus.held)
    }

    @Test
    fun carDownmixAndRateConversionAreIndependentOfByteBoundaries() = runTest {
        // Three stereo frames at each extreme, followed by three with cancelling channels.
        val raw = ByteArray(36) { i ->
            val left = i % 4 < 2
            val sample = if (i < 12 || (i >= 24 && left)) -32768 else 32767
            (sample shr ((i % 2) * 8)).toByte()
        }
        val pcm = session(PcmFormat(48_000, 2)) { flow { raw.forEach { emit(byteArrayOf(it)) } } }
        val actual = pcm.capture().toList().fold(byteArrayOf()) { a, b -> a + b }
        assertArrayEquals(byteArrayOf(0, -128, -1, 127, 0, 0), actual)
        assertNull(focus.held)
        val frames = LiveFrames(PcmFormat(44_100, 1), 16_000)
        val packets = mutableListOf<ByteArray>()
        repeat(100) { frames.accept(ByteArray(882) { 0x11 }) { packets.add(it) } }
        frames.finish()
        assertEquals(32_000, packets.sumOf { it.size })
        assertTrue(packets.all { it.size <= 640 && it.all { b -> b == 0x11.toByte() } })
    }

    @Test
    fun invalidFormatAndCarFailureDoNotOpenPhoneOrLeakDetails() = runTest {
        val invalid = session(PcmFormat(16_000, 1, 8)) { throw AssertionError("invalid mic opened") }
        assertTrue(runCatching { invalid.capture().collect() }.exceptionOrNull() is IOException)
        assertEquals(0, focus.requests)
        val disconnected = session { flowOf(byteArrayOf()) }
        assertTrue(runCatching { disconnected.capture().collect() }.exceptionOrNull() is IOException)
        val pcm = session { flow { error("private") } }
        val failure = runCatching { pcm.capture().collect() }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertFalse(failure.toString().contains("private"))
        assertNull(failure?.cause)
        assertNull(focus.held)
    }

    @Test
    fun focusLossAndRevocationCloseEvenAnIdleCarAndOldCallbackCannotStopNextTurn() = runTest {
        var stops = 0
        val pcm = session {
            flow {
                try {
                    awaitCancellation()
                } finally {
                    stops++
                }
            }
        }
        val first = async { runCatching { pcm.capture().collect() }.exceptionOrNull() }
        testScheduler.runCurrent()
        assertEquals(FocusPurpose.CAPTURE, focus.held)
        val stale = checkNotNull(focus.onLoss)
        stale()
        assertTrue(first.await() is IOException)
        assertEquals(1, stops)
        assertNull(focus.held)
        val second = async { runCatching { pcm.capture().collect() }.exceptionOrNull() }
        testScheduler.runCurrent()
        stale()
        testScheduler.runCurrent()
        assertFalse(second.isCompleted)
        allowed = false
        assertTrue(second.await() is IOException)
        assertEquals(2, stops)
        assertNull(focus.held)
    }

    @Test
    fun carReplyReframesWithoutDroppingBytesAndAbortsOnTruncationOrFailure() = runTest {
        val pcm = session()
        val bytes = ByteArray(4800) { it.toByte() }
        pcm.play(flowOf(byteArrayOf(), bytes.copyOfRange(0, 1), bytes.copyOfRange(1, bytes.size)))
        assertTrue(written.all { it.size <= 960 && it.size % 2 == 0 })
        assertArrayEquals(bytes, written.fold(byteArrayOf()) { a, b -> a + b })
        assertEquals(listOf("begin", "end"), events)
        assertTrue(runCatching { pcm.play(flowOf(ByteArray(3))) }.exceptionOrNull() is IOException)
        onWrite = { error("private") }
        val failure = runCatching { pcm.play(flowOf(bytes)) }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertFalse(failure.toString().contains("private"))
        assertNull(failure?.cause)
        assertEquals(listOf("begin", "end", "begin", "abort", "begin", "abort"), events)
        assertNull(focus.held)
    }

    @Test
    fun closeCancelsBackpressuredWriteAndPendingPromptOnlyOnce() = runTest {
        val pcm = session()
        allowed = false
        val prompt = async { pcm.permission() }
        onWrite = { awaitCancellation() }
        var sent = 0
        val play = launch { pcm.play(flow { repeat(20) { sent++; emit(ByteArray(4000)) } }) }
        testScheduler.runCurrent()
        assertEquals(1, sent)
        assertEquals(1, written.size)
        assertEquals(FocusPurpose.SPEECH, focus.held)
        pcm.close()
        pcm.close()
        callbacks.single()(true)
        play.join()
        prompt.join()
        assertTrue(play.isCancelled && prompt.isCancelled)
        assertEquals(listOf("begin", "abort"), events)
        assertNull(focus.held)
    }

    @Test
    fun focusRefusalDoesNotBeginAndLossInterruptsAWaitingReply() = runTest {
        val pcm = session()
        focus.grant = false
        assertTrue(runCatching { pcm.play(flowOf(ByteArray(2))) }.exceptionOrNull() is IOException)
        assertTrue(events.isEmpty())
        focus.grant = true
        val play = async {
            runCatching { pcm.play(flow { emit(ByteArray(2)); awaitCancellation() }) }.exceptionOrNull()
        }
        testScheduler.runCurrent()
        focus.lose()
        assertTrue(play.await() is IOException)
        assertEquals(listOf("begin", "abort"), events)
        assertNull(focus.held)
    }

    @Test
    fun phoneReleaseFollowsDrainOrInterruptEvenWhenStartFails() = runTest {
        val drain = CompletableDeferred<Unit>()
        var refuse = true
        val pcm = session(output = object : LiveOutput {
            override fun start() {
                check(!refuse)
            }

            override suspend fun write(bytes: ByteArray) = Unit
            override suspend fun drain() {
                events.add("drain"); drain.await()
            }

            override fun release(drained: Boolean) {
                events.add("release $drained")
            }
        })
        assertTrue(runCatching { pcm.play(flowOf(ByteArray(2))) }.exceptionOrNull() is IOException)
        refuse = false
        val interrupted = launch { pcm.play(flowOf(ByteArray(2))) }
        testScheduler.runCurrent()
        assertEquals(listOf("release false", "drain"), events)
        interrupted.cancelAndJoin()
        assertNull(focus.held)
        val normal = launch { pcm.play(flowOf(ByteArray(2))) }
        testScheduler.runCurrent()
        assertFalse(normal.isCompleted)
        drain.complete(Unit)
        normal.join()
        assertEquals(listOf("release false", "drain", "release false", "drain", "release true"), events)
        assertNull(focus.held)
    }
}
