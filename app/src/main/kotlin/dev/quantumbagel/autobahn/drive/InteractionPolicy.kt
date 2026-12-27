// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.drive

import dev.quantumbagel.autobahn.panes.AppInteractionGate
import dev.quantumbagel.autobahn.vehicle.policy.Capability
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor

/** Whether a person may do something now. Driving state never refuses (`:vehicle`'s `CapabilityPolicy`). */
class InteractionPolicy(private val monitor: () -> DrivingMonitor) {
    private val touch = AppInteractionGate(monitor)

    fun check(capability: Capability = Capability.DETAILED_LAYOUT_EDITING): EditGate =
        EditGate.check(monitor(), capability)

    fun allowed(): Boolean = touch.allowed()

    fun restrictedSentence(): String? = (check(Capability.ARBITRARY_APP_INTERACTION) as? EditGate.Closed)?.message
}
