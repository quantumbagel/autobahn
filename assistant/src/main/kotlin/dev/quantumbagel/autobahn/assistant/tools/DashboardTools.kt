// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tools

import dev.quantumbagel.autobahn.assistant.dashboard.DashboardHost
import dev.quantumbagel.autobahn.assistant.tool.Candidate
import dev.quantumbagel.autobahn.assistant.tool.Param
import dev.quantumbagel.autobahn.assistant.tool.ParamType
import dev.quantumbagel.autobahn.assistant.tool.PlainWords
import dev.quantumbagel.autobahn.assistant.tool.RefKind
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.ToolArgs
import dev.quantumbagel.autobahn.assistant.tool.ToolContext
import dev.quantumbagel.autobahn.assistant.tool.ToolGroup
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.tool.result
import dev.quantumbagel.autobahn.assistant.tool.sentenceOf
import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.RailItem
import dev.quantumbagel.autobahn.core.screen.ScreenNames
import dev.quantumbagel.autobahn.core.screen.Side
import dev.quantumbagel.autobahn.core.screen.ThemeMode
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

// What a person can do to the dashboard by touch beyond its windows: the rail, the theme, a layout's name, a window along
// an edge or out of the way. Each is one `:core` edit, like the tools in LayoutTools.kt.

/** The sides of the screen as people say them. The buttons and the windows are placed from the left. */
private val EDGES = mapOf("left" to Side.START, "right" to Side.END, "top" to Side.TOP, "bottom" to Side.BOTTOM)

/** Has an app come first in Apps, beside the sets, or not any more. */
class RailPinTool(host: DashboardHost, log: LayoutRecoveryLog) : LayoutTool(host, log) {
    override val name = "rail_pin"
    override val group = ToolGroup.LOOK
    override val plain = PlainWords("The pinned apps changed.", "changing the pinned apps")
    override val description = "Pin an app so that it comes first in Apps, or remove its pin."
    override val params = listOf(
        Param("app", ParamType.STRING, "The app.", ref = RefKind.APP),
        Param("remove", ParamType.BOOLEAN, "True to unpin it.", required = false),
        baseRevisionParam,
    )
    override val ownFields get() = EDIT_FACTS + setOf("app", "pinned")

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val app = args.app("app") ?: return ctx.result(this, ResultStatus.REJECTED, "Which app?")
        val remove = args.bool("remove") == true
        val pinned = host.editor.live.rail.shortcuts.any { it.packageName == app.packageName }
        if (pinned != remove) return ctx.result(
            this, ResultStatus.EMPTY, if (remove) "${app.label} isn't pinned." else "${app.label} is pinned already.",
            outsideWords = true,
        )
        val op = if (remove) EditOp.UnpinShortcut(RailItem.APP_PREFIX + app.packageName) else EditOp.PinShortcut(app.packageName, app.label)
        return edit(
            ctx, args, op, mapOf("app" to JsonPrimitive(app.packageName), "pinned" to JsonPrimitive(!remove)),
            done = if (remove) "${app.label} isn't pinned any more" else "${app.label} now comes first in Apps", outsideWords = true,
        )
    }
}

/** Which side of the display Autobahn's own buttons are on. */
class RailPositionTool(host: DashboardHost, log: LayoutRecoveryLog) : LayoutTool(host, log) {
    override val name = "rail_position"
    override val group = ToolGroup.LOOK
    override val plain = PlainWords("The buttons moved.", "moving the buttons")
    override val description =
        "Move Autobahn's own buttons (the strip with the time, Talk and Apps) to a side of the screen, or let them follow the display's shape."
    override val params = listOf(
        Param("edge", ParamType.STRING, "The edge.", allowed = EDGES.keys.toList() + "automatic"),
        baseRevisionParam,
    )
    override val ownFields get() = EDIT_FACTS + "edge"

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val edge = args.string("edge")!!.lowercase()
        val facts = mapOf("edge" to JsonPrimitive(edge))
        val side = EDGES[edge] ?: return edit(ctx, args, EditOp.UseDefaultDock, facts, done = "The buttons follow the display's shape")
        return edit(ctx, args, EditOp.SetDockPosition(DockPosition.valueOf(side.name)), facts, done = "The buttons moved to the $edge")
    }
}

/**
 * Day, night, high contrast, or by the light, on the display asked from alone, as an automation's `set_theme` does it.
 * The accent colour and text size stay as they are.
 */
class ThemeTool(host: DashboardHost, log: LayoutRecoveryLog) : LayoutTool(host, log) {
    override val name = "theme_set"
    override val group = ToolGroup.LOOK
    override val plain = PlainWords("The theme changed.", "changing the theme")
    override val description =
        "Change the theme of the display the person asks from: day (light), night (dark), high_contrast, or auto (by the light outside)."
    override val params = listOf(
        Param("mode", ParamType.STRING, "The theme.", allowed = ThemeMode.entries.map { it.name.lowercase() }),
        baseRevisionParam,
    )
    override val ownFields get() = EDIT_FACTS + setOf("mode", PREVIOUS_MODE)

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val mode = ThemeMode.entries.first { it.name.equals(args.string("mode"), ignoreCase = true) }
        val editor = host.editor
        val before = editor.live
        if (before.theme.mode == mode) return ctx.result(this, ResultStatus.EMPTY, "That theme is already on.")
        val done = when (mode) {
            ThemeMode.AUTO -> "Changed to the theme that follows the light"
            ThemeMode.DAY -> "Changed to the day theme"
            ThemeMode.NIGHT -> "Changed to the night theme"
            ThemeMode.HIGH_CONTRAST -> "Changed to high contrast"
        }
        val facts = linkedMapOf<String, JsonElement>(
            "mode" to JsonPrimitive(mode.name.lowercase()), PREVIOUS_MODE to JsonPrimitive(before.theme.mode.name.lowercase()),
        )
        val switch = host.modeSwitch() ?: return edit(ctx, args, EditOp.SetTheme(before.theme.copy(mode = mode)), facts, done = done)
        if (!ctx.isCurrent()) return ctx.result(this, ResultStatus.CANCELLED, "Cancelled. Nothing was changed.")
        switch(mode, ctx.requestId)?.let {
            return ctx.result(this, ResultStatus.REJECTED, "Not changed. ${sentenceOf(it.reason)}", outsideWords = true)
        }
        log.replaced(editor, before)
        // On a display whose theme is another's this is no edit, and there is no new revision.
        if (editor.live.revision != before.revision) {
            facts["revision"] = JsonPrimitive(editor.live.revision)
            facts["previous_revision"] = JsonPrimitive(before.revision)
        }
        val display = host.display()
        val words = if (display == null) "$done." else "$done on $display."
        ctx.committed(words, facts)
        return ctx.result(this, ResultStatus.OK, words, facts = facts)
    }

    companion object {
        /** What it was before, for an undo: the mode is not in every display's own layout. */
        const val PREVIOUS_MODE: String = "previous_mode"
    }
}

/** Gives a saved layout another name. */
class ScreenRenameTool(host: DashboardHost, log: LayoutRecoveryLog) : LayoutTool(host, log) {
    override val name = "screen_rename"
    override val group = ToolGroup.LAYOUTS
    override val plain = PlainWords("The layout has its new name.", "renaming the layout")
    override val description = "Rename a saved screen."
    override val params = listOf(
        Param("name", ParamType.STRING, "The saved screen's name now (default: the one in use).", required = false),
        Param("new_name", ParamType.STRING, "Its new name."),
        baseRevisionParam,
    )
    override val ownFields get() = EDIT_FACTS + "to"
    override val outsideFields get() = super.outsideFields + "from"

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val editor = host.editor
        val wanted = args.string("name")
        val from = (if (wanted == null) editor.live.activeScreen else editor.namedScreens.firstOrNull { ScreenNames.same(it, wanted) } ?: wanted)
            ?: return ctx.result(this, ResultStatus.REJECTED, "This layout isn't saved yet. Which saved layout should get the name?")
        val to = ScreenNames.normalize(args.string("new_name")!!) ?: args.string("new_name")!!
        return edit(
            ctx, args, EditOp.RenameScreen(from, to), mapOf("from" to JsonPrimitive(from), "to" to JsonPrimitive(to)),
            // A saved layout is the same on every display.
            done = "\"$from\" is now called \"$to\"", outsideWords = true, display = null,
        )
    }
}

/** Moves a window along a whole edge of the screen. */
class LayoutDockTool(host: DashboardHost, log: LayoutRecoveryLog) : LayoutTool(host, log) {
    override val name = "layout_dock"
    override val group = ToolGroup.WINDOWS
    override val plain = PlainWords("The window is along that edge.", "moving the window to an edge")
    override val laterStepsNeedIt = true
    override val description =
        "Move a pane along a whole edge of the screen (the full height at the left or right, the full width at the top or bottom)."
    override val params = listOf(
        Param("pane", ParamType.STRING, "The pane (default: the focused one).", required = false, ref = RefKind.PANE),
        Param("edge", ParamType.STRING, "The edge.", allowed = EDGES.keys.toList()),
        baseRevisionParam,
    )
    override val ownFields get() = EDIT_FACTS + setOf("pane", "edge")

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val (pane, ask) = focusedOrAsk(ctx, args, "pane")
        if (pane == null) return ask!!
        val edge = args.string("edge")!!.lowercase()
        return edit(
            ctx, args, EditOp.DockPane(pane, EDGES.getValue(edge)),
            mapOf("pane" to JsonPrimitive(pane.value), "edge" to JsonPrimitive(edge)), done = "The window moved to the $edge",
        )
    }
}

/** Takes a window off the screen without closing it, or brings one that is away back to its place. */
class LayoutMinimizeTool(host: DashboardHost, log: LayoutRecoveryLog) : LayoutTool(host, log) {
    override val name = "layout_minimize"
    override val group = ToolGroup.WINDOWS
    override val plain = PlainWords("The window is minimized, or back.", "minimizing or restoring the window")
    override val laterStepsNeedIt = true
    override val description =
        "Minimize a pane (it leaves the screen but stays open), or restore a minimized one to its place."
    override val params = listOf(
        Param(
            "pane", ParamType.STRING, "The pane (default: the focused one; with restore, the only one that is minimized).",
            required = false, ref = RefKind.PANE,
        ),
        Param("restore", ParamType.BOOLEAN, "True to bring a minimized pane back.", required = false),
        baseRevisionParam,
    )
    override val ownFields get() = EDIT_FACTS + setOf("pane", "restored")

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        if (args.bool("restore") == true) {
            val layout = host.editor.live.layout
            if (layout.minimizedPanes.isEmpty()) return ctx.result(this, ResultStatus.EMPTY, "No window is minimized.")
            val away = args.pane("pane") ?: layout.minimizedPanes.singleOrNull() ?: return ctx.result(
                this, ResultStatus.NEEDS_CLARIFICATION, "Several windows are minimized. Which one?",
                clarification = layout.minimizedPanes.mapNotNull { id -> layout.content(id)?.let { Candidate(id.value, host.label(it)) } },
            )
            if (!layout.isMinimized(away)) return ctx.result(this, ResultStatus.EMPTY, "That window isn't minimized.")
            return edit(ctx, args, EditOp.RestorePane(away), mapOf("restored" to JsonPrimitive(away.value)), done = "The window is back")
        }
        val (pane, ask) = focusedOrAsk(ctx, args, "pane")
        if (pane == null) return ask!!
        return edit(ctx, args, EditOp.MinimizePane(pane), mapOf("pane" to JsonPrimitive(pane.value)), done = "The window is minimized")
    }
}
