// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.service

import dev.quantumbagel.autobahn.car.CarProjectionConfig
import dev.quantumbagel.autobahn.headunit.HeadUnitFaults
import dev.quantumbagel.autobahn.headunit.SimulatedHeadUnit
import dev.quantumbagel.autobahn.link.MonotonicClock
import dev.quantumbagel.autobahn.link.message.SensorBatch
import dev.quantumbagel.autobahn.link.secure.IdentityImporter
import dev.quantumbagel.autobahn.link.secure.IdentityResult
import dev.quantumbagel.autobahn.link.secure.ProjectionIdentity
import dev.quantumbagel.autobahn.link.state.AccessoryPort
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
 * Through the host's link ([hostLinkController]) and a simulated head unit: link liveness keeps ticking on the 0.5 s
 * keepalive's answers while car-data liveness stays silent, until the car actually sends sensor data.
 */
@OptIn(ExperimentalCoroutinesApi::class, TestingOnly::class)
@RunWith(Parameterized::class)
class CarDataLivenessTest(private val unit: SimulatedUnit) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun units() = SimulatedUnit.parameters()
    }

    private val phone: ProjectionIdentity by lazy {
        val g = ThrowawayIdentity.generate(commonName = "Autobahn car-data liveness test (not for cars)")
        (IdentityImporter().fromPem(g.certificatePem(), g.privateKeyPem()) as IdentityResult.Ok).identity
    }

    @Test
    fun pingsKeepLinkLivenessTickingWhileCarDataIsSilent() = runTest {
        val clock = MonotonicClock { testScheduler.currentTime }
        var sim: SimulatedHeadUnit? = null
        val port = object : AccessoryPort {
            override suspend fun requestPermission(): Boolean = true
            override suspend fun open(): LinkTransport {
                val link = MemoryLink.pair()
                sim = SimulatedHeadUnit(link.headUnit, unit.profile, HeadUnitFaults(), clock).also {
                    it.start(backgroundScope)
                }
                return link.phone
            }
        }
        val signals = LinkSignals()
        val heard = ArrayList<Long>()
        val carData = ArrayList<Long>()
        backgroundScope.launch { signals.heard.collect { heard += it } }
        backgroundScope.launch { signals.carDataHeard.collect { carData += it } }
        val hostScope = CoroutineScope(coroutineContext + Job())
        val link = hostLinkController(
            hostScope, port, { phone }, CarProjectionConfig.DEFAULT_SESSION, clock, ReconnectPolicy.NONE, signals,
        )
        link.accessoryAttached(permitted = true)
        withTimeout(30_000) { link.state.first { it is LinkState.Streaming } }
        advanceTimeBy(1_000)
        runCurrent()
        val heardBefore = heard.size

        advanceTimeBy(5_000)
        runCurrent()
        assertTrue("link liveness on pings: ${heard.size - heardBefore}", heard.size - heardBefore >= 8)
        assertEquals("car-data liveness silent: no sensor data was sent", emptyList<Long>(), carData)

        assertEquals("no car data yet", null, signals.lastCarDataAtMs.value)
        val heardAt = signals.lastHeardAtMs.value!!
        assertTrue("link receipt time is the session's (${testScheduler.currentTime} now): $heardAt", heardAt <= testScheduler.currentTime && heardAt >= testScheduler.currentTime - 1_000)

        val sentAt = testScheduler.currentTime
        sim!!.sendSensors(SensorBatch(speedE3 = listOf(50_000)))
        advanceTimeBy(100)
        runCurrent()
        assertEquals(listOf(1L), carData)
        assertEquals("car-data receipt time on the session's clock", sentAt, signals.lastCarDataAtMs.value)

        link.stop()
        withTimeout(10_000) { link.state.first { it is LinkState.Ended } }
        hostScope.coroutineContext[Job]!!.cancel()
    }
}
