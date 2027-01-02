// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.edit

import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.FitValidator
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.screen.DisplayShape
import dev.quantumbagel.autobahn.core.screen.Pane
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import dev.quantumbagel.autobahn.core.screen.ScreenLimits
import dev.quantumbagel.autobahn.core.screen.allSets
import dev.quantumbagel.autobahn.core.screen.arranged
import dev.quantumbagel.autobahn.core.screen.bothWays
import dev.quantumbagel.autobahn.core.screen.closing
import dev.quantumbagel.autobahn.core.screen.dockings
import dev.quantumbagel.autobahn.core.screen.freshId
import dev.quantumbagel.autobahn.core.screen.leaves
import dev.quantumbagel.autobahn.core.screen.movingSet
import dev.quantumbagel.autobahn.core.screen.openPanes
import dev.quantumbagel.autobahn.core.screen.paneIdFor
import dev.quantumbagel.autobahn.core.screen.replacing
import dev.quantumbagel.autobahn.core.screen.rememberSplits
import dev.quantumbagel.autobahn.core.screen.rested
import dev.quantumbagel.autobahn.core.screen.pathOf
import dev.quantumbagel.autobahn.core.screen.reweighted
import dev.quantumbagel.autobahn.core.screen.spans
import dev.quantumbagel.autobahn.core.screen.swapped
import dev.quantumbagel.autobahn.core.screen.takenOut
import dev.quantumbagel.autobahn.core.screen.visiting
import dev.quantumbagel.autobahn.core.screen.withPaneBeside
import dev.quantumbagel.autobahn.core.screen.withSet
import dev.quantumbagel.autobahn.core.screen.without
import dev.quantumbagel.autobahn.core.screen.withoutSet

/** A candidate document for an operation, or why the operation does not apply. */
internal sealed interface Plan {
    /** [noRoom]: what to say when [document] does not pass the fit stage, instead of the first problem's own words. */
    data class Ready(
        val document: ScreenDocument,
        val noRoom: String? = null,
        /** False when this only goes somewhere: Undo then takes back what was changed before it. */
        val step: Boolean = true,
    ) : Plan

    data class Refused(val reason: String) : Plan
}

/**
 * Turns one [EditOp] and the live document into a candidate document. Pure: nothing is checked for capability or fit
 * here, and nothing is written. Undo and Restore need history and are planned by [ScreenEditor].
 */
internal class EditPlanner(
    private val solver: LayoutSolver,
    private val fit: FitValidator,
) {
    private val room = WindowRoom(fit, solver)

    /**
     * [fits] is the editor's own fit stage, asked only to choose between ways of doing the same thing; [displays] are the
     * ones it judges by, which windows are sized for.
     */
    fun plan(
        op: EditOp,
        live: ScreenDocument,
        profile: DisplayProfile,
        defaults: () -> ScreenDocument,
        displays: List<DisplayProfile> = listOf(profile),
        fits: (ScreenDocument) -> Boolean = { true },
    ): Plan {
        val result = candidate(op, live, profile, defaults, displays, fits)
        if (result !is Plan.Ready || op == EditOp.Reset || op is EditOp.ReplaceScreen) return result
        // A move can free a place and use it again. Old layouts over the limit can still be reduced.
        if (result.document.sets.resting.size > maxOf(ScreenLimits.MAX_RESTING, live.sets.resting.size)) {
            return Plan.Refused("Up to ${ScreenLimits.MAX_RESTING} apps can stay outside sets. Close some in Apps → Open or put them in a set first.")
        }
        return result.copy(document = result.document.rememberSplits(live))
    }

    private fun candidate(
        op: EditOp, live: ScreenDocument, profile: DisplayProfile, defaults: () -> ScreenDocument,
        displays: List<DisplayProfile>, fits: (ScreenDocument) -> Boolean,
    ): Plan {
        val layout = live.layout
        val shape = profile.shape
        return when (op) {
            is EditOp.ReplaceContent -> ifPane(live, op.pane) {
                val plain = live.replacing(op.pane, op.content)
                val sized = if (fits(plain)) null else room.reflowed(plain, displays)?.takeIf(fits)
                Plan.Ready(sized ?: plain)
            }

            is EditOp.Arrange -> {
                val set = op.set ?: live.sets.current
                if (set == live.sets.current && live.fullscreen != null) {
                    val ids = op.root.leaves()
                    val placing = op.moved != null || ids.any { it !in layout.ids }
                    if (placing && layout.ids.any { it != live.fullscreen && it !in ids }) {
                        return Plan.Refused("Exit full screen before placing an app in this set.")
                    }
                }
                live.arranged(set, op.root, op.new, op.ground, shape)
                    ?.let { doc -> if (op.visit && set != doc.sets.current) doc.visiting(set) else doc }
                    ?.let { doc ->
                        if (op.moved != null && op.from != null && op.from != set) doc.takenOut(op.moved, op.from) else doc
                    }?.let { Plan.Ready(it) } ?: Plan.Refused("That set isn't there anymore.")
            }

            is EditOp.TakeOut -> live.takenOut(op.pane, op.set)?.let { Plan.Ready(it) } ?: Plan.Refused("That's the only window here.")

            is EditOp.VisitSet -> when {
                op.set == live.sets.current -> Plan.Refused("That set is already on screen.")
                else -> live.visiting(op.set)?.let { Plan.Ready(it, step = false) }
                    ?: Plan.Refused("That set isn't there anymore.")
            }

            is EditOp.NewSet -> {
                val pane = Pane(live.paneIdFor(op.content), op.content)
                val own = live.allSets.firstOrNull { set -> set.members.singleOrNull()?.takeUnless { it.content == PaneContent.Empty }?.id == pane.id }
                when {
                    own == null -> {
                        val created = live.withSet(ScreenLayout.single(pane), pane.id, op.shown, op.before)
                            ?: return Plan.Refused("That set isn't there anymore.")
                        val placed = if (op.from == null) created else created.takenOut(pane.id, op.from)
                            ?: return Plan.Refused("That window isn't in this set.")
                        Plan.Ready(placed)
                    }
                    own.id == live.sets.current || !op.shown -> Plan.Refused("It already has a set of its own.")
                    else -> Plan.Ready(live.visiting(own.id)!!, step = false)
                }
            }

            is EditOp.CloseSet -> live.withoutSet(op.set)?.let { Plan.Ready(it) }
                ?: Plan.Refused("That's the only set.")

            is EditOp.MoveSet -> live.movingSet(op.set, op.to)?.let { Plan.Ready(it) }
                ?: Plan.Refused("That set isn't there anymore.")

            is EditOp.CloseApp ->
                if (live.openPanes.none { it.id == op.pane }) Plan.Refused("That app isn't open.")
                else Plan.Ready(live.closing(op.pane))

            is EditOp.AddPane -> addPane(op, live, profile, displays, fits)
            is EditOp.ClosePane -> ifPane(live, op.pane) {
                val doc = if (live.sets.others.isNotEmpty() && layout.content(op.pane) is PaneContent.App) {
                    // An app is one app: closed here it is closed in every set.
                    live.closing(op.pane)
                } else if (layout.panes.singleOrNull()?.id == op.pane) {
                    live.copy(layout = layout.withContent(op.pane, PaneContent.Empty))
                } else {
                    live.copy(
                        layout = layout.copy(
                            panes = layout.panes.filterNot { it.id == op.pane },
                        ).mapArrangements { it.without(op.pane) ?: it })
                }
                Plan.Ready(doc.copy(fullscreen = live.fullscreen?.takeIf { it != op.pane }))
            }

            is EditOp.MovePane -> when {
                op.pane == op.beside -> Plan.Refused("Choose another window to move it next to.")
                else -> ifPane(live, op.pane) {
                    ifPane(live, op.beside) {
                        val removed = layout.arrangementFor(shape).without(op.pane)
                        if (removed == null) {
                            Plan.Refused("That's the only window here.")
                        } else {
                            val moved = removed.withPaneBeside(op.beside, op.pane, op.side)
                            Plan.Ready(live.copy(layout = layout.withArrangementFor(shape, moved)))
                        }
                    }
                }
            }

            is EditOp.SwapPanes -> when {
                op.first == op.second -> Plan.Refused("Choose two different windows to swap.")
                else -> ifPane(live, op.first) {
                    ifPane(live, op.second) {
                        val swapped = layout.arrangementFor(shape).swapped(op.first, op.second)
                        Plan.Ready(live.copy(layout = layout.withArrangementFor(shape, swapped)))
                    }
                }
            }

            is EditOp.DockPane -> ifPane(live, op.pane) { dock(op, live, profile, fits) }
            is EditOp.Fullscreen -> ifPane(live, op.pane) { Plan.Ready(live.copy(fullscreen = op.pane)) }

            EditOp.ExitFullscreen ->
                if (live.fullscreen == null) Plan.Refused("No window is full screen.") else Plan.Ready(live.copy(fullscreen = null))

            is EditOp.SetDockPosition -> Plan.Ready(live.copy(rail = live.rail.copy(dock = op.position, autoDock = false)))

            EditOp.UseDefaultDock -> Plan.Ready(live.copy(rail = live.rail.copy(autoDock = true)))

            is EditOp.SetTheme -> Plan.Ready(live.copy(theme = op.theme))
            is EditOp.ReplaceScreen -> Plan.Ready(live.copy(layout = op.layout, fullscreen = null, sets = live.sets.copy(splits = emptyList())))

            EditOp.Reset -> Plan.Ready(defaults().copy(revision = live.revision))
            EditOp.Undo, is EditOp.RestoreRevision -> error("planned by ScreenEditor")
        }
    }

    private inline fun ifPane(live: ScreenDocument, pane: PaneId, then: () -> Plan): Plan =
        if (live.layout.content(pane) == null) Plan.Refused("That window isn't in this set.") else then()

    private fun dock(
        op: EditOp.DockPane,
        live: ScreenDocument,
        profile: DisplayProfile,
        fits: (ScreenDocument) -> Boolean,
    ): Plan {
        val layout = live.layout
        val shape = profile.shape
        if (layout.panes.size == 1) return Plan.Refused("That's the only window here.")
        if (layout.arrangementFor(shape).spans(op.pane, op.edge)) return Plan.Refused("That window is already at that edge.")
        val ways = layout.arrangementFor(shape).dockings(op.pane, op.edge)
            .map { live.copy(layout = layout.withArrangementFor(shape, it)) }
        // When none fits, the fit stage refuses the first and says why.
        return Plan.Ready(ways.firstOrNull(fits) ?: ways.first())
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
        if (op.beside != null && layout.content(op.beside) == null) return Plan.Refused("That window isn't in this set.")
        // An app can be a member of more than one set while sharing a single running task.
        val known = live.paneIdFor(op.content).takeIf { id -> id !in layout.ids && live.openPanes.any { it.id == id } }
        val id = known ?: live.freshId()
        if (layout.content(id) != null) return Plan.Refused("There's already a window with that id.")
        // Every arrangement the document has gets the pane, so each keeps every pane.
        val pane = Pane(id, op.content)
        val next = layout.copy(panes = layout.panes + pane).mapArrangements { it.withPaneBeside(op.beside, id, op.side) }
        // Shown one way up only, the other arrangement isn't tried by [fits], so it is made anew, as when windows are arranged by hand.
        val mixed = displays.map { it.shape == DisplayShape.PORTRAIT }.distinct().size > 1
        fun turnable(doc: ScreenDocument) = if (mixed) doc else doc.copy(layout = doc.layout.bothWays(profile.shape, live.sets.ground ?: op.beside))
        val asked = turnable(withPairing(live.copy(layout = next, fullscreen = null).rested(), profile, id))
        val most = displays.minOfOrNull { it.maxWindows } ?: profile.maxWindows
        if (layout.panes.size >= most) {
            val close = room.smallestFirst(live, profile).firstOrNull()?.let { " Close ${fit.label(it.content)} first." }
            return Plan.Ready(asked, noRoom = "A set holds at most $most windows." + close.orEmpty())
        }
        val askedFits = fits(asked)
        if (askedFits && (pane.content != PaneContent.Empty || room.holdsAnything(asked, id, displays))) {
            return Plan.Ready(asked)
        }
        val wanted = WindowRoom.Wanted(pane, op.beside, op.side)
        val placed = room.add(live, wanted, displays)?.let { doc -> turnable(doc.rested().let { withPairing(it, profile, id).takeIf(fits) ?: it }) }
        return when {
            placed != null && fits(placed) -> Plan.Ready(placed)
            askedFits -> Plan.Ready(asked)
            else -> Plan.Ready(asked, noRoom = noRoom(live, wanted, displays))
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
            val arrangement = current.layout.arrangementFor(shape).reweighted(splitPath, weights)
            current = current.copy(layout = current.layout.withArrangementFor(shape, arrangement))
        }
        return current
    }
}
