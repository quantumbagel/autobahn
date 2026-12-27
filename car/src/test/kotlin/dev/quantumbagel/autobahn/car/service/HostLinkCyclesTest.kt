// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.service

import dev.quantumbagel.autobahn.car.CarProjectionConfig
import dev.quantumbagel.autobahn.headunit.HeadUnitFaults
import dev.quantumbagel.autobahn.headunit.HeadUnitProfile
import dev.quantumbagel.autobahn.headunit.SimulatedHeadUnit
import dev.quantumbagel.autobahn.link.MonotonicClock
import dev.quantumbagel.autobahn.link.secure.IdentityImporter
import dev.quantumbagel.autobahn.link.secure.IdentityResult
import dev.quantumbagel.autobahn.link.secure.ProjectionIdentity
import dev.quantumbagel.autobahn.link.state.AccessoryPort
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import dev.quantumbagel.autobahn.link.state.LinkState
import dev.quantumbagel.autobahn.link.state.ReconnectPolicy
import dev.quantumbagel.autobahn.link.testing.TestingOnly
import dev.quantumbagel.autobahn.link.testing.ThrowawayIdentity
import dev.quantumbagel.autobahn.link.transport.LinkTransport
import dev.quantumbagel.autobahn.link.transport.MemoryLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import dev.quantumbagel.autobahn.car.SimulatedUnit

/**
 * The host's car link ([hostLinkController]) over real sessions and a simulated head unit, in virtual time: 40
 * connect, stream, end cycles leave exactly the coroutines an idle controller has, while liveness keeps arriving in
 * every session. Before the fix the host followed each session's `messagesReceived` with `collectLatest`: four
 * coroutines at idle (the collector and `collectLatest`'s own three) and one more after every cycle, collecting the
 * ended session and holding it until the next attach (5 idle, 6 after each of the 40 cycles: constant, not growing).
 */
@OptIn(ExperimentalCoroutinesApi::class, TestingOnly::class)
@RunWith(Parameterized::class)
class HostLinkCyclesTest(private val unit: SimulatedUnit) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun units() = SimulatedUnit.parameters()
    }

    private fun count(j: Job): Int = j.children.sumOf { 1 + count(it) }

    private val phone: ProjectionIdentity by lazy {
        val g = ThrowawayIdentity.generate(commonName = "Autobahn host link test (not for cars)")
        (IdentityImporter().fromPem(g.certificatePem(), g.privateKeyPem()) as IdentityResult.Ok).identity
    }

    private class Port(
        private val simScope: CoroutineScope,
        private val clock: MonotonicClock,
        private val profile: HeadUnitProfile,
    ) : AccessoryPort {
        val sims = ArrayList<SimulatedHeadUnit>()
        val simJobs = ArrayList<Job>()
        override suspend fun requestPermission(): Boolean = true
        override suspend fun open(): LinkTransport {
            val link = MemoryLink.pair()
            val sim = SimulatedHeadUnit(link.headUnit, profile, HeadUnitFaults(), clock)
            sims += sim
            simJobs += sim.start(simScope)
            return link.phone
        }
    }

    @Test
    fun fortyReconnectCyclesLeaveOnlyTheIdleControllersCoroutinesAndLivenessFlowsInEach() = runTest {
        val clock = MonotonicClock { testScheduler.currentTime }
        val hostJob = Job()
        val hostScope = CoroutineScope(coroutineContext + hostJob)
        val port = Port(CoroutineScope(coroutineContext + Job()), clock, unit.profile)
        val signals = LinkSignals()
        val heard = ArrayList<Long>()
        backgroundScope.launch { signals.heard.collect { heard += it } }

        val link = hostLinkController(
            hostScope, port, { phone }, CarProjectionConfig.DEFAULT_SESSION, clock, ReconnectPolicy.NONE, signals,
        )
        runCurrent()
        val idle = count(hostJob)

        val after = ArrayList<Int>()
        for (cycle in 1..40) {
            link.accessoryAttached(permitted = true)
            withTimeout(30_000) { link.state.first { it is LinkState.Streaming } }
            val heardBefore = heard.size
            advanceTimeBy(2_000) // an idle link: only the 0.5 s keepalive's answers are heard
            runCurrent()
            assertTrue(
                "cycle $cycle: liveness while streaming (${heard.size - heardBefore})",
                heard.size - heardBefore >= 3
            )

            if (cycle % 2 == 0) link.stop() else port.sims.last().unplug()
            val end = withTimeout(10_000) { link.state.first { it is LinkState.Ended } } as LinkState.Ended
            assertTrue(
                "cycle $cycle: ${end.diagnosis.code}",
                end.diagnosis.code in setOf(
                    DiagnosisCode.STOPPED_BY_USER,
                    DiagnosisCode.DETACHED,
                    DiagnosisCode.HEAD_UNIT_ENDED
                ),
            )
            withTimeout(5_000) { port.simJobs.last().join() }
            runCurrent()
            after += count(hostJob)

            val quiet = heard.size
            advanceTimeBy(5_000)
            runCurrent()
            assertEquals("cycle $cycle: nothing heard once the session ended", quiet, heard.size)
        }
        assertEquals("after cycles 1..40 (idle $idle): $after", List(40) { idle }, after)
        assertEquals("an idle controller runs its own loop only", 1, idle)
        link.close()
        hostJob.cancel()
    }
}
