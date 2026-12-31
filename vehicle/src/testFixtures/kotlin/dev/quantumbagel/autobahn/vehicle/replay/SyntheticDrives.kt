// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.replay

/** A made-up drive for the debug build's simulated drive and for tests. Its source is trusted and marked simulated. */
object SyntheticDrives {
    /** Parked, a drive, a stop at a light (still in Drive), parked again, then the car surface is released. */
    private const val DRIVE_LIGHT_PARK: String = """
        @format autobahn-timeline 1
        @source sim trusted simulated
        @name Drive, stop at a light, park
        0 link up sim-1
        0 mark parked
        0-5000/500 gear park sim
        0-5000/500 speed 0 sim
        0-5000/500 parking_brake on sim
        5500 mark driving
        5500-29500/500 gear drive sim
        5500-29500/500 parking_brake off sim
        5500-9500/500 speed 18 sim
        10000-16000/500 speed 46 sim
        16500-21000/500 speed 27 sim
        21500 mark stopped-at-light
        21500-29500/500 speed 0 sim
        30000 mark parked-again
        30000-44000/500 gear park sim
        30000-44000/500 speed 0 sim
        30000-44000/500 parking_brake on sim
        44500 link released sim-1
        44500 mark released
    """

    val DRIVE: Timeline = when (val p = TimelineParser.parse(DRIVE_LIGHT_PARK.trimIndent())) {
        is TimelineParse.Parsed -> p.timeline
        is TimelineParse.Failed -> error("the drive does not parse: ${p.errors}")
    }
}
