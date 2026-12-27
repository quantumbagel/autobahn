// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.carlink

import dev.quantumbagel.autobahn.assistant.bridge.VehicleBridge
import dev.quantumbagel.autobahn.core.edit.DrivingQuery
import dev.quantumbagel.autobahn.core.edit.DrivingVerdict
import dev.quantumbagel.autobahn.core.edit.EditKind
import dev.quantumbagel.autobahn.core.edit.EditSource
import dev.quantumbagel.autobahn.drive.EditGate
import dev.quantumbagel.autobahn.drive.vehicleDrivingCheck
import dev.quantumbagel.autobahn.link.message.SensorBatch
import dev.quantumbagel.autobahn.link.message.SensorType
import dev.quantumbagel.autobahn.link.session.SensorChannelEvent
import dev.quantumbagel.autobahn.panes.AppInteractionGate
import dev.quantumbagel.autobahn.vehicle.policy.Capability
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.policy.GearDeliveryResolver
import dev.quantumbagel.autobahn.vehicle.policy.GearHoldCode
import dev.quantumbagel.autobahn.vehicle.policy.capabilityAnswer
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalStore
import dev.quantumbagel.autobahn.vehicle.time.ManualClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The P0 fix through the app's own wiring ([CarVehicleLink], as `:car` feeds it) and every way to ask the monitor: the
 * published decision, a fresh view, a recheck, a capability answer and `:core`'s Park gate over the assistant's bridge.
 * None of them keeps its own copy of the decision, so each one follows the movement latch and the movement-data limit
 * without being told. The app's own gates (hosted-app input, the editor's check, the edit gate) stay open throughout:
 * driving state restricts nothing. The engine's recheck is `:vehicle`'s own test.
 */
class MovementLimitGatesTest {
    private val clock = ManualClock(50_000)
    private val monitor = DrivingMonitor(SignalStore(SignalRegistry.standard(), clock), clock)
    private val link = CarVehicleLink({ monitor }, "car-p0", clock)

    private val appInput = AppInteractionGate { monitor }
    private val editor = vehicleDrivingCheck(monitor)
    private val parkGate = VehicleBridge.parkGate { monitor }
    private val detailed = DrivingQuery(EditSource.TOUCH, EditKind.DETAILED, emptyList(), emptyList())

    /** Every answer, asked now: true when all of them see Park, false when none does; mixed fails. */
    private fun parkSeen(): Boolean {
        val answers = listOf(
            !monitor.decision.value.restricted,
            !monitor.view().decision.restricted,
            !monitor.recheck().decision.restricted,
            parkGate.check(detailed) == DrivingVerdict.Allowed,
            !monitor.capabilityAnswer(Capability.TEXT_ENTRY).decision.restricted,
        )
        assertEquals("the answers disagree: $answers", 1, answers.toSet().size)
        assertTrue(appInput.allowed())
        assertEquals(DrivingVerdict.Allowed, editor.check(detailed))
        assertEquals(EditGate.Open, EditGate.check(monitor))
        return answers.first()
    }

    private fun at(ms: Long) = clock.set(50_000 + ms)

    private fun connectAndReportPark() {
        link.up()
        link.onSensorEvent(SensorChannelEvent.Started(SensorType.GEAR, clock.nowMs()))
        link.onSensorEvent(SensorChannelEvent.Started(SensorType.SPEED, clock.nowMs()))
        link.onBatch(SensorBatch(speedE3 = listOf(0), gear = listOf(SensorBatch.GEAR_PARK)), clock.nowMs())
    }

    /** Steps of 500 ms up to [untilMs], the link heard at each (as `:car` reports an idle link), [each] first. */
    private fun heardUntil(untilMs: Long, each: (Long) -> Unit = {}): Map<Long, Boolean> {
        val parked = LinkedHashMap<Long, Boolean>()
        var t = clock.nowMs() - 50_000 + 500
        while (t <= untilMs) {
            at(t)
            each(t)
            link.alive(clock.nowMs())
            link.refresh()
            parked[t] = parkSeen()
            t += 500
        }
        return parked
    }

    @Test
    fun theReproductionThroughTheWiring_parkDoesNotComeBackWhenTheMovementAgesOut() {
        connectAndReportPark()
        assertTrue(parkSeen())
        val parked = heardUntil(606_000) { t ->
            // 8 km/h, as `:car` delivers it (metres per second x 1000), at 4 s.
            if (t == 4_000L) link.onBatch(SensorBatch(speedE3 = listOf(2_222)), clock.nowMs())
        }
        assertTrue(parked.filterKeys { it < 4_000 }.values.all { it })
        assertTrue(
            "from 4 s on, never Park again: ${parked.filterValues { it }.keys.maxOrNull()}",
            parked.filterKeys { it >= 4_000 }.values.none { it })
        assertEquals(GearHoldCode.NOT_HELD_MOVED_SINCE_PARK, monitor.view().gear.hold)
    }

    @Test
    fun aStalledChannelEndsParkTenSecondsAfterTheLastSpeedWhileTheLinkIsHeard() {
        connectAndReportPark()
        val parked = heardUntil(120_000) { t ->
            if (t <= 30_000 && t % 1_000 == 0L) link.onBatch(SensorBatch(speedE3 = listOf(0)), clock.nowMs())
            // other sensor-channel traffic goes on: it does not count
            link.carData(clock.nowMs())
            if (t % 1_000 == 0L) link.onBatch(SensorBatch(nightMode = listOf(true)), clock.nowMs())
        }
        assertEquals(
            30_000L + GearDeliveryResolver.DEFAULT_MOVEMENT_WITHIN_MS,
            parked.filterValues { it }.keys.maxOrNull()
        )
        assertFalse(parked[120_000]!!)
        assertEquals(GearHoldCode.NOT_HELD_MOVEMENT_DATA_STALE, monitor.view().gear.hold)
    }

    @Test
    fun aReconnectWithTheSameSessionIdDoesNotBringParkBack() {
        connectAndReportPark()
        heardUntil(1_000)
        assertTrue(parkSeen())
        link.down()
        at(1_200)
        link.up()
        link.onBatch(SensorBatch(speedE3 = listOf(0)), clock.nowMs())
        assertFalse("the Park report belongs to the earlier connection", parkSeen())
        link.onBatch(SensorBatch(gear = listOf(SensorBatch.GEAR_PARK)), clock.nowMs())
        link.alive(clock.nowMs())
        assertTrue("a report in this connection", parkSeen())
    }
}
