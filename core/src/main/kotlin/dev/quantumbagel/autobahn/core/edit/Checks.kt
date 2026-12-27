// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.edit

import dev.quantumbagel.autobahn.core.screen.PaneContent

sealed interface CapabilityVerdict {
    data object Supported : CapabilityVerdict

    data class Unsupported(val reason: String) : CapabilityVerdict
}

/**
 * Can this device show [PaneContent] the way it asks ("can this phone host this app in this mode")? Implemented by
 * the Android side from probes; the pipeline asks it about every content an edit introduces, including rail
 * shortcuts (as [dev.quantumbagel.autobahn.core.screen.HostingMode.SHORTCUT] app content).
 */
fun interface CapabilityCheck {
    fun check(content: PaneContent): CapabilityVerdict

    companion object {
        /**
         * The restrictive answer when nobody said what this device can show: Autobahn's own content (tiles, empty
         * panes) only; app content, shortcuts included, is refused. Tests that need "everything" use the test
         * fixtures' gate; no `main` source set has one.
         */
        val OWN_CONTENT_ONLY: CapabilityCheck = CapabilityCheck { content ->
            if (content is PaneContent.App) {
                CapabilityVerdict.Unsupported("Not sure this phone can show ${content.packageName}.")
            } else {
                CapabilityVerdict.Supported
            }
        }
    }
}

/** How much attention an edit asks of the driver. */
enum class EditKind {
    /** One glance: switch screens, close, full screen, theme, Save, Undo, Restore, Reset. */
    SIMPLE,

    /** Arranging: add, move, swap, resize, replace, minimize, restore, pin, dock, import. */
    DETAILED,
}

/**
 * What the driving check is asked: the kind of edit and what it would put on screen that needs attention.
 *
 * @param newAppPackages apps the edit puts into panes (other than as shortcuts) that are not already there.
 * @param newDistractingTiles titles of Park-only tiles the edit puts on screen that are not already there.
 */
data class DrivingQuery(
    val source: EditSource,
    val kind: EditKind,
    val newAppPackages: List<String>,
    val newDistractingTiles: List<String>,
)

sealed interface DrivingVerdict {
    data object Allowed : DrivingVerdict

    data class Restricted(val reason: String) : DrivingVerdict
}

/**
 * Whether an edit may happen now, given the car. Implemented elsewhere from vehicle signals ([ParkGate], `:app`'s
 * check over the driving monitor). There is no allow-all check in any `main` source set; tests take theirs from
 * `:core`'s test fixtures.
 */
fun interface DrivingCheck {
    fun check(query: DrivingQuery): DrivingVerdict

    companion object
}

/** The car as far as the edit pipeline needs to know. */
enum class DriveState {
    /** Park confirmed by fresh, trusted data. */
    PARKED_VERIFIED,

    /** Not connected to a car and not on a trip (a phone on a desk). */
    OFF_TRIP,
    MOVING,

    /** Anything else: stale data, missing gear, zero speed alone. Treated like moving. */
    UNKNOWN,
}

/**
 * The conservative default: detailed editing, apps in panes and distracting tiles only when Park is verified or the
 * device is off-trip. [state] is read on every check, so a car that starts moving restricts the next edit.
 */
class ParkGate(private val state: () -> DriveState) : DrivingCheck {
    override fun check(query: DrivingQuery): DrivingVerdict {
        val s = state()
        if (s == DriveState.PARKED_VERIFIED || s == DriveState.OFF_TRIP) return DrivingVerdict.Allowed
        // Known to be moving: lead with the fix. Unknown: say so, and never sound parked or moving.
        val moving = s == DriveState.MOVING
        val tiles = query.newDistractingTiles.joinToString(" and ")
        return when {
            query.kind == EditKind.DETAILED -> DrivingVerdict.Restricted(
                if (moving) "Park to edit your layout." else "Can't confirm Park. Editing is off.",
            )

            query.newAppPackages.isNotEmpty() -> DrivingVerdict.Restricted(
                if (moving) "Park to open apps in a window." else "Can't confirm Park. Opening apps is off.",
            )

            query.newDistractingTiles.isNotEmpty() -> DrivingVerdict.Restricted(
                if (moving) "Park to see $tiles." else "Can't confirm Park. $tiles can't show yet.",
            )

            else -> DrivingVerdict.Allowed
        }
    }
}
