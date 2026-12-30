// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tools

import dev.quantumbagel.autobahn.assistant.dashboard.DashboardHost
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.tool.Assessment
import dev.quantumbagel.autobahn.assistant.tool.Availability
import dev.quantumbagel.autobahn.assistant.tool.Candidate
import dev.quantumbagel.autobahn.assistant.tool.Consequence
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.OutsideText
import dev.quantumbagel.autobahn.assistant.tool.Param
import dev.quantumbagel.autobahn.assistant.tool.ParamType
import dev.quantumbagel.autobahn.assistant.tool.PlainWords
import dev.quantumbagel.autobahn.assistant.tool.RefKind
import dev.quantumbagel.autobahn.assistant.tool.ResultItem
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.Sensitivity
import dev.quantumbagel.autobahn.assistant.tool.SizeStep
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tool.ToolArgs
import dev.quantumbagel.autobahn.assistant.tool.ToolCapability
import dev.quantumbagel.autobahn.assistant.tool.ToolContext
import dev.quantumbagel.autobahn.assistant.tool.ToolGroup
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.tool.WINDOW_MINIMIZED
import dev.quantumbagel.autobahn.assistant.tool.fact
import dev.quantumbagel.autobahn.assistant.tool.result
import dev.quantumbagel.autobahn.assistant.tool.sentenceOf
import dev.quantumbagel.autobahn.assistant.tool.windows
import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.edit.EditOutcome
import dev.quantumbagel.autobahn.core.edit.EditRequest
import dev.quantumbagel.autobahn.core.edit.EditResult
import dev.quantumbagel.autobahn.core.edit.EditSource
import dev.quantumbagel.autobahn.core.edit.RecoveryAction
import dev.quantumbagel.autobahn.core.edit.ScreenEditor
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.NamedScreen
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import dev.quantumbagel.autobahn.core.screen.ScreenNames
import dev.quantumbagel.autobahn.vehicle.policy.Capability
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.Side
import dev.quantumbagel.autobahn.core.screen.nodeAt
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/** What the layout tools remember of their own edits, for "retry", "put it back" and "undo that". */
class LayoutRecoveryLog {
    /** The last edit whose panes did not all appear. */
    var lastFailedRequest: String? = null

    /** By display, whose revisions are numbered for itself. */
    private val screens = LinkedHashMap<Pair<ScreenEditor, Long>, ScreenDocument>()

    /** [screen] as it was on [editor]'s display when one of the tools changed it. */
    internal fun replaced(editor: ScreenEditor, screen: ScreenDocument) {
        screens[editor to screen.revision] = screen
        if (screens.size > MOST_SCREENS) screens.remove(screens.keys.first())
    }

    internal fun screen(editor: ScreenEditor, revision: Long): ScreenDocument? = screens[editor to revision]

    private companion object {
        const val MOST_SCREENS = 64
    }
}

/**
 * Base of the layout tools. Each maps to one `:core` [EditOp] submitted through the [ScreenEditor] of the display asked from
 * with the call's request id (a retried call never applies twice) and a base revision, and returns the editor's real
 * answer: rejection stage and reason, or the committed revision and the observed per-pane outcome.
 */
abstract class LayoutTool(protected val host: DashboardHost, protected val log: LayoutRecoveryLog) : Tool {
    override val capability: ToolCapability get() = ToolCapability.LAYOUT
    override val sensitivity: Sensitivity get() = Sensitivity.CHANGE
    override val ownFields: Set<String> get() = EDIT_FACTS

    /** Why something didn't fit or appear names windows by their apps, and the car's display as the car calls it. */
    override val outsideFields: Set<String> get() = setOf("reason", "problems", "failures")
    override val outsideText: OutsideText get() = OutsideText.NAMES
    override val ownMessages: Boolean get() = true

    protected open val baseRevisionParam = Param(
        "base_revision", ParamType.INTEGER,
        "The screen revision this change was computed against (default: the live one). A stale revision is rejected, never merged.",
        required = false,
    )

    protected suspend fun edit(
        ctx: ToolContext,
        args: ToolArgs,
        op: EditOp,
        extra: Map<String, JsonElement> = emptyMap(),
        /** Only a tool the gate has already had confirmed by the person may say so (see [ScreenDeleteTool]). */
        confirmed: Boolean = false,
        /** What to say when it worked, without the full stop: which display it was follows. Null: that the layout changed. */
        done: String? = null,
        /** [done] names an app or a saved layout. */
        outsideWords: Boolean = false,
        /** Another one than the call's own where one call makes several edits ([LayoutUndoTool]). */
        id: String = ctx.requestId,
        /** The display to change, and its name: the one asked from, except for an undo of what was asked on another. */
        editor: ScreenEditor = host.editor,
        display: String? = host.display(),
    ): ToolResult {
        if (!ctx.isCurrent()) return ctx.result(
            this,
            ResultStatus.CANCELLED,
            "Cancelled. Nothing was changed."
        )
        fun onDisplay(words: String) = if (display == null) words else "$words on $display"
        val changed = onDisplay("Layout changed")
        val replaced = editor.live
        val before = replaced.layout.ids.toSet()
        val base = args.long("base_revision") ?: editor.live.revision
        return when (val r =
            editor.submit(EditRequest(id, EditSource.VOICE, base, op, confirmed = confirmed))) {
            is EditResult.Rejected -> ctx.result(
                this, ResultStatus.REJECTED, "Not changed. ${sentenceOf(r.reason)}",
                facts = extra + mapOf(
                    "request_id" to JsonPrimitive(r.requestId),
                    "stage" to JsonPrimitive(r.stage.name.lowercase()),
                    "reason" to JsonPrimitive(r.reason),
                    "problems" to JsonArray(r.problems.map { JsonPrimitive(it.detail) }),
                ),
                outsideWords = true,
            )

            is EditResult.Committed -> {
                log.replaced(editor, replaced)
                // In effect from here on: a Stop while waiting for the panes must not be reported as "cancelled".
                ctx.committed(
                    "$changed.",
                    extra + mapOf(
                        "request_id" to JsonPrimitive(r.requestId),
                        "revision" to JsonPrimitive(r.revision),
                        "previous_revision" to JsonPrimitive(r.previousRevision),
                    ),
                )
                // Behind the phone's lock no app shows, however long this waits. The host brings each one up once the phone is open.
                val away = host.lock.away()
                val unseen = if (away == null) 0 else r.affectedPanes.count { runs(editor.live.layout.content(it)) }
                val outcome = when {
                    r.affectedPanes.isEmpty() -> null
                    unseen == 0 -> host.outcomes.await(editor, r.requestId, r.affectedPanes)
                    // The host still has to hear of the windows.
                    else -> withTimeoutOrNull(GLANCE_MS) { host.outcomes.await(editor, r.requestId, r.affectedPanes) }
                }
                val added = editor.live.layout.ids.filter { it !in before }
                // Minimized while it was awaited: `:core` stops waiting for it, which is not the same as it appearing.
                val hidden = r.affectedPanes.any(editor.live.layout::isMinimized)
                val facts = LinkedHashMap(extra)
                facts["request_id"] = JsonPrimitive(r.requestId)
                facts["revision"] = JsonPrimitive(r.revision)
                facts["previous_revision"] = JsonPrimitive(r.previousRevision)
                facts["temporary"] = JsonPrimitive(r.temporary)
                if (display != null) facts["display"] = JsonPrimitive(display)
                facts["affected_panes"] = JsonArray(r.affectedPanes.map { JsonPrimitive(it.value) })
                if (added.isNotEmpty()) facts["new_panes"] = JsonArray(added.map { JsonPrimitive(it.value) })
                if (away != null && unseen > 0) {
                    facts["outcome"] = JsonPrimitive("waits_for_phone")
                    val apps = if (unseen == 1) "the app" else "the apps"
                    return ctx.result(
                        this, ResultStatus.OK, "${onDisplay(done ?: "Layout changed")}. ${away.todo} to see $apps.",
                        facts = facts + away.fact(),
                        outsideWords = outsideWords,
                    )
                }
                facts["outcome"] = JsonPrimitive(
                    when (outcome) {
                        null -> "nothing_to_observe"
                        is EditOutcome.Pending -> "pending"
                        is EditOutcome.AllAppeared -> if (hidden) "minimized" else "all_appeared"
                        is EditOutcome.PaneFailed -> "pane_failed"
                    },
                )
                if (outcome is EditOutcome.PaneFailed) {
                    log.lastFailedRequest = r.requestId
                    facts["failures"] =
                        JsonArray(outcome.failures.map { obj("pane" to it.pane.value, "reason" to it.reason) })
                    facts["recovery"] = JsonArray(outcome.actions.map {
                        when (it) {
                            is RecoveryAction.Retry -> obj("action" to "retry", "pane" to it.pane.value)
                            is RecoveryAction.Restore -> obj("action" to "restore", "revision" to it.revision)
                        }
                    })
                }
                when (outcome) {
                    is EditOutcome.PaneFailed -> ctx.result(
                        this, ResultStatus.PARTIAL,
                        (if (display == null) "Your layout changed" else changed) + ", but ${windows(outcome.failures.size)} didn't appear. " +
                                outcome.failures.joinToString(" ") { sentenceOf(it.reason) } + " You can try again or put it back.",
                        facts = facts,
                        outsideWords = true,
                    )

                    is EditOutcome.Pending -> ctx.result(
                        this,
                        ResultStatus.OK,
                        "$changed. Waiting for ${windows(outcome.waitingFor.size)} to appear.",
                        verified = false,
                        unverifiedReason = "The new windows haven't shown up yet.",
                        facts = facts,
                    )

                    else -> ctx.result(
                        this,
                        ResultStatus.OK,
                        onDisplay(done ?: "Layout changed") + if (hidden) ". One of its windows was minimized since." else ".",
                        facts = facts,
                        outsideWords = outsideWords,
                    )
                }
            }
        }
    }

    /** The app itself runs in that window, rather than Autobahn drawing something for it. */
    protected fun runs(content: PaneContent?): Boolean =
        content is PaneContent.App && content.mode.presentation.isIndependentApp

    protected fun focusedOrAsk(ctx: ToolContext, args: ToolArgs, name: String): Pair<PaneId?, ToolResult?> {
        args.pane(name)?.let { return it to null }
        val v = host.view()
        val pane = v.focused ?: v.shownPanes.singleOrNull()?.id
        if (pane != null) return pane to null
        return null to ctx.result(
            this, ResultStatus.NEEDS_CLARIFICATION, "Which window?",
            clarification = v.shownPanes.map { Candidate(it.id.value, it.label) },
        )
    }

    protected companion object {
        /** Long enough to hand the windows over, and no wait to speak of. */
        const val GLANCE_MS = 100L

        /** What every edit's result says; each tool adds the facts of its own. */
        val EDIT_FACTS = setOf(
            "request_id", "stage", "revision", "previous_revision", "temporary", "display", "affected_panes", "new_panes",
            "outcome", "recovery",
        )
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

class LayoutDescribeTool(private val host: DashboardHost) : Tool {
    override val name = "layout_describe"
    override val plain = PlainWords("I looked at the layout.", "looking at the layout", aside = true)
    override val outsideText = OutsideText.NAMES
    override val laterStepsNeedIt = true
    override val description =
        "Use for questions about what's on screen, even if the context shows panes. Returns each pane's id, content, position, size, visibility, minimized state and focus, plus the display, revision, saved screen names, the buttons' edge, pinned apps and theme."
    override val params = emptyList<Param>()
    override val capability = ToolCapability.LAYOUT
    override val sensitivity = Sensitivity.READ
    override val ownFields = setOf(
        "pane", "content", "x_dp", "y_dp", "width_dp", "height_dp", "weight", "focused", "visible", "minimized", "display",
        "revision", "size_class", "shape", "fullscreen", "unsaved_changes", "rail_edge", "theme",
    )

    /** A saved layout can be named after its apps, or have come with an imported file. */
    override val outsideFields = setOf("label", "active_screen", "named_screens", "pinned_apps")
    override val ownMessages = true
    override val latestOnly = true

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val v = host.view()
        val screen = host.editor.live
        val items = v.panes.map { p ->
            ResultItem(
                id = p.id.value, kind = "pane",
                fields = mapOf(
                    "pane" to JsonPrimitive(p.id.value),
                    "content" to JsonPrimitive(p.descriptor),
                    "label" to JsonPrimitive(p.label),
                    "x_dp" to JsonPrimitive(p.boundsDp.x.toInt()),
                    "y_dp" to JsonPrimitive(p.boundsDp.y.toInt()),
                    "width_dp" to JsonPrimitive(p.boundsDp.width.toInt()),
                    "height_dp" to JsonPrimitive(p.boundsDp.height.toInt()),
                    "weight" to JsonPrimitive(p.weight),
                    "focused" to JsonPrimitive(p.id == v.focused),
                    "visible" to JsonPrimitive(p.visible),
                    "minimized" to JsonPrimitive(p.minimized),
                ),
            )
        }
        val shown = v.shownPanes.size
        val more = when (val away = items.size - shown) {
            0 -> ""
            1 -> " 1 more is minimized."
            else -> " $away more are minimized."
        }
        return ctx.result(
            this, ResultStatus.OK, "${windows(shown)} on ${host.display() ?: "your layout"}.$more", items = items,
            facts = mapOf(
                "display" to (host.display()?.let { JsonPrimitive(it) } ?: JsonNull),
                "revision" to JsonPrimitive(v.revision),
                "size_class" to JsonPrimitive(v.sizeClass.name.lowercase()),
                "shape" to JsonPrimitive(v.shape.name.lowercase()),
                "focused" to (v.focused?.let { JsonPrimitive(it.value) } ?: JsonNull),
                "fullscreen" to (v.fullscreen?.let { JsonPrimitive(it.value) } ?: JsonNull),
                "active_screen" to (v.activeScreen?.let { JsonPrimitive(it) } ?: JsonNull),
                "named_screens" to JsonArray(v.namedScreens.map { JsonPrimitive(it) }),
                "unsaved_changes" to JsonPrimitive(host.editor.hasUnsavedChanges),
                "rail_edge" to JsonPrimitive(
                    when (screen.rail.dockFor(v.shape)) {
                        DockPosition.START -> "left"
                        DockPosition.END -> "right"
                        DockPosition.TOP -> "top"
                        DockPosition.BOTTOM -> "bottom"
                    },
                ),
                "pinned_apps" to JsonArray(screen.rail.shortcuts.map { JsonPrimitive(it.label ?: it.packageName) }),
                "theme" to JsonPrimitive(screen.theme.mode.name.lowercase()),
            ),
        )
    }
}

/**
 * Put content in a pane: beside another pane, replacing a pane, or moving a pane that already shows it. Content whose
 * window is minimized is shown by restoring that window, as its pin on the rail does.
 */
class LayoutPlaceTool(host: DashboardHost, log: LayoutRecoveryLog) : LayoutTool(host, log) {
    override val name = "layout_place"
    override val plain = PlainWords("The window is on the layout.", "placing the window")
    override val laterStepsNeedIt = true
    override val opensWindow = true
    override val description =
        "Put content on the screen: beside a pane (a new pane, or the existing pane moved there), or replacing what a pane shows. If its pane is minimized, leave out beside to bring it back to its place."
    override val params = listOf(
        Param("content", ParamType.STRING, "What to show.", ref = RefKind.CONTENT),
        Param("beside", ParamType.STRING, "The pane to put it next to.", required = false, ref = RefKind.PANE),
        Param(
            "side",
            ParamType.STRING,
            "Which side of that pane (default end).",
            required = false,
            allowed = Side.entries.map { it.name.lowercase() }),
        Param(
            "replace",
            ParamType.STRING,
            "A pane whose content to replace instead.",
            required = false,
            ref = RefKind.PANE
        ),
        baseRevisionParam,
    )
    override val ownFields get() = EDIT_FACTS + setOf("content", "restored")

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val content =
            args.content("content") ?: return ctx.result(this, ResultStatus.REJECTED, "What should I show?")
        val side =
            args.string("side")?.let { s -> Side.entries.first { it.name.equals(s, ignoreCase = true) } } ?: Side.END
        val beside = args.pane("beside")
        val replace = args.pane("replace")
        val facts = mapOf("content" to JsonPrimitive(DashboardHost.descriptor(content.content)))
        val op = when {
            replace != null -> EditOp.ReplaceContent(replace, content.content)
            content.existingPane != null && beside == null && host.editor.live.layout.isMinimized(content.existingPane) ->
                return edit(
                    ctx, args, EditOp.RestorePane(content.existingPane),
                    facts + ("restored" to JsonPrimitive(content.existingPane.value)),
                )

            content.existingPane != null && beside == null -> {
                val away = host.lock.away()?.takeIf { runs(content.content) }
                return ctx.result(
                    this,
                    ResultStatus.EMPTY,
                    if (away == null) "That's already showing in a window." else "That already has a window. ${away.todo} to see it.",
                    facts = facts + away?.fact().orEmpty()
                )
            }

            content.existingPane != null && content.existingPane == beside ->
                return ctx.result(this, ResultStatus.REJECTED, "A window can't go beside itself.", facts = facts)

            content.existingPane != null -> EditOp.MovePane(content.existingPane, beside!!, side)
            else -> EditOp.AddPane(content.content, beside, side)
        }
        return edit(ctx, args, op, facts)
    }
}

/**
 * Bigger or smaller by a fixed relative step: the pane's weight in its split is multiplied by [SMALLER_FACTOR] or
 * [BIGGER_FACTOR]; its siblings keep theirs. `:core` then checks that everything still fits.
 */
class LayoutResizeTool(host: DashboardHost, log: LayoutRecoveryLog) : LayoutTool(host, log) {
    override val name = "layout_resize"
    override val plain = PlainWords("The window has its new size.", "changing the window's size")
    override val laterStepsNeedIt = true
    override val description = "Make a pane bigger or smaller by one step relative to its current size."
    override val params = listOf(
        Param("pane", ParamType.STRING, "The pane (default: the focused one).", required = false, ref = RefKind.PANE),
        Param("direction", ParamType.STRING, "Bigger or smaller.", ref = RefKind.SIZE_STEP),
        baseRevisionParam,
    )
    override val ownFields get() = EDIT_FACTS + setOf("pane", "weight_before", "weight_after", "step_factor")

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val (pane, ask) = focusedOrAsk(ctx, args, "pane")
        if (pane == null) return ask!!
        val step = args.step("direction") ?: return ctx.result(this, ResultStatus.REJECTED, "Bigger or smaller?")
        val v = host.view()
        val target =
            v.pane(pane) ?: return ctx.result(this, ResultStatus.REJECTED, "That window isn't on your layout.")
        if (target.minimized) return ctx.result(this, ResultStatus.REJECTED, WINDOW_MINIMIZED)
        val path = target.path
        if (path.isEmpty()) return ctx.result(
            this,
            ResultStatus.REJECTED,
            "That window fills your layout, so there's nothing to resize."
        )
        val parentPath = path.dropLast(1)
        val split = v.arrangement.nodeAt(parentPath) as LayoutNode.Split
        val factor = if (step == SizeStep.SMALLER) SMALLER_FACTOR else BIGGER_FACTOR
        val before = split.children[path.last()].weight
        val weights = split.children.mapIndexed { i, c -> if (i == path.last()) c.weight * factor else c.weight }
        return edit(
            ctx, args, EditOp.SetWeights(parentPath, weights),
            mapOf(
                "pane" to JsonPrimitive(pane.value),
                "weight_before" to JsonPrimitive(before),
                "weight_after" to JsonPrimitive(before * factor),
                "step_factor" to JsonPrimitive(factor),
            ),
        )
    }

    companion object {
        const val SMALLER_FACTOR: Double = 0.8
        const val BIGGER_FACTOR: Double = 1.25
    }
}

class LayoutSwapTool(host: DashboardHost, log: LayoutRecoveryLog) : LayoutTool(host, log) {
    override val name = "layout_swap"
    override val plain = PlainWords("The windows changed places.", "swapping the windows")
    override val laterStepsNeedIt = true
    override val description =
        "Swap two panes' positions. Without a second pane, swaps with the pane on the other side of a two-pane split."
    override val params = listOf(
        Param("first", ParamType.STRING, "One pane.", ref = RefKind.PANE),
        Param("second", ParamType.STRING, "The other pane.", required = false, ref = RefKind.PANE),
        baseRevisionParam,
    )
    override val ownFields get() = EDIT_FACTS + setOf("first", "second")

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val first = args.pane("first") ?: return ctx.result(this, ResultStatus.REJECTED, "Which window?")
        val v = host.view()
        if (v.pane(first)?.minimized == true) return ctx.result(this, ResultStatus.REJECTED, WINDOW_MINIMIZED)
        val second = args.pane("second") ?: v.oppositeOf(first)
        ?: return ctx.result(
            this,
            ResultStatus.NEEDS_CLARIFICATION,
            "Swap with which window?",
            clarification = v.shownPanes.filter { it.id != first }.map { Candidate(it.id.value, it.label) })
        return edit(
            ctx,
            args,
            EditOp.SwapPanes(first, second),
            mapOf("first" to JsonPrimitive(first.value), "second" to JsonPrimitive(second.value))
        )
    }
}

class LayoutCloseTool(host: DashboardHost, log: LayoutRecoveryLog) : LayoutTool(host, log) {
    override val name = "layout_close"
    override val plain = PlainWords("The window is closed.", "closing the window")
    override val laterStepsNeedIt = true
    override val description = "Close a pane (the last pane is emptied instead)."
    override val params =
        listOf(Param("pane", ParamType.STRING, "The pane to close.", ref = RefKind.PANE), baseRevisionParam)
    override val ownFields get() = EDIT_FACTS + "pane"

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val pane = args.pane("pane") ?: return ctx.result(this, ResultStatus.REJECTED, "Which window?")
        return edit(ctx, args, EditOp.ClosePane(pane), mapOf("pane" to JsonPrimitive(pane.value)))
    }
}

class LayoutFullscreenTool(host: DashboardHost, log: LayoutRecoveryLog) : LayoutTool(host, log) {
    override val name = "layout_fullscreen"
    override val plain = PlainWords("Full screen changed.", "changing full screen")
    override val laterStepsNeedIt = true
    override val description = "Show one pane full screen, or restore the arrangement."
    override val params = listOf(
        Param("pane", ParamType.STRING, "The pane (default: the focused one).", required = false, ref = RefKind.PANE),
        Param("restore", ParamType.BOOLEAN, "True to leave full screen.", required = false),
        baseRevisionParam,
    )
    override val ownFields get() = EDIT_FACTS + "pane"

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        if (args.bool("restore") == true) return edit(ctx, args, EditOp.ExitFullscreen)
        val (pane, ask) = focusedOrAsk(ctx, args, "pane")
        if (pane == null) return ask!!
        return edit(ctx, args, EditOp.Fullscreen(pane), mapOf("pane" to JsonPrimitive(pane.value)))
    }
}

/**
 * Saves what is on screen under a name. A new name loses nothing. Under a taken one [EditOp.SaveAs] loses the old layout for
 * good, and Undo can't bring it back, so that is a consequence for the gate to have confirmed. [execute] then replaces only
 * the layout that was named there, with the screen it was about.
 */
class ScreenSaveTool(host: DashboardHost, log: LayoutRecoveryLog) : LayoutTool(host, log) {
    override val name = "screen_save"
    override val group = ToolGroup.LAYOUTS
    override val plain = PlainWords("The layout is saved.", "saving the layout")
    override val description = "Save the current layout as a named screen (asks before it replaces a saved one)."
    override val params = listOf(Param("name", ParamType.STRING, "The screen's name."), baseRevisionParam)
    override val sensitivity = Sensitivity.CONSEQUENTIAL
    override val ownFields get() = EDIT_FACTS + setOf("name", REPLACED)

    private class Save(val layout: ScreenLayout, val replaces: NamedScreen?)

    private val assessed = Assessed<Save>()

    private fun saved(args: ToolArgs): NamedScreen? =
        args.string("name")?.let { wanted -> host.editor.namedScreenLayouts.firstOrNull { ScreenNames.same(it.name, wanted) } }

    override fun assess(args: ToolArgs, ctx: ToolContext): Assessment {
        val old = saved(args)
        assessed.put(ctx, Save(host.editor.live.layout, old))
        if (old == null) return Assessment(noConsequenceBecause = "No saved layout has that name, so nothing is lost.")
        return Assessment(
            consequence = Consequence(
                ConsequenceKind.REPLACE_NAMED_SCREEN,
                "Replace the saved layout \"${old.name}\" with what's on screen? The old one can't be brought back.",
            ),
        )
    }

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val save = assessed.take(ctx)
        val old = saved(args)
        if (old != null && (save == null || old != save.replaces || host.editor.live.layout != save.layout)) {
            val changed = if (old != save?.replaces) "The saved layout \"${old.name}\" is not the one it was" else "What's on screen changed"
            return ctx.result(this, ResultStatus.REJECTED, "Nothing was saved. $changed. Ask again to replace it.")
        }
        // Under the name it has: how a word was heard is no reason to write it differently.
        val name = old?.name ?: args.string("name")!!
        val facts = mapOf("name" to JsonPrimitive(name))
        return edit(ctx, args, EditOp.SaveAs(name), if (old == null) facts else facts + (REPLACED to JsonPrimitive(true)))
    }

    companion object {
        /** The layout that had the name before is gone, which an undo has to say. */
        const val REPLACED: String = "replaced"
    }
}

class ScreenSwitchTool(host: DashboardHost, log: LayoutRecoveryLog) : LayoutTool(host, log) {
    override val name = "screen_switch"
    override val group = ToolGroup.LAYOUTS
    override val named get() = host.editor.namedScreens
    override val plain = PlainWords("The layout is switched.", "switching the layout")
    override val laterStepsNeedIt = true
    override val description = "Switch to a saved screen by name."
    override val params = listOf(Param("name", ParamType.STRING, "The saved screen's name."), baseRevisionParam)
    override val ownFields get() = EDIT_FACTS + "name"

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult =
        edit(ctx, args, EditOp.SwitchTo(args.string("name")!!), mapOf("name" to JsonPrimitive(args.string("name")!!)))
}

/**
 * Deleting a saved screen with `:core`'s [EditOp.DeleteScreen]. It cannot be undone, so it is a consequential call: the
 * gate checks that the car is parked (deleting is a detailed edit), asks the person through the confirmation port with
 * code-written text naming the screen, checks parking again, and only then does this run, passing `confirmed = true` to
 * the editor because the person has just said yes. A name that is not a saved screen asks nothing (there is nothing to
 * delete); the editor refuses it with its own sentence. `:core` applies its usual stages, request-id memory and
 * revision check.
 *
 * Built without a [host] (the old no-argument form) the tool stays what it was: registered, and unavailable.
 */
class ScreenDeleteTool(private val host: DashboardHost? = null, log: LayoutRecoveryLog = LayoutRecoveryLog()) : Tool {
    override val name = "screen_delete"
    override val group = ToolGroup.LAYOUTS
    override val plain = PlainWords("The saved layout is deleted.", "deleting the saved layout")
    override val outsideText = OutsideText.NAMES
    override val description = "Delete a saved screen by name (asks for confirmation; it cannot be undone)."
    override val params = listOf(Param("name", ParamType.STRING, "The saved screen's name."))
    override val capability = ToolCapability.LAYOUT
    override val sensitivity = Sensitivity.CONSEQUENTIAL
    override val ownFields get() = deleter?.ownFields.orEmpty()
    override val outsideFields get() = deleter?.outsideFields.orEmpty()
    override val ownMessages = true

    /** The edit plumbing (revision, outcome, facts) is [LayoutTool]'s; this is the same tool, seen as one. */
    private class Deleter(host: DashboardHost, log: LayoutRecoveryLog) : LayoutTool(host, log) {
        override val name = "screen_delete"
        override val description = ""
        override val params = emptyList<Param>()
        override val ownFields get() = EDIT_FACTS + "name"

        override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult =
            throw UnsupportedOperationException("only delete() is used")

        suspend fun delete(ctx: ToolContext, args: ToolArgs, screen: String): ToolResult =
            edit(ctx, args, EditOp.DeleteScreen(screen), mapOf("name" to JsonPrimitive(screen)), confirmed = true)
    }

    private val deleter: Deleter? = host?.let { Deleter(it, log) }

    /**
     * The saved screen each call's confirmation named (the gate confirms what [assess] found). [execute] deletes only that
     * screen: one saved under the name between the two is refused, never deleted unconfirmed.
     */
    private val confirmedScreens = Assessed<String>()

    override fun availability(): Availability =
        if (deleter != null) Availability.Available
        else Availability.Unavailable("Deleting a saved layout isn't available here.")

    override fun assess(args: ToolArgs, ctx: ToolContext): Assessment {
        val saved = args.string("name")
            ?.let { wanted -> host?.editor?.namedScreens?.firstOrNull { ScreenNames.same(it, wanted) } }
        confirmedScreens.put(ctx, saved)
        return Assessment(
            driving = Capability.DETAILED_LAYOUT_EDITING,
            consequence = saved?.let {
                Consequence(
                    ConsequenceKind.DELETE_NAMED_SCREEN,
                    "Delete the saved layout \"$it\". This can't be undone.",
                )
            },
            noConsequenceBecause = if (saved == null) "No saved layout has that name, so there is nothing to delete." else null,
        )
    }

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val d = deleter ?: return ctx.result(
            this,
            ResultStatus.UNAVAILABLE,
            "Deleting a saved layout isn't available here."
        )
        val name = args.string("name")!!
        val asked = confirmedScreens.take(ctx)
        val now = host?.editor?.namedScreens?.firstOrNull { ScreenNames.same(it, name) }
        // No saved screen now: `:core` refuses the delete with its own reason, as before.
        if (now != null && (asked == null || !ScreenNames.same(asked, now))) {
            return ctx.result(
                this,
                ResultStatus.REJECTED,
                "Nothing was deleted. The saved layout \"$now\" isn't the one you confirmed. Ask again to delete it.",
            )
        }
        return d.delete(ctx, args, name)
    }
}

/**
 * [EditOp.Reset] on the display asked from: the document of a new install in place of this one, so also without the other
 * sets, the apps that are open in none, and the pins. Only the saved layouts are not part of it. One Undo brings all of it back.
 */
class LayoutResetTool(host: DashboardHost, log: LayoutRecoveryLog) : LayoutTool(host, log) {
    override val name = "layout_reset"
    override val group = ToolGroup.LAYOUTS
    override val plain = PlainWords("The layout is reset.", "resetting the layout")
    override val laterStepsNeedIt = true
    override val description =
        "Start over: close every app and set on this display, remove all pins, and put the edge and theme back as in a new installation (asks first, can be undone). Only when the person wants everything gone. Not for evening out, tidying or resizing windows, and not for going back a step."
    override val params = listOf(baseRevisionParam)
    override val sensitivity = Sensitivity.CONSEQUENTIAL

    override fun assess(args: ToolArgs, ctx: ToolContext): Assessment {
        val where = host.display()?.let { " on $it" }.orEmpty()
        // A car's display has the phone's colors, which no edit there changes.
        val back = if (host.editor.ownsTheme) "the edge and the look go" else "the edge goes"
        return Assessment(
            consequence = Consequence(
                ConsequenceKind.RESET_LAYOUT,
                "Reset the layout$where? Every app and set closes, your pins are removed, and $back back to how a new " +
                        "installation starts. Saved layouts stay. You can undo this.",
            ),
        )
    }

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult = edit(ctx, args, EditOp.Reset)
}

/** Retry or Restore after an edit whose panes did not appear, using `:core`'s recovery actions. */
class LayoutRecoverTool(host: DashboardHost, log: LayoutRecoveryLog) : LayoutTool(host, log) {
    override val name = "layout_recover"
    override val group = ToolGroup.WINDOWS
    override val plain = PlainWords("The windows were tried again.", "bringing the windows back")
    override val laterStepsNeedIt = true
    override val description =
        "After a screen change where a pane failed to appear: retry showing the failed panes, or restore the screen as it was before."
    override val params = listOf(
        Param("action", ParamType.STRING, "retry or restore.", allowed = listOf("retry", "restore")),
        Param(
            "request_id",
            ParamType.STRING,
            "The failed change's request id (default: the last one).",
            required = false
        ),
    )
    override val ownFields get() = EDIT_FACTS + setOf("unsupported_reason", "retried", "restored_from")

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val failedId = args.string("request_id") ?: log.lastFailedRequest
        ?: return ctx.result(this, ResultStatus.REJECTED, "Nothing failed to appear recently.")
        val failed = host.editor.outcome(failedId) as? EditOutcome.PaneFailed
            ?: return ctx.result(this, ResultStatus.REJECTED, "Nothing failed to appear in that change.")
        return if (args.string("action") == "retry") {
            // Retrying needs the host to show the pane again; without that hook nothing would happen, so say so.
            val showAgain = host.showAgain ?: return ctx.result(
                this, ResultStatus.UNSUPPORTED,
                "I can't retry that here, so nothing was retried. I can put your layout back as it was.",
                facts = mapOf(
                    "request_id" to JsonPrimitive(failedId),
                    "unsupported_reason" to JsonPrimitive("no_retry_hook")
                ),
            )
            // Nothing draws a minimized window, so asking for it again could only look like it appeared.
            val (minimized, shown) = failed.failures.partition { host.editor.live.layout.isMinimized(it.pane) }
            if (shown.isEmpty() && minimized.isNotEmpty()) {
                return ctx.result(
                    this, ResultStatus.REJECTED, WINDOW_MINIMIZED,
                    facts = mapOf("request_id" to JsonPrimitive(failedId)),
                )
            }
            val panes = shown.mapNotNull { f -> host.editor.retry(failedId, f.pane)?.let { f.pane to it } }
            panes.forEach { (pane, content) -> showAgain(pane, content) }
            val outcome = host.outcomes.await(host.editor, failedId, panes.map { it.first }.toSet())
            val facts = mapOf(
                "request_id" to JsonPrimitive(failedId),
                "retried" to JsonArray(panes.map { JsonPrimitive(it.first.value) })
            )
            when (outcome) {
                is EditOutcome.AllAppeared -> ctx.result(
                    this,
                    ResultStatus.OK,
                    "Tried again. Every window appeared.",
                    facts = facts
                )

                is EditOutcome.PaneFailed -> ctx.result(
                    this,
                    ResultStatus.PARTIAL,
                    "Tried again, but ${windows(outcome.failures.size)} still didn't appear. ${
                        outcome.failures.joinToString(
                            " "
                        ) { sentenceOf(it.reason) }
                    }",
                    facts = facts,
                    outsideWords = true,
                )

                else -> ctx.result(
                    this,
                    ResultStatus.OK,
                    "Tried again. Waiting for the windows to appear.",
                    verified = false,
                    unverifiedReason = "They haven't shown up yet.",
                    facts = facts
                )
            }
        } else {
            val request = host.editor.restoreRequest(failedId, ctx.requestId, EditSource.VOICE)
                ?: return ctx.result(this, ResultStatus.REJECTED, "There's nothing to put back for that change.")
            edit(ctx, args, request.op, mapOf("restored_from" to JsonPrimitive(failedId)))
        }
    }
}
