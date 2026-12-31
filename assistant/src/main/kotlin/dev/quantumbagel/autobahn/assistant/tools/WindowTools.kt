// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tools

import dev.quantumbagel.autobahn.assistant.dashboard.DashboardHost
import dev.quantumbagel.autobahn.assistant.dashboard.ModeSwitch
import dev.quantumbagel.autobahn.assistant.dashboard.PaneView
import dev.quantumbagel.autobahn.assistant.dashboard.ScreenView
import dev.quantumbagel.autobahn.assistant.dashboard.facts
import dev.quantumbagel.autobahn.assistant.dashboard.setFacts
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.json.toJson
import dev.quantumbagel.autobahn.assistant.select.ReferenceResolver
import dev.quantumbagel.autobahn.assistant.tool.Candidate
import dev.quantumbagel.autobahn.assistant.tool.OutsideText
import dev.quantumbagel.autobahn.assistant.tool.Param
import dev.quantumbagel.autobahn.assistant.tool.ParamType
import dev.quantumbagel.autobahn.assistant.tool.PlainWords
import dev.quantumbagel.autobahn.assistant.tool.RefKind
import dev.quantumbagel.autobahn.assistant.tool.ResultItem
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.Sayings
import dev.quantumbagel.autobahn.assistant.tool.Sensitivity
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tool.ToolArgs
import dev.quantumbagel.autobahn.assistant.tool.ToolCapability
import dev.quantumbagel.autobahn.assistant.tool.ToolContext
import dev.quantumbagel.autobahn.assistant.tool.ToolGroup
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.tool.Topic
import dev.quantumbagel.autobahn.assistant.tool.fact
import dev.quantumbagel.autobahn.assistant.tool.result
import dev.quantumbagel.autobahn.assistant.tool.sentenceOf
import dev.quantumbagel.autobahn.assistant.tool.windows
import dev.quantumbagel.autobahn.core.arrange.Going
import dev.quantumbagel.autobahn.core.arrange.Outcome
import dev.quantumbagel.autobahn.core.arrange.WindowSize
import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.edit.EditOutcome
import dev.quantumbagel.autobahn.core.edit.EditRequest
import dev.quantumbagel.autobahn.core.edit.EditResult
import dev.quantumbagel.autobahn.core.edit.EditSource
import dev.quantumbagel.autobahn.core.edit.ScreenEditor
import dev.quantumbagel.autobahn.core.geometry.RectDp
import dev.quantumbagel.autobahn.core.pane.PaneObservation
import dev.quantumbagel.autobahn.core.screen.Axis
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.Side
import dev.quantumbagel.autobahn.core.screen.isBare
import dev.quantumbagel.autobahn.core.screen.leaves
import dev.quantumbagel.autobahn.core.screen.openPanes
import dev.quantumbagel.autobahn.core.screen.paneIdFor
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/** What the tools that edit a display remember of their own edits, for "try again" and "undo that". */
class EditLog {
    /** Which display an edit was made on. [name] is in words that follow "on"; [mode] puts its day or night back where that is no edit. */
    internal class Where(val editor: ScreenEditor, val name: String?, val mode: ModeSwitch?)

    /** The request in which a model last closed something. */
    private var closedIn: Long? = null

    /**
     * One request that names one thing closes one thing: a model that hears "Clothes tunes" may not close what is beside it as well.
     * True when this call goes further than the person's words. [said]: they name what it is about.
     */
    internal fun closesTooMuch(ctx: ToolContext, said: Boolean): Boolean {
        val request = ctx.chosenIn ?: return false
        if (closedIn == request && !said && !CloseIntent.several(ctx.userText)) return true
        closedIn = request
        return false
    }

    /** The request in which a model went to a set the person named. What it opens next belongs there, as beside a window that was named. */
    private var wentIn: Long? = null

    internal fun went(ctx: ToolContext) {
        wentIn = ctx.chosenIn
    }

    internal fun belongsHere(ctx: ToolContext): Boolean = wentIn != null && wentIn == ctx.chosenIn

    /** The last edit whose windows did not all appear. */
    internal var lastFailed: Pair<ScreenEditor, String>? = null

    /** By display, whose revisions are numbered for itself. */
    private val screens = LinkedHashMap<Pair<ScreenEditor, Long>, ScreenDocument>()
    private val displays = LinkedHashMap<String, Where>()

    /** [screen] as it was on [editor]'s display when the edit [requestId] changed it. */
    internal fun replaced(editor: ScreenEditor, screen: ScreenDocument, requestId: String, name: String?, mode: ModeSwitch? = null) {
        screens[editor to screen.revision] = screen
        displays[requestId] = Where(editor, name, mode)
        if (screens.size > MOST) screens.remove(screens.keys.first())
        if (displays.size > MOST) displays.remove(displays.keys.first())
    }

    internal fun screen(editor: ScreenEditor, revision: Long): ScreenDocument? = screens[editor to revision]

    internal fun where(requestId: String?): Where? = displays[requestId]

    private companion object {
        const val MOST = 64
    }
}

/**
 * Base of the tools that change a display. Each call is one `:core` [EditOp], or a few that belong together, submitted through the
 * [ScreenEditor] of the display with the call's request id (a retried call never applies twice) and a base revision. It returns the
 * editor's real answer: the rejection and why, or the committed revision and what was seen of every window.
 *
 * The display is the one Talk was opened on.
 */
abstract class EditTool(protected val host: DashboardHost, protected val log: EditLog) : Tool {
    override val capability: ToolCapability get() = ToolCapability.LAYOUT
    override val sensitivity: Sensitivity get() = Sensitivity.CHANGE
    override val ownFields: Set<String> get() = EDIT_FACTS

    /** Why something didn't fit or appear names windows by their apps, and the car's display as the car calls it. */
    override val outsideFields: Set<String> get() = setOf("reason", "problems", "failures")
    override val outsideText: OutsideText get() = OutsideText.NAMES
    override val ownMessages: Boolean get() = true

    /** What a change came to: [done] without the full stop, so that the display can follow, and [more] about the screen it left. */
    protected class Said(val done: String, val outsideWords: Boolean = true, val more: () -> String? = { null })

    protected suspend fun edit(
        ctx: ToolContext,
        args: ToolArgs,
        op: EditOp,
        extra: Map<String, JsonElement> = emptyMap(),
        said: Said = Said("The windows changed", outsideWords = false),
        /** Only a tool the gate has already had confirmed by the person may say so. */
        confirmed: Boolean = false,
        /** What belongs to it as well, each from the screen that the one before left; null: nothing to do. A refusal ends it there. */
        then: List<(ScreenDocument) -> EditOp?> = emptyList(),
        /** Another one than the call's own where one call makes several changes ([UndoTool]). */
        id: String = ctx.requestId,
        editor: ScreenEditor = host.editor,
        display: String? = host.display(),
        /** The edge may offer to take it back. */
        undoable: Boolean = true,
    ): ToolResult {
        if (!ctx.isCurrent()) return ctx.result(this, ResultStatus.CANCELLED, "Cancelled. Nothing was changed.")
        fun onDisplay(words: String) = if (display == null) words else "$words on $display"
        val replaced = editor.live
        val before = replaced.layout.ids.toSet()
        // Not offered to a model, which has no screen in mind but the one it was just told of. What the phone understood by itself has.
        val base = args.long("base_revision") ?: replaced.revision
        val first = when (val r = editor.submit(EditRequest(id, EditSource.VOICE, base, op, confirmed = confirmed))) {
            is EditResult.Rejected -> return refused(ctx, r, extra)
            is EditResult.Committed -> r
        }
        val made = arrayListOf(first)
        var refused: EditResult.Rejected? = null
        for ((i, next) in then.withIndex()) {
            val more = next(editor.live) ?: continue
            when (val r = editor.submit(EditRequest("$id-${i + 1}", EditSource.VOICE, editor.live.revision, more))) {
                is EditResult.Committed -> made += r
                is EditResult.Rejected -> refused = r
            }
            if (refused != null) break
        }
        val last = made.last()
        val steps = made.count { it.step }
        log.replaced(editor, replaced, id, display)
        host.edited(editor, replaced, undoable && steps > 0)
        val facts = LinkedHashMap(extra)
        facts["request_id"] = JsonPrimitive(id)
        facts["revision"] = JsonPrimitive(last.revision)
        facts["previous_revision"] = JsonPrimitive(first.previousRevision)
        facts["undo_steps"] = JsonPrimitive(steps)
        val changed = onDisplay("The windows changed")
        // In effect from here on: a Stop while waiting for the windows must not be reported as "cancelled".
        ctx.committed("$changed.", facts.toMap())
        if (display != null) facts["display"] = JsonPrimitive(display)
        val affected = made.flatMap { it.affectedPanes }.toSet()
        if (affected.isNotEmpty()) facts["windows"] = JsonArray(affected.map { JsonPrimitive(it.value) })
        val same = editor.live.sameContentAs(replaced)
        // Those that were on screen and still are. What was opened or closed is told by itself.
        if (editor === host.editor) moved(host.places(replaced), host.places(editor.live)).let { if (it.isNotEmpty()) facts["changes"] = JsonArray(it) }
        val added = editor.live.layout.ids.filter { it !in before }
        if (added.isNotEmpty()) facts["new_windows"] = JsonArray(added.map { JsonPrimitive(it.value) })

        // Behind the phone's lock no app shows, however long this waits. The host brings each one up once the phone is open.
        val away = host.lock.away()
        val unseen = if (away == null) 0 else affected.count { runs(editor.live.layout.content(it)) }
        val outcomes = made.filter { it.affectedPanes.isNotEmpty() }.mapNotNull {
            if (unseen == 0) host.outcomes.await(editor, it.requestId, it.affectedPanes)
            // The host still has to hear of the windows.
            else withTimeoutOrNull(GLANCE_MS) { host.outcomes.await(editor, it.requestId, it.affectedPanes) }
        }
        val also = listOfNotNull("It was like that already, so nothing changed.".takeIf { same && refused == null }, said.more(), refused?.let { "The rest wasn't done. ${sentenceOf(it.reason)}" }).joinToString("") { " $it" }
        val outsideWords = said.outsideWords || refused != null
        if (away != null && unseen > 0) {
            facts["outcome"] = JsonPrimitive("waits_for_phone")
            val apps = if (unseen == 1) "the app" else "the apps"
            return ctx.result(
                this, if (refused == null) ResultStatus.OK else ResultStatus.PARTIAL, "${onDisplay(said.done)}.$also ${away.todo} to see $apps.",
                facts = facts + away.fact(), outsideWords = outsideWords,
            )
        }
        val failures = outcomes.filterIsInstance<EditOutcome.PaneFailed>()
        val pending = outcomes.filterIsInstance<EditOutcome.Pending>()
        // Put away or closed while it was awaited: `:core` stops waiting for it, which is not the same as it appearing.
        val gone = affected.any { it !in editor.live.layout.ids || editor.live.layout.isMinimized(it) }
        facts["outcome"] = JsonPrimitive(
            when {
                failures.isNotEmpty() -> "window_failed"
                pending.isNotEmpty() -> "pending"
                // Nothing had to appear for it. That is no word about whether something happened.
                outcomes.isEmpty() -> if (same) "unchanged" else "changed"
                gone -> "put_away"
                else -> "all_appeared"
            },
        )
        if (failures.isNotEmpty()) {
            log.lastFailed = editor to failures.last().requestId
            val each = failures.flatMap { it.failures }
            facts["failures"] = JsonArray(each.map { obj("window" to it.pane.value, "reason" to it.reason) })
            facts["recovery"] = JsonArray(each.map { obj("action" to "retry", "window" to it.pane.value) } + obj("action" to "undo"))
            return ctx.result(
                this, ResultStatus.PARTIAL,
                "$changed, but ${windows(each.size)} didn't appear. ${each.joinToString(" ") { sentenceOf(it.reason) }} You can try again or undo it.",
                facts = facts, outsideWords = true,
            )
        }
        if (pending.isNotEmpty()) return ctx.result(
            this, ResultStatus.OK, "$changed. Waiting for ${windows(pending.sumOf { it.waitingFor.size })} to appear.",
            verified = false, unverifiedReason = "The new windows haven't shown up yet.", facts = facts,
        )
        return ctx.result(
            this, if (refused == null) ResultStatus.OK else ResultStatus.PARTIAL,
            "${onDisplay(said.done)}.${if (outcomes.isNotEmpty() && gone) " One of its windows was put away or closed since." else ""}$also",
            facts = facts, outsideWords = outsideWords,
        )
    }

    /** The windows that stand somewhere else or have another size than before, each with what it was and is. */
    private fun moved(before: Map<PaneId, RectDp>, now: Map<PaneId, RectDp>): List<JsonElement> = now.mapNotNull { (id, at) ->
        val was = before[id]?.takeIf { !it.approximately(at, 1.0) } ?: return@mapNotNull null
        fun words(r: RectDp) = "${Math.round(r.width)} x ${Math.round(r.height)} dp" + host.spot(r)?.let { " $it" }.orEmpty()
        obj("window" to id.value, "was" to words(was), "is" to words(at))
    }

    private fun refused(ctx: ToolContext, r: EditResult.Rejected, extra: Map<String, JsonElement>) = ctx.result(
        this, ResultStatus.REJECTED, "Not changed. ${sentenceOf(r.reason)}",
        facts = extra + mapOf(
            "request_id" to JsonPrimitive(r.requestId),
            "stage" to JsonPrimitive(r.stage.name.lowercase()),
            "reason" to JsonPrimitive(r.reason),
            "problems" to JsonArray(r.problems.map { JsonPrimitive(it.detail) }),
        ),
        outsideWords = true,
    )

    /** There is nothing to do, or it can't be done, and why. */
    protected fun ToolContext.no(status: ResultStatus, words: String, outsideWords: Boolean = false): ToolResult =
        result(this@EditTool, status, words, outsideWords = outsideWords)

    protected fun ToolContext.ask(question: String, among: List<Candidate>): ToolResult =
        result(this@EditTool, ResultStatus.NEEDS_CLARIFICATION, question, clarification = among)

    /** The app itself runs in that window, rather than Autobahn drawing something for it. */
    protected fun runs(content: PaneContent?): Boolean =
        content is PaneContent.App && content.mode.presentation.isIndependentApp

    /** The set on screen in words, once it became another one. */
    protected fun nowOnScreen(): String = host.view().sets.first { it.current }.apps.let {
        if (it.isEmpty()) "Nothing is open here now." else "Your set with ${ReferenceResolver.said(it.map { app -> app.label })} is on screen now."
    }

    /** Where [label] is once it was asked for, as an edit's words and facts. */
    protected fun said(going: Going, label: String, wasOpen: Boolean): Pair<Said, Map<String, JsonElement>> {
        val doc = host.editor.live
        fun name(id: PaneId) = doc.openPanes.firstOrNull { it.id == id }?.let { host.label(it.content) } ?: "the other window"
        val outcome = going.outcome
        val is_ = if (wasOpen) "is back" else "is open"
        return when {
            going.op is EditOp.VisitSet -> Said("$label was already open in another set") { "That set is on screen now." } to
                    mapOf("went" to JsonPrimitive("other_set"))

            outcome is Outcome.Instead -> Said("$label took the place of ${name(outcome.of)}") { "The set was full. ${name(outcome.of)} is still open, out of sight." } to
                    mapOf("went" to JsonPrimitive("instead"), "put_away" to JsonPrimitive(outcome.of.value))

            outcome is Outcome.Beside -> Said("$label $is_ beside ${outcome.on.singleOrNull()?.let(::name) ?: "the others"}") to
                    mapOf("went" to JsonPrimitive("beside"))

            outcome is Outcome.Swap -> Said("$label changed places with ${name(outcome.with)}") { "It has the large window now." } to
                    mapOf("went" to JsonPrimitive("larger"))

            !doc.layout.isBare -> Said(if (wasOpen) "$label is in a set of its own now" else "$label is open in a set of its own") {
                "There's too little room beside the others."
            } to mapOf("went" to JsonPrimitive("set_of_its_own"))

            else -> Said("$label $is_") to mapOf("went" to JsonPrimitive("own_set"))
        }
    }

    /** In another set it may have been too small for somebody who asks for it. */
    protected fun larger(going: Going, content: PaneContent): List<(ScreenDocument) -> EditOp?> =
        if (going.op is EditOp.VisitSet) listOf({ _ -> host.asked(content)?.op }) else emptyList()

    protected companion object {
        /** Long enough to hand the windows over, and no wait to speak of. */
        const val GLANCE_MS = 100L

        /** What every edit's result says; each tool adds the facts of its own. */
        val EDIT_FACTS = setOf(
            "request_id", "stage", "revision", "previous_revision", "undo_steps", "display", "windows", "new_windows", "changes", "outcome", "recovery",
        )

        /** The sides of the display as people say them. The edge and the windows are placed from the left. */
        val SIDES = mapOf("left" to Side.START, "right" to Side.END, "top" to Side.TOP, "bottom" to Side.BOTTOM)
    }
}

/** What a tool's `assess` found for each call, for its `execute`. Bounded: a call that is declined never gets there. */
internal class Assessed<T : Any> {
    private val byCall = object : LinkedHashMap<String, T>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, T>?): Boolean = size > 64
    }

    @Synchronized
    fun put(ctx: ToolContext, found: T?) {
        if (found != null) byCall[ctx.callId] = found else byCall.remove(ctx.callId)
    }

    @Synchronized
    fun take(ctx: ToolContext): T? = byCall.remove(ctx.callId)
}

/** What is open on a display: the windows on screen, the sets, and what was put away. */
class WindowsDescribeTool(host: DashboardHost) : EditTool(host, EditLog()) {
    override val name = "windows_describe"
    override val group = ToolGroup.WINDOWS
    override val sayings = Sayings(Topic.WINDOWS, "What do I have open?", last = true)
    override val plain = PlainWords("I looked at the windows.", "looking at the windows", aside = true)
    override val laterStepsNeedIt = true
    override val description =
        "What is open and where, for questions such as \"what do I have open?\", even if the context shows it: the windows on screen with their places, the sets, the apps put away, the saved layouts, the edge's side and the theme."
    override val params = emptyList<Param>()
    override val sensitivity = Sensitivity.READ
    override val ownFields = setOf(
        "window", "shows", "x_dp", "y_dp", "width_dp", "height_dp", "visible", "focused", "display", "revision", "size_class", "shape",
        "full_screen", "unsaved_changes", "edge_side", "theme",
    )

    /** A saved layout can be named after its apps, or have come with an imported file. */
    override val outsideFields = setOf("label", "sets", "put_away", "layout", "saved_layouts")
    override val latestOnly = true

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val v = host.view()
        val screen = host.editor.live
        val shown = v.shownPanes.filter { it.content != PaneContent.Empty }
        val more = listOfNotNull(
            (v.sets.size - 1).takeIf { it > 0 }?.let { if (it == 1) "1 other set" else "$it other sets" },
            v.putAway.size.takeIf { it > 0 }?.let { if (it == 1) "1 app put away" else "$it apps put away" },
        )
        val message = (if (shown.isEmpty()) "Nothing is open" else windows(shown.size)) + " on ${host.display() ?: "screen"}." +
                if (more.isEmpty()) "" else " Also ${more.joinToString(" and ")}."
        return ctx.result(
            this, ResultStatus.OK, message,
            items = shown.map { ResultItem(id = it.id.value, kind = "window", fields = it.facts() + ("focused" to JsonPrimitive(it.id == v.focused))) },
            facts = v.setFacts() + mapOf(
                "display" to toJson(host.display()),
                "revision" to JsonPrimitive(v.revision),
                "size_class" to JsonPrimitive(v.sizeClass.name.lowercase()),
                "shape" to JsonPrimitive(v.shape.name.lowercase()),
                "full_screen" to toJson(v.fullscreen?.value),
                "layout" to toJson(v.activeScreen),
                "saved_layouts" to toJson(v.namedScreens),
                "unsaved_changes" to JsonPrimitive(host.editor.hasUnsavedChanges),
                "edge_side" to JsonPrimitive(
                    when (screen.rail.dockFor(v.shape)) {
                        DockPosition.START -> "left"
                        DockPosition.END -> "right"
                        DockPosition.TOP -> "top"
                        DockPosition.BOTTOM -> "bottom"
                    },
                ),
                "theme" to JsonPrimitive(screen.theme.mode.name.lowercase()),
            ),
        )
    }

    /** What is on screen, and in the other sets and out of sight. */
    override fun told(result: ToolResult): String {
        val away = (result.facts["put_away"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }
        return super.told(result) + if (away.isEmpty()) "" else " Put away: ${ReferenceResolver.said(away)}."
    }
}

/**
 * An app into a window. Without a place it gets one it can be used in ([DashboardHost.asked]): in the set that has it, or beside what is on
 * screen as a tap would put it, or else in a set of its own. Beside a window, on a side of the display or in a set that was named it goes
 * there, however small, or not at all.
 */
class WindowPlaceTool(host: DashboardHost, log: EditLog) : EditTool(host, log) {
    override val name = "window_place"
    override val sayings = Sayings(Topic.WINDOWS, "Open Maps", "Put Music next to Maps")
    override val plain = PlainWords("The window is in its place.", "placing the window") {
        when ((it.facts["went"] as? JsonPrimitive)?.content) {
            "other_set" -> "The app was already open in another set, which is on screen now."
            "larger" -> "The app has the large window now. Another one took its place."
            "set_of_its_own" -> "The app is in a set of its own, because there's too little room beside the others."
            "instead" -> "The app is open. The set was full, so another window made room and is still open, out of sight."
            else -> null
        }
    }
    override val laterStepsNeedIt = true
    override val opensWindow = true
    override val description =
        "Open an app, or move its window. Give only the app unless the person says where: it is then shown where it is open, or gets a good place."
    override val params = listOf(
        Param("app", ParamType.STRING, "The app.", ref = RefKind.CONTENT),
        Param("beside", ParamType.STRING, "What to put it next to. An app that isn't open is opened for it.", required = false, ref = RefKind.NEIGHBOR),
        Param("side", ParamType.STRING, "The side of that window (default right). Without beside, a side of the display.", required = false, allowed = SIDES.keys.toList()),
        Param("instead_of", ParamType.STRING, "A window whose place it takes.", required = false, ref = RefKind.PANE),
    )
    override val ownFields get() = EDIT_FACTS + setOf("app", "went", "put_away")

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val app = args.content("app") ?: return ctx.no(ResultStatus.REJECTED, "Which app?")
        val v = host.view()
        val content = host.asOpen(app.content)
        val label = host.label(content)
        val descriptor = DashboardHost.descriptor(content)
        val facts = mapOf("app" to JsonPrimitive(descriptor))
        val side = SIDES[args.string("side")?.lowercase()]
        val beside = args.pane("beside")
        val other = args.content("beside")?.let { host.asOpen(it.content) }
        val instead = args.pane("instead_of")
        val shown = app.existingPane?.let(v::pane)?.takeIf { !it.minimized }
        val open = (v.sets.flatMap { it.apps } + v.putAway).any { it.descriptor == descriptor }
        fun name(id: PaneId) = v.pane(id)?.label ?: "that window"
        return when {
            instead != null -> edit(ctx, args, EditOp.ReplaceContent(instead, content), facts, Said("$label took the place of ${name(instead)}"))
            beside != null && beside == shown?.id || other == content -> ctx.result(this, ResultStatus.REJECTED, "A window can't go beside itself.", facts = facts)
            other != null -> together(ctx, args, content, other, shown != null, side, facts)
            beside != null -> edit(
                ctx, args, if (shown != null) EditOp.MovePane(shown.id, beside, side ?: Side.END) else EditOp.AddPane(content, beside, side ?: Side.END),
                facts, Said("$label ${if (shown != null) "moved" else "is open"} beside ${name(beside)}"),
            )

            side != null && !host.editor.live.layout.isBare -> {
                // One that is open in another set comes here too, to the window that stands there.
                val elsewhere = shown == null && v.sets.any { !it.current && it.apps.any { a -> a.descriptor == descriptor } }
                edit(
                    ctx, args, if (shown != null) EditOp.DockPane(shown.id, side) else EditOp.AddPane(content, if (elsewhere) v.outermost(side)?.id else null, side),
                    facts,
                    args.string("side")!!.lowercase().let { to ->
                        val from = shown?.boundsDp?.let(host::spot)?.let { " from ${it.substringAfter(' ')}" }.orEmpty()
                        if (shown != null) Said("$label moved$from to the $to") else Said("$label is open ${if (side.axis == Axis.ROW) "on" else "at"} the $to")
                    },
                )
            }

            else -> {
                val going = if (log.belongsHere(ctx)) host.going(content) else host.asked(content)
                if (going == null) {
                    val away = host.lock.away()?.takeIf { runs(content) }
                    // Behind a full-screen window it is on screen only in the document.
                    if (shown?.visible == false) return edit(ctx, args, EditOp.ExitFullscreen, facts, Said("$label is back"))
                    return ctx.result(
                        this, ResultStatus.EMPTY,
                        if (away == null) "$label is already on screen." else "$label already has a window. ${away.todo} to see it.",
                        facts = facts + away?.fact().orEmpty(), outsideWords = true,
                    )
                }
                val minimized = app.existingPane?.takeIf(host.editor.live.layout::isMinimized)
                val (said, more) = said(going, label, open)
                if (minimized != null) edit(ctx, args, EditOp.RestorePane(minimized), facts + more, said)
                else edit(ctx, args, going.op, facts + more, said, then = larger(going, content))
            }
        }
    }

    /**
     * [content] beside [other], which isn't on screen. If [content] is ([shown]), [other] comes to it. Else both are shown in the set that has one
     * of them, or in one of their own, so that what is on screen stays as it is.
     */
    private suspend fun together(
        ctx: ToolContext, args: ToolArgs, content: PaneContent, other: PaneContent, shown: Boolean, side: Side?, facts: Map<String, JsonElement>,
    ): ToolResult {
        val on = side ?: Side.END
        val opposite = Side.entries.first { it.axis == on.axis && it != on }
        val (label, name) = host.label(content) to host.label(other)
        fun put(new: PaneContent, at: PaneContent, side: Side) = { doc: ScreenDocument -> EditOp.AddPane(new, doc.paneIdFor(at), side).takeIf { doc.paneIdFor(new) !in doc.layout.ids } }
        val doc = host.editor.live
        val said = Said(if (on.axis == Axis.ROW) "$label and $name are side by side" else "$label is ${if (on.before) "above" else "below"} $name")
        // Without a place to give it one: minimized by an earlier version, it has its own.
        if (shown) return edit(ctx, args, put(other, content, opposite)(doc) ?: EditOp.RestorePane(doc.paneIdFor(other)), facts, said)
        fun setOf(app: PaneContent) = doc.sets.others.firstOrNull { doc.paneIdFor(app) in it.layout.ids }?.let { EditOp.VisitSet(it.id) }
        val there = setOf(other)
        val here = if (there == null) setOf(content) else null
        val then = listOf(
            if (here != null) put(other, content, opposite) else put(content, other, on),
            // Both were there already.
            { now: ScreenDocument -> EditOp.MovePane(now.paneIdFor(content), now.paneIdFor(other), on).takeIf { side != null && there != null && doc.has(there.set, content) } },
        )
        return edit(ctx, args, there ?: here ?: EditOp.NewSet(other), facts, said, then = then)
    }

    private fun ScreenDocument.has(set: Int, app: PaneContent) = sets.others.any { it.id == set && paneIdFor(app) in it.layout.ids }

    private fun ScreenView.outermost(side: Side): PaneView? = panes.filter { it.visible }.minByOrNull {
        when (side) {
            Side.START -> it.boundsDp.x
            Side.TOP -> it.boundsDp.y
            Side.END -> -(it.boundsDp.x + it.boundsDp.width)
            Side.BOTTOM -> -(it.boundsDp.y + it.boundsDp.height)
        }
    }
}

/** Sizes, places and what is out of sight, for the windows of the set on screen. The sizes are the places where a line between windows rests. */
class WindowChangeTool(host: DashboardHost, log: EditLog) : EditTool(host, log) {
    override val name = "window_change"
    override val sayings = Sayings(Topic.WINDOWS, "Make the left window bigger")
    override val plain = PlainWords("The windows changed.", "changing the window")
    override val laterStepsNeedIt = true
    override val description =
        "Change windows on screen. bigger and smaller go one step, biggest and smallest all the way. even without a window is for all of them. exit_full_screen brings the others back beside a window that stands alone. put_away keeps the app open off screen, bring_back shows it again."
    override val params = listOf(
        Param("action", ParamType.STRING, "What to do.", allowed = SIZES.keys.toList() + listOf(FULL, EXIT, AWAY, BACK, SWAP)),
        Param("window", ParamType.STRING, "The window (default: the one in use; for bring_back the last one put away).", required = false, ref = RefKind.OPEN),
        Param("with", ParamType.STRING, "For swap: the other window.", required = false, ref = RefKind.PANE),
    )
    override val ownFields get() = EDIT_FACTS + setOf("action", "window", "with", "went", "put_away")

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val v = host.view()
        val action = args.string("action")!!.lowercase()
        val named = args.pane("window")
        val facts = mapOf("action" to JsonPrimitive(action))
        when (action) {
            EXIT -> return othersBack(ctx, args, v, facts)
            BACK -> return bringBack(ctx, args, v, named, facts)
            "even" -> if (named == null) {
                val even = host.rearrange { rules, now ->
                    val next = rules.evened(now)
                    val (a, b) = rules.places(now) to rules.places(next)
                    next.takeIf { a.any { (id, r) -> !r.approximately(b.getValue(id), 1.0) } }
                } ?: return ctx.no(ResultStatus.EMPTY, if (v.shownPanes.size < 2 || v.fullscreen != null) ALONE else "They're even already.")
                return edit(ctx, args, even, facts, Said("The windows are even now", outsideWords = false))
            }
        }
        val id = named ?: v.focused ?: v.shownPanes.singleOrNull()?.id
            // Two windows can only trade places with each other.
            ?: v.shownPanes.takeIf { action == SWAP && it.size == 2 }?.first()?.id
            ?: return ctx.ask("Which window?", v.shownPanes.map { Candidate(it.id.value, it.label) })
        val pane = v.shownPanes.firstOrNull { it.id == id }
        val label = pane?.label ?: host.editor.live.openPanes.firstOrNull { it.id == id }?.let { host.label(it.content) } ?: "That window"
        val about = facts + ("window" to JsonPrimitive(id.value))
        if (action == FULL) {
            if (v.fullscreen == id) return ctx.no(ResultStatus.EMPTY, "$label is full screen already.", outsideWords = true)
            val there = pane?.let { null } ?: host.editor.live.openPanes.firstOrNull { it.id == id }?.content?.let { host.going(it) }
            val said = Said("$label is full screen")
            return if (pane != null || there == null) edit(ctx, args, EditOp.Fullscreen(id), about, said)
            else edit(ctx, args, there.op, about, said, then = listOf({ _ -> EditOp.Fullscreen(id) }))
        }
        if (pane == null) return ctx.no(ResultStatus.REJECTED, "$label isn't on screen, so nothing was changed. Bring it back first.", outsideWords = true)
        return when (action) {
            AWAY -> {
                val op = host.rearrange(whole = true) { rules, now -> rules.putAway(now, id) }
                    ?: return ctx.no(ResultStatus.REJECTED, "$label is the only window in this set, so it stays.", outsideWords = true)
                edit(ctx, args, op, about, Said("$label is put away") { "It's still open." })
            }

            SWAP -> {
                val with = args.pane("with") ?: v.oppositeOf(id) ?: v.shownPanes.takeIf { it.size == 2 }?.first { it.id != id }?.id
                    ?: return ctx.ask("Swap with which window?", v.shownPanes.filter { it.id != id }.map { Candidate(it.id.value, it.label) })
                edit(
                    ctx, args, EditOp.SwapPanes(id, with), about + ("with" to JsonPrimitive(with.value)),
                    Said("$label and ${v.pane(with)?.label ?: "the other window"} changed places"),
                )
            }

            else -> {
                val size = SIZES.getValue(action)
                val op = host.rearrange { rules, now -> rules.sized(now, id, size) } ?: return ctx.no(
                    ResultStatus.EMPTY,
                    when {
                        v.shownPanes.size < 2 || v.fullscreen != null -> ALONE
                        size == WindowSize.EVEN -> "$label is even with its neighbor already."
                        size == WindowSize.BIGGER || size == WindowSize.BIGGEST -> "$label is as big as it goes beside the others."
                        else -> "$label is as small as it goes."
                    },
                    outsideWords = true,
                )
                edit(
                    ctx, args, op, about,
                    Said(
                        when (size) {
                            WindowSize.EVEN -> "$label is even with its neighbor now"
                            WindowSize.BIGGER, WindowSize.BIGGEST -> "$label is bigger"
                            else -> "$label is smaller"
                        },
                    ) { "That's as big as it gets beside the others. Full screen is bigger.".takeIf { size in GROWS && !canGrow(id) } },
                )
            }
        }
    }

    private fun canGrow(id: PaneId): Boolean {
        var more = false
        host.rearrange { rules, now -> null.also { more = rules.sized(now, id, WindowSize.BIGGER) != null } }
        return more
    }

    /** What stood beside a window that is alone now, whether it was asked for alone or a line was pushed. */
    private suspend fun othersBack(ctx: ToolContext, args: ToolArgs, v: ScreenView, facts: Map<String, JsonElement>): ToolResult {
        if (v.fullscreen != null) return edit(ctx, args, EditOp.ExitFullscreen, facts, Said("The other windows are back", outsideWords = false))
        if (v.shownPanes.size > 1) return ctx.no(ResultStatus.EMPTY, "No window is full screen.")
        val op = beside(v) ?: return ctx.no(ResultStatus.EMPTY, "That's the only window in this set.")
        return edit(ctx, args, op, facts, Said("${brought(op, v)} back beside it"))
    }

    private suspend fun bringBack(
        ctx: ToolContext, args: ToolArgs, v: ScreenView, named: PaneId?, facts: Map<String, JsonElement>,
    ): ToolResult {
        val pane = named?.let { id -> v.shownPanes.firstOrNull { it.id == id } }
        if (pane != null && pane.visible) return ctx.no(ResultStatus.EMPTY, "${pane.label} is already on screen.", outsideWords = true)
        if (v.fullscreen != null && (named == null || pane != null)) return othersBack(ctx, args, v, facts)
        if (named == null) {
            beside(v)?.let { return edit(ctx, args, it, facts, Said("${brought(it, v)} back")) }
        }
        val app = if (named == null) v.putAway.lastOrNull() else (v.putAway + v.sets.flatMap { it.apps }).firstOrNull { it.id == named }
        if (app == null) return ctx.no(ResultStatus.EMPTY, "Nothing is put away.")
        val about = facts + ("window" to JsonPrimitive(app.id.value))
        // From an earlier version, which kept its place.
        if (host.editor.live.layout.isMinimized(app.id)) return edit(ctx, args, EditOp.RestorePane(app.id), about, Said("${app.label} is back"))
        val going = host.asked(app.content) ?: return ctx.no(ResultStatus.EMPTY, "${app.label} is already on screen.", outsideWords = true)
        val (said, more) = said(going, app.label, wasOpen = true)
        return edit(ctx, args, going.op, about + more, said, then = larger(going, app.content))
    }

    /** What the line at the edge brings back beside a single window, only if something was put away: not an app of another set. */
    private fun beside(v: ScreenView): EditOp.Arrange? {
        if (v.shownPanes.size != 1) return null
        val away = v.putAway.map { it.id }.toSet()
        return host.rearrange { rules, now ->
            rules.broughtBack(now)?.takeIf { next -> next.tree.leaves().all { it in now.tree.leaves() || it in away || now.back?.leaves()?.contains(it) == true } }
        }
    }

    /** "Tunes is", "Tunes and Notes are": the windows that [op] adds to [v]. */
    private fun brought(op: EditOp.Arrange, v: ScreenView): String {
        val new = op.root.leaves().filter { id -> v.shownPanes.none { it.id == id } }
        val names = new.map { id -> host.editor.live.openPanes.firstOrNull { it.id == id }?.let { host.label(it.content) } ?: "a window" }
        return ReferenceResolver.said(names) + if (names.size == 1) " is" else " are"
    }

    private companion object {
        const val FULL = "full_screen"
        const val EXIT = "exit_full_screen"
        const val AWAY = "put_away"
        const val BACK = "bring_back"
        const val SWAP = "swap"
        const val ALONE = "Only one window is on screen, so there's nothing to share the room with."
        val GROWS = setOf(WindowSize.BIGGER, WindowSize.BIGGEST)
        val SIZES = mapOf(
            "bigger" to WindowSize.BIGGER, "smaller" to WindowSize.SMALLER, "biggest" to WindowSize.BIGGEST, "smallest" to WindowSize.SMALLEST,
            "even" to WindowSize.EVEN,
        )
    }
}

/** An app is one app: closed here it is closed in every set. */
class WindowCloseTool(host: DashboardHost, log: EditLog) : EditTool(host, log) {
    override val name = "window_close"
    override val sayings = Sayings(Topic.WINDOWS, "Close Maps")
    override val plain = PlainWords("The app is closed.", "closing the app")
    override val laterStepsNeedIt = true
    override val description = "Close the one app the person named, wherever it is open. It closes in every set. For several, call it for each."
    override val params = listOf(Param("window", ParamType.STRING, "The app or its window.", ref = RefKind.OPEN))
    override val ownFields get() = EDIT_FACTS + "window"

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val id = args.pane("window") ?: return ctx.no(ResultStatus.REJECTED, "Which window?")
        val open = host.editor.live.openPanes.firstOrNull { it.id == id }
        val label = open?.let { host.label(it.content) } ?: "The window"
        val set = host.editor.live.sets.current
        if (log.closesTooMuch(ctx, said = PersonWords.names(ctx.userText, label))) {
            return ctx.no(ResultStatus.REJECTED, "Only one thing was to be closed, so $label stays open.", outsideWords = true)
        }
        return edit(
            ctx, args, if (open == null) EditOp.ClosePane(id) else EditOp.CloseApp(id), mapOf("window" to JsonPrimitive(id.value)),
            Said("$label is closed") { if (host.editor.live.sets.current != set || host.editor.live.layout.isBare) nowOnScreen() else null },
        )
    }
}

/** The buttons of the app's own window: they need no accessibility service and no permission for the app, and see nothing of it. */
class WindowAppTool(host: DashboardHost, log: EditLog) : EditTool(host, log) {
    override val name = "window_app"
    override val group = ToolGroup.WINDOWS
    override val sayings = Sayings(Topic.WINDOWS, "Go back in this app")
    override val plain = PlainWords("The button for the app was pressed.", "using the app's window") {
        when ((it.facts["action"] as? JsonPrimitive)?.content) {
            "retry" -> if (it.verified) "The app was started again and is there." else "The app was started again."
            else -> null
        }
    }
    override val laterStepsNeedIt = true
    override val description =
        "For the app in a window, without looking into it: back goes one step back inside the app, retry starts an app again that didn't appear."
    override val params = listOf(
        Param("action", ParamType.STRING, "What to do.", allowed = listOf("back", "retry")),
        Param("window", ParamType.STRING, "The window (default: the one in use; for retry the one that failed).", required = false, ref = RefKind.PANE),
    )
    override val repeatable = true
    override val ownFields get() = EDIT_FACTS + setOf("action", "window")

    /** Starting an app again leaves nothing to take back. */
    override fun changed(result: ToolResult): Boolean = result.facts["action"] != JsonPrimitive("retry")

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val v = host.view()
        val action = args.string("action")!!.lowercase()
        if (action == "retry") return retry(ctx, args, v)
        // "This app" is the one they touched, or that was just used for them. A step back in the wrong one does no harm, and is told.
        val used = ctx.tools.firstNotNullOfOrNull { (it as? AppActionTool)?.lastWindow }?.takeIf { id -> v.shownPanes.any { it.id == id } }
        val id = args.pane("window") ?: v.focused ?: v.shownPanes.singleOrNull()?.id ?: used
            ?: return ctx.ask("Which window?", v.shownPanes.map { Candidate(it.id.value, it.label) })
        val label = v.pane(id)?.label ?: "That window"
        val apps = host.apps() ?: return ctx.no(ResultStatus.UNAVAILABLE, "That isn't possible here.")
        val facts = mapOf("action" to JsonPrimitive(action), "window" to JsonPrimitive(id.value))
        host.lock.away()?.let { return ctx.result(this, ResultStatus.UNAVAILABLE, "${it.todo} first. Nothing was done.", facts = facts + it.fact()) }
        return if (apps.back(id)) ctx.result(this, ResultStatus.OK, "Went back in $label.", facts = facts, outsideWords = true)
        else ctx.result(this, ResultStatus.REJECTED, "$label isn't running in a window now, so nothing was done.", facts = facts, outsideWords = true)
    }

    private suspend fun retry(ctx: ToolContext, args: ToolArgs, v: ScreenView): ToolResult {
        val named = args.pane("window")
        val request = log.lastFailed?.takeIf { it.first === host.editor }?.second
        val edit = request?.let { host.editor.outcome(it) as? EditOutcome.PaneFailed }
        val failed = edit?.failures.orEmpty().map { it.pane }.filter { (named == null || it == named) && it in v.shownPanes.map { p -> p.id } }
        val facts = mutableMapOf<String, JsonElement>("action" to JsonPrimitive("retry"))
        if (edit != null && failed.isNotEmpty()) {
            // Without that hook nothing would happen, so say so.
            val showAgain = host.showAgain ?: return ctx.no(ResultStatus.UNSUPPORTED, "I can't try that again here, so nothing was done.")
            failed.mapNotNull { id -> host.editor.retry(edit.requestId, id)?.let { id to it } }.forEach { (id, content) -> showAgain(id, content) }
            facts["windows"] = JsonArray(failed.map { JsonPrimitive(it.value) })
            return when (val outcome = host.outcomes.await(host.editor, edit.requestId, failed.toSet())) {
                is EditOutcome.AllAppeared -> ctx.result(this, ResultStatus.OK, "Tried again. Every window appeared.", facts = facts)
                is EditOutcome.PaneFailed -> stillNot(ctx, facts, outcome.failures.map { it.reason })
                else -> waiting(ctx, facts)
            }
        }
        // One that failed for another reason than an edit of ours: opened by hand, or gone since.
        val apps = host.apps()
        val gone = apps?.failed().orEmpty().filter { id -> (named == null || id == named) && v.shownPanes.any { it.id == id } }
        if (apps == null || gone.isEmpty()) return ctx.no(ResultStatus.REJECTED, if (named == null) "Every app here is running." else "That app is running.")
        facts["windows"] = JsonArray(gone.map { JsonPrimitive(it.value) })
        val seen = gone.map { apps.retry(it) }
        val reasons = seen.filterIsInstance<PaneObservation.Failed>().map { it.reason }
        return when {
            reasons.isNotEmpty() -> stillNot(ctx, facts, reasons)
            null in seen -> waiting(ctx, facts)
            else -> ctx.result(this, ResultStatus.OK, "Tried again. Every window appeared.", facts = facts)
        }
    }

    private fun stillNot(ctx: ToolContext, facts: Map<String, JsonElement>, reasons: List<String>) = ctx.result(
        this, ResultStatus.PARTIAL, "Tried again, but ${windows(reasons.size)} still didn't appear. ${reasons.joinToString(" ") { sentenceOf(it) }}",
        facts = facts, outsideWords = true,
    )

    private fun waiting(ctx: ToolContext, facts: Map<String, JsonElement>) = ctx.result(
        this, ResultStatus.OK, "Tried again. Waiting for the windows to appear.", verified = false, unverifiedReason = "They haven't shown up yet.", facts = facts,
    )
}
