// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car

import dev.quantumbagel.autobahn.headunit.HeadUnitBehavior
import dev.quantumbagel.autobahn.headunit.HeadUnitProfile

/**
 * Which simulated head unit the instrumented suite runs against: `-e headUnit bench` (the default, the suite as it
 * always ran) or `-e headUnit real`, the real-shaped unit of `:headunit-sim` (version 4.1, codec on the formats only,
 * no codec-config acknowledgement, late focus, Talk as a press with no release, an encrypted auth complete, unsolicited
 * notifications). Both are **simulated**; neither is a car.
 *
 * Under `real`, [of] turns the bench presets the tests name into their real-shaped counterparts: the wide shapes into
 * [HeadUnitProfile.REAL_SHAPED] (which, like the earlier project's car, has no HOME key), any other shape into the same
 * shape with the real-shaped behaviour. A profile that already behaves real-shaped is kept. No test of the suite is
 * bench-only: those whose expectations differ by unit (Talk's release, the extra guidance sink) check [realShaped].
 */
object HeadUnits {
    val realShaped: Boolean
        get() = when (val v = DeviceGuard.arg("headUnit")) {
            null, "", "bench" -> false
            "real" -> true
            else -> throw IllegalArgumentException("-e headUnit must be bench or real, not \"$v\"")
        }

    /** For logs and the timing JSON. */
    val label: String get() = if (realShaped) "real-shaped simulated head unit" else "bench-like simulated head unit"

    fun of(p: HeadUnitProfile): HeadUnitProfile = when {
        !realShaped || p.behavior == HeadUnitBehavior.REAL_SHAPED -> p
        p == HeadUnitProfile.WIDE || p == HeadUnitProfile.WIDE_NO_HOME -> HeadUnitProfile.REAL_SHAPED
        else -> p.realShaped()
    }

    /** The wide shape with a HOME key, in the behaviour asked for (for the tests of the Home key itself). */
    fun wideWithHome(): HeadUnitProfile = if (realShaped) HeadUnitProfile.WIDE.realShaped() else HeadUnitProfile.WIDE
}
