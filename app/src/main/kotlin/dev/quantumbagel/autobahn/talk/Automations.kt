// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.talk

import java.util.Locale
import dev.quantumbagel.autobahn.vehicle.signals.Units
import dev.quantumbagel.autobahn.vehicle.signals.UnitSystem
import dev.quantumbagel.autobahn.vehicle.automation.ActionExecutor
import dev.quantumbagel.autobahn.vehicle.automation.Allowance
import dev.quantumbagel.autobahn.vehicle.automation.ApprovalState
import dev.quantumbagel.autobahn.vehicle.automation.AutomationEngine
import dev.quantumbagel.autobahn.vehicle.automation.AutomationRule
import dev.quantumbagel.autobahn.vehicle.automation.Condition
import dev.quantumbagel.autobahn.vehicle.automation.Decoded
import dev.quantumbagel.autobahn.vehicle.automation.NotArmedCause
import dev.quantumbagel.autobahn.vehicle.automation.Outcome
import dev.quantumbagel.autobahn.vehicle.automation.Reason
import dev.quantumbagel.autobahn.vehicle.automation.RecordingActionExecutor
import dev.quantumbagel.autobahn.vehicle.automation.RunStatus
import dev.quantumbagel.autobahn.vehicle.automation.RuleBookJson
import dev.quantumbagel.autobahn.vehicle.automation.RuleChange
import dev.quantumbagel.autobahn.vehicle.automation.RuleExplanation
import dev.quantumbagel.autobahn.vehicle.automation.RulePreview
import dev.quantumbagel.autobahn.vehicle.automation.RuleReadings
import dev.quantumbagel.autobahn.vehicle.automation.RuleWords
import dev.quantumbagel.autobahn.vehicle.automation.StoreFailure
import dev.quantumbagel.autobahn.vehicle.automation.StoreFiles
import dev.quantumbagel.autobahn.vehicle.automation.Trigger
import dev.quantumbagel.autobahn.vehicle.automation.UnreadableStoreException
import dev.quantumbagel.autobahn.vehicle.automation.keepAside
import dev.quantumbagel.autobahn.vehicle.automation.replace
import dev.quantumbagel.autobahn.vehicle.automation.sentence
import dev.quantumbagel.autobahn.vehicle.replay.DryRun
import dev.quantumbagel.autobahn.vehicle.replay.Timeline
import dev.quantumbagel.autobahn.vehicle.replay.TimelineEvent
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import java.io.IOException
import java.nio.file.Path

/** The automations file could not be used at start. [keptAside]: moved to `rules.json.unreadable…`, never deleted. */
data class RuleFileProblem(val detail: String, val keptAside: Boolean)

/**
 * The record of past runs could not be read at start ([detail]). Its content was kept as [keptAs] (a file name next to
 * it) and a new record started, or, if [keptAs] is null, it was left in place and runs are remembered in memory only.
 * Either way every automation waits one cooldown first, so nothing the lost record held runs twice.
 */
data class RunHistoryProblem(val detail: String, val keptAs: String?)

/** What [RuleFile.load] found: the rules, or none and why. */
data class RuleLoad(val rules: List<AutomationRule>, val problem: RuleFileProblem? = null)

/**
 * Automations on disk in `:vehicle`'s own versioned format ([RuleBookJson]), through [StoreFiles]: written to a
 * temporary file, forced to storage and renamed ([replace]), so a crash leaves the old file or the new one; a leftover
 * temporary file is never read. A file this build cannot read or decode is moved aside under a new name (never
 * deleted, never replacing an earlier one) and reported; no rules are loaded from it. If it cannot even be moved, every
 * [save] is refused ([UnreadableStoreException]) so nothing is written over it.
 */
class RuleFile(private val path: Path, private val files: StoreFiles = StoreFiles.SYSTEM) {
    @Volatile
    private var refused: String? = null

    fun load(): RuleLoad {
        val bytes = try {
            if (!files.exists(path)) return RuleLoad(emptyList())
            files.read(path)
        } catch (e: IOException) {
            return RuleLoad(emptyList(), keepAsideOrRefuse(e.message ?: "unreadable"))
        }
        val problem = when (val d = RuleBookJson.decode(String(bytes, Charsets.UTF_8))) {
            is Decoded.Ok -> return RuleLoad(d.value)
            is Decoded.UnsupportedVersion -> "schema version ${d.found} is not supported (expected ${d.supported})"
            is Decoded.Malformed -> d.message.lineSequence().firstOrNull() ?: "malformed"
        }
        return RuleLoad(emptyList(), keepAsideOrRefuse(problem))
    }

    private fun keepAsideOrRefuse(problem: String): RuleFileProblem = try {
        files.keepAside(path)
        RuleFileProblem(problem, keptAside = true)
    } catch (e: IOException) {
        refused = problem
        RuleFileProblem("$problem; ${e.message ?: "it cannot be moved"}", keptAside = false)
    }

    /** Stores [rules] or throws [IOException]; the file is unchanged after a failure. */
    fun save(rules: List<AutomationRule>) {
        refused?.let { throw UnreadableStoreException("the saved automations could not be read ($it)") }
        files.replace(path, RuleBookJson.encode(rules).toByteArray(Charsets.UTF_8))
    }
}

/** One past firing: when (wall clock; null in records from before that was kept), what came of it, and whether it ran. */
data class PastRun(val atMs: Long?, val text: String, val ran: Boolean)

/** One rule as the Automations page lists it. */
data class RuleRow(
    val id: String,
    val name: String,
    val state: ApprovalState,
    val preview: RulePreview,
    /** What it waits for now, a sentence each. Not its state, which is [state], nor its last run, which is in [history]. */
    val now: List<String>,
    /** What the last firing came to (`:vehicle`'s stable outcome). */
    val outcome: Outcome = Outcome.NEVER_FIRED,
    /**
     * When the last run was carried out in a reduced form ([Outcome.RAN_REDUCED]): what was and was not done, in the
     * executor's words (for example "Music was placed as a shortcut because App windows is off"); else null.
     */
    val reducedDetail: String? = null,
    /** The last firings, newest first. */
    val history: List<PastRun> = emptyList(),
    /** What keeps it from working, for the closed row: a problem with it, or how its last run failed. */
    val trouble: String? = null,
    /** The test drives that say something about it: they have every reading it asks for. */
    val drives: List<String> = emptyList(),
    /** The readings it asks for that no test drive has. */
    val drivesLack: List<String> = emptyList(),
)

/**
 * A change that did not reach the disk, for the page to say so with Retry. [inEffect] false: nothing changed (approve,
 * resume), and [retry] is the same request. [inEffect] true: a pause or delete holds until the app restarts but is not
 * saved, and [retry] saves the rules as they are now ([AutomationIntent.SaveAgain]).
 */
data class SaveProblem(
    val ruleName: String,
    val failure: StoreFailure,
    val inEffect: Boolean,
    val retry: AutomationIntent,
)

/** The Automations page's state. [dryRun] is the last dry run's report text, for [dryRunRule]. */
data class AutomationsUi(
    /** True until the automation stores were read for the first time: no rules are shown yet, and none is missing. */
    val loading: Boolean = true,
    val rules: List<RuleRow> = emptyList(),
    val timelines: List<String> = emptyList(),
    val dryRunRule: String? = null,
    val dryRun: String? = null,
    val message: String? = null,
    /** The rule [message] and [saveProblem] are about, or null for one that is not stored. */
    val about: String? = null,
    /** The last change from the page that was not saved, or null. */
    val saveProblem: SaveProblem? = null,
    /** A stricter change (from the page or the assistant) is in effect but not saved: it comes back at a restart. */
    val unsaved: Boolean = false,
    /** The automations file could not be used when it was read, or null. */
    val rulesFile: RuleFileProblem? = null,
    /** The record of past runs could not be read when it was opened, or null. */
    val runHistory: RunHistoryProblem? = null,
    /** The automation being written or changed, or null. */
    val editor: EditorUi? = null,
    /** The person's own unfinished automation while the assistant's proposal is in the editor; it comes back after. */
    val setAside: EditorUi? = null,
    /** Counts what the editor finished, so its page knows when to leave. */
    val editorDone: Int = 0,
)

/** What one change from the page came to. */
sealed interface PageChange {
    data object Done : PageChange

    /** Refused before anything changed (restricted while driving, a stale review, no such rule); [message] says why. */
    data class Refused(val message: String) : PageChange

    data class NotSaved(val problem: SaveProblem) : PageChange
}

/**
 * What the Automations page does, over `:vehicle`'s [AutomationEngine]: list rules with their preview, approval
 * state and explanation; approve exactly the reviewed preview, pause, resume, delete; and a dry run against a
 * bundled synthetic drive (its own store and ledger, nothing executes). Call from the engine's thread.
 *
 * [editingBlocked] is asked at the moment of each approve, pause, resume and delete (the page's
 * buttons were only disabled when it was drawn): `:vehicle`'s sentence while automation editing is restricted, else
 * null. A blocked change does nothing and returns that sentence.
 */
class AutomationsModel(
    private val engine: AutomationEngine,
    private val registry: SignalRegistry,
    private val timelines: Map<String, Timeline>,
    /** How the person reads speeds, distances and temperatures. The rules keep the units they were made in. */
    private val units: () -> Units = { Units(UnitSystem.METRIC, Locale.getDefault()) },
    /** The app's own, for what an action does and whether it can run here. */
    executor: ActionExecutor = RecordingActionExecutor(),
    /** A copy's name, from the original's. */
    private val copyName: (String) -> String = { "$it 2" },
    private val editingBlocked: () -> String? = { null },
) {
    private val editor = AutomationEditor(engine, registry, executor, units)
    private val words = RuleWords(registry)

    /** The readings each test drive has. */
    private val driven = timelines.mapValues { (_, t) -> t.events.filterIsInstance<TimelineEvent.Sample>().mapTo(HashSet()) { it.id } }

    /** A rule the assistant wrote, opened for the person to check. An unfinished one of their own is not thrown away. */
    fun review(rule: AutomationRule, previous: AutomationsUi): AutomationsUi {
        val own = previous.editor?.takeIf { it.changed && it.origin != DraftOrigin.ASSISTANT }
        return snapshot(
            previous.withoutResult().copy(editor = editor.proposed(rule), setAside = own ?: previous.setAside),
        )
    }

    private fun AutomationsUi.closeEditor() = copy(editor = setAside, setAside = null)

    /** For another draft: what was said about the last one, and the Retry that would save it, go with it. */
    private fun AutomationsUi.withoutResult() =
        copy(message = null, saveProblem = saveProblem?.takeUnless { it.retry is AutomationIntent.SaveDraft })

    fun snapshot(previous: AutomationsUi = AutomationsUi()): AutomationsUi = previous.copy(
        loading = false,
        unsaved = engine.hasUnsavedRules,
        // A pause or delete that a later write saved (from the assistant, say) is no longer a problem.
        saveProblem = previous.saveProblem?.takeUnless { it.inEffect && !engine.hasUnsavedRules },
        // A draft kept while its rule was paused, approved or deleted in the list.
        editor = previous.editor?.let(editor::refreshed),
        rules = engine.rules().map { rule ->
            val units = units()
            val preview = units.say(checkNotNull(engine.preview(rule.id)) { "rule ${rule.id} has no preview" })
            val explanation = engine.explain(rule.id)
            val outcome = explanation?.outcome ?: Outcome.NEVER_FIRED
            val asked = RuleReadings.of(rule, registry)
            val drivable = rule.trigger !is Trigger.TimeOfDay && rule.trigger !is Trigger.LightChanged
            val drives = if (drivable) timelines.filterKeys { name -> driven.getValue(name).containsAll(asked) }.keys.sorted() else emptyList()
            RuleRow(
                id = rule.id,
                name = preview.name,
                state = preview.state,
                preview = preview,
                now = explanation?.let { waitingFor(rule, it) }.orEmpty().map(units::say),
                outcome = outcome,
                reducedDetail = explanation?.lastRun
                    ?.takeIf { outcome == Outcome.RAN_REDUCED && it.status == RunStatus.EXECUTED_REDUCED }
                    ?.let { run -> run.detail.ifBlank { run.actionResults.joinToString("; ") } },
                history = engine.history(rule.id).take(HISTORY)
                    .map { PastRun(it.wallMs, units.say(it.sentence), it.status.carriedOut) },
                trouble = preview.problems.firstOrNull() ?: explanation?.lastRun?.takeIf {
                    outcome == Outcome.FAILED && rule.isActive && it.ruleRevision == rule.revision
                }?.let { units.say(it.sentence) },
                drives = drives,
                drivesLack = if (!drivable || drives.isNotEmpty() || driven.isEmpty()) emptyList()
                else driven.values.map { asked - it }.minBy { it.size }.map { words.signal(it.value) },
            )
        },
        timelines = timelines.keys.sorted(),
    )

    /**
     * One intent from the page, applied to [previous]: the new page state, with the refusal sentence or the save
     * problem of this change (and none from an earlier one).
     */
    suspend fun onIntent(intent: AutomationIntent, previous: AutomationsUi): AutomationsUi {
        return when (intent) {
            is AutomationIntent.Approve -> changed(previous, approve(intent.id, intent.fingerprint), intent.id)
            is AutomationIntent.Pause -> changed(previous, pause(intent.id), intent.id)
            is AutomationIntent.Resume -> changed(previous, resume(intent.id), intent.id)
            is AutomationIntent.Delete -> changed(previous, delete(intent.id), intent.id)

            is AutomationIntent.SaveAgain -> changed(previous, saveAgain(previous.saveProblem?.ruleName), previous.about)
            is AutomationIntent.New -> snapshot(previous.withoutResult().copy(editor = editor.start(intent.template)))
            is AutomationIntent.Edit -> open(previous, editor.edit(intent.id))
            is AutomationIntent.Duplicate -> open(previous, editor.duplicate(intent.id, copyName))
            is AutomationIntent.ChangeDraft ->
                previous.copy(editor = previous.editor?.let { editor.change(it, intent.draft) })

            is AutomationIntent.SaveDraft -> {
                val open = previous.editor ?: return snapshot(previous)
                val saved = editor.save(open, intent.fingerprint, intent.turnOn)
                val next = saved.editor?.let { previous.copy(editor = it) }
                    ?: previous.closeEditor().copy(editorDone = previous.editorDone + 1)
                // What a test drive said was about the rule as it was.
                changed(next.copy(dryRunRule = null, dryRun = null), saved.change, about = (saved.editor ?: open).draft.ruleId)
            }

            AutomationIntent.DiscardDraft -> snapshot(previous.closeEditor().withoutResult())
            is AutomationIntent.DryRun -> {
                val report = dryRun(intent.id, intent.timeline)
                snapshot(previous.copy(dryRunRule = intent.id, dryRun = report))
            }
        }
    }

    private fun changed(previous: AutomationsUi, change: PageChange, about: String?) = snapshot(
        previous.copy(
            about = about,
            message = (change as? PageChange.Refused)?.message,
            saveProblem = (change as? PageChange.NotSaved)?.problem,
        ),
    )

    private fun open(previous: AutomationsUi, opened: EditorUi?): AutomationsUi =
        if (opened != null) snapshot(previous.withoutResult().copy(editor = opened))
        else snapshot(previous.copy(message = GONE, about = null))

    /** Approves the definition the person saw, by its fingerprint, and turns it on; a rule edited since is not approved. */
    fun approve(id: String, reviewedFingerprint: String): PageChange =
        gated { turnOn(engine, id, reviewedFingerprint, AutomationIntent.Approve(id, reviewedFingerprint)) }

    fun pause(id: String): PageChange = gated { outcome(engine.pause(id), AutomationIntent.Pause(id)) }

    fun resume(id: String): PageChange = gated { outcome(engine.resume(id), AutomationIntent.Resume(id)) }

    fun delete(id: String): PageChange = gated { outcome(engine.delete(id), AutomationIntent.Delete(id)) }

    /** Retry for a pause or delete in effect but not saved: stores the rules as they are now. */
    fun saveAgain(ruleName: String?): PageChange = gated {
        val failure = engine.saveRules() ?: return@gated PageChange.Done
        PageChange.NotSaved(SaveProblem(ruleName.orEmpty(), failure, inEffect = true, AutomationIntent.SaveAgain))
    }

    private inline fun gated(change: () -> PageChange): PageChange =
        editingBlocked()?.let { PageChange.Refused(it) } ?: change()

    suspend fun dryRun(id: String, timeline: String): String {
        val rule = engine.rule(id) ?: return GONE
        val t = timelines[timeline] ?: return "The test drive \u201c$timeline\u201d isn't available."
        return units().say(DryRun.run(rule, t, registry).text())
    }

    /**
     * What [explanation] says about now, without what the row says already. Whether Park is confirmed is only of interest to
     * a rule about it. A trigger that has to be reset first need not have run: it was skipped, or it was so from the start.
     */
    private fun waitingFor(rule: AutomationRule, explanation: RuleExplanation): List<String> {
        val aboutPark = rule.trigger is Trigger.BecameParked || rule.trigger is Trigger.StartedDriving ||
                rule.actions.any { it.allowance == Allowance.VERIFIED_PARK_ONLY } ||
                rule.conditions.any { c ->
                    when (c) {
                        is Condition.Expr -> RuleWords.PARKED in c.text
                    }
                }
        return explanation.reasons.mapNotNull { reason ->
            when {
                reason is Reason.Unapproved || reason is Reason.Paused -> null
                reason is Reason.SignalUnknown && !aboutPark -> null
                reason is Reason.NotArmed && reason.cause == NotArmedCause.ALREADY_FIRED -> resetBy(rule.trigger)
                else -> explanation.copy(reasons = listOf(reason), lastRun = null).lines().single()
            }
        }
    }

    private fun resetBy(trigger: Trigger): String = when (trigger) {
        is Trigger.BecameParked -> "Waiting for your next drive."
        is Trigger.StartedDriving -> "Waiting for you to park first."
        is Trigger.LightChanged -> if (trigger.dark) "Waiting for it to get light first." else "Waiting for it to get dark first."
        Trigger.CarConnected -> "Waiting for the next time your car connects."
        is Trigger.SignalCrossed, is Trigger.SignalSwitched -> "Waiting for the reading to change back first."
        Trigger.CarDisconnected, is Trigger.TimeOfDay -> "Waiting."
    }

    companion object {
        private const val GONE = "This automation no longer exists."

        /** What the ledger keeps of a rule however busy the others are. */
        private const val HISTORY = 5

        internal fun stateOf(rule: AutomationRule): ApprovalState = when {
            !rule.isApproved -> ApprovalState.UNAPPROVED
            rule.paused -> ApprovalState.PAUSED
            else -> ApprovalState.APPROVED
        }

        /**
         * Turns a stored rule on for [fingerprint], the preview the person saw: approved if it is not approved as it stands,
         * then resumed if it was paused. If only the second is not stored it stays off, and [retry] does the rest.
         */
        internal fun turnOn(engine: AutomationEngine, id: String, fingerprint: String, retry: AutomationIntent): PageChange {
            val rule = engine.rule(id) ?: return PageChange.Refused(GONE)
            if (!rule.isApproved || rule.fingerprint != fingerprint) {
                val approved = outcome(engine.approve(id, fingerprint), retry)
                if (approved != PageChange.Done) return approved
            }
            return if (rule.paused) outcome(engine.resume(id), retry) else PageChange.Done
        }

        internal fun outcome(change: RuleChange, intent: AutomationIntent): PageChange = when (change) {
            is RuleChange.Changed -> PageChange.Done
            is RuleChange.NotFound -> PageChange.Refused(GONE)
            is RuleChange.DuplicateId -> PageChange.Refused("An automation with this name already exists.")
            is RuleChange.Invalid -> PageChange.Refused(change.problems.joinToString(" ") { it.message })
            is RuleChange.StaleReview ->
                PageChange.Refused("This automation has changed. Check it again before you approve it.")

            is RuleChange.NotSaved -> PageChange.NotSaved(
                SaveProblem(
                    ruleName = change.rule.name,
                    failure = change.failure,
                    inEffect = change.inEffect,
                    retry = if (change.inEffect) AutomationIntent.SaveAgain else intent,
                ),
            )
        }
    }
}
