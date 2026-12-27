// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.replay

import dev.quantumbagel.autobahn.vehicle.automation.ActionContext
import dev.quantumbagel.autobahn.vehicle.automation.ActionExecutor
import dev.quantumbagel.autobahn.vehicle.automation.ActionResult
import dev.quantumbagel.autobahn.vehicle.automation.ActionSpec
import dev.quantumbagel.autobahn.vehicle.automation.AutomationRule
import dev.quantumbagel.autobahn.vehicle.automation.EdgeOutcome
import dev.quantumbagel.autobahn.vehicle.automation.HoldReason
import dev.quantumbagel.autobahn.vehicle.automation.InMemoryRunLedger
import dev.quantumbagel.autobahn.vehicle.automation.RunKey
import dev.quantumbagel.autobahn.vehicle.automation.RunOutcome
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry

/** One firing a dry run saw. */
data class DryRunEntry(
    val atMs: Long,
    val key: RunKey,
    val wouldRun: Boolean,
    /** What the edge was. */
    val why: String,
    val holdReason: HoldReason?,
    /** Why it was held back, or what would have run. */
    val detail: String,
)

data class DryRunReport(
    val ruleId: String,
    val timeline: String,
    val entries: List<DryRunEntry>,
) {
    val wouldRunCount: Int get() = entries.count { it.wouldRun }
    val heldBackCount: Int get() = entries.count { !it.wouldRun }

    /** The report as short lines: a summary, then one line per firing ("At 1:05, it would run when you parked."). */
    fun text(): String = buildString {
        appendLine("Tried on $timeline. It would run ${times(wouldRunCount)} and skip ${times(heldBackCount)}. Nothing ran.")
        entries.forEach {
            val at = "At ${clock(it.atMs)}"
            if (it.wouldRun) {
                appendLine("$at, it would run" + (if (it.why.isBlank()) "." else " ${it.why}."))
            } else {
                appendLine("$at, skipped." + (if (it.detail.isBlank()) "" else " ${it.detail}"))
            }
        }
    }.trimEnd()

    private fun times(n: Int): String = if (n == 1) "once" else "$n times"

    /** Time into the drive as m:ss. */
    private fun clock(ms: Long): String {
        val s = ms / 1000
        return "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
    }
}

/**
 * Replays a recorded or synthetic timeline against one rule and reports what would have fired and why. It builds its
 * own store, monitor, in-memory ledger and an executor that does nothing, so no real action runs and the real ledger
 * is untouched. The rule is treated as approved for the replay, so a proposal can be tried before it is approved;
 * conditions, limits, arming, dwell and the driving policy all apply exactly as they would live.
 */
object DryRun {
    suspend fun run(
        rule: AutomationRule,
        timeline: Timeline,
        registry: SignalRegistry = SignalRegistry.standard(),
        tickMs: Long = 250,
    ): DryRunReport {
        val ledger = InMemoryRunLedger()
        val executor = NonExecutingExecutor()
        val simulated = rule.copy(paused = false).approvedAs("dry-run", 0)
        val session = ReplaySession(timeline, registry, listOf(simulated), ledger, executor, tickMs)
        session.runToEnd()
        // History is compacted even mid-trip. Each pending edge has exactly one outcome in tick order;
        // edges held at claim time live only in the step reports.
        val outcomes = session.outcomes.iterator()
        val entries = session.stepReports.asSequence().flatMap { it.edges }.mapNotNull { edge ->
            when (edge) {
                is EdgeOutcome.HeldBack -> edge.record
                is EdgeOutcome.Pending -> (outcomes.next() as? RunOutcome.Finished)?.record
                is EdgeOutcome.Duplicate, is EdgeOutcome.LedgerUnavailable -> null
            }
        }.map {
            DryRunEntry(
                atMs = it.claimedAtMs,
                key = it.key,
                wouldRun = it.status.carriedOut,
                why = it.why,
                holdReason = it.holdReason,
                detail = if (it.status.carriedOut) it.actionResults.joinToString("; ") else it.detail,
            )
        }.toList()
        return DryRunReport(rule.id, timeline.name, entries)
    }


    /**
     * Pretends every action succeeded in full; touches nothing. A dry run cannot know that a real executor would have
     * carried an action out in a reduced form, so it reports [ActionResult.Done]; the status is still counted as a
     * run if a ledger ever holds it.
     */
    private class NonExecutingExecutor : ActionExecutor {
        override suspend fun execute(action: ActionSpec, context: ActionContext): ActionResult =
            ActionResult.Done("Would ${describe(action).replaceFirstChar { it.lowercase() }}.")
    }
}
