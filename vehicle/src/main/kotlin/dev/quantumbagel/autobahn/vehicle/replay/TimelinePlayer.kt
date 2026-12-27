// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.replay

import dev.quantumbagel.autobahn.vehicle.automation.AutomationEngine
import dev.quantumbagel.autobahn.vehicle.automation.PendingRun
import dev.quantumbagel.autobahn.vehicle.automation.RunOutcome
import dev.quantumbagel.autobahn.vehicle.automation.StepReport
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.signals.SignalSample
import dev.quantumbagel.autobahn.vehicle.time.ManualClock
import dev.quantumbagel.autobahn.vehicle.time.VehicleClock

/** The pieces a [TimelinePlayer] drives. A `restart` line in a timeline asks the caller for fresh ones. */
class PlayerRuntime(val monitor: DrivingMonitor, val engine: AutomationEngine? = null)

/**
 * Plays a [Timeline] into a runtime the **caller** built: its [DrivingMonitor] (and so its `SignalStore`), optionally
 * its [AutomationEngine], and the caller's own [VehicleClock]. Nothing is created here and nothing sleeps; the caller
 * decides when time moves.
 *
 * Timeline offsets are relative to the clock's reading when the player was created ([originMs]). Two ways to drive it:
 *
 * - **Clock under your control** (a [ManualClock], in tests, dry runs and the assistant): [advanceTo], [advanceBy],
 *   [runTo] and [runToEnd] move the clock themselves. Each event is applied at its exact time, stamped with that
 *   time, and the engine is stepped after each event and every [tickMs] between events (with no engine the monitor
 *   is refreshed so staleness is noticed). Calling them with any other clock throws [IllegalStateException].
 * - **Clock that runs by itself** (the app's live `MonotonicClock`): call [pump] from your own ticker. It applies
 *   every event that has become due on the clock, stamps it with the clock's time, and steps once. It never moves
 *   time and is also valid with a [ManualClock].
 *
 * Replaying into live objects does what the timeline says to them: its `link` lines change the monitor's link state
 * and its samples go into the live store. Replay into a monitor that real hardware is also feeding only when that is
 * what you want (a simulated drive replaces the car).
 *
 * A `restart` event calls [onRestart] to get a new [PlayerRuntime] and carries on with it; with no [onRestart] the
 * event is skipped and counted in [skippedRestarts]. The player is not thread-safe: drive it from one coroutine.
 *
 * @param autoExecute when false, firings are left in [pending] for the caller to [executePending].
 * @param clock must be the same clock the monitor and engine read, or they will not see time pass.
 */
class TimelinePlayer(
    val timeline: Timeline,
    val clock: VehicleClock,
    monitor: DrivingMonitor,
    engine: AutomationEngine? = null,
    val tickMs: Long = 250,
    val autoExecute: Boolean = true,
    private val onRestart: (() -> PlayerRuntime)? = null,
) {
    init {
        require(tickMs > 0) { "tickMs must be positive" }
    }

    private val manual: ManualClock? = clock as? ManualClock

    /** The clock reading that offset 0 of the timeline maps to. */
    val originMs: Long = clock.nowMs()

    var monitor: DrivingMonitor = monitor
        private set
    var engine: AutomationEngine? = engine
        private set

    private var nextEvent = 0
    private var lastStepAtMs = originMs - tickMs
    private val pendingRuns = ArrayList<PendingRun>()
    private val finished = ArrayList<RunOutcome>()
    private val steps = ArrayList<StepReport>()

    /** How far into the timeline the clock is. */
    val offsetMs: Long get() = clock.nowMs() - originMs

    /** True when every event has been applied. */
    val isFinished: Boolean get() = nextEvent >= timeline.events.size

    /** Firings waiting to run (only when `autoExecute` is false). */
    val pending: List<PendingRun> get() = pendingRuns.toList()

    /** Every run executed or held back, in order. */
    val outcomes: List<RunOutcome> get() = finished.toList()

    val stepReports: List<StepReport> get() = steps.toList()

    /** How many `restart` events were skipped because no [onRestart] was given. */
    var skippedRestarts: Int = 0
        private set

    /** Applies everything up to and including the mark named [mark], and leaves the clock there. */
    suspend fun runTo(mark: String) {
        advanceTo(requireNotNull(timeline.markTime(mark)) { "the timeline has no mark '$mark'" })
    }

    suspend fun runToEnd() = advanceTo(timeline.durationMs)

    suspend fun advanceBy(deltaMs: Long) = advanceTo(offsetMs + deltaMs)

    /**
     * Applies every event that is due on the clock now and steps once. For a clock that moves by itself; the caller's
     * ticker decides how often. Returns the engine's report, or null with no engine.
     */
    suspend fun pump(): StepReport? {
        while (nextEvent < timeline.events.size && originMs + timeline.events[nextEvent].atMs <= clock.nowMs()) {
            apply(timeline.events[nextEvent++])
        }
        return step()
    }

    /** Moves to [targetMs] on the timeline (an offset), applying events and stepping on the way. Needs a [ManualClock]. */
    suspend fun advanceTo(targetMs: Long) {
        val clock =
            checkNotNull(manual) { "advanceTo needs a ManualClock; with a clock that runs by itself call pump()" }
        require(targetMs >= offsetMs) { "cannot replay backwards: $targetMs < $offsetMs" }
        val target = originMs + targetMs
        while (true) {
            val due = timeline.events.getOrNull(nextEvent)?.let { originMs + it.atMs }?.takeIf { it <= target }
            val stopAt = due ?: target
            tickBefore(stopAt)
            if (stopAt > clock.nowMs()) clock.set(stopAt)
            if (due == null) {
                if (lastStepAtMs != clock.nowMs()) step()
                return
            }
            while (nextEvent < timeline.events.size && originMs + timeline.events[nextEvent].atMs == stopAt) {
                apply(timeline.events[nextEvent++])
            }
            step()
        }
    }

    /**
     * One step at the clock's current time: [AutomationEngine.tick] (or `step`, without auto-execute) if there is an
     * engine, otherwise a monitor refresh. Returns the engine's report, or null with no engine.
     */
    suspend fun step(): StepReport? {
        lastStepAtMs = clock.nowMs()
        val engine = engine
        if (engine == null) {
            monitor.refresh()
            return null
        }
        return if (autoExecute) {
            val tick = engine.tick()
            steps += tick.step
            finished += tick.runs
            tick.step
        } else {
            val report = engine.step()
            steps += report
            pendingRuns += report.pending
            report
        }
    }

    /** Runs the firings left in [pending] now, against the world as it is now. */
    suspend fun executePending(): List<RunOutcome> {
        val engine = engine ?: return emptyList()
        val runs = pendingRuns.toList()
        pendingRuns.clear()
        return runs.map { engine.execute(it).also(finished::add) }
    }

    private suspend fun tickBefore(stopAt: Long) {
        val clock = checkNotNull(manual)
        var t = lastStepAtMs + tickMs
        while (t < stopAt) {
            if (t > clock.nowMs()) clock.set(t)
            step()
            t = lastStepAtMs + tickMs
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
                val restart = onRestart
                if (restart == null) {
                    skippedRestarts++
                } else {
                    pendingRuns.clear()
                    val runtime = restart()
                    monitor = runtime.monitor
                    engine = runtime.engine
                }
            }
        }
    }
}
