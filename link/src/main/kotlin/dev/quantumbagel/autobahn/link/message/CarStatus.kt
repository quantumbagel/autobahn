// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.message

import dev.quantumbagel.autobahn.link.wire.Blob
import dev.quantumbagel.autobahn.link.wire.Fields
import dev.quantumbagel.autobahn.link.wire.ProtoWriter
import dev.quantumbagel.autobahn.link.wire.toBlob

/**
 * What the car's own displays can say about the phone: behind the wheel, in a widget, over another source. A car gets what
 * it has a service for. Nothing of it belongs in a log.
 */
data class CarStatus(val playing: PlayingNow? = null, val route: RouteNow? = null, val calls: List<CallNow> = emptyList()) {
    override fun toString(): String = "CarStatus(redacted)"
}

data class PlayingNow(
    val state: PlayState,
    /** The player, as a person knows it. */
    val app: String,
    val title: String?,
    val artist: String? = null,
    val album: String? = null,
    /** JPEG or PNG. */
    val cover: Blob? = null,
    val lengthSeconds: Int? = null,
    val atSeconds: Int? = null,
) {
    override fun toString(): String = "PlayingNow(redacted)"
}

enum class PlayState(val code: Int) { STOPPED(1), PLAYING(2), PAUSED(3) }

/** A route that goes on. [step] is null while the map app says nothing that we understand. */
data class RouteNow(val step: RouteStep?, val arrival: Arrival? = null) {
    override fun toString(): String = "RouteNow(redacted)"
}

data class RouteStep(
    val maneuver: Maneuver,
    /** What to do, in the map app's words. */
    val cue: String?,
    val road: String?,
    val distance: Distance?,
    /** At a roundabout: which exit to take. */
    val exit: Int? = null,
)

data class Arrival(val distance: Distance?, val at: String?, val seconds: Long?)

/** [shown] is the number as the map app writes it, in [unit]. */
data class Distance(val meters: Int, val shown: String, val unit: DistanceUnit)

/** A number with a decimal needs the unit for tenths: a Honda Accord of 2026 showed no distance for "0.2" in whole miles. */
enum class DistanceUnit(val code: Int) { METERS(1), KILOMETERS(2), KILOMETER_TENTHS(3), MILES(4), MILE_TENTHS(5), FEET(6), YARDS(7) }

/** The same numbers as the types of a maneuver in Android's library for car apps. */
enum class Maneuver(val code: Int) {
    UNKNOWN(0), DEPART(1), NAME_CHANGE(2), KEEP_LEFT(3), KEEP_RIGHT(4), SLIGHT_LEFT(5), SLIGHT_RIGHT(6), LEFT(7), RIGHT(8),
    SHARP_LEFT(9), SHARP_RIGHT(10), U_TURN_LEFT(11), U_TURN_RIGHT(12), ON_RAMP_LEFT(15), ON_RAMP_RIGHT(16), OFF_RAMP_LEFT(23),
    OFF_RAMP_RIGHT(24), FORK_LEFT(25), FORK_RIGHT(26), MERGE_LEFT(27), MERGE_RIGHT(28), MERGE(29), ROUNDABOUT_CLOCKWISE(32),
    ROUNDABOUT(34), STRAIGHT(36), FERRY(37), ARRIVE(39), ARRIVE_LEFT(41), ARRIVE_RIGHT(42),
}

data class CallNow(val state: CallStage, val who: String?, val seconds: Int? = null) {
    override fun toString(): String = "CallNow($state)"
}

enum class CallStage(val code: Int) { IN_CALL(1), INCOMING(4) }

// ------------------------------------------------------------------------------------------------------ on the wire

data class PlaybackStatus(val state: Int, val source: String?, val seconds: Int?) : LinkMessage {
    override val id: Int get() = PlaybackId.STATUS
    override fun encode(): ByteArray = ProtoWriter.encode {
        int32(1, state)
        source?.let { string(2, it) }
        seconds?.let { uint32(3, it) }
    }

    companion object {
        fun decode(b: ByteArray): PlaybackStatus = Fields(b).let { PlaybackStatus(it.int(1) ?: 0, it.string(2), it.int(3)) }
    }
}

data class PlaybackMetadata(val song: String?, val artist: String?, val album: String?, val cover: Blob?, val seconds: Int?) : LinkMessage {
    override val id: Int get() = PlaybackId.METADATA
    override fun encode(): ByteArray = ProtoWriter.encode {
        song?.let { string(1, it) }
        artist?.let { string(2, it) }
        album?.let { string(3, it) }
        cover?.let { bytes(4, it.toByteArray()) }
        seconds?.let { uint32(6, it) }
    }

    override fun toString(): String = "PlaybackMetadata(redacted)"

    companion object {
        fun decode(b: ByteArray): PlaybackMetadata =
            Fields(b).let { PlaybackMetadata(it.string(1), it.string(2), it.string(3), it.bytes(4)?.toBlob(), it.int(6)) }
    }
}

data class GuidanceStatus(val active: Boolean) : LinkMessage {
    override val id: Int get() = NavigationId.STATUS
    override fun encode(): ByteArray = ProtoWriter.encode { int32(1, if (active) 1 else 2) }

    companion object {
        fun decode(b: ByteArray): GuidanceStatus = GuidanceStatus(Fields(b).int(1) == 1)
    }
}

/** The step ahead, without how far it is: that is [GuidancePosition]. */
data class GuidanceState(val step: RouteStep) : LinkMessage {
    override val id: Int get() = NavigationId.STATE
    override fun encode(): ByteArray = ProtoWriter.encode {
        message(1) {
            message(1) {
                int32(1, step.maneuver.code)
                step.exit?.let { int32(2, it) }
            }
            step.road?.let { message(2) { string(1, it) } }
            step.cue?.let { message(4) { string(1, it) } }
        }
    }

    override fun toString(): String = "GuidanceState(redacted)"
}

data class GuidancePosition(val toStep: Distance?, val arrival: Arrival?) : LinkMessage {
    override val id: Int get() = NavigationId.POSITION
    override fun encode(): ByteArray = ProtoWriter.encode {
        toStep?.let { message(1) { message(1) { distance(it) } } }
        arrival?.let { a ->
            message(2) {
                a.distance?.let { message(1) { distance(it) } }
                a.at?.let { string(2, it) }
                a.seconds?.let { varint(3, it) }
            }
        }
    }

    private fun ProtoWriter.distance(d: Distance) {
        int32(1, d.meters)
        string(2, d.shown)
        int32(3, d.unit.code)
    }

    override fun toString(): String = "GuidancePosition(redacted)"
}

/** For a car on a protocol before 1.6, which knows neither [GuidanceState] nor [GuidancePosition]. */
data class OldTurn(val step: RouteStep) : LinkMessage {
    override val id: Int get() = NavigationId.OLD_TURN
    override fun encode(): ByteArray = ProtoWriter.encode {
        (step.road ?: step.cue)?.let { string(1, it) }
        int32(2, if (step.maneuver.name.endsWith("LEFT")) 1 else if (step.maneuver.name.endsWith("RIGHT")) 2 else 3)
        int32(3, event(step.maneuver))
        step.exit?.let { int32(5, it) }
    }

    private fun event(m: Maneuver): Int = when (m) {
        Maneuver.UNKNOWN -> 0
        Maneuver.DEPART -> 1
        Maneuver.NAME_CHANGE -> 2
        Maneuver.SLIGHT_LEFT, Maneuver.SLIGHT_RIGHT, Maneuver.KEEP_LEFT, Maneuver.KEEP_RIGHT -> 3
        Maneuver.LEFT, Maneuver.RIGHT -> 4
        Maneuver.SHARP_LEFT, Maneuver.SHARP_RIGHT -> 5
        Maneuver.U_TURN_LEFT, Maneuver.U_TURN_RIGHT -> 6
        Maneuver.ON_RAMP_LEFT, Maneuver.ON_RAMP_RIGHT -> 7
        Maneuver.OFF_RAMP_LEFT, Maneuver.OFF_RAMP_RIGHT -> 8
        Maneuver.FORK_LEFT, Maneuver.FORK_RIGHT -> 9
        Maneuver.MERGE, Maneuver.MERGE_LEFT, Maneuver.MERGE_RIGHT -> 10
        Maneuver.ROUNDABOUT, Maneuver.ROUNDABOUT_CLOCKWISE -> 13
        Maneuver.STRAIGHT -> 14
        Maneuver.FERRY -> 16
        Maneuver.ARRIVE, Maneuver.ARRIVE_LEFT, Maneuver.ARRIVE_RIGHT -> 19
    }

    override fun toString(): String = "OldTurn(redacted)"
}

data class OldTurnDistance(val distance: Distance) : LinkMessage {
    override val id: Int get() = NavigationId.OLD_DISTANCE
    override fun encode(): ByteArray = ProtoWriter.encode {
        int32(1, distance.meters)
        distance.shown.replace(',', '.').toDoubleOrNull()?.let { int32(3, (it * 1_000).toInt()) }
        int32(4, distance.unit.code)
    }
}

data class PhoneStatus(val calls: List<CallNow>) : LinkMessage {
    override val id: Int get() = PhoneId.STATUS
    override fun encode(): ByteArray = ProtoWriter.encode {
        calls.forEach { c ->
            message(1) {
                int32(1, c.state.code)
                c.seconds?.let { uint32(2, it) }
                c.who?.let { string(4, it) }
            }
        }
    }
}

object PlaybackId {
    const val STATUS: Int = 0x8001
    const val METADATA: Int = 0x8003
}

object NavigationId {
    const val START: Int = 0x8001
    const val STOP: Int = 0x8002
    const val STATUS: Int = 0x8003
    const val OLD_TURN: Int = 0x8004
    const val OLD_DISTANCE: Int = 0x8005
    const val STATE: Int = 0x8006
    const val POSITION: Int = 0x8007
}

object PhoneId {
    const val STATUS: Int = 0x8001
}
