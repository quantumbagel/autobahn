// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.replay

import dev.quantumbagel.autobahn.vehicle.policy.LinkEvent
import dev.quantumbagel.autobahn.vehicle.signals.GearPosition
import dev.quantumbagel.autobahn.vehicle.signals.SignalId
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalSource
import dev.quantumbagel.autobahn.vehicle.signals.SignalUnit
import dev.quantumbagel.autobahn.vehicle.signals.SignalValue
import dev.quantumbagel.autobahn.vehicle.signals.UnknownReason
import dev.quantumbagel.autobahn.vehicle.signals.ValueKind

/** One line of a timeline. [atMs] is an offset from the start of the replay. */
sealed interface TimelineEvent {
    val atMs: Long

    data class Sample(override val atMs: Long, val id: SignalId, val value: SignalValue, val source: SignalSource) :
        TimelineEvent

    data class Link(override val atMs: Long, val event: LinkEvent) : TimelineEvent

    /** A named point a test can run to and then ask questions at. */
    data class Mark(override val atMs: Long, val name: String) : TimelineEvent

    /** Discards the engine's in-memory state; the ledger and the rules survive. The session must be re-announced with `link up`. */
    data class Restart(override val atMs: Long) : TimelineEvent
}

/** A recorded or synthetic drive: signal samples, link events, marks and restarts, in time order. */
data class Timeline(val name: String, val events: List<TimelineEvent>) {
    val durationMs: Long get() = events.maxOfOrNull { it.atMs } ?: 0L

    fun markTime(mark: String): Long? =
        events.filterIsInstance<TimelineEvent.Mark>().firstOrNull { it.name == mark }?.atMs
}

data class TimelineError(val line: Int, val message: String)

sealed interface TimelineParse {
    data class Parsed(val timeline: Timeline) : TimelineParse

    data class Failed(val errors: List<TimelineError>) : TimelineParse
}

/**
 * Reads the line-oriented timeline format (synthetic data only; see the README):
 *
 * ```text
 * # comment
 * @format autobahn-timeline 1
 * @name acceptance
 * @source car trusted                    # optional; car, phone and synthetic exist already
 * 0     link up s1                      # up | down | released
 * 0-9000/1000  gear drive car           # <offset ms> or <from>-<to>/<every>, signal, value, source
 * 9000  speed 0 car
 * 20000 gear unknown:not_reported car   # an explicit unknown
 * 26000 mark fired
 * 30000 restart
 * ```
 *
 * Values: a number (in the signal's own unit), `on`/`off`, `park|reverse|neutral|drive`, or
 * `unknown:<not_reported|no_value|invalid|disconnected>`. Which one is valid is decided by the signal's descriptor.
 */
object TimelineParser {
    const val FORMAT = "autobahn-timeline"
    const val VERSION = 1

    private val RANGE = Regex("(\\d+)-(\\d+)/(\\d+)")
    private val UNKNOWNS = mapOf(
        "not_reported" to UnknownReason.NOT_REPORTED,
        "no_value" to UnknownReason.NO_VALUE,
        "invalid" to UnknownReason.INVALID,
        "disconnected" to UnknownReason.DISCONNECTED,
    )

    fun parse(text: String, registry: SignalRegistry = SignalRegistry.standard()): TimelineParse {
        val errors = ArrayList<TimelineError>()
        val events = ArrayList<TimelineEvent>()
        val sources = HashMap<String, SignalSource>().apply {
            put("car", SignalSource.headUnit())
            put("phone", SignalSource("phone", trusted = false))
            put("synthetic", SignalSource.synthetic())
        }
        var name = "unnamed"
        var sawFormat = false

        text.lines().forEachIndexed { index, raw ->
            val lineNo = index + 1
            val line = raw.substringBefore('#').trim()
            if (line.isEmpty()) return@forEachIndexed
            val tokens = line.split(Regex("\\s+"))
            fun fail(message: String) {
                errors += TimelineError(lineNo, message)
            }
            if (tokens[0].startsWith("@")) {
                when (tokens[0]) {
                    "@format" ->
                        if (tokens.size == 3 && tokens[1] == FORMAT && tokens[2] == VERSION.toString()) {
                            sawFormat = true
                        } else fail("expected '@format $FORMAT $VERSION'")

                    "@name" -> name = line.removePrefix("@name").trim().ifEmpty { name }
                    "@source" -> {
                        val trust = tokens.getOrNull(2)
                        if (tokens.size < 3 || trust !in listOf("trusted", "untrusted")) {
                            fail("expected '@source <name> trusted|untrusted [simulated]'")
                        } else {
                            sources[tokens[1]] = SignalSource(
                                tokens[1],
                                trusted = trust == "trusted",
                                simulated = tokens.getOrNull(3) == "simulated"
                            )
                        }
                    }

                    else -> fail("unknown directive ${tokens[0]}")
                }
                return@forEachIndexed
            }
            if (!sawFormat) {
                fail("the first line must be '@format $FORMAT $VERSION'")
                return@forEachIndexed
            }
            val times = parseTimes(tokens[0]) ?: run {
                fail("'${tokens[0]}' is not a time: write milliseconds, or <from>-<to>/<every>")
                return@forEachIndexed
            }
            val isRange = RANGE.matches(tokens[0])
            when (tokens.getOrNull(1)) {
                null -> fail("a time alone is not an event")
                "restart" -> if (tokens.size == 2 && !isRange) events += TimelineEvent.Restart(times.first()) else fail(
                    "expected '<ms> restart'"
                )

                "mark" -> if (tokens.size == 3 && !isRange) events += TimelineEvent.Mark(
                    times.first(),
                    tokens[2]
                ) else fail("expected '<ms> mark <name>'")

                "link" -> {
                    val session = tokens.getOrNull(3)
                    val event = when (tokens.getOrNull(2)) {
                        "up" -> session?.let { LinkEvent.LinkUp(it) }
                        "down" -> session?.let { LinkEvent.LinkDown(it) }
                        "released" -> session?.let { LinkEvent.SurfaceReleased(it) }
                        else -> null
                    }
                    if (event == null || tokens.size != 4 || isRange) fail("expected '<ms> link up|down|released <session>'") else events += TimelineEvent.Link(
                        times.first(),
                        event
                    )
                }

                else -> {
                    if (tokens.size != 4) {
                        fail("expected '<time> <signal> <value> <source>'")
                        return@forEachIndexed
                    }
                    val id = runCatching { SignalId(tokens[1]) }.getOrNull()
                    val descriptor = id?.let { registry[it] }
                    if (descriptor == null) {
                        fail("'${tokens[1]}' is not a registered signal")
                        return@forEachIndexed
                    }
                    val source = sources[tokens[3]]
                    if (source == null) {
                        fail("unknown source '${tokens[3]}'; declare it with '@source ${tokens[3]} trusted|untrusted'")
                        return@forEachIndexed
                    }
                    val value = parseValue(tokens[2], descriptor.kind, descriptor.unit)
                    if (value == null) {
                        fail("'${tokens[2]}' is not a valid ${descriptor.kind.name.lowercase()} value for ${descriptor.id}")
                        return@forEachIndexed
                    }
                    times.forEach { events += TimelineEvent.Sample(it, descriptor.id, value, source) }
                }
            }
        }
        if (!sawFormat && errors.isEmpty()) errors += TimelineError(
            1,
            "the first line must be '@format $FORMAT $VERSION'"
        )
        if (errors.isNotEmpty()) return TimelineParse.Failed(errors)
        return TimelineParse.Parsed(Timeline(name, events.sortedBy { it.atMs }))
    }

    private fun parseTimes(token: String): List<Long>? {
        token.toLongOrNull()?.takeIf { it >= 0 }?.let { return listOf(it) }
        val m = RANGE.matchEntire(token) ?: return null
        val (from, to, every) = m.destructured.toList().map { it.toLong() }
        if (every <= 0 || to < from) return null
        return generateSequence(from) { it + every }.takeWhile { it <= to }.toList()
    }

    private fun parseValue(
        token: String,
        kind: ValueKind,
        unit: SignalUnit?,
    ): SignalValue? {
        if (token.startsWith("unknown:")) return UNKNOWNS[token.removePrefix("unknown:")]?.let { SignalValue.Unknown(it) }
        return when (kind) {
            ValueKind.NUMBER -> token.toDoubleOrNull()?.takeIf { it.isFinite() }?.let { SignalValue.Numeric(it, unit) }
            ValueKind.GEAR -> GearPosition.parse(token)?.let { SignalValue.Gear(it) }
            ValueKind.FLAG -> when (token) {
                "on" -> SignalValue.Flag(true)
                "off" -> SignalValue.Flag(false)
                else -> null
            }
        }
    }
}
