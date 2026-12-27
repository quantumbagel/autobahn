// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.signals

import dev.quantumbagel.autobahn.vehicle.time.ManualClock

/** One scripted observation: [atMs] is an offset on the script's own timeline, which starts at the clock's start. */
data class ScriptedSample(val atMs: Long, val id: SignalId, val value: SignalValue, val source: SignalSource) {
    init {
        require(atMs >= 0) { "atMs must not be negative" }
    }

    fun toSample(): SignalSample = SignalSample(id, value, source, atMs)
}

/**
 * Replays a script of samples for a simulated drive, on a [ManualClock]. Nothing sleeps: [advanceTo] moves the fake
 * clock to each sample's time in order, hands the sample to [sink] (usually `store::accept`), and finally to the
 * requested time, so a consumer sees exactly what a live source would have produced.
 */
class SyntheticSignalSource(
    script: List<ScriptedSample>,
    private val clock: ManualClock,
    private val sink: (SignalSample) -> Unit,
) {
    private val queue: List<ScriptedSample> = script.sortedBy { it.atMs }
    private var next = 0

    val isFinished: Boolean get() = next >= queue.size

    /** Delivers every sample due at or before [targetMs] and leaves the clock at [targetMs]. Returns how many. */
    fun advanceTo(targetMs: Long): Int {
        require(targetMs >= clock.nowMs()) { "cannot replay backwards: $targetMs < ${clock.nowMs()}" }
        var delivered = 0
        while (next < queue.size && queue[next].atMs <= targetMs) {
            val scripted = queue[next++]
            if (scripted.atMs > clock.nowMs()) clock.set(scripted.atMs)
            sink(scripted.toSample())
            delivered++
        }
        clock.set(targetMs)
        return delivered
    }

    companion object {
        /** A sample every [everyMs] from [fromMs] to [toMs] inclusive, all with the same value. */
        fun steady(
            id: SignalId,
            value: SignalValue,
            source: SignalSource,
            fromMs: Long,
            toMs: Long,
            everyMs: Long = 1000,
        ): List<ScriptedSample> {
            require(everyMs > 0 && toMs >= fromMs) { "bad range $fromMs..$toMs every $everyMs" }
            return generateSequence(fromMs) { it + everyMs }.takeWhile { it <= toMs }
                .map { ScriptedSample(it, id, value, source) }.toList()
        }
    }
}
