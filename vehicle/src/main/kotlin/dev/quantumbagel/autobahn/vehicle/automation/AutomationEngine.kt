// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.automation

import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.policy.LinkState
import dev.quantumbagel.autobahn.vehicle.policy.VehicleView
import dev.quantumbagel.autobahn.vehicle.policy.sentence
import dev.quantumbagel.autobahn.vehicle.signals.SignalId
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.time.VehicleClock
import kotlinx.coroutines.CancellationException
import java.io.IOException
import java.time.LocalDateTime
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** The outcome of changing the rule set. */
sealed interface RuleChange {
    data class Changed(val rule: AutomationRule) : RuleChange

    data class NotFound(val id: String) : RuleChange

    data class DuplicateId(val id: String) : RuleChange

    data class Invalid(val problems: List<RuleProblem>) : RuleChange

    /** Approval was asked for a definition other than the one the person reviewed. */
    data class StaleReview(val current: RulePreview) : RuleChange

    /**
     * The rule set could not be stored. [inEffect] false: nothing changed (approve, resume, propose, or an edit that does
     * not take an approval away). [inEffect] true: the change makes the rules stricter (pause, delete, an edit that
     * un-approves), so it holds for this process anyway (fail closed), but the file still has the old rules: they come
     * back at the next start unless [AutomationEngine.saveRules] succeeds first. [rule] is the rule as asked for.
     */
    data class NotSaved(val rule: AutomationRule, val inEffect: Boolean, val failure: StoreFailure) : RuleChange
}

/** An edit: any field left null is kept. Changing anything but the name un-approves the rule. */
data class RuleEdit(
    val name: String? = null,
    val trigger: Trigger? = null,
    val conditions: List<Condition>? = null,
    val actions: List<ActionSpec>? = null,
    val once: Boolean? = null,
)

/**
 * A firing that passed its limits and conditions and is waiting to run. Run it with [AutomationEngine.execute].
 * [needsSession]: it is about the car that was connected, and is dropped when that car is gone first.
 */
data class PendingRun(
    val key: RunKey,
    val ruleRevision: Int,
    val fingerprint: String,
    val why: String,
    val needsSession: Boolean = true,
    val instanceId: String? = null,
)

/** What the engine did with one edge. */
sealed interface EdgeOutcome {
    data class Pending(val run: PendingRun) : EdgeOutcome

    /** The edge fired but a limit or a condition stopped it; the record says which. */
    data class HeldBack(val record: RunRecord) : EdgeOutcome

    data class Duplicate(val key: RunKey) : EdgeOutcome

    data class LedgerUnavailable(val message: String) : EdgeOutcome
}

data class StepReport(val atMs: Long, val decision: DrivingDecision, val edges: List<EdgeOutcome>) {
    val pending: List<PendingRun> get() = edges.filterIsInstance<EdgeOutcome.Pending>().map { it.run }
}

sealed interface RunOutcome {
    /** The run reached a finished state; [RunRecord.status] says which. */
    data class Finished(val record: RunRecord) : RunOutcome

    /** The key was not in a state that allows running: nothing was executed. */
    data class Duplicate(val key: RunKey, val existing: RunRecord?) : RunOutcome

    data class LedgerUnavailable(val message: String) : RunOutcome
}

data class TickReport(val step: StepReport, val runs: List<RunOutcome>)

/**
 * The automation engine: holds the rules, watches their triggers against the driving monitor, and runs approved
 * rules' actions through an [ActionExecutor].
 *
 * Flow of one firing: [step] (edge detected, key claimed in the ledger, cooldown and conditions checked) then
 * [execute] (rule still approved and unchanged, session still the same, **driving policy re-evaluated immediately
 * before each action of a rule that asks for Park or for driving**, actions run, outcome recorded). [tick] does both.
 * They are separate so a caller can run work off the stepping loop, and so a test can move the car between the two.
 *
 * Not thread-safe: use it from one coroutine or dispatcher. Arming state is deliberately in memory only: a restarted
 * engine starts disarmed, and the ledger makes sure nothing that was already claimed can run again.
 *
 * Rule changes are written first and take effect only once [onRulesChanged] returned (write, then commit). It is
 * given the whole new rule set and throws [IOException] if it cannot store it; see [RuleChange.NotSaved] for what
 * happens then.
 */
class AutomationEngine(
    private val registry: SignalRegistry,
    private val monitor: DrivingMonitor,
    private val ledger: RunLedger,
    private val executor: ActionExecutor,
    private val clock: VehicleClock,
    initialRules: List<AutomationRule> = emptyList(),
    /** The local date and time, because `:vehicle` has no wall clock. Null where there is none: no time ever comes then. */
    private val localTime: () -> LocalDateTime? = { null },
    /** Whether a car reading can arrive here at all, and from the car that is connected; asked before approval. */
    private val reading: (SignalId) -> ActionCheck = { ActionCheck.Fine },
    /** The least time between two runs of a rule. */
    private val cooldownMs: Long = COOLDOWN_MS,
    private val onRulesChanged: (List<AutomationRule>) -> Unit = {},
) {
    private val words = RuleWords(registry)
    private val checks = ConditionCheck(registry)
    private val rules = LinkedHashMap<String, AutomationRule>()
    // Deferred actions can read this from a media worker. An explicit change permanently retires that run.
    private class LiveRun(val key: RunKey, val link: LinkState)
    private val liveRuns = ConcurrentHashMap<String, LiveRun>()
    private val detectors = HashMap<String, Pair<String, EdgeDetector>>()

    /** When a rule was turned on or redefined in this process. Absent: before it started. */
    private val watchingSince = HashMap<String, Long>()

    /** The last look while a car was connected: what a rule about its leaving can still ask. */
    private var lastConnected: VehicleView? = null

    /** Rules whose car just connected and has yet to say what they ask about it ([settled]), by rule id. */
    private val settling = HashMap<String, Settling>()

    private class Settling(val sessionId: String?, val untilMs: Long, val why: String)

    /** Stands in for a car session in the key of a run without one: a new one for every stretch without a car. */
    private var away: String? = null

    /** True while a pause, delete or un-approving edit is in effect but not stored ([RuleChange.NotSaved]). */
    var hasUnsavedRules: Boolean = false
        private set

    init {
        initialRules.forEach { rules[it.id] = it }
        // A record still claimed or executing belongs to a process that no longer exists. It is never run again.
        ledger.interruptUnfinished(clock.nowMs())
    }

    // ------------------------------------------------------------------ rule lifecycle

    fun rules(): List<AutomationRule> = rules.values.sortedBy { it.id }

    fun rule(id: String): AutomationRule? = rules[id]

    /** Stores a new rule, always unapproved (any approval it carries is dropped). It does nothing until [approve]. */
    fun propose(rule: AutomationRule): RuleChange {
        if (rule.id in rules) return RuleChange.DuplicateId(rule.id)
        val proposed = rule.copy(approval = null, paused = false, instanceId = UUID.randomUUID().toString())
        val problems = RuleValidator.validate(proposed, registry)
        if (problems.isNotEmpty()) return RuleChange.Invalid(problems)
        return commit(proposed, stricter = false, resetTrigger = false) { it[proposed.id] = proposed }
    }

    /** Bind a choice the person just made. An old rule must never silently pick up a new target by name. */
    fun bind(action: ActionSpec): ActionSpec = executor.bind(action)

    fun preview(id: String): RulePreview? = rules[id]?.let(::preview)

    /** Whether the car reading [id] can arrive here, as a preview says it of a whole rule. */
    fun check(id: SignalId): ActionCheck = reading(id)

    /** The preview of any rule, stored or not, with what this device and the connected car have to say about it. */
    fun preview(rule: AutomationRule): RulePreview = RulePreviewer.preview(rule, registry, executor, reading)

    /**
     * Approves the rule as the person reviewed it. [reviewedFingerprint] is [RulePreview.fingerprint] from the
     * preview they saw; if the rule has changed since, nothing is approved. Neither is a rule with an action that
     * cannot run here ([ActionCheck.Refused]).
     */
    fun approve(id: String, reviewedFingerprint: String, approvedBy: String = "user"): RuleChange {
        val rule = rules[id] ?: return RuleChange.NotFound(id)
        val problems = problems(rule)
        if (problems.isNotEmpty()) return RuleChange.Invalid(problems)
        if (rule.fingerprint != reviewedFingerprint) return RuleChange.StaleReview(preview(rule))
        val approved = rule.approvedAs(approvedBy, clock.nowMs())
        return commit(approved, stricter = false, resetTrigger = true) { it[id] = approved }
    }

    fun edit(id: String, edit: RuleEdit): RuleChange {
        val old = rules[id] ?: return RuleChange.NotFound(id)
        var edited = old.copy(
            name = edit.name ?: old.name,
            trigger = edit.trigger ?: old.trigger,
            conditions = edit.conditions ?: old.conditions,
            actions = edit.actions ?: old.actions,
            once = edit.once ?: old.once,
        )
        val problems = RuleValidator.validate(edited, registry)
        if (problems.isNotEmpty()) return RuleChange.Invalid(problems)
        val redefined = edited.fingerprint != old.fingerprint
        if (redefined) edited = edited.copy(revision = old.revision + 1, approval = null)
        val result = edited
        return commit(result, stricter = redefined && old.isApproved, resetTrigger = redefined) { it[id] = result }
    }

    /** Stops the rule watching its trigger. It forgets what it had seen, so it resumes disarmed. */
    fun pause(id: String): RuleChange = setPaused(id, true)

    /** A paused rule may have lost its permission, a saved destination, or its approval. */
    fun resume(id: String): RuleChange {
        val rule = rules[id] ?: return RuleChange.NotFound(id)
        if (!rule.isApproved) return RuleChange.Invalid(listOf(RuleProblem("approval", "Review and turn it on in Automations first.")))
        val problems = problems(rule)
        if (problems.isNotEmpty()) return RuleChange.Invalid(problems)
        return setPaused(id, false)
    }

    private fun problems(rule: AutomationRule): List<RuleProblem> =
        RuleValidator.validate(rule, registry) + rule.actions.mapIndexedNotNull { i, action ->
            (executor.check(action) as? ActionCheck.Refused)?.let { RuleProblem("actions[$i]", it.why) }
        } + RuleReadings.of(rule).mapNotNull { id ->
            (reading(id) as? ActionCheck.Refused)?.let { RuleProblem("readings", it.why) }
        }

    fun delete(id: String): RuleChange {
        val removed = rules[id] ?: return RuleChange.NotFound(id)
        return commit(removed, stricter = true, resetTrigger = true) { it.remove(id) }
    }

    private fun setPaused(id: String, paused: Boolean): RuleChange {
        val rule = rules[id] ?: return RuleChange.NotFound(id)
        val updated = rule.copy(paused = paused)
        return commit(updated, stricter = paused, resetTrigger = true) { it[id] = updated }
    }

    /**
     * Stores the current rules again, for a retry after [RuleChange.NotSaved]. Null when they are stored (and
     * [hasUnsavedRules] is false again), else why not.
     */
    fun saveRules(): StoreFailure? = store(rules()).also { if (it == null) hasUnsavedRules = false }

    /**
     * Writes the rule set with [change] applied, then applies it. If the write fails, a [stricter] change is applied
     * anyway (fail closed) and remembered as unsaved; any other change is dropped. A successful write stores the whole
     * set, so it also saves earlier unsaved changes.
     */
    private fun commit(
        rule: AutomationRule,
        stricter: Boolean,
        resetTrigger: Boolean,
        change: (MutableMap<String, AutomationRule>) -> Unit,
    ): RuleChange {
        val next = LinkedHashMap(rules).also(change)
        // A pause or deletion takes effect even on a write failure. Stop pending work before waiting for storage.
        if (stricter) liveRuns.remove(rule.id)
        val failure = store(next.values.sortedBy { it.id })
        if (failure != null && !stricter) return RuleChange.NotSaved(rule, inEffect = false, failure = failure)
        if (!stricter) liveRuns.remove(rule.id)
        rules.clear()
        rules.putAll(next)
        if (resetTrigger) {
            detectors.remove(rule.id)
            settling.remove(rule.id)
            watchingSince[rule.id] = clock.nowMs()
        }
        hasUnsavedRules = failure != null
        return if (failure == null) RuleChange.Changed(rule) else RuleChange.NotSaved(rule, inEffect = true, failure)
    }

    private fun store(next: List<AutomationRule>): StoreFailure? = try {
        onRulesChanged(next)
        null
    } catch (e: IOException) {
        StoreFailure.of(e)
    }

    // ------------------------------------------------------------------ stepping

    /** Re-evaluates the driving policy, advances every active rule's trigger, and claims what fired. Runs nothing. */
    fun step(): StepReport {
        val view = monitor.recheck()
        val now = localTime()
        val edges = ArrayList<EdgeOutcome>()
        if (view.link.sessionId != null) away = null
        for (rule in rules()) {
            val detector = detectorFor(rule)
            if (!rule.isActive) {
                detector.reset()
                settling.remove(rule.id)
                continue
            }
            when (val edge = detector.observe(observation(rule, view, now))) {
                Edge.None -> Unit
                is Edge.Fired ->
                    if (rule.trigger == Trigger.CarConnected) settling[rule.id] = Settling(view.link.sessionId, view.atMs + SETTLE_MS, edge.why)
                    else edges += fire(rule, view, now, edge.why, edge.sessionId)

                is Edge.Missed -> edges += fire(rule, view, now, edge.why, null, HoldReason.MISSED to edge.detail)
            }
            settling[rule.id]?.let {
                if (it.sessionId != view.link.sessionId) settling.remove(rule.id)
                else if (settled(rule, view) || view.atMs >= it.untilMs) {
                    settling.remove(rule.id)
                    edges += fire(rule, view, now, it.why, null)
                }
            }
        }
        if (view.link is LinkState.Connected) lastConnected = view
        return StepReport(view.atMs, view.decision, edges)
    }

    /**
     * Whether the car has said what [rule] asks about it. One that just connected hasn't said anything, and "when my car
     * connects, if fuel is low" is not about that moment: it gets [SETTLE_MS] to say so. What it hasn't said by then is unknown.
     */
    private fun settled(rule: AutomationRule, view: VehicleView): Boolean =
        rule.conditions.none { it !is Condition.Between && checks.check(it, view, null) is Verdict.Unsure }

    private fun observation(rule: AutomationRule, view: VehicleView, now: LocalDateTime?) = Observation(
        view.atMs, view.link.sessionId, view.decision, view.signals,
        movedBeforeRule = beforeRule(rule, view.movedSinceMs),
        connectedBeforeRule = beforeRule(rule, view.sessionSinceMs),
        localTime = now,
    )

    /** Whether something that happened at [atMs] was already so when [rule] was turned on in this process. */
    private fun beforeRule(rule: AutomationRule, atMs: Long?): Boolean {
        return (atMs ?: return false) < (watchingSince[rule.id] ?: return false)
    }

    /** [step], then [execute] everything that came out of it. */
    suspend fun tick(): TickReport {
        val step = step()
        return TickReport(step, step.pending.map { execute(it) })
    }

    private fun detectorFor(rule: AutomationRule): EdgeDetector {
        val existing = detectors[rule.id]
        if (existing != null && existing.first == rule.fingerprint) return existing.second
        return EdgeDetector.of(rule.trigger).also { detectors[rule.id] = rule.fingerprint to it }
    }

    /** Claims one firing about [about] (default: the session now, or this stretch without a car). [held]: it won't run. */
    private fun fire(
        rule: AutomationRule,
        view: VehicleView,
        now: LocalDateTime?,
        why: String,
        about: String?,
        held: Pair<HoldReason, String>? = null,
    ): EdgeOutcome {
        val session = about ?: view.link.sessionId ?: awaySession()
        val key = RunKey(rule.id, session, ledger.nextEdge(rule.id, session))
        val record = RunRecord(key, rule.revision, view.atMs, RunStatus.CLAIMED, why = why, instanceId = rule.instanceId)
        when (val claim = ledger.claim(record)) {
            is ClaimResult.Duplicate -> return EdgeOutcome.Duplicate(key)
            is ClaimResult.Unavailable -> return EdgeOutcome.LedgerUnavailable(claim.message)
            is ClaimResult.Claimed -> Unit
        }
        val hold = held ?: holdFor(rule, asked(rule, key, view), now, key)
        if (hold != null) {
            return when (val done = ledger.finish(key, RunStatus.HELD_BACK, view.atMs, hold.first, hold.second)) {
                is TransitionResult.Done -> {
                    // "At five" was today's five. Tomorrow's would come as a surprise.
                    if (rule.once && hold.first == HoldReason.MISSED) spend(rule)
                    EdgeOutcome.HeldBack(done.record)
                }

                else -> EdgeOutcome.LedgerUnavailable("could not record that $key was held back")
            }
        }
        // Another rule from the same step may have to wait before this one even starts.
        liveRuns[rule.id] = LiveRun(key, view.link)
        return EdgeOutcome.Pending(PendingRun(key, rule.revision, rule.fingerprint, why, rule.trigger.needsCar, rule.instanceId))
    }

    private fun awaySession(): String =
        away ?: ("away-" + (ledger.boot.wallMs() ?: clock.nowMs()).toString(36)).also { away = it }

    /**
     * What the conditions of a run are asked of: the car now. A rule about the car leaving has only the car as it was last
     * seen, because its readings went with it.
     */
    private fun asked(rule: AutomationRule, key: RunKey, now: VehicleView): VehicleView =
        lastConnected?.takeIf { rule.trigger == Trigger.CarDisconnected && it.link.sessionId == key.sessionId }?.copy(atMs = now.atMs) ?: now

    private fun holdFor(rule: AutomationRule, view: VehicleView, now: LocalDateTime?, key: RunKey): Pair<HoldReason, String>? {
        val latest = ledger.recordsFor(rule.id).lastOrNull { it.key != key && it.countsFor(rule) }
        cooldownUntil(latest, view.atMs)?.let {
            return HoldReason.COOLDOWN to "It ran too recently. It can run again in ${durationText(it - view.atMs)}."
        }
        carNotAsAsked(rule, view, key)?.let { return HoldReason.POLICY_RESTRICTED to it }
        for (condition in rule.conditions) {
            val only = "It runs ${words.condition(condition)}"
            when (val v = checks.check(condition, view, now)) {
                Verdict.Holds -> Unit
                is Verdict.Fails -> return HoldReason.CONDITION_FALSE to only + v.why.inBrackets() + "."
                is Verdict.Unsure -> return HoldReason.CONDITION_UNKNOWN to "$only. That couldn't be checked" + v.why.inBrackets() + "."
            }
        }
        return null
    }

    /** An interrupted legacy run may already have acted. Guard that uncertainty for one cooldown across the upgrade. */
    private fun RunRecord.countsFor(rule: AutomationRule): Boolean =
        status.counts && (instanceId == rule.instanceId || instanceId == null && holdReason == HoldReason.INTERRUPTED)

    /** Null if the car is parked, or driving, as [rule] asks, in the run's own session; otherwise why not. */
    private fun carNotAsAsked(rule: AutomationRule, view: VehicleView, key: RunKey): String? =
        rule.conditions.filterIsInstance<Condition.While>().firstNotNullOfOrNull { wanted ->
            when {
                key.sessionId == away -> "No car was connected."
                view.link.sessionId != key.sessionId -> "The car disconnected."
                else -> ConditionCheck.notAs(wanted.state, view.decision)
            }
        }

    /**
     * Counts from the rule's latest counted run ([latest], in claim order), or, if the ledger has none, from a lost
     * history (a run at the moment the loss was found: fail closed for at most one cooldown). Only the latest run
     * matters, which is what lets the ledger drop older ones ([RunRetention]). Across a reboot the ledger's boot and
     * wall clock decide how long ago it was ([Cooldown]).
     */
    private fun cooldownUntil(latest: RunRecord?, nowMs: Long): Long? {
        if (cooldownMs == 0L) return null
        val lost = ledger.historyLost
        val remaining = when {
            latest != null ->
                Cooldown.remaining(latest.claimedAtMs, latest.bootId, latest.wallMs, cooldownMs, nowMs, ledger.boot)

            lost != null -> Cooldown.remaining(lost.atMs, lost.bootId, lost.wallMs, cooldownMs, nowMs, ledger.boot)
            else -> return null
        }
        return if (remaining > 0) nowMs + remaining else null
    }

    // ------------------------------------------------------------------ running

    /**
     * Runs a firing that [step] produced. Immediately before acting it checks, in order: the key is still only
     * claimed (a second call never runs again), the rule is unchanged and still active, the car session is the same,
     * and the car, by the driving policy re-evaluated now, is parked or driving as the rule asks. All but the first is checked
     * again before each action. Nothing is thrown for an expected outcome; the ledger record says what happened.
     */
    suspend fun execute(run: PendingRun): RunOutcome {
        val key = run.key
        when (val begun = ledger.begin(key)) {
            is TransitionResult.Done -> Unit
            is TransitionResult.WrongState -> return RunOutcome.Duplicate(key, begun.current)
            is TransitionResult.NotFound -> return RunOutcome.Duplicate(key, null)
            is TransitionResult.Unavailable -> return RunOutcome.LedgerUnavailable(begun.message)
        }
        val rule = rules[key.ruleId]
        val live = liveRuns[key.ruleId]
        if (live == null || live.key != key || rule == null || !rule.isActive || rule.instanceId != run.instanceId ||
            rule.revision != run.ruleRevision || rule.fingerprint != run.fingerprint
        ) {
            return hold(
                key,
                HoldReason.RULE_CHANGED,
                "The rule changed before it ran."
            )
        }
        val first = monitor.recheck()
        if (first.link !== live.link || first.link is LinkState.Lost || run.needsSession && first.link.sessionId != key.sessionId) {
            return hold(key, HoldReason.SESSION_ENDED, "The car disconnected before it ran.")
        }
        carNotAsAsked(rule, asked(rule, key, first), key)?.let { return hold(key, HoldReason.POLICY_RESTRICTED, it) }

        // Before it acts: whatever ends this process then, it doesn't run a second time.
        if (rule.once) {
            spend(rule)
            // Automatic consumption belongs to this run. A later explicit pause still cancels it.
            liveRuns[rule.id] = live
        }
        fun current() = liveRuns[rule.id] === live && monitor.linkState === live.link
        val results = ArrayList<String>()
        var ran = 0
        val reduced = ArrayList<String>()
        var stopped: Pair<HoldReason?, String>? = null
        for ((index, action) in rule.actions.withIndex()) {
            val view = monitor.recheck()
            // The one before can have taken a while, and the person or the car did something meanwhile.
            val held = when {
                liveRuns[rule.id] !== live -> HoldReason.RULE_CHANGED to "The rule was changed or turned off."
                !current() -> HoldReason.SESSION_ENDED to "The car disconnected."
                else -> carNotAsAsked(rule, asked(rule, key, view), key)?.let { HoldReason.POLICY_RESTRICTED to it }
            }
            if (held != null) {
                stopped = held
                results += "${action.command}: not run. ${held.second}"
                break
            }
            var thrown: String? = null
            val result = try {
                executor.execute(
                    action,
                    ActionContext(key, key.sessionId, view.decision, view.atMs, ::current, { observed(key, rule, it) }),
                    ActionPosition(key, index, rule.actions.size),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The person reads the reason; the exception stays in the run's action results, for developers.
                thrown = "the executor threw ${e::class.simpleName}: ${e.message}"
                ActionResult.Failed("Something went wrong.")
            }
            when (result) {
                is ActionResult.Done -> {
                    ran++
                    results += "${action.command}: done" + result.detail.let { if (it.isEmpty()) "" else " ($it)" }
                }

                is ActionResult.Partial -> {
                    ran++
                    reduced += result.detail
                    results += "${action.command}: done in a reduced form (${result.detail})"
                }

                is ActionResult.Failed -> {
                    results += "${action.command}: failed, ${thrown ?: result.reason}"
                    stopped = null to result.reason
                    break
                }
            }
        }

        val now = clock.nowMs()
        val finished = when (val s = stopped) {
            null -> if (reduced.isEmpty()) {
                ledger.finish(key, RunStatus.EXECUTED, now, actionResults = results)
            } else {
                ledger.finish(
                    key,
                    RunStatus.EXECUTED_REDUCED,
                    now,
                    detail = reduced.filter { it.isNotBlank() }.joinToString(" "),
                    actionResults = results
                )
            }

            else -> {
                val (reason, detail) = s
                val status = if (ran > 0) RunStatus.PARTIAL else if (reason != null) RunStatus.HELD_BACK else RunStatus.FAILED
                ledger.finish(key, status, now, reason, detail, results)
            }
        }
        return when (finished) {
            is TransitionResult.Done -> RunOutcome.Finished(finished.record)
            is TransitionResult.Unavailable -> RunOutcome.LedgerUnavailable(finished.message)
            else -> RunOutcome.Duplicate(key, ledger.get(key))
        }
    }

    /** A rule for one time has had it. It is paused and not deleted, so that the person sees what became of it and can use it again. */
    private fun spend(rule: AutomationRule) = setPaused(rule.id, true)

    /** Update only this run. A successful Retry of one action never completes any later actions that were skipped. */
    private fun observed(key: RunKey, rule: AutomationRule, results: List<ActionResult>) {
        val record = ledger.get(key) ?: return
        if (record.instanceId != rule.instanceId || results.isEmpty() || record.holdReason != null) return
        val failed = results.filterIsInstance<ActionResult.Failed>()
        val reduced = results.filterIsInstance<ActionResult.Partial>()
        val skipped = results.size < rule.actions.size
        val status = when {
            failed.size == results.size -> RunStatus.FAILED
            failed.isNotEmpty() || skipped -> RunStatus.PARTIAL
            reduced.isNotEmpty() -> RunStatus.EXECUTED_REDUCED
            else -> RunStatus.EXECUTED
        }
        val detail = when {
            failed.isNotEmpty() -> failed.joinToString(" ") { it.reason }
            skipped -> "The remaining actions didn't run."
            else -> reduced.joinToString(" ") { it.detail }
        }
        if (status == record.status && detail == record.detail) return
        val actions = rule.actions.zip(results) { action, result ->
            val what = when (result) {
                is ActionResult.Done -> "done"
                is ActionResult.Partial -> result.detail
                is ActionResult.Failed -> result.reason
            }
            "${action.command}: $what"
        }
        ledger.observed(key, status, detail, actions)
    }

    private fun hold(key: RunKey, reason: HoldReason, detail: String): RunOutcome =
        when (val done = ledger.finish(key, RunStatus.HELD_BACK, clock.nowMs(), reason, detail)) {
            is TransitionResult.Done -> RunOutcome.Finished(done.record)
            is TransitionResult.Unavailable -> RunOutcome.LedgerUnavailable(done.message)
            else -> RunOutcome.Duplicate(key, ledger.get(key))
        }

    // ------------------------------------------------------------------ explanations

    /** Why [id] did or did not run, as of now. Reads the live signals; changes nothing. */
    fun explain(id: String): RuleExplanation? {
        val rule = rules[id] ?: return null
        val view = monitor.view()
        val records = ledger.recordsFor(id)
        val last = records.lastOrNull { it.instanceId == rule.instanceId }
        val outcome = when (last?.status) {
            null -> Outcome.NEVER_FIRED
            RunStatus.CLAIMED, RunStatus.EXECUTING -> Outcome.IN_PROGRESS
            RunStatus.EXECUTED -> Outcome.RAN
            RunStatus.EXECUTED_REDUCED -> Outcome.RAN_REDUCED
            RunStatus.PARTIAL, RunStatus.FAILED -> Outcome.FAILED
            RunStatus.HELD_BACK -> Outcome.HELD_BACK
        }
        val reasons = ArrayList<Reason>()
        when {
            !rule.isApproved -> reasons += Reason.Unapproved
            rule.paused -> reasons += Reason.Paused
            view.link.sessionId == null && rule.trigger.let { it.needsCar || it is Trigger.CarDisconnected } ->
                reasons += Reason.NoCarSession

            else -> {
                when (val status = detectorFor(rule).status(view.atMs)) {
                    // Not stepped in this session yet: what the first step will find.
                    is TriggerStatus.NotArmed -> reasons += if (status.cause != NotArmedCause.NO_SESSION) {
                        Reason.NotArmed(status.cause)
                    } else if (rule.trigger is Trigger.StartedDriving && !beforeRule(rule, view.movedSinceMs)) {
                        Reason.Armed
                    } else if (rule.trigger is Trigger.CarDisconnected) {
                        Reason.Armed
                    } else {
                        Reason.NotArmed(firstCause(rule.trigger))
                    }

                    is TriggerStatus.Armed -> reasons += Reason.Armed
                    is TriggerStatus.DwellPending -> reasons += Reason.DwellPending(status.remainingMs)
                }
                (view.decision as? DrivingDecision.Unknown)?.let {
                    reasons += Reason.SignalUnknown(
                        it.cause,
                        it.sentence
                    )
                }
                cooldownUntil(records.lastOrNull { it.countsFor(rule) }, view.atMs)?.let { reasons += Reason.CooldownActive(it) }
                val now = localTime()
                for (condition in rule.conditions) {
                    val verdict = checks.check(condition, view, now)
                    if (verdict != Verdict.Holds) reasons += when {
                        condition is Condition.While -> Reason.PolicyRestricted(view.decision, condition.state)
                        verdict is Verdict.Fails -> Reason.ConditionFalse(words.condition(condition), verdict.why)
                        else -> Reason.ConditionUnknown(words.condition(condition), verdict.why)
                    }
                }
            }
        }
        return RuleExplanation(id, view.atMs, outcome, reasons, last)
    }

    private fun firstCause(trigger: Trigger): NotArmedCause = when (trigger) {
        is Trigger.BecameParked -> NotArmedCause.DRIVING_NOT_OBSERVED
        is Trigger.StartedDriving -> NotArmedCause.PARK_NOT_OBSERVED
        is Trigger.SignalCrossed, is Trigger.SignalSwitched -> NotArmedCause.OTHER_SIDE_NOT_OBSERVED
        Trigger.CarConnected -> NotArmedCause.ALREADY_FIRED
        Trigger.CarDisconnected, is Trigger.TimeOfDay -> NotArmedCause.NO_SESSION
    }

    companion object {
        /** One minute. */
        const val COOLDOWN_MS: Long = 60_000

        private const val SETTLE_MS: Long = 10_000
    }
}

/** " (detail)" for a sentence, or nothing when there is no detail. */
private fun String.inBrackets(): String = if (isBlank()) "" else " ($this)"
