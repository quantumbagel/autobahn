// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.app

import dev.quantumbagel.autobahn.car.history.ConnectionRecord
import dev.quantumbagel.autobahn.car.history.ConnectionReport
import dev.quantumbagel.autobahn.car.output.Load
import dev.quantumbagel.autobahn.carlink.CarLinkPhase
import dev.quantumbagel.autobahn.link.message.SensorType
import dev.quantumbagel.autobahn.link.session.SensorChannelEvent
import dev.quantumbagel.autobahn.windows.LostReason
import dev.quantumbagel.autobahn.windows.ModeState
import dev.quantumbagel.autobahn.windows.label
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** How Autobahn is doing on this phone, as the Health page shows it and the report says it. */
data class HealthFacts(
    val safeStart: Boolean,
    /** Newest first. */
    val failures: List<CrashRecord>,
    /** Null where Android keeps no record of it. */
    val exits: List<ProcessExit>?,
    val windows: ModeState,
    val car: CarLinkPhase,
    /** What is held back now because the phone is warm or short of memory. */
    val load: Load = Load(),
    /** The latest word on each kind of the car's data, in this or the last session of this run. */
    val carData: Map<Int, SensorChannelEvent> = emptyMap(),
)

/**
 * The one text a person copies or shares about Autobahn: how it is doing, then their connections ([ConnectionReport]).
 * Put together line by line from typed fields; the few that were kept as text (class names, the frames of its code) are
 * let through only in the form those have. What a component said about itself in free text is left out.
 * English on purpose, like the connection report: it is for whoever helps.
 */
object HealthReport {
    private val TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    private val CLASS = Regex("[A-Za-z_][\\w$]*(\\.[A-Za-z_][\\w$]*)*")
    private val FRAME = Regex("[A-Za-z_][\\w$]*(\\.[A-Za-z_<][\\w$<>-]*)*:-?\\d+")

    fun lines(
        facts: HealthFacts, connections: List<ConnectionRecord>, includeCar: Boolean, appVersion: String, androidApi: Int,
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<String> = buildList {
        fun at(millis: Long) = TIME.format(Instant.ofEpochMilli(millis).atZone(zone))
        add("Autobahn report")
        add("App ${version(appVersion)}, Android API $androidApi")
        add("Safe start: ${if (facts.safeStart) "yes" else "no"}")
        add("App windows: ${windows(facts.windows)}")
        add("Car: ${facts.car}")
        if (facts.carData.isNotEmpty()) {
            add("Car data: " + SensorType.REQUEST_ORDER.joinToString { "${kind(it)} ${answer(facts.carData[it])}" })
        }
        if (facts.load != Load()) add("Current limits: ${facts.load.step}${if (facts.load.memoryLow) ", low memory" else ""}")
        add("")
        when {
            facts.exits == null -> add("Previous exits: unavailable before Android 11")
            facts.exits.isEmpty() -> add("Previous exits: none recorded")
            else -> {
                add("Previous exits:")
                facts.exits.forEach { add("  ${at(it.atMillis)} ${it.kind}") }
            }
        }
        add("")
        add(if (facts.failures.isEmpty()) "Problems: none recorded" else "Problems:")
        facts.failures.forEach { f ->
            add("  ${at(f.atMillis)} ${if (f.ended) "closed Autobahn" else "continued running"}, version ${version(f.version)}")
            add("    " + f.kinds.filter(CLASS::matches).joinToString(" from ").ifEmpty { "unknown kind" })
            f.frames.filter(FRAME::matches).forEach { add("    at $it") }
        }
        add("")
        add(if (connections.isEmpty()) "Connections: none recorded" else "Connections:")
        addAll(ConnectionReport.attempts(connections, includeCar, zone))
    }

    private fun kind(type: Int): String = when (type) {
        SensorType.DRIVING_STATUS -> "driving status"
        SensorType.SPEED -> "speed"
        SensorType.GEAR -> "gear"
        SensorType.PARKING_BRAKE -> "parking brake"
        SensorType.NIGHT_MODE -> "night"
        SensorType.FUEL -> "fuel"
        SensorType.ODOMETER -> "odometer"
        SensorType.ENVIRONMENT -> "environment"
        else -> "type $type"
    }

    private fun answer(event: SensorChannelEvent?): String = when (event) {
        is SensorChannelEvent.Started -> "yes"
        is SensorChannelEvent.Unavailable -> event.reason.name.lowercase().replace('_', ' ')
        null -> "not answered"
    }

    private fun version(text: String) = text.filter { it.isLetterOrDigit() || it in ".-+() " }

    private fun windows(mode: ModeState): String = when (mode) {
        is ModeState.Lost -> "${mode.label()}, " + when (mode.reason) {
            is LostReason.CompanionStopped -> "helper stopped"
            is LostReason.CompanionOutdated -> "helper version mismatch"
            is LostReason.HandshakeFailed -> "helper not accepted"
        }

        else -> mode.label().name
    }
}
