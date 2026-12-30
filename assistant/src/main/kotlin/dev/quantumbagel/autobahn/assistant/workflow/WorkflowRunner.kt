// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.workflow

import dev.quantumbagel.autobahn.assistant.dashboard.DashboardHost
import dev.quantumbagel.autobahn.assistant.dashboard.PaneView
import dev.quantumbagel.autobahn.assistant.dashboard.ScreenView
import dev.quantumbagel.autobahn.assistant.gate.AppPermissions
import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.assistant.json.bool
import dev.quantumbagel.autobahn.assistant.json.long
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.json.str
import dev.quantumbagel.autobahn.assistant.port.AppCatalogPort
import dev.quantumbagel.autobahn.assistant.port.InstalledApp
import dev.quantumbagel.autobahn.assistant.session.SessionLimits
import dev.quantumbagel.autobahn.assistant.session.ToolExecution
import dev.quantumbagel.autobahn.assistant.tool.Availability
import dev.quantumbagel.autobahn.assistant.tool.ResultItem
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.ToolRegistry
import dev.quantumbagel.autobahn.assistant.tools.InAppActions
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.ScreenNames
import dev.quantumbagel.autobahn.core.screen.Side
import dev.quantumbagel.autobahn.core.screen.nodeAt
import dev.quantumbagel.autobahn.core.screen.pathOf
import dev.quantumbagel.autobahn.core.screen.spans
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * How a workflow ended. [message] can be shown and said: it counts steps, and names no app, layout or typed word.
 * [declined]: the person said no to a question on the way.
 */
internal data class WorkflowRun(val completed: Boolean, val message: String, val declined: Boolean = false)

/**
 * Carries out a [Workflow] step by step, without a model. It changes nothing itself: every effect is a call of `execute`,
 * which has to go through the session's gate, and nothing is typed or submitted before `approveTyping` said yes.
 *
 * What a step is about is looked up on the live screen right before the step. Each edit names the revision it was meant
 * for, so one that somebody else's change overtook is refused by `:core`, and is then looked for on the dashboard
 * ([isSeen]). The first step that is not seen to work ends the run; no step is tried twice, and what was done stays. Call
 * it on the session's dispatcher.
 */
internal class WorkflowRunner(
    private val dashboard: DashboardHost,
    private val apps: AppCatalogPort?,
    private val permissions: AppPermissions,
    private val registry: ToolRegistry,
    private val limits: SessionLimits,
) {
    /** Why a step is not done, and what is known of its effect. */
    private class Stop(val why: String, val declined: Boolean = false)

    suspend fun run(
        workflow: Workflow,
        text: String?,
        execute: suspend (String, JsonObject) -> ToolExecution,
        approveTyping: suspend (app: String, question: String) -> Boolean,
    ): WorkflowRun {
        // The tool trims what it types, so the person is asked about the trimmed text too.
        val typed = text?.trim().orEmpty()
        problem(workflow, typed)?.let { return WorkflowRun(false, "Nothing was done. $it") }
        val replay = Replay(typed, execute, approveTyping)
        val total = workflow.steps.size
        for ((done, step) in workflow.steps.withIndex()) {
            val stop = replay.perform(step) ?: continue
            val before = when (done) {
                0 -> ""
                1 -> " Step 1 was done and stays."
                else -> " Steps 1 to $done were done and stay."
            }
            return WorkflowRun(false, "Stopped at step ${done + 1} of $total. ${stop.why}$before", stop.declined)
        }
        val all = if (total == 1) "The step was done." else "All $total steps were done."
        val entered = when {
            workflow.steps.any { it.op == WorkflowOp.TYPE } -> " The text was typed, not submitted."
            workflow.steps.any { it.op == WorkflowOp.SEARCH } -> " The query was submitted and the app changed. Results were not checked."
            else -> ""
        }
        return WorkflowRun(true, all + entered)
    }

    // ------------------------------------------------------------------ before anything is done

    private fun problem(workflow: Workflow, text: String): String? {
        try {
            WorkflowBook.validate(workflow)
        } catch (_: IllegalArgumentException) {
            return "This workflow isn't valid."
        }
        val editor = dashboard.editor
        if (!dashboard.isOpen(editor)) return "That display isn't available anymore."

        val (typing, layout) = workflow.steps.partition { it.op == WorkflowOp.TYPE || it.op == WorkflowOp.SEARCH }
        if (layout.size > limits.maxToolCallsPerTurn || typing.sumOf { appCalls(it) } > limits.maxAppCallsPerTurn) {
            return "It has too many steps for one request."
        }
        if (workflow.steps.any { registry[toolOf(it.op)]?.availability() !is Availability.Available }) {
            return "Something it needs isn't available now."
        }

        val (screens, others) = workflow.steps.partition { it.op == WorkflowOp.SCREEN }
        if (screens.any { savedScreen(editor.namedScreens, it.target) == null }) return "A layout it uses isn't saved anymore."
        val references = others.flatMap { listOf(it.target, it.other) }.filter { it.isNotEmpty() }.distinct()
        val installed = if (references.any { it.startsWith(APP) }) apps?.installed().orEmpty() else emptyList()
        if (references.any { it.startsWith(TILE) && dashboard.tiles[it.removePrefix(TILE)] == null }) {
            return "It uses a widget, and Autobahn has none anymore."
        }
        if (references.any { it.startsWith(APP) && !exists(it.removePrefix(APP), installed) }) return "An app it uses isn't on this phone."

        val app = typing.firstOrNull()?.target?.removePrefix(APP) ?: return null
        return when {
            text.isEmpty() -> "It needs the text to type."
            text.length > MAX_TEXT -> "The text can have at most $MAX_TEXT characters."
            // A line break is Enter in some fields, and the question could not show the others.
            text.any { it.isISOControl() || it in DIRECTION_CONTROLS || it == '\u2028' || it == '\u2029' } ->
                "The text must be one line of plain text."
            !permissions.granted(app, Grant.CONTROL) -> NOT_ALLOWED
            installed.first { it.packageName == app }.controlMechanism == null -> "The app it types into can't be operated now."
            else -> null
        }
    }

    /** The resolver ignores case in package names, so the only match has to be the exact one. */
    private fun exists(app: String, installed: List<InstalledApp>): Boolean =
        installed.filter { it.packageName.equals(app, ignoreCase = true) }.singleOrNull()?.packageName == app

    // ------------------------------------------------------------------ the steps

    private inner class Replay(
        private val text: String,
        private val execute: suspend (String, JsonObject) -> ToolExecution,
        private val approveTyping: suspend (app: String, question: String) -> Boolean,
    ) {
        private val editor = dashboard.editor

        /** The screen this run left. Any other one is somebody else's change. */
        private var revision = editor.live.revision

        private fun current(): ScreenView? =
            if (dashboard.editor !== editor || !dashboard.isOpen(editor)) null
            else dashboard.view().takeIf { it.revision == revision }

        /** Null when [step] was seen to work, or was so already. */
        suspend fun perform(step: WorkflowStep): Stop? {
            val screen = current() ?: return untouched(CHANGED)
            return when (step.op) {
                WorkflowOp.PLACE -> place(step, screen)
                WorkflowOp.REPLACE -> when {
                    screen.showing(step.target).isNotEmpty() -> untouched("What it adds is already open in a window.")
                    else -> screen.missing(step.other)
                        ?: (if (screen.showing(step.other).single().visible) null else untouched(HIDDEN))
                        ?: edit(step, screen, "window_place", "app" to step.target, "instead_of" to screen.id(step.other))
                }

                WorkflowOp.SWAP -> screen.missing(step.target) ?: screen.missing(step.other) ?: screen.covered()
                    ?: edit(step, screen, "window_change", "action" to "swap", "window" to screen.id(step.target), "with" to screen.id(step.other))

                WorkflowOp.RESIZE -> screen.missing(step.target) ?: screen.covered()
                    ?: edit(step, screen, "window_change", "action" to step.option, "window" to screen.id(step.target))

                WorkflowOp.CLOSE -> screen.missing(step.target, mayBeMinimized = true)
                    ?: edit(step, screen, "window_close", "window" to screen.id(step.target))

                WorkflowOp.FULLSCREEN -> screen.missing(step.target, mayBeMinimized = true)
                    ?: edit(step, screen, "window_change", "action" to "full_screen", "window" to screen.id(step.target))

                WorkflowOp.RESTORE ->
                    // The tool would bring back what was put away otherwise, and that is not what was kept.
                    if (screen.fullscreen == null) untouched("No window is full screen.")
                    else edit(step, screen, "window_change", "action" to "exit_full_screen")

                WorkflowOp.SCREEN -> {
                    val name = savedScreen(screen.namedScreens, step.target)
                    if (name == null) untouched("That layout isn't saved anymore.")
                    else edit(step, screen, "layout_open", "name" to name)
                }

                WorkflowOp.TYPE -> inApp(step.target, screen, NOT_FINISHED) { app, window, looked -> enter(app, window, looked) }
                WorkflowOp.SEARCH -> inApp(step.target, screen, SEARCH_NOT_FINISHED) { app, window, looked ->
                    search(app, window, looked, mayOpen = step.option == "open")
                }
            }
        }

        private suspend fun place(step: WorkflowStep, screen: ScreenView): Stop? {
            val showing = screen.showing(step.target)
            if (showing.size > 1) return untouched(AMBIGUOUS)
            val existing = showing.singleOrNull()
            if (step.other.isNotEmpty()) {
                if (existing?.minimized == true) return untouched(MINIMIZED)
                // A new window ends full screen; one that is only moved would be moved out of sight.
                return screen.missing(step.other) ?: (if (existing == null) null else screen.covered()) ?: edit(
                    step, screen, "window_place", "app" to step.target, "beside" to screen.id(step.other), "side" to SIDES[step.option],
                )
            }
            return when {
                existing == null ->
                    edit(step, screen, "window_place", "app" to step.target, "side" to SIDES[step.option])
                existing.minimized -> edit(step, screen, "window_place", "app" to step.target)
                step.option.isNotEmpty() -> screen.covered()
                    ?: if (screen.arrangement.spans(existing.id, Side.valueOf(step.option.uppercase()))) null
                    else edit(step, screen, "window_place", "app" to step.target, "side" to SIDES[step.option])
                existing.visible -> null
                else -> untouched(HIDDEN)
            }
        }

        /**
         * One layout change for [step], reported as made to [screen] and to what [args] name, and then seen on the same
         * display. Another display may be at the same revision number, so the number alone would not tell.
         */
        private suspend fun edit(step: WorkflowStep, screen: ScreenView, tool: String, vararg args: Pair<String, Any?>): Stop? {
            val given = args.filter { it.second != null }
            val execution = execute(tool, obj(*given.toTypedArray(), "base_revision" to revision))
            val facts = JsonObject(execution.result.facts)
            val to = facts.long("revision") ?: return refused(execution, Stop(UNSURE))
            val done = execution.worked(tool) && facts.long("previous_revision") == revision &&
                facts.str("outcome") in SETTLED && given.all { (key, value) -> key !in SUBJECTS || facts.str(key) == value }
            if (!done) return Stop(NOT_IN_FULL)
            revision = to
            val now = current() ?: return Stop(CHANGED_SINCE)
            return if (step.isSeen(screen, now)) null else Stop(NOT_IN_FULL)
        }

        // -------------------------------------------------------------- in an app

        /** One run in the app: a look, then [work] from what it showed, then the end. */
        private suspend fun inApp(
            target: String,
            screen: ScreenView,
            notFinished: String,
            work: suspend (app: String, window: PaneView, looked: ToolExecution) -> Stop?,
        ): Stop? {
            screen.missing(target)?.let { return it }
            val window = screen.showing(target).single()
            if (!window.visible) return untouched(HIDDEN)
            val app = target.removePrefix(APP)
            lost(app)?.let { return it }
            // Naming the app starts a run of its own: one from an earlier request is never continued.
            val looked = execute(APP_ACTION, obj("op" to "inspect", "app" to target, "pane" to window.id.value))
            if (!looked.worked(APP_ACTION)) return notRead(looked)
            val stop = work(app, window, looked)
            // Once, whether or not anything was done: it is no step in the app, and nothing goes on following the app.
            val finished = if (permissions.granted(app, Grant.CONTROL)) execute(APP_ACTION, FINISH) else null
            return stop ?: if (finished?.finishes(looked) == true && current() != null) null else Stop(notFinished)
        }

        private suspend fun enter(app: String, window: PaneView, looked: ToolExecution): Stop? {
            lost(app)?.let { return it }
            val run = JsonObject(looked.result.facts).str("run_id") ?: return untouched(NOT_READ)
            fun fieldIn(execution: ToolExecution): ResultItem? =
                if (execution.reports(run, app, window, emptyList())) execution.textField() else null
            val into = fieldIn(looked) ?: return untouched("The app doesn't show exactly one text field.")
            if (!approveTyping(app, question(app))) return Stop("You said no, so nothing was typed.", declined = true)

            // The question may have been open for long. Without an app this only continues the run, and fails if it ended.
            lost(app)?.let { return it }
            val again = execute(APP_ACTION, obj("op" to "inspect"))
            if (!again.worked(APP_ACTION)) return notRead(again)
            if (fieldIn(again) != into) return untouched("The text field changed.")
            lost(app)?.let { return it }

            val typed = act(into.id, "type", "text" to text, "enter" to false)
            val done = typed.reports(run, app, window, listOf("type" to into.id)) && typed.mayShow(text, into.id)
            return if (done) null else refused(typed, Stop(MAYBE_TYPED))
        }

        /**
         * Opens the app's search when [mayOpen] and no search field shows, then types and submits once. Every action has to be
         * reported by the same run, after exactly the ones before it, and controls are known by role and id, never by label.
         */
        private suspend fun search(app: String, window: PaneView, looked: ToolExecution, mayOpen: Boolean): Stop? {
            lost(app)?.let { return it }
            val run = JsonObject(looked.result.facts).str("run_id") ?: return untouched(NOT_READ)
            val acts = ArrayList<Pair<String, String>>()
            fun asExpected(execution: ToolExecution) = execution.reports(run, app, window, acts)
            if (!asExpected(looked)) return untouched(NOT_READ)

            var had: String? = null
            var shown = looked
            if (mayOpen && shown.result.items.none { it.inFront(InAppActions.SEARCH_FIELD) }) {
                val opener = shown.searchOpener() ?: return untouched("The app doesn't show exactly one search button.")
                shown = act(opener.id, "click")
                acts += "click" to opener.id
                if (!asExpected(shown)) return refused(shown, Stop(MAYBE_OPENED))
                had = OPENED
            }
            val into = shown.searchField()
                ?: return untouched("The app doesn't show exactly one search field that can be submitted.", had)
            lost(app, had)?.let { return it }
            if (!approveTyping(app, searchQuestion(app))) return Stop("You said no. ${had ?: "Nothing was typed."}", declined = true)

            lost(app, had)?.let { return it }
            val again = execute(APP_ACTION, obj("op" to "inspect"))
            if (!asExpected(again)) return notRead(again, had)
            if (again.searchField() != into) return untouched(FIELD_CHANGED, had)
            lost(app, had)?.let { return it }

            val typed = act(into.id, "type", "text" to text, "enter" to false)
            acts += "type" to into.id
            if (!asExpected(typed)) return refused(typed, Stop(MAYBE_TYPED), had)
            // Its text is another one now, so only what makes it the field to submit is compared.
            if (typed.searchField()?.id != into.id) return untouched(FIELD_CHANGED, QUERY_TYPED)
            if (!typed.mayShow(text, into.id)) return Stop("The search field doesn't show the query. Nothing was submitted.")
            lost(app, QUERY_TYPED)?.let { return it }

            val submitted = act(into.id, "submit")
            acts += "submit" to into.id
            return if (asExpected(submitted)) null else refused(submitted, Stop(MAYBE_SUBMITTED), QUERY_TYPED)
        }

        private suspend fun act(node: String, action: String, vararg more: Pair<String, Any?>): ToolExecution =
            execute(APP_ACTION, obj("op" to "act", "node" to node, "action" to action, *more))

        /**
         * The same revision means the same windows, so the pane is still the one that was found. [had]: what the step already
         * did, see [untouched].
         */
        private fun lost(app: String, had: String? = null): Stop? = when {
            current() == null -> untouched(CHANGED, had)
            !permissions.granted(app, Grant.CONTROL) -> untouched(NOT_ALLOWED, had)
            else -> null
        }

        private fun appLabel(app: String): String? = apps?.installed()?.singleOrNull { it.packageName == app }?.label
            ?.takeIf { label -> label.isNotBlank() && label.length <= 100 && label.none {
                it.isISOControl() || it in DIRECTION_CONTROLS || it == '\u2028' || it == '\u2029'
            } }

        private fun question(app: String): String {
            val name = appLabel(app) ?: app
            return "Type \"$text\" into the only text field of $name, replacing what's in it. It won't be submitted."
        }

        private fun searchQuestion(app: String): String {
            val name = appLabel(app)
            val where = if (name == null) app else "$name ($app)"
            return "Search for \"$text\" in $where. This replaces what's in the search field and submits the search once. " +
                "No result will be chosen."
        }
    }

    private companion object {
        const val APP = "app:"
        const val TILE = "tile:"
        const val APP_ACTION = "app_action"
        const val MAX_TEXT = 200
        // Don't let a supplied value reorder the surrounding confirmation or obscure the destination.
        const val DIRECTION_CONTROLS = "\u061C\u200E\u200F\u202A\u202B\u202C\u202D\u202E\u2066\u2067\u2068\u2069"

        /** A control's label may be cut off after this many characters. */
        const val READ_LABEL = 100

        /** Inspect, inspect again after the question, act, finish. */
        const val CALLS_TO_TYPE = 4

        /** The same, and the submit; opening the search is one more. */
        const val CALLS_TO_SEARCH = 5
        val FINISH = obj("op" to "finish")

        /** Arguments a layout tool repeats in its facts. */
        val SUBJECTS = setOf("app", "window", "with", "name")

        /** A step's side as the tool takes it. */
        val SIDES = mapOf("start" to "left", "end" to "right", "top" to "top", "bottom" to "bottom")

        /** As for the recorder: "pending" and "put_away" were not seen to work. */
        val SETTLED = setOf("all_appeared", "changed", "unchanged")

        const val CHANGED = "The layout or display changed meanwhile."
        const val CHANGED_SINCE = "The layout or display changed meanwhile, so I couldn't confirm the step."
        const val NOT_IN_FULL = "The layout changed, but I couldn't confirm the whole step."
        const val AMBIGUOUS = "More than one window matches."
        const val MINIMIZED = "A window it needs is put away."
        const val HIDDEN = "That window is behind a full-screen window."
        const val COVERED = "A window is full screen, so the change couldn't be checked."
        const val NOT_ALLOWED = "The assistant isn't allowed to control that app."
        const val UNSURE = "The step didn't finish, but may have taken effect."
        const val MAYBE_TYPED = "The text may have been typed, but I couldn't confirm it. Nothing was submitted."
        const val NOT_FINISHED = "The text was typed and not submitted, but I couldn't confirm that the step finished."

        const val SEARCH_NOT_FINISHED = "The query was submitted and the app changed, but I couldn't confirm that the step finished."
        const val NOT_READ = "The app couldn't be read."
        const val FIELD_CHANGED = "The search field changed."
        const val OPENED = "The app's search was opened, but nothing was typed."
        const val QUERY_TYPED = "The query was typed, but not submitted."
        const val MAYBE_OPENED = "The app's search may have been opened, but I couldn't confirm it. Nothing was typed."
        const val MAYBE_SUBMITTED = "The query was typed and may have been submitted, but I couldn't confirm it. I didn't try again."

        fun appCalls(step: WorkflowStep): Int = when {
            step.op == WorkflowOp.TYPE -> CALLS_TO_TYPE
            step.option == "open" -> CALLS_TO_SEARCH + 1
            else -> CALLS_TO_SEARCH
        }

        fun toolOf(op: WorkflowOp): String = when (op) {
            WorkflowOp.PLACE, WorkflowOp.REPLACE -> "window_place"
            WorkflowOp.SWAP, WorkflowOp.RESIZE, WorkflowOp.FULLSCREEN, WorkflowOp.RESTORE -> "window_change"
            WorkflowOp.CLOSE -> "window_close"
            WorkflowOp.SCREEN -> "layout_open"
            WorkflowOp.TYPE, WorkflowOp.SEARCH -> APP_ACTION
        }

        fun savedScreen(names: List<String>, name: String): String? = names.singleOrNull { ScreenNames.same(it, name) }

        fun ScreenView.showing(reference: String): List<PaneView> = panes.filter { it.descriptor == reference }

        /** Why [reference] is not one certain window, or null when it is. */
        fun ScreenView.missing(reference: String, mayBeMinimized: Boolean = false): Stop? {
            val found = showing(reference)
            return when {
                found.isEmpty() -> untouched("A window it needs isn't open.")
                found.size > 1 -> untouched(AMBIGUOUS)
                found.single().minimized && !mayBeMinimized -> untouched(MINIMIZED)
                else -> null
            }
        }

        /** Why how the windows are arranged can't be seen now, or null when it can. */
        fun ScreenView.covered(): Stop? = if (fullscreen == null) null else untouched(COVERED)

        fun ScreenView.id(reference: String): String = showing(reference).single().id.value

        /** Stopped before doing more. [had] says what the step had already done; null: nothing. */
        fun untouched(why: String, had: String? = null) = Stop("$why ${had ?: "The step changed nothing."}")

        fun ToolExecution.worked(name: String): Boolean =
            tool == name && blockedAt == null && result.verified && result.status == ResultStatus.OK

        /** What a call that didn't work came to; [unclear] when its status doesn't rule out an effect. */
        fun refused(execution: ToolExecution, unclear: Stop, had: String? = null): Stop = when (execution.result.status) {
            ResultStatus.DECLINED ->
                Stop(if (had == null) "You said no, so the step changed nothing." else "You said no. $had", declined = true)

            ResultStatus.NOT_PERMITTED -> untouched(NOT_ALLOWED, had)
            ResultStatus.RESTRICTED_WHILE_DRIVING -> untouched("That isn't possible while driving.", had)
            ResultStatus.UNAVAILABLE, ResultStatus.UNSUPPORTED -> untouched("That isn't possible here now.", had)
            ResultStatus.REJECTED, ResultStatus.NEEDS_CLARIFICATION, ResultStatus.DUPLICATE, ResultStatus.EMPTY ->
                untouched("The step was refused.", had)

            ResultStatus.OK, ResultStatus.PARTIAL, ResultStatus.CANCELLED, ResultStatus.ERROR -> unclear
        }

        /** An inspection has no effect, however it ended. */
        fun notRead(execution: ToolExecution, had: String? = null): Stop {
            val yours = JsonObject(execution.result.facts).str("ended") == "handed_over_sensitive"
            return refused(
                execution,
                untouched(if (yours) "The app shows something only you can use." else NOT_READ, had),
                had,
            )
        }

        /** A disabled control lists no actions. */
        fun ResultItem.takes(action: String): Boolean =
            (fields["actions"] as? JsonArray).orEmpty().any { (it as? JsonPrimitive)?.content == action }

        fun ResultItem.inFront(role: String): Boolean =
            JsonObject(fields).let { it.str("role") == role && it.bool("behind") != true }

        /** Known to need no confirmation of its own. */
        fun ResultItem.benign(): Boolean = JsonObject(fields).bool("needs_confirmation") == false

        fun ToolExecution.only(matches: (ResultItem) -> Boolean): ResultItem? =
            result.items.singleOrNull(matches)?.takeIf { found -> result.items.count { it.id == found.id } == 1 }

        /** The one text field in front, of whatever kind. */
        fun ToolExecution.textField(): ResultItem? =
            only { it.takes("type") && JsonObject(it.fields).bool("behind") != true }?.takeIf { it.benign() }

        /** False when the app can be read and [node] shows anything but [text]. That something changed is less than that. */
        fun ToolExecution.mayShow(text: String, node: String): Boolean {
            val shown = result.items.firstOrNull { it.id == node }?.let { JsonObject(it.fields).str("label") } ?: return true
            return shown.length >= minOf(text.length, READ_LABEL) && text.startsWith(shown)
        }

        fun ToolExecution.searchField(): ResultItem? =
            only { it.inFront(InAppActions.SEARCH_FIELD) && it.takes("type") }?.takeIf { it.takes("submit") && it.benign() }

        fun ToolExecution.searchOpener(): ResultItem? =
            only { it.inFront(InAppActions.SEARCH) && it.takes("click") }?.takeIf { it.benign() }

        /** It worked, in [run] on [app] in [window], whose whole report is [acts] (action to node), each seen to work. */
        fun ToolExecution.reports(run: String, app: String, window: PaneView, acts: List<Pair<String, String>>): Boolean {
            val facts = JsonObject(result.facts)
            val steps = facts["steps"] as? JsonArray ?: return false
            return worked(APP_ACTION) && facts.str("run_id") == run && facts.str("app") == app &&
                facts.str("pane") == window.id.value && result.items.all { it.appContentOf == app } &&
                steps.size == acts.size && steps.zip(acts).all { (step, act) ->
                    step is JsonObject && step.str("action") == act.first && step.str("node") == act.second &&
                        step.bool("observed") == true
                }
        }

        /** The run that [looked] began ended as asked, with every action in it seen to work. */
        fun ToolExecution.finishes(looked: ToolExecution): Boolean {
            val facts = JsonObject(result.facts)
            return worked(APP_ACTION) && facts.str("ended") == "finished" &&
                facts.str("run_id") == JsonObject(looked.result.facts).str("run_id")
        }
    }
}

/**
 * Whether [after] shows what this layout step says was done to [before]. This is the dashboard's word and not the tool's: an
 * edit can be made and its window appear, and still not be what was asked for, because `:core` puts a new window wherever it
 * fits when the side asked for has no room. The windows the step does not name have to be the same as before, which also
 * tells another display's screen from this one. Always false for a step inside an app.
 */
internal fun WorkflowStep.isSeen(before: ScreenView, after: ScreenView): Boolean {
    fun ScreenView.one(reference: String): PaneView? = panes.singleOrNull { it.descriptor == reference }
    val named = (before.panes + after.panes).filter { it.descriptor == target || it.descriptor == other }.map { it.id }.toSet()
    // An empty window stands for "nothing is open", and goes with the first app.
    fun ScreenView.rest() = panes.filter { it.id !in named && it.content != PaneContent.Empty }.map { Triple(it.id, it.content, it.minimized) }
    if (after.shape != before.shape || (op != WorkflowOp.SCREEN && after.rest() != before.rest())) return false

    val was = before.one(target)
    val now = after.one(target)
    val otherWas = before.one(other)
    val otherNow = after.one(other)
    val side = Side.entries.firstOrNull { it.name.equals(option, ignoreCase = true) }
    val arranged = after.fullscreen == null
    return when (op) {
        WorkflowOp.PLACE -> arranged && now != null && now.visible && when {
            other.isNotEmpty() -> otherNow != null && after.arrangement.hasBeside(otherNow.id, now.id, side ?: Side.END)
            else -> side == null || after.arrangement.spans(now.id, side)
        }

        WorkflowOp.REPLACE -> now != null && now.visible && now.id == otherWas?.id
        WorkflowOp.SWAP -> arranged && was != null && otherWas != null && now?.path == otherWas.path && otherNow?.path == was.path
        WorkflowOp.RESIZE -> arranged && was != null && now != null && now.id == was.id &&
            if (option == "bigger") now.area > was.area else now.area < was.area

        WorkflowOp.CLOSE -> was != null && (after.pane(was.id)?.content ?: PaneContent.Empty) == PaneContent.Empty
        WorkflowOp.FULLSCREEN -> was != null && now?.id == was.id && after.fullscreen == was.id
        WorkflowOp.RESTORE -> before.fullscreen != null && arranged
        WorkflowOp.SCREEN -> arranged && after.activeScreen?.let { ScreenNames.same(it, target) } == true
        WorkflowOp.TYPE, WorkflowOp.SEARCH -> false
    }
}

private val PaneView.area: Double get() = boundsDp.width * boundsDp.height

/** Whether [pane] is right next to [target], on its [side]. */
private fun LayoutNode.hasBeside(target: PaneId, pane: PaneId, side: Side): Boolean {
    val from = pathOf(target) ?: return false
    val to = pathOf(pane) ?: return false
    if (from.isEmpty() || to.isEmpty() || from.dropLast(1) != to.dropLast(1)) return false
    val split = nodeAt(from.dropLast(1)) as? LayoutNode.Split ?: return false
    return split.axis == side.axis && to.last() - from.last() == (if (side.before) -1 else 1)
}
