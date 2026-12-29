// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.render

import dev.quantumbagel.autobahn.core.arrange.ArrangeRooms
import dev.quantumbagel.autobahn.core.arrange.Arranger
import dev.quantumbagel.autobahn.core.arrange.Standing
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.FitValidator
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.geometry.PaneMinimums
import dev.quantumbagel.autobahn.core.screen.AppSet
import dev.quantumbagel.autobahn.core.screen.DpSize
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.allSets
import dev.quantumbagel.autobahn.core.screen.isBare
import dev.quantumbagel.autobahn.core.screen.lastSet
import dev.quantumbagel.autobahn.core.screen.leaves
import dev.quantumbagel.autobahn.core.screen.openPanes
import dev.quantumbagel.autobahn.core.screen.paneIdFor
import dev.quantumbagel.autobahn.home.EditIntent

/** A document as `:core`'s rules for windows see it, on one display, and what a plain tap on an app comes to. */
class DeskPlans(private val solver: LayoutSolver, private val fit: FitValidator?) {
    fun rules(doc: ScreenDocument, profile: DisplayProfile): Arranger {
        val solved = solver.solve(doc, profile)
        val open = doc.openPanes.associate { it.id to it.content }
        return Arranger(ArrangeRooms.of(profile, solved.rail.dock, solved.contentDp)) { id -> least(open[id], doc) }
    }

    /** Every window is an app's, or one of ours that needs more. */
    private fun least(content: PaneContent?, doc: ScreenDocument): DpSize {
        val app = PaneMinimums.APP
        val own = content?.let { fit?.minimumFor(it, doc.theme) } ?: return app
        return DpSize(maxOf(app.width, own.width), maxOf(app.height, own.height))
    }

    /** The windows of [set], or null when nothing is open there. One that was asked for alone has the display, and the edge brings the others back. */
    fun standing(doc: ScreenDocument, set: AppSet, rules: Arranger, profile: DisplayProfile): Standing? {
        if (set.layout.isBare) return null
        // The latest is what the edge brings back, so what rests goes last.
        val resting = doc.sets.resting.map { it.id }
        val all = rules.standing(set.layout.arrangementFor(profile.shape), set.ground, doc.openPanes.map { it.id }.filter { it !in resting } + resting)
        val alone = doc.fullscreen?.takeIf { set.id == doc.sets.current && it in all.tree.leaves() && all.tree !is LayoutNode.Leaf } ?: return all
        return rules.standing(LayoutNode.Leaf(alone), alone, all.open).copy(back = rules.without(all, alone)?.tree)
    }

    /** To [content] wherever it is: here, in the set that has it, or, if none has, beside what is here. Null: it is on screen. */
    fun going(doc: ScreenDocument, content: PaneContent, profile: DisplayProfile, memory: DeskMemory): EditIntent? {
        val id = doc.paneIdFor(content)
        if (id in doc.layout.ids && !doc.layout.isMinimized(id)) return null
        val there = doc.sets.others.filter { id in it.layout.ids }
        if (there.isNotEmpty()) return EditIntent.VisitSet((there.firstOrNull { it.id == doc.lastSet?.id } ?: there.first()).id)
        val here = doc.allSets.first { it.id == doc.sets.current }
        val rules = rules(doc, profile)
        val now = standing(doc, here, rules, profile) ?: return EditIntent.NewSet(content)
        val seat = rules.seat(memory.standing(here.id, now), id)
        memory.remember(here.id, seat.next)
        return arrange(doc, seat.next, mapOf(id to content), null)
    }

    /** What [next] is as an edit of set [set], or of the one on screen. */
    fun arrange(doc: ScreenDocument, next: Standing, new: Map<PaneId, PaneContent>, set: Int?): EditIntent.Arrange {
        val open = doc.openPanes.map { it.id }.toSet()
        return EditIntent.Arrange(next.tree, new.filterKeys { it !in open }, next.ground, set, doc.revision)
    }
}
