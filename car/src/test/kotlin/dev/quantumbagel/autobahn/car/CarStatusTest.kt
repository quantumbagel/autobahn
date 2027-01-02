// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car

import dev.quantumbagel.autobahn.headunit.HeadUnitFaults
import dev.quantumbagel.autobahn.headunit.HeadUnitProfile
import dev.quantumbagel.autobahn.headunit.SimulatedHeadUnit
import dev.quantumbagel.autobahn.link.MonotonicClock
import dev.quantumbagel.autobahn.link.message.Arrival
import dev.quantumbagel.autobahn.link.message.CallNow
import dev.quantumbagel.autobahn.link.message.CallStage
import dev.quantumbagel.autobahn.link.message.CarStatus
import dev.quantumbagel.autobahn.link.message.Distance
import dev.quantumbagel.autobahn.link.message.DistanceUnit
import dev.quantumbagel.autobahn.link.message.LinkMessage
import dev.quantumbagel.autobahn.link.message.GuidancePosition
import dev.quantumbagel.autobahn.link.message.GuidanceState
import dev.quantumbagel.autobahn.link.message.GuidanceStatus
import dev.quantumbagel.autobahn.link.message.Maneuver
import dev.quantumbagel.autobahn.link.message.OldTurn
import dev.quantumbagel.autobahn.link.message.OldTurnDistance
import dev.quantumbagel.autobahn.link.message.PhoneStatus
import dev.quantumbagel.autobahn.link.message.PlayState
import dev.quantumbagel.autobahn.link.message.PlaybackMetadata
import dev.quantumbagel.autobahn.link.message.PlaybackStatus
import dev.quantumbagel.autobahn.link.message.PlayingNow
import dev.quantumbagel.autobahn.link.message.RouteNow
import dev.quantumbagel.autobahn.link.message.RouteStep
import dev.quantumbagel.autobahn.link.session.CarEvent
import dev.quantumbagel.autobahn.link.session.CarSession
import dev.quantumbagel.autobahn.link.session.SessionConfig
import dev.quantumbagel.autobahn.link.transport.MemoryLink
import dev.quantumbagel.autobahn.link.wire.toBlob
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** The song, the turn and the call on the car's own displays: what changed, once, in the words this car knows. */
@OptIn(ExperimentalCoroutinesApi::class)
class CarStatusTest {
    private val song = PlayingNow(PlayState.PLAYING, "Player", "Song", "Artist", "Album", byteArrayOf(1, 2).toBlob(), 200, 10)
    private val turn = RouteStep(Maneuver.LEFT, "Turn left", "First Street", Distance(300, "300", DistanceUnit.METERS))
    private val arrival = Arrival(Distance(5_600, "5.6", DistanceUnit.KILOMETER_TENTHS), "10:45", 720)

    private suspend fun TestScope.connect(profile: HeadUnitProfile): Pair<CarSession, SimulatedHeadUnit> {
        val clock = MonotonicClock { testScheduler.currentTime }
        val link = MemoryLink.pair()
        val car = SimulatedHeadUnit(link.headUnit, profile, HeadUnitFaults(), clock).also { it.start(backgroundScope) }
        val session = CarSession(link.phone, throwawayPhone("Autobahn car status test"), SessionConfig(touchConvention = profile.touchConvention), clock)
        session.start(backgroundScope)
        val streaming = CompletableDeferred<Unit>()
        backgroundScope.launch { session.events.collect { if (it is CarEvent.VideoReady) streaming.complete(Unit) } }
        streaming.await()
        return session to car
    }

    private fun SimulatedHeadUnit.heard() = toOtherServices().map { it.id to it.body.toList() }
    private fun told(vararg messages: LinkMessage) = messages.map { it.id to it.encode().toList() }

    @Test
    fun eachDisplayGetsWhatChangedAndTurnsNoFasterThanTheCarAsks() = runTest {
        val (session, car) = connect(SimulatedUnit.REAL_SHAPED.profile)
        val cover = PlaybackMetadata("Song", "Artist", "Album", song.cover, 200)
        session.showStatus(CarStatus(song, RouteNow(turn, arrival)))
        delay(100)
        val first = told(
            cover, PlaybackStatus(2, "Player", 10), GuidanceStatus(true), GuidanceState(turn), GuidancePosition(turn.distance, arrival),
        )
        assertEquals(first, car.heard())

        // Two quick steps closer: the last one counts, and the song isn't told again.
        val closer = turn.copy(distance = Distance(250, "250", DistanceUnit.METERS))
        val closest = turn.copy(distance = Distance(200, "200", DistanceUnit.METERS))
        session.showStatus(CarStatus(song.copy(atSeconds = 11), RouteNow(closer, arrival)))
        session.showStatus(CarStatus(song.copy(atSeconds = 11), RouteNow(closest, arrival)))
        delay(1_000)
        val second = first + told(PlaybackStatus(2, "Player", 11), GuidancePosition(closest.distance, arrival))
        assertEquals(second, car.heard())

        val call = listOf(CallNow(CallStage.INCOMING, "Somebody"))
        session.showStatus(CarStatus(calls = call))
        delay(1_000)
        val third = second + told(PlaybackStatus(1, null, null), GuidanceStatus(false), PhoneStatus(call))
        assertEquals(third, car.heard())
        session.showStatus(CarStatus())
        delay(1_000)
        assertEquals(third + told(PhoneStatus(emptyList())), car.heard())
    }

    @Test
    fun anOldCarGetsTurnsInTheOldWordsOnly() = runTest {
        val (session, car) = connect(SimulatedUnit.REAL_SHAPED.profile.copy(protocolMajor = 1, protocolMinor = 5))
        session.showStatus(CarStatus(route = RouteNow(turn, arrival)))
        delay(1_000)
        assertEquals(told(GuidanceStatus(true), OldTurn(turn), OldTurnDistance(turn.distance!!)), car.heard())
    }
}
