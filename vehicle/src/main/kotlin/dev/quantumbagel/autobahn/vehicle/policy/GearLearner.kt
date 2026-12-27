// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.policy

import dev.quantumbagel.autobahn.vehicle.signals.GearPosition
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Why a car was classified, as a stable code ([wire]); the numbers that go with it are in [LearnEvidence]. */
@Serializable
enum class LearnReason(val wire: String) {
    /** The car repeated an unchanged gear value at a regular cadence, several times. */
    @SerialName("periodic_repeats")
    PERIODIC_REPEATS("periodic_repeats"),

    /** The car said nothing about its gear for a long while with a live link and other readings arriving, then changed. */
    @SerialName("on_change_silence")
    ON_CHANGE_SILENCE("on_change_silence"),

    /** Recorded from outside (an import or a test), not observed here. */
    @SerialName("recorded")
    RECORDED("recorded"),
}

/** What was observed. [repeats] and [cadenceMs] describe periodic evidence; [silenceMs] describes on-change evidence. */
@Serializable
data class LearnEvidence(
    val reason: LearnReason,
    val repeats: Int = 0,
    val cadenceMs: Long = 0,
    val silenceMs: Long = 0,
) {
    /** What was seen, as one plain sentence that follows [GearExplanation.deliverySentence] ("It repeated the same gear 4 times…"). */
    val sentence: String
        get() = when (reason) {
            LearnReason.PERIODIC_REPEATS ->
                "It repeated the same gear $repeats times, about every ${GearExplanation.ageText(cadenceMs)}."

            LearnReason.ON_CHANGE_SILENCE ->
                "It sent no gear for ${GearExplanation.ageText(silenceMs)} while other data kept coming, then a new gear."

            LearnReason.RECORDED -> "It was recorded that way."
        }
}

/** One conclusion about a car, with its [weight]: how many confirmations it counts for (see [CarGearRecord.withFinding]). */
data class Finding(val delivery: LearnedDelivery, val evidence: LearnEvidence, val weight: Int = 1)

/**
 * Works out, from one car's own gear stream, whether it **repeats** its gear or reports it **only when it changes**. Pure:
 * a [State] and an event give the next [State]; no clock, no I/O, nothing shared. The result of a step is
 * [State.finding], present only on the step that produced it. The classification must depend on what the car
 * demonstrably does and not on scheduling, so every threshold has a margin and every input is made order- and
 * duplicate-insensitive first:
 *
 * - **One report, however delivered.** Gear reports of the same value closer than [COALESCE_MS] count once (a batch that
 *   carried two, a duplicate delivery, a burst).
 * - **Settling.** A report that starts a run (the first report of a value) is followed by [SETTLE_MS] during which
 *   further reports of that value count for nothing: this is the burst of initial values a head unit sends when the
 *   sensor channel starts, and the re-send after a change.
 * - **Periodic**: after settling, at least [MIN_REPEATS] consecutive reports of the same value whose mean interval is at
 *   most [MAX_CADENCE_MS] and none of whose intervals is shorter than 0.4 or longer than 2.6 times that mean (so one
 *   sample lost, or two landing in one batch, does not matter, and neither does jitter). Reaching [STRONG_REPEATS] with
 *   the same regularity is a second, independent confirmation.
 * - **On change**: a gear value, then silence of at least [SILENCE_MS] (twice the slowest cadence still called periodic)
 *   with **the link reported alive and other trusted readings arriving throughout** (neither ever absent for more than
 *   [GAP_MS]), then a trusted report of a **different** value. A previous run that looked periodic never qualifies.
 *   Evidence is kept as merged spans, so the order in which liveness ticks and samples arrive does not matter.
 *
 * Anything else is no finding. Only trusted gear reports with a real value are gear events; feed trusted real readings
 * of other signals to [onTraffic] (they prove both that the car is talking and that the link is alive) and link
 * liveness to [onLiveness].
 */
class GearLearner {
    /** Evidence times merged into spans in which no two neighbours are more than [GAP_MS] apart. */
    data class Coverage(val spans: List<Span> = emptyList()) {
        data class Span(val start: Long, val end: Long)

        fun add(t: Long): Coverage {
            var start = t
            var end = t
            val kept = ArrayList<Span>()
            for (s in spans) {
                if (s.end + GAP_MS >= t && s.start - GAP_MS <= t) {
                    start = minOf(start, s.start)
                    end = maxOf(end, s.end)
                } else {
                    kept += s
                }
            }
            kept += Span(start, end)
            return Coverage(kept.sortedBy { it.start }.takeLast(MAX_SPANS))
        }

        /** True when one span reaches from within [GAP_MS] of [from] to within [GAP_MS] of [to]. */
        fun covers(from: Long, to: Long): Boolean = spans.any { it.start <= from + GAP_MS && it.end >= to - GAP_MS }
    }

    /** The current run of one gear value: when it began, the reports counted after settling, how many findings it gave. */
    data class Run(val startedAtMs: Long, val counted: List<Long> = emptyList(), val emitted: Int = 0)

    data class State(
        val lastValue: GearPosition? = null,
        /** The latest arrival of a gear report of any value (the silence is measured from here). */
        val lastReportAtMs: Long = 0,
        /** The first arrival of the report now being coalesced. */
        val clusterAtMs: Long = 0,
        val run: Run = Run(0),
        /** The link was alive: liveness ticks, gear reports and every trusted reading. */
        val alive: Coverage = Coverage(),
        /** The car was talking: trusted real readings of signals other than the gear. */
        val talking: Coverage = Coverage(),
        /** The conclusion this step reached, if any. Present only on the step that produced it. */
        val finding: Finding? = null,
    )

    /** A trusted gear report of [position] arrived at [atMs]. */
    fun onGear(state: State, atMs: Long, position: GearPosition): State {
        val at = maxOf(atMs, state.lastReportAtMs)
        val alive = state.alive.add(at)
        val last = state.lastValue
        if (last == null) {
            return state.copy(
                lastValue = position,
                lastReportAtMs = at,
                clusterAtMs = at,
                run = Run(at),
                alive = alive,
                finding = null,
            )
        }
        if (position == last) {
            if (at - state.clusterAtMs < COALESCE_MS) {
                return state.copy(lastReportAtMs = at, alive = alive, finding = null)
            }
            var run = state.run
            if (at - run.startedAtMs >= SETTLE_MS) run = run.copy(counted = (run.counted + at).takeLast(MAX_COUNTED))
            val (next, finding) = periodicFinding(run)
            return state.copy(lastReportAtMs = at, clusterAtMs = at, run = next, alive = alive, finding = finding)
        }
        val finding = onChangeFinding(state, at)
        return state.copy(
            lastValue = position,
            lastReportAtMs = at,
            clusterAtMs = at,
            run = Run(at),
            alive = alive,
            finding = finding,
        )
    }

    /** A trusted real reading of another signal arrived: the car is talking, and the link is alive. */
    fun onTraffic(state: State, atMs: Long): State =
        state.copy(talking = state.talking.add(atMs), alive = state.alive.add(atMs), finding = null)

    /** The link was reported alive at [atMs] (a keepalive, or any message heard). */
    fun onLiveness(state: State, atMs: Long): State = state.copy(alive = state.alive.add(atMs), finding = null)

    /** The link dropped or a new session began: nothing observed before can vouch for what follows. */
    fun onLinkBreak(@Suppress("UNUSED_PARAMETER") state: State): State = State()

    private fun periodicFinding(run: Run): Pair<Run, Finding?> {
        val window = run.counted.takeLast(STRONG_REPEATS)
        if (run.counted.size < MIN_REPEATS || !isRegular(window)) return run to null
        val cadence = (window.last() - window.first()) / (window.size - 1)
        fun finding() = Finding(
            LearnedDelivery.PERIODIC,
            LearnEvidence(LearnReason.PERIODIC_REPEATS, repeats = run.counted.size, cadenceMs = cadence),
        )
        return when {
            run.emitted == 0 -> run.copy(emitted = 1) to finding()
            run.emitted == 1 && run.counted.size >= STRONG_REPEATS -> run.copy(emitted = 2) to finding()
            else -> run to null
        }
    }

    private fun onChangeFinding(state: State, at: Long): Finding? {
        val silence = at - state.lastReportAtMs
        if (silence < SILENCE_MS || state.run.emitted > 0) return null
        if (!state.alive.covers(state.lastReportAtMs, at) || !state.talking.covers(
                state.lastReportAtMs,
                at
            )
        ) return null
        return Finding(LearnedDelivery.ON_CHANGE, LearnEvidence(LearnReason.ON_CHANGE_SILENCE, silenceMs = silence))
    }

    /** Reports at about the same cadence: mean interval within bounds, every interval between 0.4 and 2.6 times it. */
    private fun isRegular(times: List<Long>): Boolean {
        if (times.size < MIN_REPEATS) return false
        val intervals = times.zipWithNext { a, b -> b - a }
        if (intervals.any { it <= 0 }) return false
        val mean = intervals.sum().toDouble() / intervals.size
        if (mean > MAX_CADENCE_MS) return false
        return intervals.all { it >= 0.4 * mean && it <= 2.6 * mean }
    }

    companion object {
        /** Same-value reports closer than this are one report (duplicate delivery, two in one batch, a burst). */
        const val COALESCE_MS: Long = 200

        /** After a run's first report, further reports of that value count for nothing: the startup burst and re-sends. */
        const val SETTLE_MS: Long = 4_000

        /** Reports (after settling) needed before a car is called periodic. */
        const val MIN_REPEATS: Int = 4

        /** Reports of one regular run that count as a second, independent confirmation. */
        const val STRONG_REPEATS: Int = 10

        /** The slowest cadence called periodic. */
        const val MAX_CADENCE_MS: Long = 15_000

        /** Silence about the gear needed for "only on change": twice the slowest cadence, so one lost report cannot fake it. */
        const val SILENCE_MS: Long = 30_000

        /** The longest stretch without evidence that still counts as "throughout": the 2 s window plus 1 s of slack. */
        const val GAP_MS: Long = 3_000

        private const val MAX_COUNTED = 12
        private const val MAX_SPANS = 6
    }
}
