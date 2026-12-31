// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.replay

import dev.quantumbagel.autobahn.vehicle.automation.ActionExecutor
import dev.quantumbagel.autobahn.vehicle.automation.AutomationEngine
import dev.quantumbagel.autobahn.vehicle.automation.AutomationRule
import dev.quantumbagel.autobahn.vehicle.automation.InMemoryRunLedger
import dev.quantumbagel.autobahn.vehicle.automation.PendingRun
import dev.quantumbagel.autobahn.vehicle.automation.RunLedger
import dev.quantumbagel.autobahn.vehicle.automation.RunOutcome
import dev.quantumbagel.autobahn.vehicle.automation.StepReport
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.policy.inMemoryGearDelivery
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalSample
import dev.quantumbagel.autobahn.vehicle.signals.SignalStore
import dev.quantumbagel.autobahn.vehicle.time.ManualClock
import java.time.LocalDateTime

/**
 * Plays a [Timeline] into a fresh store, monitor and [AutomationEngine] on a fake clock. Nothing sleeps.
 *
 * Time advances in two ways: every event is applied at its exact time and followed by an engine step, and between
 * events the engine is stepped every [tickMs] so that staleness, dwell and cooldown are noticed exactly as they would
 * be by a live ticker.
 *
 * @param autoExecute when false, firings are left in [pending] for the caller to [executePending], so a test can
 *   change the world between "the edge fired" and "the actions run".
 * @param cooldownMs the least time between two runs of a rule, for a timeline shorter than the engine's minute.
 * @param startsAt the local time at offset 0, or null: then no time of day ever comes.
 */
class ReplaySession(
    val timeline: Timeline,
    val registry: SignalRegistry = SignalRegistry.standard(),
    rules: List<AutomationRule> = emptyList(),
    val ledger: RunLedger = InMemoryRunLedger(),
    val executor: ActionExecutor = RecordingActionExecutor(),
    private val tickMs: Long = 250,
    private val autoExecute: Boolean = true,
    private val cooldownMs: Long = AutomationEngine.COOLDOWN_MS,
    private val startsAt: LocalDateTime? = null,
) {
    init {
        require(tickMs > 0) { "tickMs must be positive" }
    }

    val clock = ManualClock(0)

    lateinit var store: SignalStore
        private set
    lateinit var monitor: DrivingMonitor
        private set
    lateinit var engine: AutomationEngine
        private set

    private var currentRules: List<AutomationRule> = rules
    private var nextEvent = 0
    private var lastStepAtMs = -tickMs

    private val pendingRuns = ArrayList<PendingRun>()
    private val finished = ArrayList<RunOutcome>()
    private val steps = ArrayList<StepReport>()

    /** Firings waiting to run (only when `autoExecute` is false). */
    val pending: List<PendingRun> get() = pendingRuns.toList()

    /** Every run the session has executed or held back, in order. */
    val outcomes: List<RunOutcome> get() = finished.toList()

    val stepReports: List<StepReport> get() = steps.toList()

    init {
        build()
    }

    private fun build() {
        store = SignalStore(registry, clock)
        monitor = DrivingMonitor(store, clock, gearDelivery = inMemoryGearDelivery())
        engine = AutomationEngine(
            registry, monitor, ledger, executor, clock, currentRules,
            localTime = { startsAt?.plusNanos(clock.nowMs() * 1_000_000) }, cooldownMs = cooldownMs,
        ) { currentRules = it }
    }

    /** Applies everything up to and including the mark named [mark], and leaves the clock there. */
    suspend fun runTo(mark: String) {
        val at = requireNotNull(timeline.markTime(mark)) { "the timeline has no mark '$mark'" }
        advanceTo(at)
    }

    suspend fun runToEnd() = advanceTo(timeline.durationMs)

    suspend fun advanceTo(targetMs: Long) {
        require(targetMs >= clock.nowMs()) { "cannot replay backwards: $targetMs < ${clock.nowMs()}" }
        while (true) {
            val due = timeline.events.getOrNull(nextEvent)?.atMs?.takeIf { it <= targetMs }
            val stopAt = due ?: targetMs
            tickBefore(stopAt)
            clock.set(stopAt)
            if (due == null) {
                if (lastStepAtMs != stopAt) step()
                return
            }
            while (nextEvent < timeline.events.size && timeline.events[nextEvent].atMs == stopAt) apply(timeline.events[nextEvent++])
            step()
        }
    }

    /** Runs the firings left in [pending] now, against the world as it is now. */
    suspend fun executePending(): List<RunOutcome> {
        val runs = pendingRuns.toList()
        pendingRuns.clear()
        return runs.map { engine.execute(it).also(finished::add) }
    }

    private suspend fun tickBefore(stopAt: Long) {
        var t = lastStepAtMs + tickMs
        while (t < stopAt) {
            if (t > clock.nowMs()) clock.set(t)
            step()
            t = lastStepAtMs + tickMs
        }
    }

    private suspend fun step() {
        lastStepAtMs = clock.nowMs()
        if (autoExecute) {
            val tick = engine.tick()
            steps += tick.step
            finished += tick.runs
        } else {
            val report = engine.step()
            steps += report
            pendingRuns += report.pending
        }
    }

    private fun apply(event: TimelineEvent) {
        when (event) {
            is TimelineEvent.Sample -> monitor.onSample(
                SignalSample(
                    event.id,
                    event.value,
                    event.source,
                    clock.nowMs()
                )
            )

            is TimelineEvent.Link -> monitor.onLink(event.event)
            is TimelineEvent.Mark -> Unit
            is TimelineEvent.Restart -> {
                pendingRuns.clear()
                build()
            }
        }
    }
}
