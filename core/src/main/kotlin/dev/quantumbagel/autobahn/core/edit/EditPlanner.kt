// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.edit

import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.FitValidator
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.NamedScreen
import dev.quantumbagel.autobahn.core.screen.Pane
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.RailItem
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import dev.quantumbagel.autobahn.core.screen.ScreenLimits
import dev.quantumbagel.autobahn.core.screen.ScreenNames
import dev.quantumbagel.autobahn.core.screen.ScreenRules
import dev.quantumbagel.autobahn.core.screen.Shortcut
import dev.quantumbagel.autobahn.core.screen.DisplayShape
import dev.quantumbagel.autobahn.core.screen.SizeClass
import dev.quantumbagel.autobahn.core.screen.adopted
import dev.quantumbagel.autobahn.core.screen.allSets
import dev.quantumbagel.autobahn.core.screen.arranged
import dev.quantumbagel.autobahn.core.screen.closing
import dev.quantumbagel.autobahn.core.screen.dockings
import dev.quantumbagel.autobahn.core.screen.movingSet
import dev.quantumbagel.autobahn.core.screen.nodeAt
import dev.quantumbagel.autobahn.core.screen.freshId
import dev.quantumbagel.autobahn.core.screen.openPanes
import dev.quantumbagel.autobahn.core.screen.freshId
import dev.quantumbagel.autobahn.core.screen.openPanes
import dev.quantumbagel.autobahn.core.screen.paneIdFor
import dev.quantumbagel.autobahn.core.screen.replacing
import dev.quantumbagel.autobahn.core.screen.rested
import dev.quantumbagel.autobahn.core.screen.pathOf
import dev.quantumbagel.autobahn.core.screen.reweighted
import dev.quantumbagel.autobahn.core.screen.spans
import dev.quantumbagel.autobahn.core.screen.swapped
import dev.quantumbagel.autobahn.core.screen.visiting
import dev.quantumbagel.autobahn.core.screen.withPaneBeside
import dev.quantumbagel.autobahn.core.screen.withSet
import dev.quantumbagel.autobahn.core.screen.without
import dev.quantumbagel.autobahn.core.screen.withoutSet
import dev.quantumbagel.autobahn.core.tile.TileRegistry

/**
 * A change to the set of saved names that is not a layout edit. It is stored in its own transaction against the saved
 * screen (never the unsaved one) and does not count as an undo step.
 */
internal sealed interface NamedChange {
    /** What the `activeScreen` of a document becomes. */
    fun remap(active: String?): String?

    data class Rename(val from: String, val to: String) : NamedChange {
        override fun remap(active: String?): String? =
            if (active != null && ScreenNames.same(active, from)) to else active
    }

    data class Delete(val name: String) : NamedChange {
        override fun remap(active: String?): String? = active?.takeUnless { ScreenNames.same(it, name) }
    }

    /** A saved screen added or replaced from outside the live screen: no name moves. */
    data class Put(val name: String) : NamedChange {
        override fun remap(active: String?): String? = active
    }
}

/** A candidate document for an operation, or why the operation does not apply. */
internal sealed interface Plan {
    /**
     * [alwaysSave]: never temporary. [named]: also saved under a name in the same transaction. [namedChange]: the
     * operation renames or deletes a saved name; [document] is then the live screen as it will look afterwards.
     * [noRoom]: what to say when [document] does not pass the fit stage, instead of the first problem's own words.
     */
    data class Ready(
        val document: ScreenDocument,
        val kind: EditKind,
        val alwaysSave: Boolean = false,
        val named: NamedScreen? = null,
        val namedChange: NamedChange? = null,
        val noRoom: String? = null,
        /** False when this only goes somewhere: Undo then takes back what was changed before it. */
        val step: Boolean = true,
    ) : Plan

    data class Refused(val reason: String) : Plan
}

/**
 * Turns one [EditOp] and the live document into a candidate document. Pure: nothing is checked for capability, driving
 * or fit here, and nothing is written. Save, Undo and Restore need history and are planned by [ScreenEditor].
 */
internal class EditPlanner(
    private val registry: TileRegistry,
    private val solver: LayoutSolver,
    private val fit: FitValidator,
) {
    private val spans = DividerSpans(fit, solver)
    private val room = WindowRoom(fit, solver)

    /**
     * [fits] is the editor's own fit stage, asked only to choose between ways of doing the same thing; [displays] are the
     * ones it judges by, which windows are sized for.
     */
    fun plan(
        op: EditOp,
        live: ScreenDocument,
        profile: DisplayProfile,
        named: List<NamedScreen>,
        defaults: () -> ScreenDocument,
        confirmed: Boolean = false,
        displays: List<DisplayProfile> = listOf(profile),
        fits: (ScreenDocument) -> Boolean = { true },
    ): Plan {
        val layout = live.layout
        val shape = profile.shape
        return when (op) {
            is EditOp.ReplaceContent -> ifShown(live, op.pane) {
                val plain = live.replacing(op.pane, normalize(op.content))
                val sized = if (fits(plain)) null else room.reflowed(plain, displays)?.takeIf(fits)
                Plan.Ready(sized ?: plain, EditKind.DETAILED)
            }

            is EditOp.Arrange -> {
                val new = op.new.mapValues { normalize(it.value) }
                live.arranged(op.set ?: live.sets.current, op.root, new, op.ground, shape)?.let { Plan.Ready(it, EditKind.SIMPLE) }
                    ?: Plan.Refused("That set isn't there anymore.")
            }

            is EditOp.VisitSet -> when {
                op.set == live.sets.current -> Plan.Refused("That set is already on screen.")
                else -> live.visiting(op.set)?.let { Plan.Ready(it, EditKind.SIMPLE, step = false) }
                    ?: Plan.Refused("That set isn't there anymore.")
            }

            is EditOp.NewSet -> {
                val pane = Pane(live.paneIdFor(op.content), normalize(op.content))
                val own = live.allSets.firstOrNull { set -> set.layout.panes.singleOrNull()?.id == pane.id }
                when {
                    own == null -> Plan.Ready(live.withSet(ScreenLayout.single(pane), pane.id, op.shown), EditKind.SIMPLE)
                    own.id == live.sets.current || !op.shown -> Plan.Refused("It already has a set of its own.")
                    else -> Plan.Ready(live.visiting(own.id)!!, EditKind.SIMPLE, step = false)
                }
            }

            is EditOp.CloseSet -> live.withoutSet(op.set)?.let { Plan.Ready(it, EditKind.SIMPLE) }
                ?: Plan.Refused("That's the only set.")

            is EditOp.MoveSet -> live.movingSet(op.set, op.to)?.let { Plan.Ready(it, EditKind.SIMPLE) }
                ?: Plan.Refused("That set isn't there anymore.")

            is EditOp.CloseApp ->
                if (live.openPanes.none { it.id == op.pane }) Plan.Refused("That app isn't open.")
                else Plan.Ready(live.closing(op.pane), EditKind.SIMPLE)

            is EditOp.AddPane -> addPane(op, live, profile, displays, fits)
            is EditOp.ClosePane -> ifPane(live, op.pane) {
                val doc = if (live.sets.others.isNotEmpty() && layout.content(op.pane) is PaneContent.App) {
                    // An app is one app: closed here it is closed in every set.
                    live.closing(op.pane)
                } else if (layout.shownPanes.singleOrNull()?.id == op.pane) {
                    live.copy(layout = layout.withContent(op.pane, PaneContent.Empty))
                } else {
                    live.copy(
                        layout = layout.copy(
                            panes = layout.panes.filterNot { it.id == op.pane },
                        ).restoring(op.pane).mapArrangements { it.without(op.pane) ?: it })
                }
                Plan.Ready(doc.copy(fullscreen = live.fullscreen?.takeIf { it != op.pane }), EditKind.SIMPLE)
            }

            is EditOp.MovePane -> when {
                op.pane == op.beside -> Plan.Refused("Choose another window to move it next to.")
                else -> ifShown(live, op.pane) {
                    ifShown(live, op.beside) {
                        val removed = layout.storedArrangementFor(shape).without(op.pane)
                        if (removed == null) {
                            Plan.Refused("That's the only window here.")
                        } else {
                            val moved = removed.withPaneBeside(op.beside, op.pane, op.side)
                            Plan.Ready(
                                live.copy(layout = layout.withArrangementFor(shape, moved)),
                                EditKind.DETAILED
                            )
                        }
                    }
                }
            }

            is EditOp.SwapPanes -> when {
                op.first == op.second -> Plan.Refused("Choose two different windows to swap.")
                else -> ifShown(live, op.first) {
                    ifShown(live, op.second) {
                        val swapped = layout.storedArrangementFor(shape).swapped(op.first, op.second)
                        Plan.Ready(live.copy(layout = layout.withArrangementFor(shape, swapped)), EditKind.DETAILED)
                    }
                }
            }

            is EditOp.DockPane -> ifShown(live, op.pane) { dock(op, live, profile, fits) }
            is EditOp.MinimizePane -> ifPane(live, op.pane) { minimize(op, live) }
            is EditOp.RestorePane -> ifPane(live, op.pane) {
                if (!layout.isMinimized(op.pane)) Plan.Refused("That window isn't minimized.")
                else Plan.Ready(live.copy(layout = layout.restoring(op.pane), fullscreen = null), EditKind.DETAILED)
            }

            is EditOp.ResizeDivider -> resize(op, live, profile)
            is EditOp.BalanceDivider -> balance(op, live, profile)
            is EditOp.SetWeights -> {
                val arrangement = layout.arrangementFor(shape)
                val split = arrangement.nodeAt(op.splitPath) as? LayoutNode.Split
                when {
                    split == null -> Plan.Refused("That part of the layout has changed.")
                    op.weights.size != split.children.size || op.weights.any { !it.isFinite() || it <= 0.0 } ->
                        Plan.Refused("Give each of the ${split.children.size} parts a size above zero.")

                    else -> Plan.Ready(reweighted(live, shape, op.splitPath, op.weights), EditKind.DETAILED)
                }
            }

            is EditOp.SetArrangement -> when {
                op.sizeClass == SizeClass.WIDE && op.root == null -> Plan.Refused("The layout for wide screens can't be removed.")
                op.sizeClass == SizeClass.WIDE -> Plan.Ready(
                    live.copy(layout = layout.copy(wide = op.root!!)),
                    EditKind.DETAILED
                )

                else -> Plan.Ready(live.copy(layout = layout.copy(compact = op.root)), EditKind.DETAILED)
            }

            is EditOp.SetShapeArrangement -> when {
                op.shape == DisplayShape.WIDE && op.root == null -> Plan.Refused("The layout for wide screens can't be removed.")
                op.shape == DisplayShape.WIDE -> Plan.Ready(
                    live.copy(layout = layout.copy(wide = op.root!!)),
                    EditKind.DETAILED
                )

                op.shape == DisplayShape.COMPACT_LANDSCAPE ->
                    Plan.Ready(live.copy(layout = layout.copy(compact = op.root)), EditKind.DETAILED)

                else -> Plan.Ready(live.copy(layout = layout.copy(portrait = op.root)), EditKind.DETAILED)
            }

            is EditOp.Fullscreen -> ifPane(live, op.pane) {
                if (layout.isMinimized(op.pane)) {
                    Plan.Ready(live.copy(layout = layout.restoring(op.pane), fullscreen = op.pane), EditKind.DETAILED)
                } else {
                    Plan.Ready(live.copy(fullscreen = op.pane), EditKind.SIMPLE)
                }
            }

            EditOp.ExitFullscreen ->
                if (live.fullscreen == null) Plan.Refused("No window is full screen.") else Plan.Ready(
                    live.copy(
                        fullscreen = null
                    ), EditKind.SIMPLE
                )

            is EditOp.PinShortcut -> pin(op, live)
            is EditOp.UnpinShortcut -> unpin(op, live)
            is EditOp.SetDockPosition -> Plan.Ready(
                live.copy(rail = live.rail.copy(dock = op.position, autoDock = false)),
                EditKind.DETAILED
            )

            EditOp.UseDefaultDock -> Plan.Ready(live.copy(rail = live.rail.copy(autoDock = true)), EditKind.DETAILED)

            is EditOp.SetTheme -> Plan.Ready(live.copy(theme = op.theme), EditKind.SIMPLE)
            is EditOp.ReplaceScreen -> Plan.Ready(
                live.copy(
                    layout = op.layout.copy(panes = op.layout.panes.map { it.copy(content = normalize(it.content)) }),
                    rail = op.rail ?: live.rail,
                    theme = op.theme ?: live.theme,
                    activeScreen = null,
                    fullscreen = null,
                ),
                EditKind.DETAILED,
            )

            is EditOp.SaveAs -> {
                val name = ScreenNames.normalize(op.name)
                when {
                    name == null -> Plan.Refused("Use a name of 1 to ${ScreenLimits.MAX_NAME_LENGTH} characters.")
                    named.none { ScreenNames.same(it.name, name) } && named.size >= ScreenLimits.MAX_NAMED_SCREENS ->
                        Plan.Refused("You can save up to ${ScreenLimits.MAX_NAMED_SCREENS} layouts. Delete one first.")

                    else -> Plan.Ready(
                        live.copy(activeScreen = name),
                        EditKind.SIMPLE,
                        alwaysSave = true,
                        named = NamedScreen(name, layout)
                    )
                }
            }

            is EditOp.SwitchTo -> {
                val screen = named.firstOrNull { ScreenNames.same(it.name, op.name) }
                if (screen == null) {
                    Plan.Refused(unknownName(op.name))
                } else {
                    // It opens as a set. What was on screen stays the set it is, also with changes nobody saved.
                    val opened = live.adopted(screen.layout)
                    val there = live.sets.others.firstOrNull { it.layout == opened }
                    val doc = when {
                        live.layout == opened -> live.copy(fullscreen = null)
                        there != null -> live.visiting(there.id)!!
                        else -> live.withSet(opened, ground = null, shown = true)
                    }
                    Plan.Ready(doc.copy(activeScreen = screen.name), EditKind.SIMPLE)
                }
            }

            is EditOp.RenameScreen -> {
                val existing = named.firstOrNull { ScreenNames.same(it.name, op.from) }
                val to = ScreenNames.normalize(op.to)
                when {
                    existing == null -> Plan.Refused(unknownName(op.from))
                    to == null -> Plan.Refused("Use a name of 1 to ${ScreenLimits.MAX_NAME_LENGTH} characters.")
                    existing.name == to -> Plan.Refused("${existing.name} already has that name.")
                    named.any { it !== existing && ScreenNames.same(it.name, to) } ->
                        Plan.Refused("There's already a layout called $to. Choose another name.")

                    else -> {
                        val change = NamedChange.Rename(existing.name, to)
                        Plan.Ready(
                            live.copy(activeScreen = change.remap(live.activeScreen)),
                            EditKind.DETAILED,
                            alwaysSave = true,
                            namedChange = change,
                        )
                    }
                }
            }

            is EditOp.DeleteScreen -> {
                val existing = named.firstOrNull { ScreenNames.same(it.name, op.name) }
                when {
                    existing == null -> Plan.Refused(unknownName(op.name))
                    !confirmed -> Plan.Refused(
                        "Deleting ${existing.name} can't be undone. Confirm to delete it.",
                    )

                    else -> {
                        val change = NamedChange.Delete(existing.name)
                        Plan.Ready(
                            live.copy(activeScreen = change.remap(live.activeScreen)),
                            EditKind.DETAILED,
                            alwaysSave = true,
                            namedChange = change,
                        )
                    }
                }
            }

            is EditOp.PutNamedScreen -> {
                val name = ScreenNames.normalize(op.name)
                val existing = name?.let { n -> named.firstOrNull { ScreenNames.same(it.name, n) } }
                when {
                    name == null -> Plan.Refused("Use a name of 1 to ${ScreenLimits.MAX_NAME_LENGTH} characters.")
                    existing != null && !op.replace ->
                        Plan.Refused("There's already a layout called ${existing.name}. Choose another name, or replace it.")

                    existing != null && !confirmed -> Plan.Refused(
                        "Replacing ${existing.name} can't be undone. Confirm to replace it.",
                    )

                    existing == null && named.size >= ScreenLimits.MAX_NAMED_SCREENS ->
                        Plan.Refused("You can save up to ${ScreenLimits.MAX_NAMED_SCREENS} layouts. Delete one first.")

                    else -> Plan.Ready(
                        live,
                        EditKind.DETAILED,
                        alwaysSave = true,
                        named = NamedScreen(existing?.name ?: name, sized(live, op.layout, displays)),
                        namedChange = NamedChange.Put(existing?.name ?: name),
                    )
                }
            }

            EditOp.Reset -> Plan.Ready(defaults().copy(revision = live.revision), EditKind.SIMPLE)
            EditOp.Save, EditOp.Undo, is EditOp.RestoreRevision -> error("planned by ScreenEditor")
        }
    }

    /**
     * A [layout] from elsewhere with its sizes moved as far as the displays here need, or as it is when that is not enough
     * (the fit stage then says why) or not needed.
     */
    private fun sized(live: ScreenDocument, layout: ScreenLayout, displays: List<DisplayProfile>): ScreenLayout {
        val doc = live.copy(layout = layout, fullscreen = null)
        return if (ScreenRules.check(doc).isEmpty()) room.reflowed(doc, displays)?.layout ?: layout else layout
    }

    private fun unknownName(name: String): String = "No layout called ${name.trim()}."

    /** Tile content with the tile's defaults filled in, so equal tiles compare equal. */
    fun normalize(content: PaneContent): PaneContent = when (content) {
        is PaneContent.Tile -> registry[content.tileId]?.let { content.copy(config = it.defaultConfig + content.config) }
            ?: content

        else -> content
    }

    private inline fun ifPane(live: ScreenDocument, pane: PaneId, then: () -> Plan): Plan =
        if (live.layout.content(pane) == null) Plan.Refused("That window isn't in this layout.") else then()

    /** For edits that need to see the window they change. */
    private inline fun ifShown(live: ScreenDocument, pane: PaneId, then: () -> Plan): Plan = ifPane(live, pane) {
        if (live.layout.isMinimized(pane)) Plan.Refused("That window is minimized. Restore it first.") else then()
    }

    private fun dock(
        op: EditOp.DockPane,
        live: ScreenDocument,
        profile: DisplayProfile,
        fits: (ScreenDocument) -> Boolean,
    ): Plan {
        val layout = live.layout
        val shape = profile.shape
        if (layout.shownPanes.size == 1) return Plan.Refused("That's the only window here.")
        if (layout.arrangementFor(shape).spans(op.pane, op.edge)) return Plan.Refused("That window is already at that edge.")
        val ways = layout.storedArrangementFor(shape).dockings(op.pane, op.edge)
            .map { live.copy(layout = layout.withArrangementFor(shape, it)) }
        // When none fits, the fit stage refuses the first and says why.
        return Plan.Ready(ways.firstOrNull(fits) ?: ways.first(), EditKind.DETAILED)
    }

    private fun minimize(op: EditOp.MinimizePane, live: ScreenDocument): Plan {
        val layout = live.layout
        return when {
            layout.isMinimized(op.pane) -> Plan.Refused("That window is already minimized.")
            layout.shownPanes.size == 1 -> Plan.Refused("That's the only window here.")
            else -> Plan.Ready(
                live.copy(
                    layout = layout.minimizing(op.pane),
                    fullscreen = live.fullscreen?.takeIf { it != op.pane },
                ),
                EditKind.DETAILED,
            )
        }
    }

    /** [doc] with the shown split at [path] given [weights], in the stored arrangement [shape] uses. */
    private fun reweighted(
        doc: ScreenDocument,
        shape: DisplayShape,
        path: List<Int>,
        weights: List<Double>,
    ): ScreenDocument {
        val layout = doc.layout
        val arrangement = layout.storedArrangementFor(shape).reweighted(layout.minimizedPanes, path, weights)
        return doc.copy(layout = layout.withArrangementFor(shape, arrangement))
    }

    /**
     * The new window where it was asked for if that fits, else wherever it fits on each display shape, the others shrunk
     * as far as that takes ([WindowRoom]). With no room anywhere the fit stage refuses it and says what to close.
     */
    private fun addPane(
        op: EditOp.AddPane,
        live: ScreenDocument,
        profile: DisplayProfile,
        displays: List<DisplayProfile>,
        fits: (ScreenDocument) -> Boolean,
    ): Plan {
        val layout = live.layout
        if (op.beside != null && layout.content(op.beside) == null) return Plan.Refused("That window isn't in this layout.")
        if (layout.isMinimized(op.beside)) return Plan.Refused("That window is minimized. Restore it first.")
        // An app is one app, whichever set it is in. Asked for by itself it is gone to; beside something here, it comes here too.
        val known = live.paneIdFor(op.content).takeIf { id -> id !in layout.ids && live.openPanes.any { it.id == id } }
        val home = known?.takeIf { op.beside == null }?.let { id -> live.sets.others.firstOrNull { id in it.layout.ids } }
        if (home != null) return Plan.Ready(live.visiting(home.id)!!, EditKind.SIMPLE, step = false)
        val id = known ?: op.newPane ?: live.freshId()
        if (layout.content(id) != null) return Plan.Refused("There's already a window with that id.")
        // Every arrangement the document has gets the pane, so each keeps every pane.
        val pane = Pane(id, normalize(op.content))
        val next = layout.copy(panes = layout.panes + pane).mapArrangements { it.withPaneBeside(op.beside, id, op.side) }
        val asked = withPairing(live.copy(layout = next, fullscreen = null).rested(), profile, id)
        val most = displays.minOfOrNull { it.maxWindows } ?: profile.maxWindows
        if (layout.panes.size >= most) {
            val close = room.smallestFirst(live, profile).firstOrNull()?.let { " Close ${fit.label(it.content)} first." }
            return Plan.Ready(asked, EditKind.DETAILED, noRoom = "A layout holds at most $most windows." + close.orEmpty())
        }
        val askedFits = fits(asked)
        if (askedFits && (pane.content != PaneContent.Empty || room.holdsAnything(asked, id, displays))) {
            return Plan.Ready(asked, EditKind.DETAILED)
        }
        val wanted = WindowRoom.Wanted(pane, op.beside, op.side)
        val placed = room.add(live, wanted, displays)?.let { doc -> doc.rested().let { withPairing(it, profile, id).takeIf(fits) ?: it } }
        return when {
            placed != null && fits(placed) -> Plan.Ready(placed, EditKind.DETAILED)
            askedFits -> Plan.Ready(asked, EditKind.DETAILED)
            else -> Plan.Ready(asked, EditKind.DETAILED, noRoom = noRoom(live, wanted, displays))
        }
    }

    private fun noRoom(live: ScreenDocument, wanted: WindowRoom.Wanted, displays: List<DisplayProfile>): String? {
        val (display, close) = room.noRoom(live, wanted, displays) ?: return null
        val content = wanted.pane.content
        val what = if (content == PaneContent.Empty) "another window" else fit.label(content)
        val advice = close?.let { " Close ${fit.label(it.content)} first." }
        return "No room for $what on ${display.name}." + advice.orEmpty()
    }

    /**
     * Applies compatibility pairing preferences (Amazon Music's width beside a companion) to every row the new pane
     * ends up in, from the outermost row inwards, wherever an app with such a preference sits in it. The solver is the
     * only place that knows the preference ([LayoutSolver.pairedWeights]); this only writes its answer into weights.
     */
    private fun withPairing(doc: ScreenDocument, profile: DisplayProfile, added: PaneId): ScreenDocument {
        val shape = profile.shape
        var current = doc
        val path = current.layout.arrangementFor(shape).pathOf(added) ?: return doc
        for (depth in 0 until path.size) {
            val splitPath = path.take(depth)
            val weights = solver.pairedWeights(current, profile, splitPath) ?: continue
            current = reweighted(current, shape, splitPath, weights)
        }
        return current
    }

    private fun resize(op: EditOp.ResizeDivider, live: ScreenDocument, profile: DisplayProfile): Plan {
        val span = spans.of(live, profile, op.divider) ?: return Plan.Refused(DIVIDER_GONE)
        if (!span.movable) return Plan.Refused(NO_ROOM)
        val first = span.after(op.deltaDp)
        if (Math.abs(first - span.firstDp) < 0.01 && op.deltaDp != 0.0) {
            return Plan.Refused("That window is already as small as it can be.")
        }
        return divided(live, profile, span, first)
    }

    private fun balance(op: EditOp.BalanceDivider, live: ScreenDocument, profile: DisplayProfile): Plan {
        val span = spans.of(live, profile, op.divider) ?: return Plan.Refused(DIVIDER_GONE)
        if (!span.movable) return Plan.Refused(NO_ROOM)
        if (Math.abs(span.balancedDp - span.firstDp) < 0.01) {
            return Plan.Refused("Those windows are already as even as they can be.")
        }
        return divided(live, profile, span, span.balancedDp)
    }

    /** The two sides of [span] sharing their present weight so that the first is [firstDp] long. */
    private fun divided(live: ScreenDocument, profile: DisplayProfile, span: DividerSpan, firstDp: Double): Plan {
        val split = live.layout.arrangementFor(profile.shape).nodeAt(span.ref.splitPath) as LayoutNode.Split
        val i = span.ref.index
        val weights = split.children.map { it.weight }.toMutableList()
        val pair = weights[i] + weights[i + 1]
        weights[i] = pair * firstDp / span.pairDp
        weights[i + 1] = pair - weights[i]
        return Plan.Ready(reweighted(live, profile.shape, span.ref.splitPath, weights), EditKind.DETAILED)
    }

    private fun pin(op: EditOp.PinShortcut, live: ScreenDocument): Plan {
        if (!ScreenLimits.PACKAGE_NAME.matches(op.packageName)) return Plan.Refused("That isn't a valid app.")
        val shortcuts = live.rail.shortcuts
        if (shortcuts.any { it.packageName == op.packageName }) return Plan.Refused("${op.label ?: op.packageName} is pinned already.")
        val at = (op.index ?: shortcuts.size).coerceIn(0, shortcuts.size)
        val next = shortcuts.toMutableList().apply { add(at, Shortcut(op.packageName, op.label)) }
        return Plan.Ready(live.copy(rail = live.rail.copy(shortcuts = next)), EditKind.DETAILED)
    }

    private fun unpin(op: EditOp.UnpinShortcut, live: ScreenDocument): Plan {
        if (op.itemId == RailItem.Home.id || op.itemId == RailItem.Back.id || op.itemId == RailItem.Talk.id) {
            return Plan.Refused("Home, Back and Talk can't be unpinned.")
        }
        val pkg = op.itemId.removePrefix(RailItem.APP_PREFIX)
        if (!op.itemId.startsWith(RailItem.APP_PREFIX) || live.rail.shortcuts.none { it.packageName == pkg }) {
            return Plan.Refused("That app isn't pinned.")
        }
        return Plan.Ready(
            live.copy(rail = live.rail.copy(shortcuts = live.rail.shortcuts.filterNot { it.packageName == pkg })),
            EditKind.DETAILED
        )
    }

    companion object {
        private const val DIVIDER_GONE = "That divider isn't there anymore."
        private const val NO_ROOM = "No room to resize these windows here."
    }
}
