// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.automation

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

import kotlinx.serialization.json.Json
import java.security.MessageDigest

/**
 * When a rule's trigger fires. Every trigger is an *edge*, never a level: it fires once when something becomes true,
 * and must be re-armed before it can fire again. A trigger about the car is evaluated per car session; a new session
 * starts disarmed. The ones that do not [needsCar] are also watched without one.
 */
@Serializable
sealed interface Trigger {
    /** Can only fire while a car is connected, and a run it started is dropped when that car is gone first. */
    val needsCar: Boolean get() = true

    /**
     * "Whenever I park." Fires when the policy decision becomes `VerifiedPark` **after driving has been positively
     * observed earlier in the same car session and since the last time this rule fired**, and the Park evidence has
     * then persisted for [dwellMs] of consecutive evaluations.
     *
     * - "Driving observed" means a `Driving` decision: speed above zero, the head unit's restriction flag, or a gear
     *   other than Park. A stop at a light (zero speed, gear still Drive) is `Driving`, so it neither fires nor
     *   un-arms the rule; and zero speed alone is `Unknown`, which is not parking either.
     * - A sensor gap (`Unknown`) never fires by itself and counts as neither driving nor parked. It does not disarm
     *   the rule, but it restarts the dwell: after a gap, Park must be re-established from fresh trusted samples that
     *   persist for [dwellMs] (default 1 s) before the rule fires.
     * - Repeated Park samples after firing do not fire again. The rule re-arms only when driving is observed again.
     * - A new car session starts disarmed: connecting to an already-parked car is not a parking event.
     * - Park flapping for less than [dwellMs] at a time never fires.
     *
     * This deliberately differs from the earlier project, whose `drive-gap-park` fixture expected no run after a gap.
     */
    @Serializable
    @SerialName("became_parked")
    data class BecameParked(val dwellMs: Long = DEFAULT_DWELL_MS) : Trigger

    /**
     * "Whenever I start driving." Fires when the car first moves in a session (speed above zero, or the car's own
     * restriction flag), whether or not Park was ever confirmed: some cars never confirm it. After that, only verified
     * Park that persisted for [parkedDwellMs] makes another start possible, and then any `Driving` decision is one, the
     * gear leaving Park included. So a stop at a light is never followed by a "start".
     *
     * - A gear other than Park does not count by itself before Park was confirmed: a manual car stands in neutral.
     * - Connecting while already moving counts as the start of that session.
     * - A rule approved, resumed or edited while the car is already moving waits for the next Park.
     */
    @Serializable
    @SerialName("started_driving")
    data class StartedDriving(val parkedDwellMs: Long = DEFAULT_DWELL_MS) : Trigger

    /**
     * Fires when a numeric signal crosses [threshold] (in the signal's own unit) in [direction]. It is armed by a fresh
     * reading on the other side of the threshold in this session, fires on the first fresh reading across it, and
     * must be re-armed by a reading back on the other side. An unknown or stale reading changes nothing, so a gap is
     * neither side.
     */
    @Serializable
    @SerialName("signal_crossed")
    data class SignalCrossed(val signal: String, val direction: Direction, val threshold: Double) : Trigger

    /**
     * Fires when an on/off reading changes to [on]. Armed by a fresh reading of the opposite in this session, so what
     * was already on when the car connected does not fire.
     */
    @Serializable
    @SerialName("signal_switched")
    data class SignalSwitched(val signal: String, val on: Boolean) : Trigger

    /** Fires once at the start of every car session. A connection that drops and comes back is the same session. */
    @Serializable
    @SerialName("car_connected")
    data object CarConnected : Trigger

    /** Fires when a car session ends for good: the car is gone, not merely the link for a moment. */
    @Serializable
    @SerialName("car_disconnected")
    data object CarDisconnected : Trigger {
        override val needsCar: Boolean get() = false
    }

    /**
     * Fires at [minuteOfDay] (0 to 1439, local time) on [days] (1 Monday to 7 Sunday; empty: every day). Up to
     * [GRACE_MINUTES] late counts, because a phone sleeps; later than that it is recorded as missed.
     */
    @Serializable
    @SerialName("time_of_day")
    data class TimeOfDay(val minuteOfDay: Int, val days: List<Int> = emptyList()) : Trigger {
        override val needsCar: Boolean get() = false

        companion object {
            const val GRACE_MINUTES: Long = 10
        }
    }

    /**
     * Fires when it gets [dark], or light: by the car's own night setting while it sends one, else by the phone
     * ([Surroundings.dark]). What it already was when the rule was turned on does not fire.
     */
    @Serializable
    @SerialName("light_changed")
    data class LightChanged(val dark: Boolean) : Trigger {
        override val needsCar: Boolean get() = false
    }

    enum class Direction { ABOVE, BELOW }

    companion object {
        /** About one second of consecutive evaluations. */
        const val DEFAULT_DWELL_MS: Long = 1_000
    }
}

/** A condition that must hold when the trigger fires. Anything not provably true counts as not satisfied. */
@Serializable
sealed interface Condition {
    /** A yes/no expression in the `expr` language, over signals: `speed < 5 km/h and fuel_level > 20 %`. */
    @Serializable
    @SerialName("expr")
    data class Expr(val text: String) : Condition
}

/** In which driving decisions an action may run. The default is the conservative one. */
@Serializable
enum class Allowance {
    /** Only while the car is in verified Park, checked again immediately before the action. */
    VERIFIED_PARK_ONLY,

    /** Any state; for glanceable, non-interactive actions. */
    ANY_STATE,
}

/**
 * An opaque, typed command: an id and string parameters. `:vehicle` never interprets it; an [ActionExecutor]
 * implemented elsewhere does (for example `open_app` with `package=...` and `pane=...`).
 */
@Serializable
data class ActionSpec(
    val command: String,
    val parameters: Map<String, String> = emptyMap(),
    val allowance: Allowance = Allowance.VERIFIED_PARK_ONLY,
)

/** [cooldownMs] is the least time between two runs of the rule; [oncePerTrip] allows one run per car session. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class Limits(
    val cooldownMs: Long = 60_000,
    val oncePerTrip: Boolean = false,
    /**
     * It pauses itself as it runs for the first time, or once its time of day was missed. Written only when it is so: it is part of
     * the fingerprint, and rules approved before there was such a limit have to stay approved.
     */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val once: Boolean = false,
)

/** Records that a person approved exactly the definition whose [fingerprint] is stored. */
@Serializable
data class Approval(val fingerprint: String, val approvedAtMs: Long, val approvedBy: String)

/**
 * One automation. A rule does nothing until it is approved, and approval is bound to its definition (trigger,
 * conditions, actions, limits): changing any of them makes the stored fingerprint stop matching, so an edited rule
 * is unapproved again. Name and pause state are not part of the definition.
 */
@Serializable
data class AutomationRule(
    val id: String,
    val name: String,
    val trigger: Trigger,
    val conditions: List<Condition> = emptyList(),
    val actions: List<ActionSpec>,
    val limits: Limits = Limits(),
    val revision: Int = 1,
    val paused: Boolean = false,
    val approval: Approval? = null,
) {
    /** A SHA-256 of the canonical definition. Equal definitions have equal fingerprints. */
    val fingerprint: String by lazy { fingerprintOf(this) }

    val isApproved: Boolean get() = approval?.fingerprint == fingerprint

    /** Approved and not paused: the only state in which the engine watches the trigger. */
    val isActive: Boolean get() = isApproved && !paused

    /** The same rule approved as it stands. */
    fun approvedAs(approvedBy: String, atMs: Long): AutomationRule =
        copy(approval = Approval(fingerprint, atMs, approvedBy))

    private companion object {
        val canonical = Json { encodeDefaults = true }

        @Serializable
        class Definition(
            val trigger: Trigger,
            val conditions: List<Condition>,
            val actions: List<ActionSpec>,
            val limits: Limits
        )

        fun fingerprintOf(rule: AutomationRule): String {
            val definition = Definition(
                rule.trigger,
                rule.conditions,
                rule.actions.map { it.copy(parameters = it.parameters.toSortedMap()) },
                rule.limits,
            )
            val bytes = canonical.encodeToString(Definition.serializer(), definition).toByteArray(Charsets.UTF_8)
            return MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        }
    }
}

/** The result of decoding a versioned JSON document. */
sealed interface Decoded<out T> {
    data class Ok<T>(val value: T) : Decoded<T>

    /** The document names a schema version this build does not read. Nothing was changed. */
    data class UnsupportedVersion(val found: Int?, val supported: Int) : Decoded<Nothing>

    data class Malformed(val message: String) : Decoded<Nothing>
}

@Serializable
private class RuleBookFile(val schemaVersion: Int, val rules: List<AutomationRule>)

/** Reads and writes the rules as JSON with a `schemaVersion`. Approvals are part of it, so a restart keeps them. */
object RuleBookJson {
    const val SCHEMA_VERSION: Int = 1

    private val json = Json { encodeDefaults = true; prettyPrint = true }

    fun encode(rules: List<AutomationRule>): String =
        json.encodeToString(RuleBookFile.serializer(), RuleBookFile(SCHEMA_VERSION, rules))

    fun decode(text: String): Decoded<List<AutomationRule>> = decodeVersioned(text, SCHEMA_VERSION, json) {
        json.decodeFromString(RuleBookFile.serializer(), text).rules
    }
}

internal fun <T> decodeVersioned(text: String, supported: Int, json: Json, read: () -> T): Decoded<T> {
    val version = try {
        (json.parseToJsonElement(text) as? kotlinx.serialization.json.JsonObject)
            ?.get("schemaVersion")?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull() }
    } catch (e: kotlinx.serialization.SerializationException) {
        return Decoded.Malformed(e.message ?: "not JSON")
    }
    if (version != supported) return Decoded.UnsupportedVersion(version, supported)
    return try {
        Decoded.Ok(read())
    } catch (e: kotlinx.serialization.SerializationException) {
        Decoded.Malformed(e.message ?: "does not match the schema")
    } catch (e: IllegalArgumentException) {
        Decoded.Malformed(e.message ?: "does not match the schema")
    }
}
