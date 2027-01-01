// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.car.audio.MicFrame
import dev.quantumbagel.autobahn.car.output.CarOutputOptions
import dev.quantumbagel.autobahn.car.output.CarResources
import dev.quantumbagel.autobahn.car.output.OutputStep
import dev.quantumbagel.autobahn.car.output.StartupMode
import dev.quantumbagel.autobahn.headunit.HeadUnitFaults
import dev.quantumbagel.autobahn.headunit.HeadUnitProfile
import dev.quantumbagel.autobahn.headunit.SimStage
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import dev.quantumbagel.autobahn.link.transport.LinkTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference

/** Simulated receiver, in-memory link, emulator: reconnects, detach during startup, Stop with a blocked write. */
@RunWith(AndroidJUnit4::class)
class LifecycleTest {
    private companion object {
        const val TAG = "LifecycleTest"
    }

    @Test
    fun tenConnectStreamEndReconnectCyclesLeakNothing() = runBlocking {
        Harness(HeadUnitProfile.WIDE).use { h ->
            h.awaitIdleHost()
            val baseline = h.host.liveCoroutines
            for (cycle in 1..10) {
                h.connectAndStream()
                val frames = CopyOnWriteArrayList<MicFrame>()
                val mic = h.scope.launch { h.host.openMicrophone().collect { frames += it } }
                eventually(what = "mic open at the receiver") { h.sim.record().microphoneOpen }
                h.sim.injectMicrophone(ByteArray(640) { cycle.toByte() })
                eventually(what = "mic frame") { frames.isNotEmpty() }
                val (cx, cy) = h.counterCentre
                h.sim.tapFrame(cx, cy)
                eventually(what = "tap $cycle") { h.counter.count.intValue == cycle }

                val sim = h.sim
                val code = if (cycle % 2 == 0) {
                    h.bench.stop()
                    h.awaitEnded()
                } else {
                    h.bench.unplug()
                    h.awaitEnded()
                }
                assertEquals(
                    "cycle $cycle",
                    if (cycle % 2 == 0) DiagnosisCode.STOPPED_BY_USER else DiagnosisCode.DETACHED,
                    code,
                )
                mic.join()
                if (cycle % 2 == 0) assertFalse("receiver told the mic closed", sim.record().microphoneOpen)
                assertFalse(h.host.currentSession!!.microphoneOpen.value)
                h.assertReleased()
                assertTrue(h.host.state.value.lastTeardown!!.clean)
                runCatching { eventually { h.host.liveCoroutines <= baseline } }.onFailure {
                    throw AssertionError(
                        "cycle $cycle: coroutines not back to $baseline (now ${h.host.liveCoroutines}): " +
                                h.host.liveCoroutineNames().joinToString("; ") { n -> n.trim() },
                    )
                }
            }
            assertEquals(10, h.host.state.value.generation)
            h.assertSurfaceOrdered(10)
        }
    }

    /**
     * A leak grows with the number of cycles; a long-lived collector of the host does not. 40 cycles, the count read after
     * every teardown (once it has stopped falling) and compared at cycles 10, 20 and 40 with the idle host's own count.
     */
    @Test
    fun fortyCyclesDoNotGrowTheCoroutineCount() = runBlocking {
        Harness(HeadUnitProfile.WIDE).use { h ->
            h.awaitIdleHost()
            val baseline = h.host.liveCoroutines
            val baselineNames = h.host.liveCoroutineNames()
            val after = ArrayList<Int>()
            for (cycle in 1..40) {
                h.connectAndStream()
                val (cx, cy) = h.counterCentre
                h.sim.tapFrame(cx, cy)
                eventually(what = "tap $cycle") { h.counter.count.intValue == cycle }
                if (cycle % 2 == 0) h.bench.stop() else h.bench.unplug()
                h.awaitEnded()
                h.assertReleased()
                // Wait for the count to reach the baseline, but not past a few seconds: the count is what is measured.
                runCatching { eventually(3_000) { h.host.liveCoroutines <= baseline } }
                after += h.host.liveCoroutines
                if (cycle in setOf(1, 10, 20, 40)) {
                    Log.i(TAG, "cycle $cycle: ${h.host.liveCoroutines} coroutines (baseline $baseline)")
                    h.host.liveCoroutineNames().forEach { Log.i(TAG, "cycle $cycle:   $it") }
                }
            }
            Log.i(TAG, "baseline $baseline: $baselineNames")
            Log.i(TAG, "after each cycle: $after")
            // What is measured is growth. The count after a session may sit one above the count before the first one
            // (the host's car-screen watcher keeps following the last, ended session until the next begins: seen on a
            // tablet as 8 after every one of the 40 cycles against 7 before the first); it must never climb.
            val steady = after[0]
            assertTrue("after the first cycle: $steady against $baseline before it", steady <= baseline + 1)
            assertEquals("cycle 10", steady, after[9])
            assertEquals("cycle 20", steady, after[19])
            assertEquals("cycle 40", steady, after[39])
            assertEquals("every cycle: $after", List(40) { steady }, after)
            assertEquals("the same coroutines as when idle", baselineNames, h.host.liveCoroutineNames())
        }
    }

    @Test
    fun detachAtEveryLinkStageEndsCleanly() = runBlocking {
        Harness(HeadUnitProfile.WIDE).use { h ->
            for (stage in listOf(
                SimStage.VERSION,
                SimStage.HANDSHAKE,
                SimStage.AUTH,
                SimStage.DISCOVERY,
                SimStage.CHANNELS,
                SimStage.DISPLAY
            )) {
                h.bench.faults = HeadUnitFaults(silentFrom = stage)
                h.bench.connect()
                // The simulator labels a stage as soon as it sees its first message, even while silent, so wait for
                // "at or past": the phone itself is stuck at the stage the simulator went silent in.
                eventually(what = "simulator at $stage") {
                    val s = h.bench.sim?.record()?.stage
                    s != null && s.ordinal >= stage.ordinal
                }
                kotlinx.coroutines.delay(150)
                h.bench.unplug()
                assertEquals("at $stage", DiagnosisCode.DETACHED, h.awaitEnded())
                h.assertReleased()
                h.assertSurfaceOrdered(h.host.state.value.generation)
            }
        }
    }

    @Test
    fun detachAtEveryOutputStartupStepEndsCleanly() = runBlocking {
        for (mode in StartupMode.entries) {
            val steps =
                OutputStep.entries.filter { mode == StartupMode.CONCURRENT || it != OutputStep.SURFACE_ATTACHED }
            val target = AtomicReference<OutputStep?>(null)
            val reached = AtomicReference(CompletableDeferred<Unit>())
            val release = AtomicReference(CompletableDeferred<Unit>())
            val options = CarOutputOptions(startupMode = mode, stepObserver = { s ->
                if (s == target.get()) {
                    reached.get().complete(Unit)
                    release.get().await()
                }
            })
            Harness(HeadUnitProfile.WIDE, options = options).use { h ->
                for (step in steps) {
                    reached.set(CompletableDeferred())
                    release.set(CompletableDeferred())
                    target.set(step)
                    h.bench.connect()
                    kotlinx.coroutines.withTimeout(20_000) { reached.get().await() }
                    h.bench.unplug()
                    assertEquals("$mode $step", DiagnosisCode.DETACHED, h.awaitEnded())
                    release.get().complete(Unit)
                    h.assertReleased()
                    h.assertSurfaceOrdered(h.host.state.value.generation)
                    target.set(null)
                }
            }
        }
    }

    @Test
    fun stopWhileAVideoWriteIsBlockedStillEndsAndReleases() = runBlocking {
        val transport = AtomicReference<BlockingTransport?>(null)
        val wrap: (LinkTransport) -> LinkTransport = { t -> BlockingTransport(t).also { transport.set(it) } }
        Harness(HeadUnitProfile.WIDE, wrap = wrap).use { h ->
            h.connectAndStream()
            val bt = transport.get()!!
            bt.blockWrites = true
            val (cx, cy) = h.counterCentre
            h.sim.tapFrame(cx, cy)
            eventually(what = "a blocked write") { bt.blockedWrites.get() > 0 }
            val t0 = System.currentTimeMillis()
            h.bench.stop()
            assertEquals(DiagnosisCode.STOPPED_BY_USER, h.awaitEnded(timeoutMs = 10_000))
            val took = System.currentTimeMillis() - t0
            assertTrue("stop took $took ms", took < 8_000)
            h.assertReleased()
            assertEquals(0, CarResources.videoPumps.get())
            h.assertSurfaceOrdered(1)
        }
    }
}
