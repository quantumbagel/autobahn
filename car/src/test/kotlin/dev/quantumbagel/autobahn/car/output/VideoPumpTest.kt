// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.output

import dev.quantumbagel.autobahn.car.CarProjectionConfig
import dev.quantumbagel.autobahn.car.SimulatedUnit
import dev.quantumbagel.autobahn.car.throwawayPhone
import dev.quantumbagel.autobahn.headunit.FrameKind
import dev.quantumbagel.autobahn.headunit.HeadUnitFaults
import dev.quantumbagel.autobahn.headunit.SimulatedHeadUnit
import dev.quantumbagel.autobahn.link.MonotonicClock
import dev.quantumbagel.autobahn.link.geometry.Size
import dev.quantumbagel.autobahn.link.session.CarSession
import dev.quantumbagel.autobahn.link.session.VideoResult
import dev.quantumbagel.autobahn.link.state.LinkState
import dev.quantumbagel.autobahn.link.transport.MemoryLink
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * An encoder that fails mid-session, through a real session to the simulated head unit: replaced once with a fresh
 * configuration and keyframe, or ended with a typed reason. The encoder is a fake; no codec runs here.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(Parameterized::class)
class VideoPumpTest(private val unit: SimulatedUnit) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun units() = SimulatedUnit.parameters()
    }

    private val frame = Size(1920, 1080)

    /** Configuration, a keyframe, then a picture every 100 ms; [failAfter] pictures it does [failure]. */
    private inner class FakeEncoder(
        override val name: String,
        private val failAfter: Int = Int.MAX_VALUE,
        private val startsWithKeyframe: Boolean = true,
        private val failure: suspend () -> EncodedOutput? = { throw IllegalStateException("codec died") },
    ) : EncoderFeed {
        override val fps = 30
        private var n = -1
        override suspend fun next(): EncodedOutput? {
            val i = n++
            if (i == -1) return EncodedOutput(TestStreams.config(frame.width, frame.height), true, false, 0)
            if (i >= failAfter) return failure()
            delay(100)
            val key = if (startsWithKeyframe) i == 0 else i == 2
            return EncodedOutput(TestStreams.picture(key), false, key, i * 100_000L)
        }
    }

    private class Phone(val session: CarSession, val sim: SimulatedHeadUnit)

    private suspend fun TestScope.connected(): Phone {
        val clock = MonotonicClock { testScheduler.currentTime }
        val link = MemoryLink.pair()
        val sim = SimulatedHeadUnit(link.headUnit, unit.profile, HeadUnitFaults(), clock)
        val session = CarSession(link.phone, throwawayPhone("pump test"), CarProjectionConfig.DEFAULT_SESSION, clock)
        sim.start(backgroundScope)
        session.start(backgroundScope)
        withTimeout(30_000) { session.state.first { it is LinkState.Streaming && it.videoFocused } }
        return Phone(session, sim)
    }

    private fun TestScope.pump(sink: VideoSink, draws: () -> Long? = { null }) =
        VideoPump(frame, sink, { testScheduler.currentTime }, paceVideo = false, draws = draws)

    @Test
    fun aFailedEncoderIsReplacedAndTheCarGetsAConfigurationThenAKeyframe() = runTest {
        val phone = connected()
        val pump = pump(phone.session::offerVideo)
        val failures = ArrayList<EncoderStopped>()
        val job = launch { pump.run(FakeEncoder("first", failAfter = 5)) { failures += it!!; FakeEncoder("second") } }
        val seen = phone.sim.awaitRecord { it.videoFrames.size >= 8 }.frames.take(9).map { it.kind }

        val fresh = listOf(FrameKind.CONFIG, FrameKind.KEYFRAME, FrameKind.DELTA)
        assertEquals(fresh + List(3) { FrameKind.DELTA } + fresh, seen)
        assertEquals("codec died", 1, failures.count { it.encoder == "first" && "codec died" in it.detail })
        assertEquals(1, pump.rebuilds)
        assertEquals(1, pump.stats().encoderRebuilds)
        assertTrue("the session goes on", phone.session.state.value is LinkState.Streaming)
        job.cancelAndJoin()
        phone.session.stop()
    }

    @Test
    fun anotherEncoderOnRequestIsNoFailureHoweverOftenAndTheCarStartsOverWithEach() = runTest {
        val phone = connected()
        val pump = pump(phone.session::offerVideo)
        val asked = ArrayList<EncoderStopped?>()
        val job = launch { pump.run(FakeEncoder("0")) { asked += it; FakeEncoder("${asked.size}") } }
        repeat(3) { n ->
            phone.sim.awaitRecord { r -> r.videoFrames.count { it.kind == FrameKind.KEYFRAME } == n + 1 }
            delay(500)
            pump.replaceEncoder()
        }
        phone.sim.awaitRecord { r -> r.videoFrames.count { it.kind == FrameKind.KEYFRAME } == 4 }
        assertEquals("each replaced for no failure", listOf(null, null, null), asked)
        assertEquals("nothing counted as a repair", 0, pump.stats().encoderRebuilds)
        val kinds = phone.sim.record().frames.map { it.kind }
        kinds.forEachIndexed { i, k -> if (k == FrameKind.KEYFRAME) assertEquals(FrameKind.CONFIG, kinds[i - 1]) }
        assertTrue(phone.session.state.value is LinkState.Streaming)
        job.cancelAndJoin()
        phone.session.stop()
    }

    @Test
    fun aFailureRightAfterAReplacementOnRequestStillGetsItsRepair() = runTest {
        var built = 0
        val pump = pump({ _, _, _, _ -> VideoResult.Sent })
        val job = launch {
            pump.run(FakeEncoder("0")) { built++; FakeEncoder("$built", failAfter = if (built == 1) 2 else Int.MAX_VALUE) }
        }
        advanceTimeBy(1_000)
        pump.replaceEncoder()
        advanceTimeBy(5_000)
        assertEquals("replaced, then repaired", 2, built)
        assertEquals(1, pump.rebuilds)
        assertTrue(job.isActive)
        job.cancelAndJoin()
    }

    @Test
    fun aSecondFailureSoonAfterIsATypedEnd() = runTest {
        val phone = connected()
        var built = 0
        val end = runCatching {
            pump(phone.session::offerVideo).run(FakeEncoder("first", failAfter = 3)) {
                built++
                FakeEncoder("second", failAfter = 3)
            }
        }.exceptionOrNull()
        assertEquals("one replacement, not a loop", 1, built)
        val problem = OutputProblem.of(end!!, "ignored")
        assertEquals(OutputProblem.Kind.ENCODER_STOPPED, problem.kind)
        assertEquals("second", problem.encoder)
        phone.session.stop()
    }

    @Test
    fun aReplacementThatCannotBeMadeIsATypedEndNamingBothFailures() = runTest {
        val end = runCatching {
            pump({ _, _, _, _ -> VideoResult.Sent }).run(FakeEncoder("first", failAfter = 1)) {
                throw IllegalArgumentException("no encoder left")
            }
        }.exceptionOrNull()
        assertTrue("$end", end is EncoderStopped)
        assertTrue("codec died" in end!!.message!! && "no encoder left" in end.message!!)
    }

    @Test
    fun anEncoderThatRanForAWhileMayFailAgain() = runTest {
        var built = 0
        val pump = pump({ _, _, _, _ -> VideoResult.Sent })
        val long = (VideoPump.SETTLED_MILLIS / 100).toInt() + 1
        val end = runCatching {
            pump.run(FakeEncoder("0", failAfter = 1)) {
                built++
                FakeEncoder("$built", failAfter = if (built < 3) long else 1)
            }
        }.exceptionOrNull()
        assertEquals("two recovered, the third did not", 3, built)
        assertEquals("3", (end as EncoderStopped).encoder)
    }

    @Test
    fun aStreamThatEndsByItselfOrGoesQuietWhileTheScreenDrawsIsAFailureToo() = runTest {
        val ended = EncodedOutput(ByteArray(0), false, false, 0, endOfStream = true)
        var drawn = 0L
        val quiet: suspend () -> EncodedOutput? = { delay(20); drawn++; null }
        for ((what, how) in listOf<Pair<String, suspend () -> EncodedOutput?>>("ended" to { ended }, "no output" to quiet)) {
            val seen = CompletableDeferred<EncoderStopped>()
            val pump = pump({ _, _, _, _ -> VideoResult.Sent }, draws = { drawn })
            val job = launch { pump.run(FakeEncoder("first", 2, failure = how)) { seen.complete(it!!); FakeEncoder("second") } }
            assertTrue(what, what in withTimeout(20_000) { seen.await() }.detail)
            job.cancelAndJoin()
        }
    }

    @Test
    fun aStillOrHiddenScreenIsNotAStalledEncoder() = runTest {
        for (draws in listOf<() -> Long?>({ 7L }, { null })) {
            val pump = pump({ _, _, _, _ -> VideoResult.Sent }, draws)
            val job = launch { pump.run(FakeEncoder("e", 2, failure = { delay(20); null })) { throw AssertionError("rebuilt") } }
            advanceTimeBy(60_000)
            assertTrue(job.isActive)
            assertEquals(0, pump.rebuilds)
            job.cancelAndJoin()
        }
    }

    @Test
    fun picturesOfANewEncoderBeforeItsKeyframeAreNotSent() = runTest {
        val kinds = ArrayList<Pair<Boolean, Boolean>>() // config, key
        val pump = pump({ _, config, key, _ -> kinds += config to key; VideoResult.Sent })
        val job = launch { pump.run(FakeEncoder("first", 1)) { FakeEncoder("second", startsWithKeyframe = false) } }
        advanceTimeBy(1_000)
        job.cancelAndJoin()
        val second = kinds.drop(2)
        assertEquals("configuration, then the keyframe", listOf(true to false, false to true), second.take(2))
    }

    @Test
    fun aTeardownIsNeitherAFailureNorARebuild() = runTest {
        val pump = pump({ _, _, _, _ -> VideoResult.Sent })
        val job = async {
            pump.run(FakeEncoder("e", 1, failure = {
                // The codec is released under a pump that was cancelled and not waited for.
                try {
                    delay(Long.MAX_VALUE)
                    null
                } finally {
                    throw IllegalStateException("released")
                }
            })) { throw AssertionError("rebuilt") }
        }
        advanceTimeBy(1_000)
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
        assertEquals(0, pump.rebuilds)
    }

    @Test
    fun aStreamTheCarDidNotAskForIsRefusedNotRebuilt() = runTest {
        val wrong = object : EncoderFeed {
            override val name = "wrong"
            override val fps = 30
            override suspend fun next() = EncodedOutput(TestStreams.config(800, 480), true, false, 0)
        }
        try {
            pump({ _, _, _, _ -> fail("sent"); VideoResult.Sent }).run(wrong) { throw AssertionError("rebuilt") }
            fail("accepted")
        } catch (e: StreamRejected) {
            assertEquals(StreamProblem.Kind.WRONG_SIZE, e.problem.kind)
        }
    }

    @Test
    fun theEndOfTheSessionEndsThePumpQuietly() = runTest {
        val phone = connected()
        val pump = pump(phone.session::offerVideo)
        val job = async { pump.run(FakeEncoder("e")) { throw AssertionError("rebuilt") } }
        phone.sim.awaitRecord { it.videoFrames.size == 3 }
        phone.session.detached()
        withTimeout(5_000) { job.await() }
        assertFalse(job.isCancelled)
    }
}
