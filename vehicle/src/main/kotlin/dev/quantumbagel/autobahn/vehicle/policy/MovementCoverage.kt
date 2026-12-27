// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.policy

import java.util.TreeMap

/**
 * When the car's movement readings (trusted, real speed or driving-status values) were **received** in one connection,
 * kept as spans: receipts closer than [mergeWithinMs] are one span. The spans are the same whatever order the readings
 * were processed in, so every answer derived from them is too. Gaps longer than [mergeWithinMs] are kept exactly, so
 * any limit of at least [mergeWithinMs] can be checked against them. Not thread-safe: the monitor holds its lock.
 *
 * Bounded: past [maxSpans] the oldest span is dropped. That can only make a gap appear (a hold ends), never hide one.
 */
internal class MovementCoverage(
    private val mergeWithinMs: Long = GearDeliveryResolver.MIN_MOVEMENT_WITHIN_MS,
    private val maxSpans: Int = MAX_SPANS,
) {
    /** Span start to span end, both receipt times; disjoint and more than [mergeWithinMs] apart. */
    private val spans = TreeMap<Long, Long>()

    /** The newest receipt, or null when nothing was received. */
    val latestMs: Long? get() = spans.lastEntry()?.value

    fun add(atMs: Long) {
        var start = atMs
        var end = atMs
        while (true) {
            val near = spans.floorEntry(end + mergeWithinMs) ?: break
            if (near.value + mergeWithinMs < start) break
            start = minOf(start, near.key)
            end = maxOf(end, near.value)
            spans.remove(near.key)
        }
        spans[start] = end
        while (spans.size > maxSpans) spans.pollFirstEntry()
    }

    /** Forgets every span that ended before [atMs] (nothing older than the Park report being held matters). */
    fun pruneBefore(atMs: Long) {
        while (true) {
            val first = spans.firstEntry() ?: return
            if (first.value >= atMs) return
            spans.pollFirstEntry()
        }
    }

    fun clear() = spans.clear()

    /** An immutable copy, oldest first, for the pure policy. */
    fun snapshot(): List<LongRange> = spans.entries.map { it.key..it.value }

    companion object {
        const val MAX_SPANS: Int = 1_024
    }
}

/** How the movement readings since a Park report measure up against a limit. */
internal enum class MovementGap {
    /** No gap longer than the limit since the report, and the newest reading (or the report) is within it. */
    NONE,

    /** A gap longer than the limit after the report, but readings arrived again since: the car was not observable. */
    INTERRUPTED,

    /** Nothing has arrived for longer than the limit, now. */
    QUIET,
}

/**
 * Whether, between a Park report received at [fromMs] and [nowMs], the movement readings in [spans] (see
 * [MovementCoverage]) ever left a gap longer than [withinMs]. Pure. The report itself counts as the first point.
 */
internal fun movementGap(spans: List<LongRange>, fromMs: Long, nowMs: Long, withinMs: Long): MovementGap {
    var cursor = fromMs
    for (span in spans) {
        if (span.last < fromMs) continue
        if (span.first > cursor + withinMs) return MovementGap.INTERRUPTED
        cursor = maxOf(cursor, span.last)
    }
    return if (nowMs - cursor > withinMs) MovementGap.QUIET else MovementGap.NONE
}
