// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle

import dev.quantumbagel.autobahn.vehicle.automation.ActionSpec
import dev.quantumbagel.autobahn.vehicle.automation.Allowance
import dev.quantumbagel.autobahn.vehicle.automation.AutomationRule
import dev.quantumbagel.autobahn.vehicle.automation.Condition
import dev.quantumbagel.autobahn.vehicle.automation.Limits
import dev.quantumbagel.autobahn.vehicle.automation.Trigger
import dev.quantumbagel.autobahn.vehicle.replay.Timeline
import dev.quantumbagel.autobahn.vehicle.replay.TimelineParse
import dev.quantumbagel.autobahn.vehicle.replay.TimelineParser
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry

/** Parses [body] as a timeline, adding the required header; fails the test on a parse error. */
fun timeline(body: String, registry: SignalRegistry = SignalRegistry.standard()): Timeline =
    parseOrFail("@format autobahn-timeline 1\n" + body.trimIndent(), registry)

/** Loads a fixture from `src/test/resources/timelines`. */
fun fixture(name: String): Timeline {
    val text =
        checkNotNull(Rig::class.java.getResource("/timelines/$name.timeline")) { "missing fixture $name" }.readText()
    return parseOrFail(text)
}

private fun parseOrFail(
    text: String,
    registry: SignalRegistry = SignalRegistry.standard(),
): Timeline = when (val parsed = TimelineParser.parse(text, registry)) {
    is TimelineParse.Parsed -> parsed.timeline
    is TimelineParse.Failed -> throw AssertionError("timeline does not parse: ${parsed.errors}")
}

/** The rule most tests use: a general "when parked, run one Park-only command". */
fun parkRule(
    id: String = "on-park",
    dwellMs: Long = Trigger.DEFAULT_DWELL_MS,
    cooldownMs: Long = 60_000,
    oncePerTrip: Boolean = false,
    conditions: List<Condition> = emptyList(),
    allowance: Allowance = Allowance.VERIFIED_PARK_ONLY,
) = AutomationRule(
    id = id,
    name = "Rule $id",
    trigger = Trigger.BecameParked(dwellMs),
    conditions = conditions,
    actions = listOf(ActionSpec("open_app", mapOf("app" to "example", "pane" to "right"), allowance)),
    limits = Limits(cooldownMs, oncePerTrip),
)
