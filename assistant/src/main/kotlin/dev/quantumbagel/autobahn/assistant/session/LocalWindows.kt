// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.session

import dev.quantumbagel.autobahn.assistant.dashboard.PaneView
import dev.quantumbagel.autobahn.assistant.dashboard.ScreenView
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowOp
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowStep
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.Axis
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.nodeAt
import dev.quantumbagel.autobahn.core.screen.pathOf

/**
 * The one swap, resize or full-screen change of windows on screen now that a sentence is, whole and alone. English only.
 * Null for anything else, which is the model's: a name that is not exactly one window's label, or a change that would not
 * be seen. What comes out is an ordinary tool call, bound to the panes and the revision it was understood against.
 */
internal object LocalWindows {
    private const val FULL = "full[ -]?screen(?: mode)?"
    private val EXIT = Regex("(?:exit|leave) $FULL")
    private const val PAIR = "swap (?:(?:the |these |those )?(?:two )?|both )(?:windows|panes)"
    private const val THEN = "(?:,? (?:and then|then|and) |\\. (?:then )?)"
    private val SWAP_TWO = Regex(PAIR)
    private val SEQUENCE = Regex("(?:(?:exit|leave) $FULL$THEN)?($PAIR)$THEN((?:make|show) .+)")
    private val WINDOW_START = Regex("^(?:please,? )?(?:swap|make|show|exit|leave) ")
    private val SWAP = Regex("swap (.+)")
    private val FILL = Regex("(?:make|show) (.+?) (?:in )?$FULL")
    private val SIZE = Regex("make (.+?) (?:a (?:bit|little) )?(bigger|larger|wider|taller|smaller|narrower|shorter)")

    private val JOIN = Regex(" (?:and|with) ")
    private val EDGES = Regex("^please,? |(?:,? please)?[.!]?$")
    private val SPACE = Regex("\\s+")
    private val SMALLER = setOf("smaller", "narrower", "shorter")

    /** Words that point at a window, even when one happens to be called that. */
    private val POINTING = setOf(
        "it", "this", "that", "them", "these", "those", "this one", "that one", "one", "other", "other one", "both", "all",
        "everything", "window", "screen", "app", "left", "right", "top", "bottom", "first", "second", "last",
    )

    /** Avoid solving the screen for questions, app commands or other unrelated requests. */
    fun candidate(text: String): Boolean = text.length <= 240 && WINDOW_START.containsMatchIn(plain(text))

    /**
     * The two panes are siblings throughout: swapping changes neither the split axis nor either identity. This lets
     * us validate the entire request up front, then let WorkflowRunner observe each edit and bind the next revision.
     * Never split an arbitrary sentence on 'and', which may belong to an app name or a condition.
     */
    fun sequence(text: String, screen: ScreenView): List<WorkflowStep>? {
        val said = plain(text).replace(EDGES, "")
        val match = SEQUENCE.matchEntire(said) ?: return null
        val restore = match.groups[1]!!.range.first > 0
        if (restore != (screen.fullscreen != null) || screen.panes.size != 2) return null
        val pair = screen.shownPanes
        if (pair.size != 2 || screen.oppositeOf(pair[0].id) != pair[1].id) return null
        if (pair.any { it.content !is PaneContent.App && it.content !is PaneContent.Tile }) return null
        if (pair[0].descriptor == pair[1].descriptor) return null
        val both = if (!restore) screen else screen.copy(fullscreen = null, panes = pair.map { it.copy(visible = true) })
        val last = match.groupValues[2]
        val fill = FILL.matchEntire(last)
        val size = SIZE.matchEntire(last.removeSuffix(" by one step"))
        val target = named((fill ?: size ?: return null).groupValues[1], both) ?: return null
        val change = if (fill != null) WorkflowStep(WorkflowOp.FULLSCREEN, target.descriptor)
        else {
            val direction = size!!.groupValues[2]
            if (resize(size.groupValues[1], direction, both) == null) return null
            WorkflowStep(WorkflowOp.RESIZE, target.descriptor, option = if (direction in SMALLER) "smaller" else "bigger")
        }
        return buildList {
            if (restore) add(WorkflowStep(WorkflowOp.RESTORE))
            add(WorkflowStep(WorkflowOp.SWAP, pair[0].descriptor, pair[1].descriptor))
            add(change)
        }
    }

    fun exact(text: String, screen: ScreenView): LocalCommands.Step? {
        val said = plain(text).replace(EDGES, "")
        if (said.endsWith('?')) return null
        if (EXIT.matches(said)) return screen.fullscreen?.let { step(screen, "layout_fullscreen", "restore" to true) }
        if (SWAP_TWO.matches(said)) {
            val shown = screen.panes.filter { it.visible }
            return if (shown.size == 2) swap(shown[0], shown[1], screen) else null
        }
        SWAP.matchEntire(said)?.let { return swapNamed(it.groupValues[1], screen) }
        FILL.matchEntire(said)?.let { return fill(it.groupValues[1], screen) }
        SIZE.matchEntire(said)?.let { return resize(it.groupValues[1], it.groupValues[2], screen) }
        return null
    }

    /** A label may itself contain "and", so every place to divide the names is tried, and only one may fit. */
    private fun swapNamed(names: String, screen: ScreenView): LocalCommands.Step? = JOIN.findAll(names).mapNotNull { join ->
        val first = named(names.substring(0, join.range.first), screen)
        val second = named(names.substring(join.range.last + 1), screen)
        if (first == null || second == null) null else first to second
    }.toList().singleOrNull()?.let { (first, second) -> swap(first, second, screen) }

    private fun swap(first: PaneView, second: PaneView, screen: ScreenView): LocalCommands.Step? =
        if (first.content == second.content) null
        else step(screen, "layout_swap", "first" to first.id.value, "second" to second.id.value)

    private fun fill(name: String, screen: ScreenView): LocalCommands.Step? {
        val pane = named(name, screen)?.takeIf { it.id != screen.fullscreen } ?: return null
        return step(screen, "layout_fullscreen", "pane" to pane.id.value)
    }

    private fun resize(name: String, size: String, screen: ScreenView): LocalCommands.Step? {
        if (screen.fullscreen != null) return null
        val pane = named(name, screen) ?: return null
        val path = screen.arrangement.pathOf(pane.id) ?: return null
        val split = screen.arrangement.nodeAt(path.dropLast(1)) as? LayoutNode.Split ?: return null
        // The tool changes the pane's share of this split only, which is a width in a row and a height in a column.
        val axis = when (size) {
            "wider", "narrower" -> Axis.ROW
            "taller", "shorter" -> Axis.COLUMN
            else -> split.axis
        }
        if (split.axis != axis) return null
        return step(screen, "layout_resize", "pane" to pane.id.value, "direction" to if (size in SMALLER) "smaller" else "bigger")
    }

    /** The visible window with this whole label, if no other window has it, not even one that is hidden or minimized. */
    private fun named(name: String, screen: ScreenView): PaneView? {
        val wanted = name.removePrefix("the ")
        if (wanted in POINTING) return null
        return screen.panes.singleOrNull { plain(it.label).removePrefix("the ") == wanted }?.takeIf { it.visible }
    }

    private fun step(screen: ScreenView, tool: String, vararg args: Pair<String, Any?>) =
        LocalCommands.Step(tool, obj(*args, "base_revision" to screen.revision))

    /** Punctuation is kept, so that a sentence with any inside it is only taken when a label has the same. */
    private fun plain(text: String): String = text.lowercase().replace('\u2019', '\'').replace(SPACE, " ").trim()
}
