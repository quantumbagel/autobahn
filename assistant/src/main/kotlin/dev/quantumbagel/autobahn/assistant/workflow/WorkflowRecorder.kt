// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.workflow

import dev.quantumbagel.autobahn.assistant.dashboard.DashboardHost
import dev.quantumbagel.autobahn.assistant.dashboard.ScreenView
import dev.quantumbagel.autobahn.assistant.json.bool
import dev.quantumbagel.autobahn.assistant.json.long
import dev.quantumbagel.autobahn.assistant.json.str
import dev.quantumbagel.autobahn.assistant.session.ToolExecution
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.SizeStep
import dev.quantumbagel.autobahn.assistant.tool.ToolArgs
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.tools.InAppActions
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.ScreenNames
import dev.quantumbagel.autobahn.core.screen.Side
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** What must be true of a call's result and of the screen after it. */
private typealias Check = (ToolResult, ScreenView?) -> Boolean

/**
 * Turns what the tools of one turn were seen to do into [WorkflowStep]s. All or nothing: one call that is not supported,
 * not verified, or not certain in what it was about, and the turn has no steps. Use a new one for each turn, on the
 * session's dispatcher.
 *
 * [before] is called immediately before a tool runs, with the screen as it is then; [after] for every execution, also of
 * a call that never got as far as running, with the screen it left. Without that screen only reads and the end of an app
 * run count: a tool's own word is not enough for a step. Pane and node ids are only compared within the turn, and the
 * text of a type action is never read.
 */
internal class WorkflowRecorder {
    /** The call of [tool] that is running; [accept] also takes in what it did. */
    private class Pending(val tool: String, val accept: Check)

    /** The one run of app actions a turn may have. */
    private data class Run(val id: String, val app: String, val pane: String)

    private data class Act(val action: String, val node: String)

    /** A control as the last result showed it. Its label is not kept. [asks]: not known to need no confirmation. */
    private class Node(val id: String, val role: String?, val actions: Set<String>, val behind: Boolean, val asks: Boolean)

    /**
     * Where the text went. [alone]: into the app's only text field, which is a TYPE by itself. [search]: into its search
     * field, which can be submitted. [after]: how many steps there were then.
     */
    private class Typed(val node: String, val alone: Boolean, val search: Boolean, val after: Int)

    private enum class AppUse { NONE, INSPECTED, OPENED, TYPED, SUBMITTED, FINISHED }

    private val recorded = ArrayList<WorkflowStep>()
    private var rejected = false
    private var pending: Pending? = null

    /** The screen the last call left. Another one before the next call is somebody else's change, or another display. */
    private var left: ScreenView? = null
    private var appUse = AppUse.NONE
    private var run: Run? = null
    private val trace = ArrayList<Act>()
    private var nodes: List<Node> = emptyList()
    private var typed: Typed? = null

    /** Something was begun in the app that is no step yet: a look, an opened search, or a query that only a submit completes. */
    private val midway: Boolean
        get() = appUse == AppUse.INSPECTED || appUse == AppUse.OPENED || (appUse == AppUse.TYPED && typed?.alone != true)

    fun before(tool: String, args: ToolArgs, screen: ScreenView?) {
        if (rejected) return
        val accept = if (pending == null) expect(tool, args, screen) else null
        if (accept == null) reject() else pending = Pending(tool, accept)
    }

    fun after(execution: ToolExecution, screenAfter: ScreenView? = null) {
        if (rejected) return
        val call = pending
        pending = null
        val result = execution.result
        val done = call != null && call.tool == execution.tool && execution.blockedAt == null &&
            result.verified && result.status.succeeded && call.accept(result, screenAfter)
        if (!done) reject()
    }

    /** The whole turn as steps [WorkflowBook] takes, or null. */
    fun steps(): List<WorkflowStep>? {
        if (rejected || pending != null || midway) return null
        val steps = recorded.toList()
        // The book is the one place that says which steps can be kept; the name only fills the slot.
        return steps.takeIf { runCatching { WorkflowBook.validate(Workflow("Recorded", it)) }.isSuccess }
    }

    private fun reject() {
        rejected = true
        pending = null
        left = null
        run = null
        trace.clear()
        nodes = emptyList()
        typed = null
        recorded.clear()
    }

    // ------------------------------------------------------------------ what each call has to turn out to be

    private fun expect(tool: String, args: ToolArgs, screen: ScreenView?): Check? {
        if (tool in READS) return { _, _ -> true }
        if (REFERENCES.any { args.string(it) != null && args.resolved(it) == null }) return null
        if (tool == "app_action" && args.string("op") == "finish") return finish()
        if (screen == null || left?.let { screen.isStill(it) } == false) return null
        if (tool == "app_action") return when (args.string("op")) {
            "inspect" -> inspect(args, screen)
            "act" -> act(args)
            else -> null
        }
        // From looking at the app until what is done in it is a step, nothing else may change.
        if (midway) return null
        return when (tool) {
            "layout_place" -> place(args, screen)
            "layout_swap" -> swap(args, screen)
            "layout_resize" -> resize(args, screen)
            "layout_close" -> args.pane("pane")?.let { onPane(WorkflowOp.CLOSE, it, screen) }
            "layout_fullscreen" ->
                if (args.bool("restore") == true) edit(WorkflowStep(WorkflowOp.RESTORE), screen)
                else (args.pane("pane") ?: screen.focusedOrOnly())?.let { onPane(WorkflowOp.FULLSCREEN, it, screen) }

            "screen_switch" -> switch(args, screen)
            else -> null
        }
    }

    private fun place(args: ToolArgs, screen: ScreenView): Check? {
        val content = args.content("content") ?: return null
        val target = reference(content.content) ?: return null
        val showing = screen.panes.filter { reference(it.content) == target }.map { it.id }
        if (showing != listOfNotNull(content.existingPane)) return null
        // A new tile set up in its own way is more than its id says.
        if (showing.isEmpty() && (content.content as? PaneContent.Tile)?.config?.isNotEmpty() == true) return null
        val side = args.string("side")?.lowercase()
        if (side != null && Side.entries.none { it.name.lowercase() == side }) return null

        val replace = args.pane("replace")
        val beside = args.pane("beside")
        val step = when {
            replace != null -> {
                // It would then be in two windows, and no later reference to it could be told apart.
                if (showing.isNotEmpty()) return null
                WorkflowStep(WorkflowOp.REPLACE, target, screen.reference(replace) ?: return null)
            }

            beside != null -> WorkflowStep(
                WorkflowOp.PLACE, target, screen.reference(beside) ?: return null, side ?: Side.END.name.lowercase(),
            )

            // Restored to its own place: the tool does not use a side here.
            showing.isNotEmpty() -> WorkflowStep(WorkflowOp.PLACE, target)
            else -> WorkflowStep(WorkflowOp.PLACE, target, option = side.orEmpty())
        }
        return edit(step, screen, "content" to target)
    }

    private fun swap(args: ToolArgs, screen: ScreenView): Check? {
        val first = args.pane("first") ?: return null
        val second = args.pane("second") ?: screen.oppositeOf(first) ?: return null
        val step = WorkflowStep(
            WorkflowOp.SWAP, screen.reference(first) ?: return null, screen.reference(second) ?: return null,
        )
        return edit(step, screen, "first" to first.value, "second" to second.value)
    }

    private fun resize(args: ToolArgs, screen: ScreenView): Check? {
        val pane = args.pane("pane") ?: screen.focusedOrOnly() ?: return null
        val size = when (args.step("direction")) {
            SizeStep.BIGGER -> "bigger"
            SizeStep.SMALLER -> "smaller"
            null -> return null
        }
        return onPane(WorkflowOp.RESIZE, pane, screen, size)
    }

    private fun switch(args: ToolArgs, screen: ScreenView): Check? {
        val name = args.string("name") ?: return null
        val saved = screen.namedScreens.singleOrNull { ScreenNames.same(it, name) } ?: return null
        return edit(WorkflowStep(WorkflowOp.SCREEN, saved), screen, "name" to name)
    }

    private fun onPane(op: WorkflowOp, pane: PaneId, screen: ScreenView, option: String = ""): Check? =
        screen.reference(pane)?.let { edit(WorkflowStep(op, it, option = option), screen, "pane" to pane.value) }

    /**
     * One committed layout change, made to [screen] itself and to what [about] says, with every window seen to appear, that
     * left a screen which shows what [step] says.
     */
    private fun edit(step: WorkflowStep, screen: ScreenView, vararg about: Pair<String, String>): Check {
        val from = screen.revision
        return { result, after ->
            val facts = JsonObject(result.facts)
            val to = facts.long("revision")
            val done = result.status == ResultStatus.OK && to != null && facts.long("previous_revision") == from &&
                facts.str("outcome") in SETTLED && about.all { (key, value) -> facts.str(key) == value } &&
                after != null && after.revision == to && step.isSeen(screen, after)
            if (done) {
                recorded += step
                left = after
            }
            done
        }
    }

    private fun inspect(args: ToolArgs, screen: ScreenView): Check? {
        if (appUse != AppUse.NONE) return null
        val app = args.app("app")?.packageName
        val pane = args.pane("pane")?.value
        val windows = screen.panes.filter { it.visible && it.content is PaneContent.App && screen.reference(it.id) != null }
            .associate { it.id.value to (it.content as PaneContent.App).packageName }
        return { result, after ->
            val found = runOf(result)
            // Nothing was done in this turn yet, so a run that reports an action began in an earlier one.
            val done = found != null && after?.isStill(screen) == true && windows[found.pane] == found.app &&
                (app == null || app == found.app) && (pane == null || pane == found.pane) &&
                follows(result, found) && (textField() ?: searchField() ?: searchOpener()) != null
            if (done) {
                run = found
                left = screen
                appUse = AppUse.INSPECTED
            }
            done
        }
    }

    private fun act(args: ToolArgs): Check? {
        val by = run ?: return null
        val app = args.app("app")?.packageName
        val pane = args.pane("pane")?.value
        if ((app != null && app != by.app) || (pane != null && pane != by.pane)) return null
        val node = args.string("node") ?: return null
        return when (args.string("action")?.lowercase()) {
            "click" -> openSearch(by, node)
            "type" -> type(by, node)
            "submit" -> submit(by, node)
            else -> null
        }
    }

    private fun openSearch(by: Run, node: String): Check? {
        if (appUse != AppUse.INSPECTED || searchOpener()?.id != node) return null
        // Replay would use the field that shows already, which need not be the one this leads to.
        if (nodes.any { it.role == InAppActions.SEARCH_FIELD && !it.behind }) return null
        return then(by, Act("click", node)) { appUse = AppUse.OPENED }
    }

    private fun type(by: Run, node: String): Check? {
        if (appUse != AppUse.INSPECTED && appUse != AppUse.OPENED) return null
        // After opening the search a TYPE would leave that out, so there only a whole search is a step.
        val alone = appUse == AppUse.INSPECTED && textField()?.id == node
        val search = searchField()?.id == node
        if (!alone && !search) return null
        return then(by, Act("type", node)) {
            if (alone) recorded += WorkflowStep(WorkflowOp.TYPE, "app:${by.app}")
            typed = Typed(node, alone, search, recorded.size)
            appUse = AppUse.TYPED
        }
    }

    private fun submit(by: Run, node: String): Check? {
        val query = typed ?: return null
        val field = searchField() ?: return null
        if (appUse != AppUse.TYPED || !query.search || query.node != node || field.id != node || "submit" !in field.actions ||
            // The layout changed since the text was typed.
            recorded.size != query.after
        ) return null
        val option = if (trace.first().action == "click") "open" else ""
        return then(by, Act("submit", node)) {
            // The search takes the place of the typing it began with.
            if (query.alone) recorded.removeAt(recorded.lastIndex)
            recorded += WorkflowStep(WorkflowOp.SEARCH, "app:${by.app}", option = option)
            appUse = AppUse.SUBMITTED
        }
    }

    private fun finish(): Check? {
        val by = run ?: return null
        if (midway || appUse == AppUse.FINISHED) return null
        return { result, _ ->
            (follows(result, by) && JsonObject(result.facts).str("ended") == "finished").also { done ->
                if (done) appUse = AppUse.FINISHED
            }
        }
    }

    /** The next action of the run, on a screen that stays as it was when the app was first looked at. */
    private fun then(by: Run, act: Act, done: () -> Unit): Check = { result, after ->
        trace += act
        val still = left?.let { after?.isStill(it) } == true
        (still && follows(result, by)).also { if (it) done() }
    }

    private fun runOf(result: ToolResult): Run? {
        val facts = JsonObject(result.facts)
        return Run(facts.str("run_id") ?: return null, facts.str("app") ?: return null, facts.str("pane") ?: return null)
    }

    /**
     * Whether [result] is of the run [by] and reports exactly the actions in [trace], each seen to work. What it shows of
     * the app is then what the next action has to be about.
     */
    private fun follows(result: ToolResult, by: Run): Boolean {
        val steps = result.facts["steps"] as? JsonArray ?: return false
        val same = result.status == ResultStatus.OK && runOf(result) == by && result.items.all { it.appContentOf == by.app } &&
            steps.size == trace.size && steps.zip(trace).all { (step, act) ->
                step is JsonObject && step.str("action") == act.action && step.str("node") == act.node &&
                    step.bool("observed") == true
            }
        if (same) nodes = result.items.map { item ->
            val fields = JsonObject(item.fields)
            Node(
                item.id, fields.str("role"),
                (fields["actions"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }.toSet(),
                behind = fields.bool("behind") == true, asks = fields.bool("needs_confirmation") != false,
            )
        }
        return same
    }

    private fun only(matches: (Node) -> Boolean): Node? =
        nodes.singleOrNull(matches)?.takeIf { found -> nodes.count { it.id == found.id } == 1 }

    /** The app's only text field of any kind, when it is in front. A field that is disabled has no "type". */
    private fun textField(): Node? = only { "type" in it.actions }?.takeIf { !it.behind && !it.asks }

    private fun searchField(): Node? =
        only { it.role == InAppActions.SEARCH_FIELD && !it.behind && "type" in it.actions }?.takeIf { !it.asks }

    private fun searchOpener(): Node? =
        only { it.role == InAppActions.SEARCH && !it.behind && "click" in it.actions }?.takeIf { !it.asks }

    private companion object {
        val READS = setOf("installed_apps", "layout_describe")

        /** Arguments the session resolves. One that is there and was not resolved is never guessed at. */
        val REFERENCES = listOf("content", "beside", "replace", "first", "second", "pane", "direction", "app")

        /** Not "minimized": then a window the step was about went off screen while it was awaited. */
        val SETTLED = setOf("all_appeared", "nothing_to_observe")

        fun reference(content: PaneContent): String? = when (content) {
            is PaneContent.App, is PaneContent.Tile -> DashboardHost.descriptor(content)
            else -> null
        }

        /**
         * The same screen as [before]. Each display numbers its revisions for itself, so the number alone does not say
         * that. Focus may have moved.
         */
        fun ScreenView.isStill(before: ScreenView): Boolean =
            revision == before.revision && shape == before.shape && fullscreen == before.fullscreen &&
                arrangement == before.arrangement && panes.map { it.id to it.content } == before.panes.map { it.id to it.content }

        /** What [id] shows, if that names no other window as well, minimized ones included. */
        fun ScreenView.reference(id: PaneId): String? = pane(id)?.let { reference(it.content) }
            ?.takeIf { name -> panes.count { reference(it.content) == name } == 1 }

        /** The window the layout tools take when none is given. */
        fun ScreenView.focusedOrOnly(): PaneId? = focused ?: shownPanes.singleOrNull()?.id
    }
}
