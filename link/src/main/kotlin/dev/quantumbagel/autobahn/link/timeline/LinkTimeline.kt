// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.timeline

import dev.quantumbagel.autobahn.link.MonotonicClock
import kotlin.math.ceil

/** Moments in a connection, in the order they normally happen. */
enum class Mark {
    /** Something said a car was connected (USB attach, or the user asked). */
    ATTACH,

    /** Android handed over the accessory and it opened. */
    USB_HANDOFF,
    WIRELESS_HANDOFF,
    VERSION_REQUEST,
    SECURE_CHANNEL_UP,

    /** Version, TLS and service discovery done. */
    NEGOTIATION_DONE,
    DISPLAY_READY,
    INPUT_BOUND,
    ENCODER_READY,

    /** The first picture frame (not codec configuration) was written to the link. */
    FIRST_FRAME_SENT,

    /**
     * The head unit took the codec configuration (SPS/PPS): its first acknowledgement of any video message after a
     * configuration was sent. Acknowledgements carry a count, not a message, so this cannot name the message: on a head
     * unit that acknowledges configurations it is that acknowledgement (possibly before [FIRST_FRAME_SENT]); on one
     * that never does (the earlier project's car) it is the first picture's, and equals [FIRST_FRAME_ACKNOWLEDGED].
     */
    CODEC_CONFIG_ACKNOWLEDGED,

    /**
     * The head unit acknowledged a picture frame (not codec configuration): the first acknowledgement that arrived while
     * a picture was outstanding.
     */
    FIRST_FRAME_ACKNOWLEDGED,
    FIRST_WORKING_TAP,
    FIRST_LIVE_APP,
}

/**
 * Timestamps of [Mark]s for one connection, from an injected monotonic clock. Only the first occurrence of each mark is
 * kept. It holds nothing but marks and milliseconds: no names, places, content or identifiers.
 */
class LinkTimeline(private val clock: MonotonicClock) {
    private val times = LinkedHashMap<Mark, Long>()

    /** Records [mark] now unless it was recorded before. Returns whether it was recorded. */
    @Synchronized
    fun mark(mark: Mark): Boolean {
        if (mark in times) return false
        times[mark] = clock.nowMillis()
        return true
    }

    @Synchronized
    fun at(mark: Mark): Long? = times[mark]

    /** Marks in the order they were recorded. */
    @Synchronized
    fun recorded(): List<Pair<Mark, Long>> = times.entries.map { it.key to it.value }

    /** Milliseconds from [from] to [to], or null if either is missing. */
    fun interval(from: Mark, to: Mark): Long? {
        val a = at(from) ?: return null
        val b = at(to) ?: return null
        return b - a
    }

    /** Home is usable once its first frame was acknowledged and the touch path is bound (no splash counts). */
    fun usableHomeAt(): Long? {
        val acked = at(Mark.FIRST_FRAME_ACKNOWLEDGED) ?: return null
        val bound = at(Mark.INPUT_BOUND) ?: return null
        return maxOf(acked, bound)
    }

    fun versionRequestToUsableHome(): Long? = at(Mark.VERSION_REQUEST)?.let { v -> usableHomeAt()?.minus(v) }

    fun cableToUsableHome(): Long? {
        if (at(Mark.WIRELESS_HANDOFF) != null) return null
        return at(Mark.ATTACH)?.let { a -> usableHomeAt()?.minus(a) }
    }

    fun versionRequestToFirstFrame(): Long? = interval(Mark.VERSION_REQUEST, Mark.FIRST_FRAME_SENT)

    /** Every consecutive pair of recorded marks with the time between them, for a log line. */
    fun steps(): List<Triple<Mark, Mark, Long>> = recorded().zipWithNext { (a, ta), (b, tb) -> Triple(a, b, tb - ta) }
}

/** Median and p95 over N sessions; a session that never got there is a failure, counted apart from the timings. */
data class TimingSummary(val sessions: Int, val failures: Int, val medianMillis: Long?, val p95Millis: Long?) {
    companion object {
        /** [values]: one per session, null for a failed session. Percentiles use the nearest-rank method. */
        fun of(values: List<Long?>): TimingSummary {
            val ok = values.filterNotNull().sorted()
            return TimingSummary(values.size, values.size - ok.size, percentile(ok, 50.0), percentile(ok, 95.0))
        }

        fun percentile(sorted: List<Long>, p: Double): Long? {
            if (sorted.isEmpty()) return null
            val rank = ceil(p / 100.0 * sorted.size).toInt().coerceIn(1, sorted.size)
            return sorted[rank - 1]
        }
    }
}
