// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.talk

import dev.quantumbagel.autobahn.vehicle.replay.Timeline
import dev.quantumbagel.autobahn.vehicle.replay.TimelineParse
import dev.quantumbagel.autobahn.vehicle.replay.TimelineParser

/**
 * Synthetic drives bundled with the app (no recorded data): for automation dry runs, the assistant's dry-run tool and
 * the debug simulated drive. Sources are trusted and marked simulated.
 */
object SyntheticDrives {
    private const val HEADER = "@format autobahn-timeline 1\n@source sim trusted simulated\n"

    /** Parked, a drive, a stop at a light (still in Drive), parked again, then the car surface is released. */
    val DRIVE_LIGHT_PARK: String = HEADER + """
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
    """.trimIndent()

    /** Driving, then the sensors go quiet for eight seconds (a gap), then Park. */
    val SENSOR_GAP: String = HEADER + """
        @name Drive, sensor gap, park
        0 link up sim-2
        0-10000/500 gear drive sim
        0-10000/500 speed 35 sim
        10500 mark gap
        18500 mark resumed
        18500-30000/500 gear park sim
        18500-30000/500 speed 0 sim
        30500 link released sim-2
    """.trimIndent()

    /** Connecting to a car that is already parked: not a parking event. */
    val CONNECT_PARKED: String = HEADER + """
        @name Connect while parked
        0 link up sim-3
        0-15000/500 gear park sim
        0-15000/500 speed 0 sim
        15500 link released sim-3
    """.trimIndent()

    val DRIVE: Timeline = parse(DRIVE_LIGHT_PARK)

    /** Every bundled drive, by name. */
    val ALL: Map<String, Timeline> =
        listOf(DRIVE_LIGHT_PARK, SENSOR_GAP, CONNECT_PARKED).map(::parse).associateBy { it.name }

    private fun parse(text: String): Timeline = when (val p = TimelineParser.parse(text)) {
        is TimelineParse.Parsed -> p.timeline
        is TimelineParse.Failed -> error("bundled timeline does not parse: ${p.errors}")
    }
}
