// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.input

import dev.quantumbagel.autobahn.car.CarProjectionConfig
import dev.quantumbagel.autobahn.car.SimulatedUnit
import dev.quantumbagel.autobahn.car.service.LinkSignals
import dev.quantumbagel.autobahn.car.service.hostLinkController
import dev.quantumbagel.autobahn.car.throwawayPhone
import dev.quantumbagel.autobahn.headunit.HeadUnitFaults
import dev.quantumbagel.autobahn.headunit.SimulatedHeadUnit
import dev.quantumbagel.autobahn.link.MonotonicClock
import dev.quantumbagel.autobahn.link.message.KeyCode
import dev.quantumbagel.autobahn.link.session.CarEvent
import dev.quantumbagel.autobahn.link.state.AccessoryPort
import dev.quantumbagel.autobahn.link.state.LinkState
import dev.quantumbagel.autobahn.link.state.ReconnectPolicy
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
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * The car's keys through a real session and the host's [KeyRouter], against both simulated behaviours: the bench-like
 * unit sends each key as a press and a release, the real-shaped one sends Talk as a press with no release (as the
 * earlier project's car did). Talk and Back must act exactly once per press either way. Simulated, virtual time.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(Parameterized::class)
class CarKeysOverSimulatorTest(private val unit: SimulatedUnit) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun units() = SimulatedUnit.parameters()
    }

    @Test
    fun talkAndBackActOncePerPressWithOrWithoutARelease() = runTest {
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
        val hostScope = CoroutineScope(coroutineContext + Job())
        val phone = throwawayPhone("Autobahn key test")
        val link = hostLinkController(
            hostScope, port, { phone }, CarProjectionConfig.DEFAULT_SESSION, clock,
            ReconnectPolicy.NONE, LinkSignals(),
        )
        val router = KeyRouter(clock::nowMillis)
        val actions = ArrayList<KeyAction>()
        backgroundScope.launch {
            link.events.collect { e -> if (e is CarEvent.Key) router.route(e)?.let { actions += it } }
        }
        link.accessoryAttached(permitted = true)
        withTimeout(30_000) { link.state.first { it is LinkState.Streaming && it.videoFocused } }

        repeat(3) {
            sim!!.key(KeyCode.SEARCH)
            advanceTimeBy(2_000)
        }
        sim!!.key(KeyCode.BACK)
        advanceTimeBy(2_000)
        val offered = unit.profile.keycodes.filter { MediaKey.of(it) != null }
        assertEquals("every playback key the car offers is bound", offered, offered.filter { it in sim!!.record().boundKeys!! })
        for (code in offered) {
            sim!!.key(code)
            sim!!.keyDownOnly(code) // a second press, whose release never comes
        }
        runCurrent()

        assertEquals("Talk acted on: $actions", 3, actions.count { it == KeyAction.Talk(TalkEvent.Pressed) })
        val releases = actions.count { it is KeyAction.Talk && it.event is TalkEvent.Released }
        val talkHasRelease = KeyCode.SEARCH !in unit.behavior.keysWithoutRelease
        assertEquals("releases reported: $actions", if (talkHasRelease) 3 else 0, releases)
        assertEquals("Back acted on: $actions", 1, actions.count { it == KeyAction.Back })
        assertEquals(offered.flatMap { listOf(it, it) }.map { KeyAction.Media(MediaKey.of(it)!!) }, actions.filterIsInstance<KeyAction.Media>())

        link.stop()
        withTimeout(10_000) { link.state.first { it is LinkState.Ended } }
        hostScope.coroutineContext[Job]!!.cancel()
    }
}
