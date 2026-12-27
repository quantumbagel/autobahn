// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.service

import dev.quantumbagel.autobahn.car.output.OutputParts
import dev.quantumbagel.autobahn.car.output.OutputPlatform
import dev.quantumbagel.autobahn.car.output.OutputStep
import dev.quantumbagel.autobahn.car.output.StartupMode
import dev.quantumbagel.autobahn.car.output.runOutputStartup
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The car picture of a fake session: the real startup sequencing ([runOutputStartup]), the real [Teardown] and the real
 * [SessionSurface] / [SurfaceLifecycle], over fake encoder, display and presentation that cut the order and ownership
 * rules a real platform enforces: a presentation needs its display, a display renders into the encoder's surface, and the
 * pump uses the encoder. Each platform call allocates **between two suspension points**, so a cancellation lands both
 * before and after an allocation.
 */
private class FakeOutput(val mode: StartupMode, private val observer: suspend (OutputStep) -> Unit = {}) :
    OutputParts, OutputPlatform {
    val violations = ArrayList<String>()
    var encoderAlive = false
    var displayAlive = false
    var presentationShowing = false
    var pumpRunning = false
    private var startJob: Job? = null

    val allReleased: Boolean get() = !encoderAlive && !displayAlive && !presentationShowing && !pumpRunning

    fun launch(scope: CoroutineScope, surface: SessionSurface, onFailure: (Throwable) -> Unit = {}): Job {
        val job = scope.launch {
            try {
                runOutputStartup(mode, this@FakeOutput, observer)
                pumpRunning = true
                surface.shown()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                onFailure(e)
            }
        }
        startJob = job
        return job
    }

    override suspend fun createEncoder() {
        yield(); encoderAlive = true; yield()
    }

    override suspend fun createDisplay(withEncoderSurface: Boolean) {
        if (withEncoderSurface && !encoderAlive) violations += "display created on a surface that does not exist"
        yield(); displayAlive = true; yield()
    }

    override suspend fun showPresentation() {
        if (!displayAlive) violations += "presentation shown without a display"
        yield(); presentationShowing = true; yield()
    }

    override suspend fun attachSurface() {
        if (!encoderAlive || !displayAlive) violations += "surface attached without both ends"
        yield()
    }

    override suspend fun cancelStartup() {
        startJob?.cancelAndJoin()
    }

    override suspend fun stopPump() {
        pumpRunning = false
    }

    override suspend fun dismissPresentation() {
        if (pumpRunning) violations += "presentation dismissed while the pump still ran"
        presentationShowing = false
    }

    override suspend fun releaseDisplay() {
        if (presentationShowing) violations += "display released under a showing presentation"
        displayAlive = false
    }

    override suspend fun releaseEncoder() {
        if (pumpRunning) violations += "encoder released while the pump dequeues"
        if (displayAlive) violations += "encoder released while the display renders into it"
        encoderAlive = false
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class SurfaceLifecycleTest {
    private class Recorder(scope: TestScope, lifecycle: SurfaceLifecycle, atReleased: () -> Boolean) {
        val events = ArrayList<SurfaceEvent>()
        val resourcesFreeWhenReleased = ArrayList<Boolean>()

        init {
            scope.backgroundScope.launch(UnconfinedTestDispatcher(scope.testScheduler)) {
                lifecycle.events.collect {
                    events += it
                    if (it.phase == SurfacePhase.RELEASED) resourcesFreeWhenReleased += atReleased()
                }
            }
        }

        fun phases(generation: Int = 1) = events.filter { it.generation == generation }.map { it.phase }
    }

    private fun steps(mode: StartupMode): List<OutputStep> = OutputStep.entries.filter {
        it != OutputStep.FIRST_FRAME && (mode == StartupMode.CONCURRENT || it != OutputStep.SURFACE_ATTACHED)
    }

    private enum class Order { SESSION_ENDS_FIRST, TEARDOWN_FIRST }

    private suspend fun TestScope.detachAt(mode: StartupMode, stage: OutputStep, order: Order) {
        val label = "$mode at $stage, $order"
        val reached = CompletableDeferred<Unit>()
        val out = FakeOutput(mode) { s ->
            if (s == stage) {
                reached.complete(Unit); awaitCancellation()
            }
        }
        val lifecycle = SurfaceLifecycle()
        val rec = Recorder(this, lifecycle) { out.allReleased }
        val surface = SessionSurface(1, lifecycle)
        surface.teardown.addOutput(out)
        surface.begin()
        out.launch(backgroundScope, surface)
        reached.await()
        assertEquals("$label: nothing released while starting", listOf(SurfacePhase.STARTING), rec.phases())

        when (order) {
            Order.SESSION_ENDS_FIRST -> {
                lifecycle.sessionEnded(1)
                assertEquals("$label: the picture is not released yet", listOf(SurfacePhase.STARTING), rec.phases())
                surface.release()
            }

            Order.TEARDOWN_FIRST -> {
                surface.release()
                assertEquals(
                    "$label: the session has not ended yet",
                    listOf(SurfacePhase.STARTING, SurfacePhase.RELEASING),
                    rec.phases()
                )
                lifecycle.sessionEnded(1)
            }
        }
        runCurrent()

        assertEquals(label, listOf(SurfacePhase.STARTING, SurfacePhase.RELEASING, SurfacePhase.RELEASED), rec.phases())
        assertEquals("$label: ${out.violations}", emptyList<String>(), out.violations)
        assertTrue("$label: everything released", out.allReleased)
        assertEquals(
            "$label: RELEASED published only when every resource was free",
            listOf(true),
            rec.resourcesFreeWhenReleased
        )
        assertEquals(SurfaceStatus(1, SurfacePhase.RELEASED, 3), lifecycle.status.value)
    }

    @Test
    fun detachDuringEveryStartupStageReleasesOnceAndOnlyAfterTeardownWhicheverEndsFirst() = runTest {
        for (mode in StartupMode.entries) for (stage in steps(mode)) for (order in Order.entries) detachAt(
            mode,
            stage,
            order
        )
    }

    @Test
    fun aSessionDetachedWhileShowingPassesThroughShowingThenReleasesOnce() = runTest {
        for (mode in StartupMode.entries) {
            val out = FakeOutput(mode)
            val lifecycle = SurfaceLifecycle()
            val rec = Recorder(this, lifecycle) { out.allReleased }
            val surface = SessionSurface(1, lifecycle)
            surface.teardown.addOutput(out)
            surface.begin()
            out.launch(backgroundScope, surface).join()
            assertEquals(listOf(SurfacePhase.STARTING, SurfacePhase.SHOWING), rec.phases())
            assertTrue(out.pumpRunning && out.presentationShowing)

            lifecycle.sessionEnded(1)
            val report = surface.release()
            assertTrue(report.clean)
            assertEquals(
                listOf(SurfacePhase.STARTING, SurfacePhase.SHOWING, SurfacePhase.RELEASING, SurfacePhase.RELEASED),
                rec.phases(),
            )
            assertEquals(emptyList<String>(), out.violations)
            assertTrue(out.allReleased)
            assertEquals(listOf(true), rec.resourcesFreeWhenReleased)
            rec.events.clear()
            lifecycle.status.value.let { assertTrue(it.isReleased && !it.isUp) }
        }
    }

    @Test
    fun aStartupFailureStillEndsInReleasedOnce() = runTest {
        for (failAt in listOf(OutputStep.ENCODER_READY, OutputStep.DISPLAY_CREATED, OutputStep.PRESENTATION_SHOWN)) {
            val out = FakeOutput(StartupMode.SERIAL) { s -> if (s == failAt) error("platform refused at $s") }
            val lifecycle = SurfaceLifecycle()
            val rec = Recorder(this, lifecycle) { out.allReleased }
            val surface = SessionSurface(1, lifecycle)
            surface.teardown.addOutput(out)
            surface.begin()
            var failure: Throwable? = null
            out.launch(backgroundScope, surface) { failure = it }.join()
            assertTrue("$failAt: the host is told", failure?.message?.contains("refused") == true)
            assertEquals("never showing", listOf(SurfacePhase.STARTING), rec.phases())
            assertTrue("the half-built picture is still up", lifecycle.status.value.isUp)

            // The host answers a failure with Stop: the session ends, then everything is released.
            lifecycle.sessionEnded(1)
            surface.release()
            assertEquals(
                failAt.name,
                listOf(SurfacePhase.STARTING, SurfacePhase.RELEASING, SurfacePhase.RELEASED),
                rec.phases()
            )
            assertEquals(emptyList<String>(), out.violations)
            assertTrue(out.allReleased)
            assertEquals(listOf(true), rec.resourcesFreeWhenReleased)
        }
    }

    @Test
    fun aFailingReleaseStepIsReportedAndStillEndsInReleasedOnce() = runTest {
        val lifecycle = SurfaceLifecycle()
        val rec = Recorder(this, lifecycle) { true }
        val surface = SessionSurface(4, lifecycle)
        surface.teardown.add(TeardownStep.PRESENTATION) { error("the window is already gone") }
        surface.teardown.add(TeardownStep.ENCODER) { }
        surface.begin()
        surface.shown()
        val report = surface.release()
        assertFalse(report.clean)
        lifecycle.sessionEnded(4)
        assertEquals(
            listOf(SurfacePhase.STARTING, SurfacePhase.SHOWING, SurfacePhase.RELEASING, SurfacePhase.RELEASED),
            rec.phases(4),
        )
    }

    @Test
    fun releasedWaitsForARunningTeardownEvenWhenTheSessionEndedLongAgo() = runTest {
        val lifecycle = SurfaceLifecycle()
        val rec = Recorder(this, lifecycle) { true }
        val gate = CompletableDeferred<Unit>()
        val surface = SessionSurface(1, lifecycle)
        surface.teardown.add(TeardownStep.ENCODER) { gate.await() }
        surface.begin()
        surface.shown()
        lifecycle.sessionEnded(1)
        val release = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { surface.release() }
        assertEquals(
            "the encoder is still being released",
            listOf(SurfacePhase.STARTING, SurfacePhase.SHOWING, SurfacePhase.RELEASING),
            rec.phases()
        )
        assertTrue(lifecycle.status.value.isUp)
        gate.complete(Unit)
        release.join()
        assertEquals(SurfacePhase.RELEASED, rec.phases().last())
        assertEquals(1, rec.phases().count { it == SurfacePhase.RELEASED })
    }

    @Test
    fun aSessionThatNeverBuiltAPictureIsReleasedOnceWhenItEnds() = runTest {
        val lifecycle = SurfaceLifecycle()
        val rec = Recorder(this, lifecycle) { true }
        assertEquals(SurfaceStatus(), lifecycle.status.value)
        assertFalse(lifecycle.status.value.isUp)

        lifecycle.sessionEnded(1)
        lifecycle.sessionEnded(1)
        assertEquals(listOf(SurfaceEvent(1, SurfacePhase.RELEASED)), rec.events)
        assertEquals(SurfaceStatus(1, SurfacePhase.RELEASED, 1), lifecycle.status.value)
    }

    @Test
    fun repeatedAndLateCallsNeverRepeatOrReorderAnEvent() = runTest {
        val lifecycle = SurfaceLifecycle()
        val rec = Recorder(this, lifecycle) { true }
        val surface = SessionSurface(1, lifecycle)
        surface.begin()
        surface.begin()
        surface.shown()
        surface.shown()
        surface.release()
        surface.release()
        surface.shown() // too late: teardown began
        lifecycle.sessionEnded(1)
        lifecycle.sessionEnded(1)
        surface.begin() // too late: released
        lifecycle.tornDown(1)
        assertEquals(
            listOf(SurfacePhase.STARTING, SurfacePhase.SHOWING, SurfacePhase.RELEASING, SurfacePhase.RELEASED),
            rec.phases(),
        )
        assertEquals(4L, lifecycle.status.value.sequence)
        lifecycle.sessionEnded(0) // no session at all
        assertEquals(4, rec.events.size)
    }

    @Test
    fun sessionsFollowOneAnotherEachWithItsOwnOrderedPhases() = runTest {
        val lifecycle = SurfaceLifecycle()
        val rec = Recorder(this, lifecycle) { true }

        // 1: a full picture, ended by a Stop.
        SessionSurface(1, lifecycle).also {
            it.begin(); it.shown(); lifecycle.sessionEnded(1); it.release()
        }
        // 2: ended before any video (a refused negotiation).
        lifecycle.sessionEnded(2)
        // 3: a picture that was still starting when the cable was pulled.
        SessionSurface(3, lifecycle).also {
            it.begin(); it.release(); lifecycle.sessionEnded(3)
        }

        assertEquals(
            listOf(
                SurfaceEvent(1, SurfacePhase.STARTING), SurfaceEvent(1, SurfacePhase.SHOWING),
                SurfaceEvent(1, SurfacePhase.RELEASING), SurfaceEvent(1, SurfacePhase.RELEASED),
                SurfaceEvent(2, SurfacePhase.RELEASED),
                SurfaceEvent(3, SurfacePhase.STARTING), SurfaceEvent(3, SurfacePhase.RELEASING),
                SurfaceEvent(3, SurfacePhase.RELEASED),
            ),
            rec.events,
        )
        assertEquals(1, rec.events.count { it.generation == 1 && it.phase == SurfacePhase.RELEASED })
        assertEquals(8L, lifecycle.status.value.sequence)
    }

    @Test
    fun theStatusIsUpExactlyFromStartingUntilReleased() = runTest {
        val lifecycle = SurfaceLifecycle()
        val surface = SessionSurface(1, lifecycle)
        val up = ArrayList<Boolean>()
        up += lifecycle.status.value.isUp
        surface.begin(); up += lifecycle.status.value.isUp
        surface.shown(); up += lifecycle.status.value.isUp
        lifecycle.sessionEnded(1); up += lifecycle.status.value.isUp
        surface.release(); up += lifecycle.status.value.isUp
        assertEquals(listOf(false, true, true, true, false), up)
    }

    @Test
    fun theAlsoPublishToHookSeesTheSameOrderedEvents() = runTest {
        val mirrored = ArrayList<SurfaceEvent>()
        val lifecycle = SurfaceLifecycle { mirrored += it }
        val rec = Recorder(this, lifecycle) { true }
        SessionSurface(1, lifecycle).also { it.begin(); it.shown(); lifecycle.sessionEnded(1); it.release() }
        assertEquals(rec.events, mirrored)
    }
}
