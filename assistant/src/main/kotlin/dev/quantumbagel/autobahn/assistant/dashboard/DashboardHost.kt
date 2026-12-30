// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.dashboard

import dev.quantumbagel.autobahn.assistant.port.PhoneLockPort
import dev.quantumbagel.autobahn.core.edit.EditOutcome
import dev.quantumbagel.autobahn.core.edit.EditResult
import dev.quantumbagel.autobahn.core.edit.ScreenEditor
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.geometry.RectDp
import dev.quantumbagel.autobahn.core.pane.PaneRuntime
import dev.quantumbagel.autobahn.core.screen.DisplayShape
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.SizeClass
import dev.quantumbagel.autobahn.core.screen.ThemeMode
import dev.quantumbagel.autobahn.core.screen.nodeAt
import dev.quantumbagel.autobahn.core.screen.pathOf
import dev.quantumbagel.autobahn.core.tile.TileRegistry

/**
 * Waits for the observed outcome of a committed edit: the host reports panes appearing or failing to the editor
 * ([ScreenEditor.report]) and this returns [ScreenEditor.outcome] once it is no longer pending, or whatever it is at
 * the deadline. `:core` now waits by itself ([ScreenEditor.awaitOutcome]), so a renderer that calls
 * [ScreenEditor.report] needs no watcher of its own: use [fromEditor]. A host that reports panes in the same call (the
 * fakes) or that polls something else still implements this directly.
 */
fun interface OutcomeWatcher {
    /** Waits (bounded) for [panes] of [requestId] to be reported, then returns the editor's outcome. */
    suspend fun await(editor: ScreenEditor, requestId: String, panes: Set<PaneId>): EditOutcome?

    companion object {
        /** Returns the outcome as it is now, without waiting. */
        val IMMEDIATE: OutcomeWatcher = OutcomeWatcher { editor, id, _ -> editor.outcome(id) }

        /**
         * Waits in the caller's coroutine for the renderer's reports with [ScreenEditor.awaitOutcome]: the outcome as soon
         * as every affected pane was reported, `PaneFailed` for a pane that failed or never appeared by the editor's own
         * deadline, and `Pending` if [timeoutMillis] is shorter than that deadline. The renderer must call
         * [ScreenEditor.report]; nothing here polls.
         */
        fun fromEditor(timeoutMillis: Long = ScreenEditor.OUTCOME_TIMEOUT_MILLIS): OutcomeWatcher =
            OutcomeWatcher { editor, id, _ -> editor.awaitOutcome(id, timeoutMillis) }
    }
}

/** One pane as the assistant sees it. [content] uses the descriptor form `tile:<id>`, `app:<package>`. */
data class PaneView(
    val id: PaneId,
    val content: PaneContent,
    val descriptor: String,
    val label: String,
    val boundsDp: RectDp,
    val path: List<Int>,
    val weight: Double,
    /** On screen now: neither [minimized] nor behind a full-screen pane. */
    val visible: Boolean,
    /** Open but off screen, with no place in the arrangement until it is restored: [boundsDp] and [path] are empty. */
    val minimized: Boolean = false,
)

/** The live screen: what is where, which pane has focus, and the revision the view was taken at. */
data class ScreenView(
    val revision: Long,
    val sizeClass: SizeClass,
    val arrangement: LayoutNode,
    val panes: List<PaneView>,
    val focused: PaneId?,
    val fullscreen: PaneId?,
    val activeScreen: String?,
    val namedScreens: List<String>,
    /**
     * The display's shape, which is what picks [arrangement] (a portrait phone is `PORTRAIT` however wide it is; the
     * 800 dp car and a portrait phone are both [SizeClass.COMPACT]). Defaults to what [sizeClass] alone implies.
     */
    val shape: DisplayShape = if (sizeClass == SizeClass.COMPACT) DisplayShape.COMPACT_LANDSCAPE else DisplayShape.WIDE,
) {
    /** The panes a person can point at by place, focus or "the other one": every one but the minimized. */
    val shownPanes: List<PaneView> get() = panes.filterNot { it.minimized }

    fun pane(id: PaneId): PaneView? = panes.firstOrNull { it.id == id }

    /** The first pane that [matches], the minimized one only when no other does. */
    fun paneWhere(matches: (PaneView) -> Boolean): PaneView? =
        shownPanes.firstOrNull(matches) ?: panes.firstOrNull(matches)

    /** The other child of [id]'s parent split when that split has exactly two children, the other a single pane. */
    fun oppositeOf(id: PaneId): PaneId? {
        val path = arrangement.pathOf(id) ?: return null
        if (path.isEmpty()) return null
        val parent = arrangement.nodeAt(path.dropLast(1)) as? LayoutNode.Split ?: return null
        if (parent.children.size != 2) return null
        return (parent.children[1 - path.last()] as? LayoutNode.Leaf)?.pane
    }
}

typealias ModeSwitch = (mode: ThemeMode, requestId: String) -> EditResult.Rejected?

/**
 * Everything the layout tools need from the dashboard: the [ScreenEditor] of the display the person is asking from (the
 * only way to change the screen), the tile registry for names, that display, pane runtime state (generations, focus) and
 * the outcome watcher. [editorNow] is read at every use, because the next request may come from another display.
 */
class DashboardHost(
    private val editorNow: () -> ScreenEditor,
    val tiles: TileRegistry,
    val profile: () -> DisplayProfile,
    val panes: PaneRuntime? = null,
    val outcomes: OutcomeWatcher = OutcomeWatcher.IMMEDIATE,
    private val appLabel: (String) -> String? = { null },
    private val focus: () -> PaneId? = { panes?.focused },
    /**
     * Called when Retry asks the host to show a pane's content again. Null when the host has no such hook: then
     * `layout_recover retry` says it is not available instead of claiming a retry that nothing carries out.
     */
    val showAgain: ((PaneId, PaneContent) -> Unit)? = null,
    /** Which display that is, in words that follow "on" ("your car display"); null while there is only one. */
    val display: () -> String? = { null },
    /**
     * Changes day or night on that display alone, and stays about it: says what was refused, or null when it is so now.
     * Null: the theme is part of the layout, and an edit of it.
     */
    val modeSwitch: () -> ModeSwitch? = { null },
    /** Whether [ScreenEditor]'s display is still there: a car's goes with the car. */
    val isOpen: (ScreenEditor) -> Boolean = { true },
    /** The phone's lock, behind which no app shows, whatever its window's state was before. */
    val lock: PhoneLockPort = PhoneLockPort { null },
) {
    /** A host with one display. */
    constructor(
        editor: ScreenEditor,
        tiles: TileRegistry,
        profile: () -> DisplayProfile,
        panes: PaneRuntime? = null,
        outcomes: OutcomeWatcher = OutcomeWatcher.IMMEDIATE,
        appLabel: (String) -> String? = { null },
        focus: () -> PaneId? = { panes?.focused },
        showAgain: ((PaneId, PaneContent) -> Unit)? = null,
        lock: PhoneLockPort = PhoneLockPort { null },
    ) : this({ editor }, tiles, profile, panes, outcomes, appLabel, focus, showAgain, lock = lock)

    val editor: ScreenEditor get() = editorNow()
    private val solver = LayoutSolver()

    fun view(): ScreenView {
        val doc = editor.live
        val p = profile()
        val solved = solver.solve(doc.copy(fullscreen = null), p)
        // By shape, as the solver and every edit do: the size class alone cannot tell a portrait phone from the compact car.
        val arrangement = doc.layout.arrangementFor(p.shape)
        val panes = doc.layout.panes.map { pane ->
            val slot = solved.pane(pane.id)
            val path = arrangement.pathOf(pane.id) ?: emptyList()
            PaneView(
                id = pane.id,
                content = pane.content,
                descriptor = descriptor(pane.content),
                label = label(pane.content),
                boundsDp = slot?.boundsDp ?: RectDp(0.0, 0.0, 0.0, 0.0),
                path = path,
                weight = arrangement.nodeAt(path)?.weight ?: 1.0,
                visible = !doc.layout.isMinimized(pane.id) && (doc.fullscreen == null || doc.fullscreen == pane.id),
                minimized = doc.layout.isMinimized(pane.id),
            )
        }
        return ScreenView(
            doc.revision, p.sizeClass, arrangement, panes,
            focus()?.takeIf { f -> panes.any { it.id == f && !it.minimized } },
            doc.fullscreen, doc.activeScreen, editor.namedScreens, p.shape,
        )
    }

    fun label(content: PaneContent): String = when (content) {
        is PaneContent.Tile -> tiles[content.tileId]?.title ?: content.tileId
        is PaneContent.App -> content.label ?: appLabel(content.packageName) ?: content.packageName
        is PaneContent.Widget -> content.label ?: content.provider.packageName
        PaneContent.Empty -> "Empty"
    }

    companion object {
        fun descriptor(content: PaneContent): String = when (content) {
            is PaneContent.Tile -> "tile:${content.tileId}"
            is PaneContent.App -> "app:${content.packageName}"
            is PaneContent.Widget -> "widget:${content.provider.packageName}"
            PaneContent.Empty -> "empty"
        }
    }
}
