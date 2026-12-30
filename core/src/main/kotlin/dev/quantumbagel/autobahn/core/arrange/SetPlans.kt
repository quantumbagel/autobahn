// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.arrange

import dev.quantumbagel.autobahn.core.edit.EditOp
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

/**
 * What the document does not keep about each set of one display: who came first, and what the edge brings back. A finger, the assistant and
 * a key all put an app at the same place because they share it. Any thread.
 */
open class SetMemory {
    private val sets = HashMap<Int, Standing>()

    /** [now], the set [id] as the document has it, with what is remembered of it. */
    @Synchronized
    fun standing(id: Int, now: Standing): Standing {
        val known = sets[id]
        val ids = now.tree.leaves()
        val next = if (known == null) now else now.copy(
            work = known.work, back = (known.back ?: now.back)?.takeIf { b -> b.leaves().all { it in now.open && it !in ids } },
            order = known.order.filter { it in ids } + ids.filter { it !in known.order },
        )
        sets[id] = next
        return next
    }

    @Synchronized
    fun remember(id: Int, standing: Standing) {
        sets[id] = standing
    }

    @Synchronized
    fun forget(others: Collection<Int>) {
        sets.keys.retainAll(others.toSet())
    }
}

/** The edit that a plain tap on an app comes to. [outcome] says where it stands then; null when that is another set, or one of its own. */
class Going(val op: EditOp, val outcome: Outcome? = null)

/** A document as the rules for windows see it, on one display, and what a plain tap on an app comes to. */
class SetPlans(private val solver: LayoutSolver, private val fit: FitValidator?) {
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
    fun going(doc: ScreenDocument, content: PaneContent, profile: DisplayProfile, memory: SetMemory): Going? {
        val id = doc.paneIdFor(content)
        if (id in doc.layout.ids && !doc.layout.isMinimized(id)) return null
        val there = doc.sets.others.filter { id in it.layout.ids }
        if (there.isNotEmpty()) return Going(EditOp.VisitSet((there.firstOrNull { it.id == doc.lastSet?.id } ?: there.first()).id))
        return seated(doc, content, profile, memory) ?: Going(EditOp.NewSet(content))
    }

    /** [content] in the set on screen, also when another set has it. Null when nothing is open there: it has a set of its own then. */
    fun seated(doc: ScreenDocument, content: PaneContent, profile: DisplayProfile, memory: SetMemory): Going? {
        val id = doc.paneIdFor(content)
        val here = doc.allSets.first { it.id == doc.sets.current }
        val rules = rules(doc, profile)
        val now = standing(doc, here, rules, profile) ?: return null
        val seat = rules.seat(memory.standing(here.id, now), id)
        memory.remember(here.id, seat.next)
        return Going(arrange(doc, seat.next, mapOf(id to content), null), seat.outcome)
    }

    /** What [next] is as an edit of set [set], or of the one on screen. */
    fun arrange(doc: ScreenDocument, next: Standing, new: Map<PaneId, PaneContent>, set: Int?): EditOp.Arrange {
        val open = doc.openPanes.map { it.id }.toSet()
        return EditOp.Arrange(next.tree, new.filterKeys { it !in open }, next.ground, set)
    }
}
