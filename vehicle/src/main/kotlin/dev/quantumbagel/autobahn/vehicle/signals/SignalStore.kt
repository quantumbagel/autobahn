// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.signals

import dev.quantumbagel.autobahn.vehicle.time.VehicleClock

/** Whether a sample is recent enough to count, at one instant. */
enum class Freshness { FRESH, STALE, FROM_FUTURE, MISSING }

/**
 * One signal as seen at one instant: value, unit, source, observation time and age.
 *
 * [value] is the sample's value only when the sample is [Freshness.FRESH] and the source reported a value; otherwise it
 * is [SignalValue.Unknown] with the reason, so a stale or missing reading can never be mistaken for a number.
 */
data class SignalReading(
    val id: SignalId,
    val value: SignalValue,
    val unit: SignalUnit?,
    val source: SignalSource?,
    val observedAtMs: Long?,
    val ageMs: Long?,
    val freshness: Freshness,
    val freshnessLimitMs: Long,
) {
    /** True when this reading carries a real value: fresh, and not reported unknown by its source. */
    val isUsable: Boolean get() = value !is SignalValue.Unknown

    val isTrusted: Boolean get() = source?.trusted == true

    /** The number, when usable and numeric. */
    val number: Double? get() = (value as? SignalValue.Numeric)?.amount

    val gear: GearPosition? get() = (value as? SignalValue.Gear)?.position

    val flag: Boolean? get() = (value as? SignalValue.Flag)?.on

    /**
     * What this reading is, in a few words for explanations, starting with the signal's name: "speed is 40.0 km/h",
     * "speed is too old, last seen 4.2 s ago", "no speed data yet", "speed isn't reported by this car". Give [name]
     * where a person reads it ("fuel level"); the id is for logs and tools.
     */
    fun describe(name: String = id.value): String = when {
        freshness == Freshness.MISSING -> "no $name data yet"
        freshness == Freshness.FROM_FUTURE -> "$name has the wrong time, so it's ignored"
        freshness == Freshness.STALE -> "$name is too old, last seen ${seconds(ageMs)} s ago"
        value is SignalValue.Unknown -> when (value.reason) {
            UnknownReason.NOT_REPORTED -> "$name isn't reported by this car"
            UnknownReason.NO_VALUE -> "$name has no value right now"
            UnknownReason.INVALID -> "$name isn't valid right now"
            UnknownReason.DISCONNECTED -> "$name sensor is disconnected"
            UnknownReason.MISSING -> "no $name data yet"
            UnknownReason.STALE -> "$name is too old"
            UnknownReason.FROM_FUTURE -> "$name has the wrong time, so it's ignored"
        }

        else -> "$name is ${valueText()}" + if (source?.simulated == true) " (simulated)" else ""
    }

    private fun valueText(): String = when (val v = value) {
        is SignalValue.Numeric -> {
            val whole = v.amount == Math.rint(v.amount)
            "${if (whole) v.amount.toLong() else v.amount}${v.unit?.let { " ${it.symbol}" } ?: ""}"
        }
        is SignalValue.Gear -> v.position.wire
        is SignalValue.Flag -> if (v.on) "on" else "off"
        is SignalValue.Unknown -> "unknown"
    }

    private fun seconds(ms: Long?): String = if (ms == null) "?" else "%.1f".format(java.util.Locale.ROOT, ms / 1000.0)
}

/**
 * An immutable view of every held sample at [atMs]. Taking one is the only way policy and expressions read signals,
 * so one decision never sees two different moments. [channelHealthy]: the car is connected and its sensor channel is
 * delivering, so an on-change reading it has not repeated is unchanged, not old.
 */
class SignalSnapshot internal constructor(
    val atMs: Long,
    val registry: SignalRegistry,
    private val held: Map<SignalId, List<SignalSample>>,
    private val channelHealthy: Boolean = false,
) {
    /**
     * The raw samples held for [id], newest first, whatever their age. Readings are what to decide from; this exists
     * for the one rule that must look at a sample's value after it went stale (on-change gear, see `VehicleProfile`).
     */
    fun heldSamples(id: SignalId): List<SignalSample> = held[id].orEmpty()

    /** One reading per provider that has sent [id], newest first; a single [Freshness.MISSING] reading if none has. */
    fun readings(id: SignalId): List<SignalReading> {
        val samples = held[id].orEmpty()
        if (samples.isEmpty()) return listOf(missing(id))
        return samples.map { readingOf(id, it) }
    }

    /**
     * The reading to show or evaluate: a usable one beats an unusable one, a trusted one beats an untrusted one,
     * then the newest wins. With nothing usable, the best explanation of why not.
     */
    fun reading(id: SignalId): SignalReading =
        readings(id).minWith(
            compareBy<SignalReading>(
                { rank(it) },
                { if (it.isTrusted) 0 else 1 },
                { -(it.observedAtMs ?: Long.MIN_VALUE) })
        )

    /** [reading] for every registered signal, in registry order. */
    fun all(): List<SignalReading> = registry.all.map { reading(it.id) }

    private fun rank(r: SignalReading): Int = when {
        r.isUsable -> 0
        r.freshness == Freshness.FRESH -> 1
        r.freshness == Freshness.STALE -> 2
        r.freshness == Freshness.FROM_FUTURE -> 3
        else -> 4
    }

    private fun limitOf(id: SignalId): Long = registry[id]?.freshnessMs ?: SignalDescriptor.DEFAULT_FRESHNESS_MS

    private fun unchanged(id: SignalId, sample: SignalSample): Boolean =
        channelHealthy && sample.source.trusted && registry[id]?.onChange == true

    private fun missing(id: SignalId) = SignalReading(
        id,
        SignalValue.Unknown(UnknownReason.MISSING),
        registry[id]?.unit,
        null,
        null,
        null,
        Freshness.MISSING,
        limitOf(id),
    )

    private fun readingOf(id: SignalId, sample: SignalSample): SignalReading {
        val limit = limitOf(id)
        val age = atMs - sample.observedAtMs
        val unit = registry[id]?.unit
        return when {
            age < 0 -> SignalReading(
                id,
                SignalValue.Unknown(UnknownReason.FROM_FUTURE),
                unit,
                sample.source,
                sample.observedAtMs,
                null,
                Freshness.FROM_FUTURE,
                limit
            )

            age > limit && !unchanged(id, sample) -> SignalReading(
                id,
                SignalValue.Unknown(UnknownReason.STALE),
                unit,
                sample.source,
                sample.observedAtMs,
                age,
                Freshness.STALE,
                limit
            )

            else -> SignalReading(
                id,
                sample.value,
                unit,
                sample.source,
                sample.observedAtMs,
                age,
                Freshness.FRESH,
                limit
            )
        }
    }
}

/** What the store did with a sample. */
sealed interface AcceptResult {
    data object Accepted : AcceptResult

    /** An older sample from the same provider is ignored: a late sample never replaces a newer one. */
    data object Superseded : AcceptResult

    data class Rejected(val reason: RejectReason, val detail: String) : AcceptResult
}

enum class RejectReason { UNREGISTERED_SIGNAL, WRONG_VALUE_KIND, FROM_FUTURE }

/**
 * Holds the latest sample of each signal from each provider and ages them on read against an injected clock.
 * Thread-safe; nothing is global.
 */
class SignalStore(val registry: SignalRegistry, private val clock: VehicleClock) {
    private val lock = Any()
    private var held: Map<SignalId, Map<String, SignalSample>> = emptyMap()

    fun accept(sample: SignalSample): AcceptResult {
        val descriptor = registry[sample.id]
            ?: return AcceptResult.Rejected(RejectReason.UNREGISTERED_SIGNAL, "${sample.id} is not a registered signal")
        descriptor.problemWith(sample.value)?.let { return AcceptResult.Rejected(RejectReason.WRONG_VALUE_KIND, it) }
        if (sample.observedAtMs > clock.nowMs()) {
            return AcceptResult.Rejected(
                RejectReason.FROM_FUTURE,
                "${sample.id} is dated ${sample.observedAtMs - clock.nowMs()} ms in the future"
            )
        }
        synchronized(lock) {
            val perProvider = held[sample.id].orEmpty()
            val existing = perProvider[sample.source.provider]
            if (existing != null && sample.observedAtMs < existing.observedAtMs) return AcceptResult.Superseded
            held = held + (sample.id to (perProvider + (sample.source.provider to sample)))
        }
        return AcceptResult.Accepted
    }

    /**
     * Drops every sample from a **trusted** source (what the car said), keeping untrusted ones (which can only add
     * contrary evidence). For when the car's sensor channel is lost: nothing it said before is evidence any more.
     */
    fun dropTrusted() {
        synchronized(lock) {
            held = held.mapValues { (_, byProvider) -> byProvider.filterValues { !it.source.trusted } }
                .filterValues { it.isNotEmpty() }
        }
    }

    /** Drops every sample, e.g. when a car session ends. */
    fun clear() {
        synchronized(lock) { held = emptyMap() }
    }

    /** The signals at [atMs] (default: now on the store's clock). See [SignalSnapshot] for [channelHealthy]. */
    fun snapshot(atMs: Long = clock.nowMs(), channelHealthy: Boolean = false): SignalSnapshot {
        val copy = synchronized(lock) { held }
        return SignalSnapshot(
            atMs,
            registry,
            copy.mapValues { (_, byProvider) -> byProvider.values.sortedByDescending { it.observedAtMs } },
            channelHealthy,
        )
    }
}
