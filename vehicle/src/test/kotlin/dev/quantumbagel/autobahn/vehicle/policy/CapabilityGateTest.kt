// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.policy

import dev.quantumbagel.autobahn.vehicle.Rig
import dev.quantumbagel.autobahn.vehicle.signals.GearPosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CapabilityGateTest {
    private val rig = Rig().also { it.connect() }

    @Test
    fun aGateReEvaluatesEveryTimeItIsCalled() {
        val gate = rig.monitor.gate(Capability.DETAILED_LAYOUT_EDITING)
        rig.gear(GearPosition.PARK)
        val open = gate.check()
        assertTrue(open.allowed)
        assertEquals(DecisionCode.VERIFIED_PARK_GEAR, open.code)
        assertEquals("You can edit your layout.", open.message)

        rig.speed(20.0)
        val moving = gate()
        assertTrue(moving.allowed)
        assertEquals(DecisionCode.DRIVING_SPEED, moving.code)
        assertEquals("You can edit your layout.", moving.message)
        assertEquals(Capability.DETAILED_LAYOUT_EDITING, moving.capability)
    }

    @Test
    fun aGateNoticesStalenessWithNoEvent() {
        rig.gear(GearPosition.PARK)
        val gate = rig.monitor.gate(Capability.TEXT_ENTRY)
        assertTrue(gate.check().allowed)
        rig.advance(2_001)
        val stale = gate.check()
        assertTrue(stale.allowed)
        assertEquals(DecisionCode.UNKNOWN_NO_FRESH_DATA, stale.code)
    }

    @Test
    fun glanceableCapabilitiesAreAlwaysAllowed() {
        rig.speed(100.0)
        assertTrue(rig.monitor.gate(Capability.GLANCEABLE_TILES).check().allowed)
        assertTrue(rig.monitor.gate(Capability.MEDIA_TRANSPORT).check().allowed)
        assertEquals(DecisionCode.DRIVING_SPEED, rig.monitor.gate(Capability.MEDIA_TRANSPORT).check().code)
    }

    @Test
    fun aGateCanLookUpTheMonitorOnEveryCallSoAHostCanSwapIt() {
        val local = Rig()
        val car = Rig().also { it.connect(); it.speed(30.0) }
        var active = local.monitor
        val gate = capabilityGate(Capability.ARBITRARY_APP_INTERACTION) { active }
        assertEquals(DecisionCode.OFF_TRIP, gate.check().code)
        assertTrue(gate.check().allowed)
        active = car.monitor
        assertEquals(DecisionCode.DRIVING_SPEED, gate.check().code)
        assertTrue(gate.check().allowed)
    }

    @Test
    fun theCheckAgreesWithThePermissionItWasMadeFrom() {
        rig.speed(5.0)
        val permission = rig.monitor.recheck(Capability.TEXT_ENTRY) as Permission.Allowed
        val check = permission.toAnswer(Capability.TEXT_ENTRY)
        assertTrue(check.allowed)
        assertEquals(permission.code, check.code)
        assertEquals(permission.decision, check.decision)
        assertEquals(check, rig.monitor.capabilityAnswer(Capability.TEXT_ENTRY))
    }
}
