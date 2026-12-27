// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.policy

import dev.quantumbagel.autobahn.vehicle.signals.GearPosition
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * What a person (or a developer, through a [VehicleProfile]) says about how one car delivers its gear. The default is
 * [AUTOMATIC]: Autobahn works it out (see [GearDeliveryResolver]).
 *
 * @param wire the stable lower-case name for JSON, logs and tests; never renamed or reused.
 */
@Serializable
enum class GearDeliverySetting(val wire: String) {
    @SerialName("automatic")
    AUTOMATIC("automatic"),

    /** The car repeats its gear: an old reading is stale. This is the strict behaviour. */
    @SerialName("periodic")
    PERIODIC("periodic"),

    /** The car sends its gear only when it changes: a Park report is kept while the car stays observable. */
    @SerialName("on_change")
    ON_CHANGE("on_change"),
}

/** What Autobahn has concluded about a car's gear delivery, as one of its answers. */
@Serializable
enum class LearnedDelivery(val wire: String) {
    @SerialName("periodic")
    PERIODIC("periodic"),

    @SerialName("on_change")
    ON_CHANGE("on_change"),
}

/** How the car is being treated. [UNDETERMINED] is treated like [ON_CHANGE] until the car is seen repeating its gear. */
enum class DeliveryMode(val wire: String) {
    PERIODIC("periodic"),
    ON_CHANGE("on_change"),
    UNDETERMINED("undetermined"),
}

/** Where the [DeliveryMode] in effect came from. */
enum class DeliverySource(val wire: String) {
    /** An explicit setting for this car (or a [VehicleProfile] entry). */
    USER_SETTING("user_setting"),

    /** The small built-in table of car models known to report gear only on change ([BuiltInCars]). */
    BUILT_IN("built_in"),

    /** Learned from this car's own gear stream ([GearLearner]) and remembered. */
    LEARNED("learned"),

    /** Nothing is known yet, so on-change is assumed; the first time the car repeats its gear this ends. */
    ASSUMED_UNDETERMINED("assumed_undetermined"),
}

/** The delivery mode in effect and its source. [holdsPark] is whether a trusted Park report may be kept beyond 2 s. */
data class GearDeliveryResolution(val mode: DeliveryMode, val source: DeliverySource) {
    val holdsPark: Boolean get() = mode != DeliveryMode.PERIODIC
}

/** Why a trusted Park report is, or is not, being kept. Stable [wire] names; never renamed or reused. */
enum class GearHoldCode(val wire: String) {
    /** The Park report is within its freshness window: nothing needs to be held. */
    FRESH("fresh"),

    /**
     * An old Park report is being kept: link continuously up since, link alive now, no movement since, and speed or
     * driving status arriving within the car's limit ([DrivingPolicy.holdStatus]).
     */
    HELD("held"),

    /** The newest gear report from the car is not a trusted Park. */
    NO_PARK_REPORT("no_park_report"),

    /** The car repeats its gear (set, built in or learned), so an old report is stale. */
    NOT_HELD_PERIODIC("not_held_periodic"),

    /** The link dropped (or a new session began) since the report: the car must report its gear again. */
    NOT_HELD_LINK_INTERRUPTED("not_held_link_interrupted"),

    /** The link has been reported alive before, but not within the freshness window. */
    NOT_HELD_LINK_SILENT("not_held_link_silent"),

    /** Nobody has reported the link alive in this connection, so there is nothing to keep an old report on. */
    NOT_HELD_NO_LIVENESS_REPORTS("not_held_no_liveness_reports"),

    /** Fresh speed above zero or the car's restriction flag overrides an old Park report immediately. */
    NOT_HELD_CONTRARY_EVIDENCE("not_held_contrary_evidence"),

    /** The car's sensor channel was lost (closed, refused, a required sensor rejected or unanswered): nothing is kept. */
    NOT_HELD_SENSORS_LOST("not_held_sensors_lost"),

    /** Neither speed nor the driving-restricted status was declared or delivered, so movement could not be seen. */
    NOT_HELD_NO_MOVEMENT_SIGNAL("not_held_no_movement_signal"),

    /**
     * No longer produced: the optional "car data" rule it belonged to became the always-on movement-data limit
     * ([NOT_HELD_MOVEMENT_DATA_STALE]). Kept so the wire name is never reused.
     */
    NOT_HELD_CAR_DATA_QUIET("not_held_car_data_quiet"),

    /**
     * Movement could be seen earlier in this connection, but every movement sensor that was providing (speed, driving
     * status) has since been reported unavailable: nothing is kept until one delivers again.
     */
    NOT_HELD_MOVEMENT_LOST("not_held_movement_lost"),

    /**
     * Movement can be seen again after a loss (every movement sensor failed, or their readings stopped for longer than
     * the car's limit), but the car has not reported its gear since: the old Park is not kept.
     */
    NOT_HELD_GEAR_NOT_REESTABLISHED("not_held_gear_not_reestablished"),

    /**
     * Something showed movement (speed above zero, the restriction flag, a gear other than Park; any source) after the
     * Park report was received. The report never counts again, even once that evidence is stale: Park must be reported
     * anew.
     */
    NOT_HELD_MOVED_SINCE_PARK("not_held_moved_since_park"),

    /** No trusted speed or driving-status reading (and no new Park report) has arrived within the car's limit. */
    NOT_HELD_MOVEMENT_DATA_STALE("not_held_movement_data_stale"),
}

/**
 * Why Park is, or is not, being kept, and how this car's gear delivery was decided. Built fresh by every evaluation
 * ([VehicleView.gear], [DrivingMonitor.gearExplanation]); it is separate from [DrivingDecision] so decisions keep
 * their identity. Branch on the [GearHoldCode], [DeliveryMode] and [DeliverySource] (stable); show the sentences.
 *
 * @param lastReport the newest gear position any source reported, or null.
 * @param lastReportAgeMs how long ago that was, or null.
 */
data class GearExplanation(
    val mode: DeliveryMode,
    val source: DeliverySource,
    val hold: GearHoldCode,
    val lastReport: GearPosition?,
    val lastReportAgeMs: Long?,
    /** The evidence a [DeliverySource.LEARNED] mode rests on; null for any other source. */
    val learnedBecause: LearnEvidence? = null,
    /** How long ago the car's sensor channel last delivered anything in this connection; null when it has not. */
    val carDataAgeMs: Long? = null,
    /**
     * How long a held Park may go without a trusted speed or driving-status reading for this car (always in force:
     * [GearDeliveryResolver.movementRequirement]).
     */
    val movementRequiredWithinMs: Long = GearDeliveryResolver.DEFAULT_MOVEMENT_WITHIN_MS,
    /** How long ago this connection's newest trusted speed or driving-status reading arrived; null when none has. */
    val movementDataAgeMs: Long? = null,
    /** Why the sensor channel is lost, or null while it is not. */
    val sensorsLost: SensorLossReason? = null,
    /** Whether movement can be seen (speed or driving status declared or delivered) in this connection. */
    val movementObservable: Boolean = true,
    /** True when the car's sensor channel has delivered nothing at all in this connection. */
    val noCarDataYet: Boolean = false,
    /**
     * The movement sensors (speed, driving status) the head unit reported unavailable in this connection and that have
     * not delivered since. Empty while all is well. With one entry and [movementObservable] true, the other still shows
     * movement and a Park report may still be kept ([sentence] says so).
     */
    val movementUnavailable: Set<VehicleSensor> = emptySet(),
    /** A finer cause for [sensorsLost] when the head unit's link gave one, else null. [lossSentence] uses it. */
    val sensorsLostDetail: SensorLossDetail? = null,
) {
    /** Why the sensor channel is lost, as one sentence (the finer cause when there is one), or null while it is not. */
    val lossSentence: String? get() = sensorsLostDetail?.sentence ?: sensorsLost?.sentence

    /** When one movement sensor is down but the other still shows movement: says so; otherwise null. */
    private val oneSensorDownSentence: String?
        get() {
            if (!movementObservable || movementUnavailable.isEmpty()) return null
            return when {
                VehicleSensor.SPEED in movementUnavailable && VehicleSensor.DRIVING_STATUS !in movementUnavailable ->
                    "Speed data stopped. Driving status still works."

                VehicleSensor.DRIVING_STATUS in movementUnavailable && VehicleSensor.SPEED !in movementUnavailable ->
                    "Driving status stopped. Speed data still works."

                else -> null
            }
        }

    /**
     * True when a Park report is being kept and the car has sent no data for more than [CAR_DATA_QUIET_MS], which only a
     * car limit above that allows: the app can show it ("No data from your car for 45 s.").
     */
    val carDataQuiet: Boolean get() = held && (noCarDataYet || (carDataAgeMs ?: 0L) > CAR_DATA_QUIET_MS)

    /** What a learned mode rests on ("It sent no gear for 36 s ..."), to follow [deliverySentence]; else null. */
    val learnedSentence: String? get() = learnedBecause?.sentence

    /** True when an old Park report is being kept (verified Park would have lapsed without it). */
    val held: Boolean get() = hold == GearHoldCode.HELD

    val modeCode: String get() = mode.wire
    val sourceCode: String get() = source.wire
    val holdCode: String get() = hold.wire

    /** How this car's gear delivery was decided, as a sentence. */
    val deliverySentence: String
        get() {
            val by = when (source) {
                DeliverySource.USER_SETTING -> " Set by you."
                DeliverySource.BUILT_IN -> " Known for this model."
                DeliverySource.LEARNED -> " Learned from this car."
                DeliverySource.ASSUMED_UNDETERMINED -> ""
            }
            return when (mode) {
                DeliveryMode.ON_CHANGE -> "This car sends its gear only when it changes.$by"
                DeliveryMode.PERIODIC -> "This car repeats its gear.$by"
                DeliveryMode.UNDETERMINED ->
                    "Not known yet how this car sends its gear. Treated as only when it changes, until it repeats."
            }
        }

    /**
     * Why Park is or is not being kept, in a few words, for example "Park reported 4 min ago, no movement since. This
     * car sends its gear only when it changes.".
     */
    val sentence: String
        get() {
            val age = lastReportAgeMs?.let(::ageText) ?: "a while"
            val why = when (mode) {
                DeliveryMode.ON_CHANGE -> "This car sends its gear only when it changes."
                else -> "This car hasn't repeated its gear."
            }
            val quiet = if (noCarDataYet) "No data from your car yet." else carDataAgeMs?.let { "No data from your car for ${ageText(it)}." }
                ?: "No data from your car for a while."
            return when (hold) {
                GearHoldCode.FRESH -> "Park reported $age ago."
                GearHoldCode.HELD -> (
                        if (carDataQuiet) {
                            "$quiet Park is kept for up to ${ageText(movementRequiredWithinMs)}."
                        } else {
                            "Park reported $age ago, no movement since. $why"
                        }
                        ) + (oneSensorDownSentence?.let { " $it" } ?: "")

                GearHoldCode.NO_PARK_REPORT -> "Your car hasn't reported Park."
                GearHoldCode.NOT_HELD_PERIODIC -> "Park report too old. This car repeats its gear."
                GearHoldCode.NOT_HELD_LINK_INTERRUPTED -> "Connection dropped. Gear not reported since."
                GearHoldCode.NOT_HELD_LINK_SILENT -> "Connection went quiet. Last gear report too old."
                GearHoldCode.NOT_HELD_NO_LIVENESS_REPORTS -> "Can't tell if the connection is live."
                GearHoldCode.NOT_HELD_CONTRARY_EVIDENCE -> "Your car reports movement or restrictions."
                GearHoldCode.NOT_HELD_SENSORS_LOST -> "Your car stopped sending data."
                GearHoldCode.NOT_HELD_NO_MOVEMENT_SIGNAL -> "Your car doesn't send speed or driving status."
                GearHoldCode.NOT_HELD_MOVEMENT_LOST -> "Speed and driving status stopped."
                GearHoldCode.NOT_HELD_GEAR_NOT_REESTABLISHED -> "Movement data is back. Gear not reported since."
                GearHoldCode.NOT_HELD_CAR_DATA_QUIET -> quiet
                GearHoldCode.NOT_HELD_MOVED_SINCE_PARK -> "Your car moved after it reported Park."
                GearHoldCode.NOT_HELD_MOVEMENT_DATA_STALE -> {
                    val limit = ageText(movementRequiredWithinMs)
                    val stale = movementDataAgeMs?.takeIf { it > movementRequiredWithinMs }
                    (stale?.let { "No speed or driving status for ${ageText(it)}." }
                        ?: "No speed or driving status since Park.") + " This car's limit is $limit."
                }
            }
        }

    companion object {
        /** Car data older than this, with Park held on link liveness alone, is called out in the sentence. */
        const val CAR_DATA_QUIET_MS: Long = 30_000

        /** Nothing known: the value a [VehicleView] built without a monitor carries. */
        val UNKNOWN: GearExplanation = GearExplanation(
            DeliveryMode.UNDETERMINED, DeliverySource.ASSUMED_UNDETERMINED, GearHoldCode.NO_PARK_REPORT, null, null,
        )

        /** A short human age: "less than a second", "7 s", "4 min", "1 h 5 min". */
        fun ageText(ms: Long): String {
            val s = ms / 1000
            return when {
                ms < 1000 -> "less than a second"
                s < 60 -> "$s s"
                s < 3600 -> "${s / 60} min"
                else -> "${s / 3600} h ${(s % 3600) / 60} min"
            }
        }
    }
}

/**
 * A car model known to report its gear only on change, with the evidence it is listed on. Matched by
 * [CarKeys.of] keys; a car whose key does not match is simply not on the list (it is then learned, or assumed).
 */
data class BuiltInCar(
    val make: String,
    val model: String,
    val year: String,
    val delivery: LearnedDelivery,
    val evidence: String,
) {
    val key: String get() = requireNotNull(CarKeys.of(make, model, year)) { "a built-in car needs a make and a model" }
}

/** The built-in table. Small on purpose: a car is listed only where the project's own notes record how it delivers gear. */
class BuiltInCars(cars: List<BuiltInCar>) {
    private val byKey: Map<String, BuiltInCar> = cars.associateBy { it.key }

    init {
        require(byKey.size == cars.size) { "each car may be listed once" }
    }

    val all: List<BuiltInCar> get() = byKey.values.toList()

    fun lookup(carKey: String?): BuiltInCar? = carKey?.let { byKey[it] }

    companion object {
        val NONE: BuiltInCars = BuiltInCars(emptyList())

        /**
         * - 2023 Honda Accord: our notes record that it "sends its gear only when it changes, never when it
         *   connects" and never sends the parking brake (first drive 2026-12-05). There is no log of it in this repository.
         *
         * Not listed: the 2016 Ford Expedition. The notes record no gear behaviour for it (and no log).
         */
        val STANDARD: BuiltInCars = BuiltInCars(
            listOf(
                BuiltInCar(
                    make = "Honda", model = "Accord", year = "2023", delivery = LearnedDelivery.ON_CHANGE,
                    evidence = "Project notes (first drive 2026-12-05): " +
                            "the car sends gear only when it changes, never at connect. No log in this repository.",
                ),
            ),
        )
    }
}

/**
 * Builds **the** car key: what the built-in table, the persisted settings and everything learned about a car are filed
 * under, from what the head unit says about itself. Use [of] with the five identity fields everywhere a per-car key is
 * needed, so one car has one key.
 *
 * ### The canonical form
 *
 * Every part is cleaned the same way: control characters and the delimiters `/`, `;` and `=` become spaces, runs of
 * white space collapse to one, the ends are trimmed, the text is lower-cased (`Locale.ROOT`) and cut at [MAX_PART]
 * characters; a part that is then empty is missing.
 *
 * 1. **`make/model/year`** when the make and the model are present, e.g. `honda/accord/2023`. A missing year is the
 *    word `unknown` (a different car key from the same car with its year, deliberately: a 2019 Accord is not known to
 *    behave like the 2023 one). The head unit's own make and model, the software build and version and the display name
 *    are **not** part of this key, so a head-unit update does not make the car a stranger.
 * 2. **`partial:make=..;model=..;year=..;hu-make=..;hu-model=..`** when the make or the model is missing but at least
 *    one of the five parts is present: the parts that are there, labelled, in that fixed order, so a missing part never
 *    shifts another's meaning. It never matches the built-in table.
 * 3. **null** when none of the five is present: the car is not identified, and nothing is remembered for it. There is
 *    no shared "unknown car" key.
 *
 * Any other string is also a valid key to the resolver; it just never matches the table.
 */
object CarKeys {
    /** The longest part kept. */
    const val MAX_PART: Int = 64

    private val WHITE_SPACE = Regex("[\\s\\p{Z}]+")
    private val CONTROL_OR_DELIMITER = Regex("[\\p{Cntrl}/;=]")

    /** One identity part, cleaned as described above, or null when nothing is left. */
    fun clean(raw: String?): String? {
        if (raw == null) return null
        val s = raw.replace(CONTROL_OR_DELIMITER, " ").replace(WHITE_SPACE, " ").trim().lowercase(java.util.Locale.ROOT)
        if (s.isEmpty()) return null
        return if (s.length <= MAX_PART) s else s.take(MAX_PART).trim()
    }

    /**
     * The key for a head unit's identity: pass its `make`, `model`, `year`, `headUnitMake` and `headUnitModel` (all
     * nullable; the software build, version and display name are not needed). See the class comment for the form.
     */
    fun of(
        make: String?,
        model: String?,
        year: String?,
        headUnitMake: String? = null,
        headUnitModel: String? = null,
    ): String? {
        val m = clean(make)
        val d = clean(model)
        if (m != null && d != null) return "$m/$d/${clean(year) ?: "unknown"}"
        val parts = listOf(
            "make" to m,
            "model" to d,
            "year" to clean(year),
            "hu-make" to clean(headUnitMake),
            "hu-model" to clean(headUnitModel)
        )
            .mapNotNull { (label, v) -> v?.let { "$label=$it" } }
        return if (parts.isEmpty()) null else "partial:" + parts.joinToString(";")
    }
}
