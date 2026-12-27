// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.drive

import dev.quantumbagel.autobahn.core.edit.DrivingCheck
import dev.quantumbagel.autobahn.core.edit.DrivingQuery
import dev.quantumbagel.autobahn.core.edit.DrivingVerdict
import dev.quantumbagel.autobahn.core.edit.EditKind
import dev.quantumbagel.autobahn.vehicle.policy.Capability
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.policy.capabilityAnswer

/** The capability `:vehicle` is asked about for an edit, as `:vehicle`'s README adapter chooses it. */
fun capabilityFor(query: DrivingQuery): Capability = when {
    query.kind == EditKind.DETAILED -> Capability.DETAILED_LAYOUT_EDITING
    query.newAppPackages.isNotEmpty() -> Capability.ARBITRARY_APP_INTERACTION
    query.newDistractingTiles.isNotEmpty() -> Capability.DISTRACTING_TILES
    else -> Capability.GLANCEABLE_TILES
}

/** The editor's driving check, answered by `:vehicle` for every source of edits alike. */
fun vehicleDrivingCheck(monitor: DrivingMonitor): DrivingCheck =
    DrivingCheck { q ->
        val a = monitor.capabilityAnswer(capabilityFor(q))
        if (a.allowed) DrivingVerdict.Allowed else DrivingVerdict.Restricted(a.message)
    }

/** Whether a part of the UI (edit mode, the content picker, typing) may open right now, and if not, why. */
sealed interface EditGate {
    data object Open : EditGate

    /** [message] is `:vehicle`'s sentence for this capability under the current decision. */
    data class Closed(val message: String) : EditGate

    companion object {
        fun check(monitor: DrivingMonitor, capability: Capability = Capability.DETAILED_LAYOUT_EDITING): EditGate {
            val a = monitor.capabilityAnswer(capability)
            return if (a.allowed) Open else Closed(a.message)
        }
    }
}
