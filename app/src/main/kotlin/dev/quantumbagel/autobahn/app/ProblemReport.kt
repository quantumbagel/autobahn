// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.app

import dev.quantumbagel.autobahn.car.history.ConnectionRecord
import dev.quantumbagel.autobahn.car.history.ConnectionReport
import dev.quantumbagel.autobahn.car.output.Load
import dev.quantumbagel.autobahn.car.service.ProjectionState
import dev.quantumbagel.autobahn.link.message.SensorType
import dev.quantumbagel.autobahn.link.session.SensorChannelEvent
import dev.quantumbagel.autobahn.windows.LostReason
import dev.quantumbagel.autobahn.windows.ModeState
import dev.quantumbagel.autobahn.windows.label
import dev.quantumbagel.autobahn.windows.shizuku.StartFailure
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** What the report is made of. */
data class ReportFacts(
    /** Its maker and model, never the name its owner gave it. */
    val phone: String,
    val android: String,
    val appVersion: String,
    val safeStart: Boolean,
    val windows: ModeState,
    /** Why the last start of the helper on this phone failed, while nothing has come after it. */
    val helper: StartFailure? = null,
    val projection: ProjectionState,
    val overWireless: Boolean,
    /** Newest first. */
    val failures: List<CrashRecord>,
    /** Null where Android keeps no record of it. */
    val exits: List<ProcessExit>,
    /** Newest first. */
    val connections: List<ConnectionRecord>,
    /** What is held back now because the phone is warm or short of memory. */
    val load: Load = Load(),
    /** The latest word on each kind of the car's data, in this or the last session of this run. */
    val carData: Map<Int, SensorChannelEvent> = emptyMap(),
)

/**
 * The one text a person reads, changes and shares when something is wrong: their phone, the cars they tried ([ConnectionReport]) and what failed.
 * Put together line by line from typed fields; the few that were kept as text (class names, the frames of its code) are
 * let through only in the form those have. What a component said about itself in free text is left out.
 * English on purpose, like the connections: it is for whoever helps.
 */
object ProblemReport {
    /** The person writes behind it. */
    const val WHAT_HAPPENED: String = "What happened: "

    private val TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    private val CLASS = Regex("[A-Za-z_][\\w$]*(\\.[A-Za-z_][\\w$]*)*")
    private val FRAME = Regex("[A-Za-z_][\\w$]*(\\.[A-Za-z_<][\\w$<>-]*)*:-?\\d+")

    /** Different failures in full. One that comes again only adds its times. */
    private const val MOST_FAILURES = 5

    fun text(facts: ReportFacts, zone: ZoneId = ZoneId.systemDefault()): String = buildList {
        fun at(millis: Long) = TIME.format(Instant.ofEpochMilli(millis).atZone(zone))
        fun part(title: String, lines: List<String>) {
            add("")
            add(if (lines.isEmpty()) "$title: none" else "$title:")
            lines.forEach { add("  $it") }
        }
        add("Autobahn report")
        add(WHAT_HAPPENED)
        add("")
        add("Phone: ${plain(facts.phone)}, Android ${plain(facts.android)}")
        add("Autobahn: ${plain(facts.appVersion)}${if (facts.safeStart) ", in safe start" else ""}")
        add("App windows: ${windows(facts.windows)}")
        facts.helper?.let { add("Last start of the helper: ${helper(it)}") }
        add("Car now: ${ConnectionReport.now(facts.projection, facts.overWireless) ?: "not connected"}")
        if (facts.load != Load()) add("Held back now: ${facts.load.step}${if (facts.load.memoryLow) ", low memory" else ""}")

        part("Cars tried", ConnectionReport.cars(facts.connections))
        part("Connections", ConnectionReport.attempts(facts.connections, zone))
        if (facts.carData.isNotEmpty()) {
            add("")
            add("Data from the car: " + SensorType.REQUEST_ORDER.joinToString { "${kind(it)} ${answer(facts.carData[it])}" })
        }
        ConnectionReport.details(facts.connections, zone).takeIf { it.isNotEmpty() }?.let {
            add("")
            addAll(it)
        }

        part("Problems", facts.failures.groupBy { Triple(it.kinds, it.frames, it.ended) }.values.take(MOST_FAILURES).flatMap { same ->
            val f = same.first()
            val times = "${at(f.atMillis)}${if (same.size > 1) " and ${same.size - 1} times since ${at(same.last().atMillis)}" else ""}"
            listOf(
                "$times ${if (f.ended) "closed Autobahn" else "continued running"}, version ${plain(f.version)}",
                "  " + f.kinds.filter(CLASS::matches).joinToString(" from ").ifEmpty { "unknown kind" },
            ) + f.frames.filter(FRAME::matches).map { "  at $it" }
        })
        part("Times Autobahn closed, as Android says", facts.exits.map { "${at(it.atMillis)} ${it.kind}" })
    }.joinToString("\n", postfix = "\n")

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

    private fun plain(text: String) = text.filter { it.isLetterOrDigit() || it in ".-+() " }

    /** What the launcher printed is free text, so it stays on the page. */
    private fun helper(failure: StartFailure): String = when (failure) {
        is StartFailure.HelperExited -> "exit status ${failure.status}"
        is StartFailure.TimedOut -> "not done in time"
        StartFailure.ShizukuStopped -> "Shizuku stopped"
        is StartFailure.Refused -> "refused, ${plain(failure.reason.replace('_', ' ').lowercase())}"
        is StartFailure.NoAnswer -> "no answer from Shizuku"
        is StartFailure.CouldNotRun -> "Shizuku couldn't run it"
        StartFailure.NotConnected -> "started, but not connected"
    }

    private fun windows(mode: ModeState): String = when (mode) {
        is ModeState.Lost -> "${mode.label()}, " + when (mode.reason) {
            is LostReason.CompanionStopped -> "helper stopped"
            is LostReason.CompanionOutdated -> "helper version mismatch"
            is LostReason.HandshakeFailed -> "helper not accepted"
        }

        else -> mode.label().name
    }
}
