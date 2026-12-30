// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.select

import dev.quantumbagel.autobahn.assistant.dashboard.ScreenView
import dev.quantumbagel.autobahn.assistant.tool.ResultItem
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.core.screen.PaneId

/** The items of one structured result, kept so later references can point into it. */
data class ResultSet(
    val resultId: String,
    val tool: String,
    val items: List<ResultItem>,
    val verified: Boolean,
    val atMs: Long,
) {
    /** By its own id, or by what a provider calls it. */
    fun item(id: String): ResultItem? = items.firstOrNull { it.id == id } ?: items.firstOrNull { it.ref == id }
}

/** What "that one" points at. */
sealed interface Selection {
    data class Item(val resultId: String, val itemId: String) : Selection

    data class Pane(val pane: PaneId) : Selection
}

/** Who changed the selection. A tap and a voice reference go through the same [SelectionContext.select]. */
enum class SelectedBy { VOICE, TAP, TOOL }

sealed interface SelectOutcome {
    data class Selected(val selection: Selection) : SelectOutcome

    data class Refused(val reason: String) : SelectOutcome
}

/** Read access for tools and the resolver. */
interface SelectionView {
    /** The newest verified, selectable result set: what "the second one" counts in. */
    val activeSet: ResultSet?
    val selected: Selection?
    val recentSets: List<ResultSet>

    fun set(resultId: String): ResultSet?

    /** Newest first. */
    fun findItem(itemId: String): Pair<ResultSet, ResultItem>?
}

/**
 * The current selection and the last result sets. Only verified, selectable results become the active set; an
 * unverified one is kept (so it can be shown and tapped) but never becomes the active set or the selection by voice.
 * Recording a new active set supersedes the previous one: a selection inside it stays, but references to it are then
 * stale and the resolver asks instead of guessing.
 */
class SelectionContext(private val maxSets: Int = MAX_SETS) : SelectionView {
    private val sets = ArrayList<ResultSet>()
    private var activeId: String? = null
    private var current: Selection? = null

    /** Every selection change, in order, for the UI and tests. */
    val changes: MutableList<Pair<Selection, SelectedBy>> = ArrayList()

    override val activeSet: ResultSet? get() = activeId?.let { set(it) }
    override val selected: Selection? get() = current
    override val recentSets: List<ResultSet> get() = sets.toList()

    override fun set(resultId: String): ResultSet? = sets.firstOrNull { it.resultId == resultId }

    override fun findItem(itemId: String): Pair<ResultSet, ResultItem>? =
        sets.asReversed().firstNotNullOfOrNull { s -> s.item(itemId)?.let { s to it } }

    /** Keeps [result]'s items if it is selectable; activates them only if verified. Returns the set, if kept. */
    fun record(result: ToolResult): ResultSet? {
        if (!result.selectable || result.items.isEmpty()) return null
        val set = ResultSet(result.resultId, result.tool, result.items, result.pickable, result.retrievedAtMs)
        sets.removeAll { it.resultId == set.resultId }
        sets += set
        while (sets.size > maxSets) {
            val dropped = sets.removeAt(0)
            if (activeId == dropped.resultId) activeId = null
        }
        if (set.verified) activeId = set.resultId
        return set
    }

    /**
     * Selects [target]. An item must be in a kept set; selecting by voice or by a tool needs a verified set, a tap
     * may pick from an unverified one because the person chose it explicitly. A tapped item's set becomes active.
     */
    fun select(target: Selection, by: SelectedBy, screen: ScreenView? = null): SelectOutcome {
        when (target) {
            is Selection.Item -> {
                val set = set(target.resultId) ?: return SelectOutcome.Refused("That list is no longer available.")
                set.item(target.itemId) ?: return SelectOutcome.Refused("That isn't in the list.")
                if (!set.verified && by != SelectedBy.TAP) {
                    return SelectOutcome.Refused("I couldn't confirm those results, so nothing was selected.")
                }
                if (by == SelectedBy.TAP && set.verified) activeId = set.resultId
            }

            is Selection.Pane -> if (screen != null) {
                val pane = screen.pane(target.pane)
                    ?: return SelectOutcome.Refused("That window is no longer on your layout.")
                if (pane.minimized) return SelectOutcome.Refused("That window is minimized.")
            }
        }
        current = target
        changes += target to by
        return SelectOutcome.Selected(target)
    }

    /** Nothing is chosen any more; the results stay. */
    fun unselect() {
        current = null
    }

    /** Forgets everything (End). */
    fun clear() {
        sets.clear()
        activeId = null
        current = null
    }

    companion object {
        const val MAX_SETS: Int = 6
    }
}
