// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tools

import dev.quantumbagel.autobahn.assistant.dashboard.DashboardHost
import dev.quantumbagel.autobahn.assistant.tool.Assessment
import dev.quantumbagel.autobahn.assistant.tool.Consequence
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.Param
import dev.quantumbagel.autobahn.assistant.tool.ParamType
import dev.quantumbagel.autobahn.assistant.tool.PlainWords
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.Sensitivity
import dev.quantumbagel.autobahn.assistant.tool.ToolArgs
import dev.quantumbagel.autobahn.assistant.tool.ToolContext
import dev.quantumbagel.autobahn.assistant.tool.ToolGroup
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.tool.result
import dev.quantumbagel.autobahn.assistant.tool.sentenceOf
import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.NamedScreen
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import dev.quantumbagel.autobahn.core.screen.ScreenNames
import dev.quantumbagel.autobahn.core.screen.ThemeMode
import dev.quantumbagel.autobahn.vehicle.policy.Capability
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

// The saved layouts, which both displays share, and the look of a display. A layout is only what was saved under a name.

/** Opens a saved layout as a set. What was on screen stays the set it is. */
class LayoutOpenTool(host: DashboardHost, log: EditLog) : EditTool(host, log) {
    override val name = "layout_open"
    override val group = ToolGroup.LAYOUTS
    override val named get() = host.editor.namedScreens
    override val plain = PlainWords("The saved layout is open.", "opening the saved layout")
    override val laterStepsNeedIt = true
    override val description = "Open a layout the person saved under a name. It opens as a set, and the windows on screen stay in theirs."
    override val params = listOf(Param("name", ParamType.STRING, "The saved layout's name."), displayParam)
    override val ownFields get() = EDIT_FACTS + "name"

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val name = args.string("name")!!
        val saved = at(args).editor.namedScreens.firstOrNull { ScreenNames.same(it, name) } ?: name
        return edit(ctx, args, EditOp.SwitchTo(name), mapOf("name" to JsonPrimitive(name)), Said("Your layout \"$saved\" is open"))
    }
}

/**
 * Saves what is on screen under a name, renames a saved layout or deletes one. Saving under a new name and renaming lose nothing. Saving
 * under a taken one loses the old layout for good and so does deleting, and Undo can't bring it back, so the gate asks. What was
 * asked about is what happens: a layout or a screen that is another one by the time of the yes is left alone.
 */
class LayoutManageTool(host: DashboardHost, log: EditLog) : EditTool(host, log) {
    override val name = "layout_manage"
    override val group = ToolGroup.LAYOUTS
    override val plain = PlainWords("The saved layouts changed.", "the saved layouts") {
        when ((it.facts["action"] as? JsonPrimitive)?.content) {
            SAVE -> "The layout is saved."
            RENAME -> "The layout has its new name."
            else -> "The saved layout is deleted."
        }
    }
    override val description = "save: save the windows on screen as a layout under a name. rename or delete: a saved layout. Deleting, and saving over another layout, asks first."
    override val params = listOf(
        Param("action", ParamType.STRING, "What to do.", allowed = listOf(SAVE, RENAME, DELETE)),
        Param("name", ParamType.STRING, "The layout's name (rename: default the one in use).", required = false),
        Param("new_name", ParamType.STRING, "For rename.", required = false),
        displayParam,
    )
    override val sensitivity = Sensitivity.CONSEQUENTIAL
    override val ownFields get() = EDIT_FACTS + setOf("action", "name", "to", REPLACED)
    override val outsideFields get() = super.outsideFields + "from"

    /** What a call was about when it was looked at. */
    private class Asked(val saved: NamedScreen?, val screen: ScreenLayout)

    private val assessed = Assessed<Asked>()

    private fun saved(args: ToolArgs): NamedScreen? =
        args.string("name")?.let { wanted -> at(args).editor.namedScreenLayouts.firstOrNull { ScreenNames.same(it.name, wanted) } }

    override fun assess(args: ToolArgs, ctx: ToolContext): Assessment {
        val old = saved(args)
        assessed.put(ctx, Asked(old, at(args).editor.live.layout))
        return when (args.string("action")?.lowercase()) {
            SAVE -> if (old == null) Assessment(noConsequenceBecause = "No saved layout has that name, so nothing is lost.") else Assessment(
                consequence = Consequence(
                    ConsequenceKind.REPLACE_NAMED_SCREEN,
                    "Replace the saved layout \"${old.name}\" with what's on screen? The old one can't be brought back.",
                ),
            )

            DELETE -> if (old == null) Assessment(noConsequenceBecause = "No saved layout has that name, so there is nothing to delete.") else Assessment(
                driving = Capability.DETAILED_LAYOUT_EDITING,
                consequence = Consequence(ConsequenceKind.DELETE_NAMED_SCREEN, "Delete the saved layout \"${old.name}\". This can't be undone."),
            )

            else -> Assessment(noConsequenceBecause = "A name can be changed back.")
        }
    }

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val asked = assessed.take(ctx)
        val editor = at(args).editor
        val action = args.string("action")!!.lowercase()
        if (action == RENAME) return rename(ctx, args)
        val wanted = args.string("name") ?: return ctx.no(ResultStatus.REJECTED, if (action == SAVE) "Under which name?" else "Which saved layout?")
        val old = saved(args)
        // Under the name it has: how a word was heard is no reason to write it differently.
        val name = old?.name ?: wanted
        val facts = mapOf("action" to JsonPrimitive(action), "name" to JsonPrimitive(name))
        if (action == DELETE) {
            // No such layout now: `:core` refuses that with its own reason.
            if (old != null && asked?.saved?.name?.let { ScreenNames.same(it, old.name) } != true) return ctx.no(
                ResultStatus.REJECTED, "Nothing was deleted. The saved layout \"${old.name}\" isn't the one you confirmed. Ask again to delete it.", outsideWords = true,
            )
            return edit(ctx, args, EditOp.DeleteScreen(name), facts, Said("The layout \"$name\" is deleted"), confirmed = true, display = null)
        }
        if (old != null && (asked == null || old != asked.saved || editor.live.layout != asked.screen)) {
            val changed = if (old != asked?.saved) "The saved layout \"${old.name}\" is not the one it was" else "What's on screen changed"
            return ctx.no(ResultStatus.REJECTED, "Nothing was saved. $changed. Ask again to replace it.", outsideWords = true)
        }
        return edit(
            ctx, args, EditOp.SaveAs(name), if (old == null) facts else facts + (REPLACED to JsonPrimitive(true)), Said("Saved as \"$name\""), display = null,
        )
    }

    private suspend fun rename(ctx: ToolContext, args: ToolArgs): ToolResult {
        val editor = at(args).editor
        val from = saved(args)?.name ?: args.string("name") ?: editor.live.activeScreen
            ?: return ctx.no(ResultStatus.REJECTED, "These windows aren't saved as a layout yet. Which saved layout should get the name?")
        val wanted = args.string("new_name") ?: return ctx.no(ResultStatus.REJECTED, "What should its new name be?")
        val to = ScreenNames.normalize(wanted) ?: wanted
        return edit(
            ctx, args, EditOp.RenameScreen(from, to),
            mapOf("action" to JsonPrimitive(RENAME), "from" to JsonPrimitive(from), "to" to JsonPrimitive(to)),
            // A saved layout is the same on every display.
            Said("\"$from\" is now called \"$to\""), display = null,
        )
    }

    companion object {
        const val SAVE: String = "save"
        const val RENAME: String = "rename"
        const val DELETE: String = "delete"

        /** The layout that had the name before is gone, which an undo has to say. */
        const val REPLACED: String = "replaced"
    }
}

/** Which side of the display the edge is on. */
class EdgePositionTool(host: DashboardHost, log: EditLog) : EditTool(host, log) {
    override val name = "edge_position"
    override val group = ToolGroup.LOOK
    override val plain = PlainWords("The edge moved.", "moving the edge")
    override val description =
        "Move the edge, Autobahn's own strip with the time, Talk and Apps, to a side of the display. automatic lets it follow the display's shape. For windows use window_place."
    override val params = listOf(Param("side", ParamType.STRING, "The side.", allowed = SIDES.keys.toList() + "automatic"), displayParam)
    override val ownFields get() = EDIT_FACTS + "side"

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val word = args.string("side")!!.lowercase()
        val facts = mapOf("side" to JsonPrimitive(word))
        val side = SIDES[word] ?: return edit(ctx, args, EditOp.UseDefaultDock, facts, Said("The edge follows the display's shape", outsideWords = false))
        return edit(ctx, args, EditOp.SetDockPosition(DockPosition.valueOf(side.name)), facts, Said("The edge moved to the $word", outsideWords = false))
    }
}

/**
 * Day, night, high contrast, or by the light, on one display alone, as an automation's `set_theme` does it. The accent colour and text size
 * stay as they are.
 */
class ThemeTool(host: DashboardHost, log: EditLog) : EditTool(host, log) {
    override val name = "theme_set"
    override val group = ToolGroup.LOOK
    override val plain = PlainWords("The theme changed.", "changing the theme")
    override val description = "Change the theme: day (light), night (dark), high_contrast, or auto (by the light outside)."
    override val params = listOf(
        Param("mode", ParamType.STRING, "The theme.", allowed = ThemeMode.entries.map { it.name.lowercase() }), displayParam,
    )
    override val ownFields get() = EDIT_FACTS + setOf("mode", PREVIOUS_MODE)

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val mode = ThemeMode.entries.first { it.name.equals(args.string("mode"), ignoreCase = true) }
        val at = at(args)
        val editor = at.editor
        val before = editor.live
        if (before.theme.mode == mode) return ctx.no(ResultStatus.EMPTY, "That theme is already on.")
        val done = when (mode) {
            ThemeMode.AUTO -> "Changed to the theme that follows the light"
            ThemeMode.DAY -> "Changed to the day theme"
            ThemeMode.NIGHT -> "Changed to the night theme"
            ThemeMode.HIGH_CONTRAST -> "Changed to high contrast"
        }
        val facts = linkedMapOf<String, JsonElement>(
            "mode" to JsonPrimitive(mode.name.lowercase()), PREVIOUS_MODE to JsonPrimitive(before.theme.mode.name.lowercase()),
        )
        val switch = at.modeSwitch() ?: return edit(ctx, args, EditOp.SetTheme(before.theme.copy(mode = mode)), facts, Said(done, outsideWords = false))
        if (!ctx.isCurrent()) return ctx.no(ResultStatus.CANCELLED, "Cancelled. Nothing was changed.")
        switch(mode, ctx.requestId)?.let {
            return ctx.no(ResultStatus.REJECTED, "Not changed. ${sentenceOf(it.reason)}", outsideWords = true)
        }
        val display = at.display()
        log.replaced(editor, before, ctx.requestId, display, switch)
        facts["request_id"] = JsonPrimitive(ctx.requestId)
        // On a display whose theme is another's this is no edit, and there is no new revision.
        if (editor.live.revision != before.revision) {
            facts["revision"] = JsonPrimitive(editor.live.revision)
            facts["previous_revision"] = JsonPrimitive(before.revision)
            facts["undo_steps"] = JsonPrimitive(1)
        }
        val words = if (display == null) "$done." else "$done on $display."
        ctx.committed(words, facts)
        return ctx.result(this, ResultStatus.OK, words, facts = facts)
    }

    companion object {
        /** What it was before, for an undo: the mode is not in every display's own layout. */
        const val PREVIOUS_MODE: String = "previous_mode"
    }
}
