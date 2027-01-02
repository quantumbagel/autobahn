// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.places

import dev.quantumbagel.autobahn.link.message.Arrival
import dev.quantumbagel.autobahn.link.message.Distance
import dev.quantumbagel.autobahn.link.message.DistanceUnit
import dev.quantumbagel.autobahn.link.message.Maneuver
import dev.quantumbagel.autobahn.link.message.RouteNow
import dev.quantumbagel.autobahn.link.message.RouteStep
import kotlin.math.roundToInt

/**
 * A map app's words as the car's own displays want them: an arrow, a number and a unit. The arrow is read from English
 * only. In another language the car gets the words and the distance without one, which is better than a wrong arrow.
 */
internal object Maneuvers {
    /** [clockwise]: traffic goes round a roundabout that way, as where people drive on the left. */
    fun step(turn: NextTurn, clockwise: Boolean = false): RouteStep {
        val words = turn.turn?.substringBeforeNextInstruction()
        val maneuver = words?.let { of(it, clockwise) } ?: Maneuver.UNKNOWN
        val round = maneuver == Maneuver.ROUNDABOUT || maneuver == Maneuver.ROUNDABOUT_CLOCKWISE
        val road = turn.road ?: words?.let { ROAD.find(it)?.groupValues?.get(1) }
        return RouteStep(maneuver, words ?: road, road, distance(turn.distance), exit = if (round) words?.let(::exit) else null)
    }

    fun route(turn: NextTurn, clockwise: Boolean = false): RouteNow {
        val left = turn.distanceLeft?.let(::distance)
        val arrival = Arrival(left, turn.eta, turn.left?.let(::seconds)).takeUnless { left == null && turn.eta == null && it.seconds == null }
        return RouteNow(step(turn, clockwise), arrival)
    }

    fun of(words: String, clockwise: Boolean = false): Maneuver {
        // A road can be called "Left Bank": what to do comes before the road's name.
        val first = words.substringBeforeNextInstruction().lowercase()
        val said = first.split(BEFORE_ROAD, limit = 2).first()
        val tokens = WORDS.findAll(said).map { it.value }.toSet()
        fun has(vararg any: String) = any.any(tokens::contains)
        if (has("left") && has("right")) return Maneuver.UNKNOWN
        fun side(left: Maneuver, right: Maneuver, neither: Maneuver) =
            if (has("left")) left else if (has("right")) right else neither
        return when {
            has("roundabout", "rotary") || "traffic circle" in said -> if (clockwise) Maneuver.ROUNDABOUT_CLOCKWISE else Maneuver.ROUNDABOUT
            U_TURN.containsMatchIn(said) -> side(Maneuver.U_TURN_LEFT, Maneuver.U_TURN_RIGHT, if (clockwise) Maneuver.U_TURN_RIGHT else Maneuver.U_TURN_LEFT)
            has("destination", "arrive") -> side(Maneuver.ARRIVE_LEFT, Maneuver.ARRIVE_RIGHT, Maneuver.ARRIVE)
            has("ferry") -> Maneuver.FERRY
            has("merge") -> side(Maneuver.MERGE_LEFT, Maneuver.MERGE_RIGHT, Maneuver.MERGE)
            has("fork") -> side(Maneuver.FORK_LEFT, Maneuver.FORK_RIGHT, Maneuver.UNKNOWN)
            has("exit") -> side(Maneuver.OFF_RAMP_LEFT, Maneuver.OFF_RAMP_RIGHT, if (clockwise) Maneuver.OFF_RAMP_LEFT else Maneuver.OFF_RAMP_RIGHT)
            has("ramp") -> side(Maneuver.ON_RAMP_LEFT, Maneuver.ON_RAMP_RIGHT, Maneuver.UNKNOWN)
            has("keep") -> side(Maneuver.KEEP_LEFT, Maneuver.KEEP_RIGHT, Maneuver.STRAIGHT)
            has("sharp") -> side(Maneuver.SHARP_LEFT, Maneuver.SHARP_RIGHT, Maneuver.UNKNOWN)
            has("slight", "bear") -> side(Maneuver.SLIGHT_LEFT, Maneuver.SLIGHT_RIGHT, Maneuver.UNKNOWN)
            has("turn") -> side(Maneuver.LEFT, Maneuver.RIGHT, Maneuver.UNKNOWN)
            has("straight", "continue") -> Maneuver.STRAIGHT
            HEAD.containsMatchIn(said) -> Maneuver.DEPART
            else -> Maneuver.UNKNOWN
        }
    }

    fun distance(words: String): Distance? {
        val (number, name) = LENGTH.matchEntire(words.trim().lowercase())?.destructured ?: return null
        // "1,000 ft" is a thousand, "1,5 km" is one and a half. Nobody says a thousandth of a kilometre.
        val thousands = THOUSANDS.matches(number)
        val tenths = !thousands && number.any { it == '.' || it == ',' }
        val (unit, meters) = when {
            name.startsWith("km") || name == "км" -> (if (tenths) DistanceUnit.KILOMETER_TENTHS else DistanceUnit.KILOMETERS) to 1_000.0
            name.startsWith("mi") -> (if (tenths) DistanceUnit.MILE_TENTHS else DistanceUnit.MILES) to 1_609.344
            name.startsWith("f") -> DistanceUnit.FEET to 0.3048
            name.startsWith("y") -> DistanceUnit.YARDS to 0.9144
            else -> DistanceUnit.METERS to 1.0
        }
        val value = (if (thousands) number.filter(Char::isDigit) else number.replace(',', '.')).toDoubleOrNull() ?: return null
        return Distance((value * meters).roundToInt(), number, unit)
    }

    fun seconds(words: String): Long? = SPAN.findAll(words.lowercase()).map { m ->
        val n = m.groupValues[1].toLong()
        when (m.groupValues[2].first()) {
            'd' -> n * 86_400
            'h', 's', 'ч' -> n * 3_600
            else -> n * 60
        }
    }.toList().takeIf { it.isNotEmpty() }?.sum()

    private fun exit(words: String): Int? = EXIT.find(words.lowercase())?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 1..20 }

    private fun String.substringBeforeNextInstruction(): String {
        val first = split(THEN, limit = 2).first().trim()
        // “At the roundabout, take the 2nd exit” describes just one turn.
        val command = first.split(NEXT, limit = 2).first().trim()
        return if (ROUND.containsMatchIn(command)) first else command
    }

    private val BEFORE_ROAD = Regex("""\s+(?:onto|on to|towards?|at|to(?! (?:the )?(?:left|right)\b))\s+""")
    private val THEN = Regex("""[,;]?\s*\b(?:and\s+)?then\b""", RegexOption.IGNORE_CASE)
    private val ROUND = Regex("""\b(?:roundabout|rotary|traffic circle)\b""", RegexOption.IGNORE_CASE)
    private val NEXT = Regex("""[;,]\s*(?=(?:turn|keep|take|bear|continue|merge|make|exit)\b)""", RegexOption.IGNORE_CASE)
    private val WORDS = Regex("""\b[a-z]+\b""")
    private val U_TURN = Regex("""\bu[-‑ ]turn\b""")
    private val HEAD = Regex("""\bhead\b""")
    private val ROAD = Regex("""\b(?:onto|towards?) (.+)$""", RegexOption.IGNORE_CASE)
    private val EXIT = Regex("""(\d{1,2})(?:st|nd|rd|th) exit""")
    private val LENGTH = Regex("""(\d[\d.,]*)\s?([a-zкм]+)\.?""")
    private val THOUSANDS = Regex("""\d{1,3}(?:[.,]000)""")
    private val SPAN = Regex("""(\d{1,3})\s?(d|h|std|ч|min|мин)""")
}
