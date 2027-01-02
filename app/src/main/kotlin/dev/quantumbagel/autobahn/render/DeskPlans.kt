// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.render

import dev.quantumbagel.autobahn.core.arrange.Arranger
import dev.quantumbagel.autobahn.core.arrange.SetMemory
import dev.quantumbagel.autobahn.core.arrange.SetPlans
import dev.quantumbagel.autobahn.core.arrange.Standing
import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.FitValidator
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.screen.AppSet
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.isBare
import dev.quantumbagel.autobahn.core.screen.lastSet
import dev.quantumbagel.autobahn.home.EditIntent

/** Translate the shared tap and placement rules into Home intents. */
class DeskPlans(solver: LayoutSolver, fit: FitValidator?) {
    private val plans = SetPlans(solver, fit)

    fun rules(doc: ScreenDocument, profile: DisplayProfile): Arranger = plans.rules(doc, profile)

    fun standing(doc: ScreenDocument, set: AppSet, rules: Arranger, profile: DisplayProfile): Standing? = plans.standing(doc, set, rules, profile)

    fun going(doc: ScreenDocument, content: PaneContent, profile: DisplayProfile, memory: SetMemory): EditIntent? =
        plans.going(doc, content, profile, memory)?.op?.intent(doc, content)

    /** Open takes people to a set they already have. Prefer here, then the one they just left. */
    internal fun existingSet(doc: ScreenDocument, pane: PaneId): Int? = when {
        !doc.layout.isBare && pane in doc.layout.ids -> doc.sets.current
        else -> doc.lastSet?.takeIf { pane in it.layout.ids }?.id
            ?: doc.sets.others.firstOrNull { pane in it.layout.ids }?.id
    }

    private fun EditOp.intent(doc: ScreenDocument, content: PaneContent): EditIntent = when (this) {
        is EditOp.VisitSet -> EditIntent.VisitSet(set)
        is EditOp.Arrange -> intent(doc)
        EditOp.ExitFullscreen -> EditIntent.ExitFullscreen
        is EditOp.NewSet -> EditIntent.NewSet(content)
        else -> error("Unexpected set plan: ${this::class.simpleName}")
    }

    fun arrange(doc: ScreenDocument, next: Standing, new: Map<PaneId, PaneContent>, set: Int?): EditIntent.Arrange =
        plans.arrange(doc, next, new, set).intent(doc)

    private fun EditOp.Arrange.intent(doc: ScreenDocument) = EditIntent.Arrange(root, new, ground, set, doc.revision, moved, from)
}
