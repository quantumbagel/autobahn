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
import dev.quantumbagel.autobahn.core.screen.ScreenLimits
import dev.quantumbagel.autobahn.core.screen.allSets
import dev.quantumbagel.autobahn.core.screen.isBare
import dev.quantumbagel.autobahn.core.screen.lastSet
import dev.quantumbagel.autobahn.core.screen.leaves
import dev.quantumbagel.autobahn.core.screen.openPanes
import dev.quantumbagel.autobahn.core.screen.paneIdFor

/**
 * What the document does not keep about each set of one display: who came first, and how wide a neighbour last was. A finger, the assistant and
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
            work = known.work,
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

/** The edit that a plain tap on an app, or asking for it, comes to. [outcome] says where it stands then; null when that is another set, or one of its own. */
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
        val all = rules.standing(set.layout.arrangementFor(profile.shape), set.ground, set.tucked.map { Tuck(it.ids, it.was.arrangementFor(profile.shape)) })
        val alone = doc.fullscreen?.takeIf { set.id == doc.sets.current && it in all.tree.leaves() && all.tree !is LayoutNode.Leaf } ?: return all
        // As if the others had been tucked. They are, once something is done with it.
        return rules.standing(LayoutNode.Leaf(alone), alone, all.tucked + Tuck(all.tree.leaves() - alone, all.tree))
    }

    /**
     * To [content] wherever it is: here, in the set that has it, or, if none has, beside what is here. Out of the edge, if it is tucked there.
     * Null: it is on screen.
     */
    fun going(doc: ScreenDocument, content: PaneContent, profile: DisplayProfile, memory: SetMemory): Going? {
        val id = doc.paneIdFor(content)
        if (id in doc.layout.ids) return null
        val there = doc.sets.others.filter { id in it.layout.ids }
        if (there.isNotEmpty()) return Going(EditOp.VisitSet((there.firstOrNull { it.id == doc.lastSet?.id } ?: there.first()).id))
        broughtBackElsewhere(doc, id, profile)?.let { return it }
        return seated(doc, content, profile, memory) ?: Going(EditOp.NewSet(content))
    }

    /**
     * To [content] as somebody asks for it by name. As [going], but into a window it can be used in ([Arranger.usable]): an app that would
     * have less beside the others gets a set of its own, and they stay as they are. One that has less already changes places with the largest
     * window there, if that is enough; in another set, once that is on screen and this is asked again. Null: it is on screen and can be used.
     */
    fun asked(doc: ScreenDocument, content: PaneContent, profile: DisplayProfile, memory: SetMemory): Going? {
        val id = doc.paneIdFor(content)
        val rules = rules(doc, profile)
        fun larger(now: Standing) = rules.enlarged(now, id)?.takeIf { rules.usable(it.next, id) }
        // Behind a window that has the display an app isn't looked at now.
        fun enough(set: AppSet) = standing(doc, set, rules, profile)?.let { id !in it.tree.leaves() || rules.usable(it, id) } != false
        val own = Going(EditOp.NewSet(content))
        val here = doc.allSets.first { it.id == doc.sets.current }
        if (id in here.layout.ids) {
            if (enough(here)) return null
            val seat = larger(memory.standing(here.id, standing(doc, here, rules, profile)!!)) ?: return own
            memory.remember(here.id, seat.next)
            return Going(arrange(doc, seat.next, emptyMap(), null), seat.outcome)
        }
        val there = doc.sets.others.filter { id in it.layout.ids }.sortedBy { it.id != doc.lastSet?.id }
        if (there.isNotEmpty()) {
            val set = there.firstOrNull(::enough) ?: there.firstOrNull { larger(standing(doc, it, rules, profile)!!) != null } ?: return own
            return Going(EditOp.VisitSet(set.id))
        }
        broughtBackElsewhere(doc, id, profile)?.let { return it }
        return seated(doc, content, profile, memory, asked = true)
            ?: if (doc.allSets.size < ScreenLimits.MAX_SETS) own else going(doc, content, profile, memory)
    }

    /** [content] in the set on screen, also when another set has it. With [asked] only into a window it can be used in. Null when nothing is open there, or there is no such room: it has a set of its own then. */
    fun seated(
        doc: ScreenDocument, content: PaneContent, profile: DisplayProfile, memory: SetMemory, asked: Boolean = false,
    ): Going? {
        val id = doc.paneIdFor(content)
        val here = doc.allSets.first { it.id == doc.sets.current }
        val rules = rules(doc, profile)
        val now = standing(doc, here, rules, profile) ?: return null
        val known = memory.standing(here.id, now)
        // From the edge it goes back to where it was.
        val back = if (tucked(here, id)) rules.broughtBack(known, id)?.takeIf { !asked || rules.usable(it, id) } else null
        val seat = back?.let { Seat(it, Outcome.Beside(rules.room.edge, known.tree.leaves())) }
            ?: (if (asked) rules.seatAsked(known, id) else rules.seat(known, id)) ?: return null
        memory.remember(here.id, seat.next)
        return Going(arrange(doc, seat.next, mapOf(id to content), null), seat.outcome)
    }

    /** To another set, where [id] is tucked, and it out of the edge there. Null when it is here, or tucked nowhere. */
    private fun broughtBackElsewhere(doc: ScreenDocument, id: PaneId, profile: DisplayProfile): Going? {
        if (doc.sets.tucked.any { id in it.ids }) return null
        val set = doc.sets.others.firstOrNull { tucked(it, id) } ?: return null
        val rules = rules(doc, profile)
        val back = standing(doc, set, rules, profile)?.let { rules.broughtBack(it, id) } ?: return null
        return Going(arrange(doc, back, emptyMap(), set.id).copy(visit = true))
    }

    private fun tucked(set: AppSet, id: PaneId) = set.tucked.any { id in it.ids }

    /** What [next] is as an edit of set [set], or of the one on screen. */
    fun arrange(doc: ScreenDocument, next: Standing, new: Map<PaneId, PaneContent>, set: Int?): EditOp.Arrange {
        val open = doc.openPanes.map { it.id }.toSet()
        return EditOp.Arrange(next.tree, new.filterKeys { it !in open }, next.ground, set, tuck = next.tucked.flatMap { it.ids })
    }
}
