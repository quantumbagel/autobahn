// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.app

import dev.quantumbagel.autobahn.car.history.ConnectionRecord
import dev.quantumbagel.autobahn.car.history.ConnectionReport
import dev.quantumbagel.autobahn.car.output.Load
import dev.quantumbagel.autobahn.carlink.CarLinkPhase
import dev.quantumbagel.autobahn.core.tile.BuiltInTiles
import dev.quantumbagel.autobahn.windows.LostReason
import dev.quantumbagel.autobahn.windows.ModeState
import dev.quantumbagel.autobahn.windows.label
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** How Autobahn is doing on this phone, as the Health page shows it and the report says it. */
data class HealthFacts(
    val safeStart: Boolean,
    val stoppedTiles: Set<String>,
    /** Newest first. */
    val failures: List<CrashRecord>,
    /** Null where Android keeps no record of it. */
    val exits: List<ProcessExit>?,
    val windows: ModeState,
    val car: CarLinkPhase,
    /** What is held back now because the phone is warm or short of memory. */
    val load: Load = Load(),
)

/**
 * The one text a person copies or shares about Autobahn: how it is doing, then their connections ([ConnectionReport]).
 * Put together line by line from typed fields; the few that were kept as text (class names, Autobahn's own frames,
 * tile ids) are let through only in the form those have. What a component said about itself in free text is left out.
 * English on purpose, like the connection report: it is for whoever helps.
 */
object HealthReport {
    private val TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    private val CLASS = Regex("[A-Za-z_][\\w$]*(\\.[A-Za-z_][\\w$]*)*")
    private val FRAME = Regex("[A-Za-z_][\\w$]*(\\.[A-Za-z_<][\\w$<>-]*)*:-?\\d+")
    private val OWN_TILES = BuiltInTiles.run { setOf(CLOCK, COUNTER, TRIP, MEDIA, PLACES, VEHICLE) }

    fun lines(
        facts: HealthFacts, connections: List<ConnectionRecord>, includeCar: Boolean, appVersion: String, androidApi: Int,
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<String> = buildList {
        fun at(millis: Long) = TIME.format(Instant.ofEpochMilli(millis).atZone(zone))
        add("Autobahn report")
        add("App ${version(appVersion)}, Android API $androidApi")
        add("Safe start: ${if (facts.safeStart) "yes" else "no"}")
        if (facts.stoppedTiles.isNotEmpty()) add("Stopped tiles: ${facts.stoppedTiles.joinToString { tile(it) }}")
        add("App windows: ${windows(facts.windows)}")
        add("Car: ${facts.car}")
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
            val tile = f.tile?.let { ", tile ${tile(it)}" }.orEmpty()
            add("  ${at(f.atMillis)} ${if (f.ended) "closed Autobahn" else "continued running"}, version ${version(f.version)}$tile")
            add("    " + f.kinds.filter(CLASS::matches).joinToString(" from ").ifEmpty { "unknown kind" })
            f.frames.filter(FRAME::matches).forEach { add("    at $it") }
        }
        add("")
        add(if (connections.isEmpty()) "Connections: none recorded" else "Connections:")
        addAll(ConnectionReport.attempts(connections, includeCar, zone))
    }

    private fun version(text: String) = text.filter { it.isLetterOrDigit() || it in ".-+() " }

    /** An extension chooses its tiles' ids, so only Autobahn's own are named. */
    private fun tile(id: String) = if (id in OWN_TILES) id else "extension"

    private fun windows(mode: ModeState): String = when (mode) {
        is ModeState.Lost -> "${mode.label()}, " + when (mode.reason) {
            is LostReason.CompanionStopped -> "helper stopped"
            is LostReason.CompanionOutdated -> "helper version mismatch"
            is LostReason.HandshakeFailed -> "helper not accepted"
        }

        else -> mode.label().name
    }
}
