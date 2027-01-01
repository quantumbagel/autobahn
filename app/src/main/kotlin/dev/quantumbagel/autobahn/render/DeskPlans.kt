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
import dev.quantumbagel.autobahn.home.EditIntent

/** [SetPlans], which the assistant and automations go by too, as the intents of a hand. */
class DeskPlans(solver: LayoutSolver, fit: FitValidator?) {
    private val plans = SetPlans(solver, fit)

    fun rules(doc: ScreenDocument, profile: DisplayProfile): Arranger = plans.rules(doc, profile)

    fun standing(doc: ScreenDocument, set: AppSet, rules: Arranger, profile: DisplayProfile): Standing? = plans.standing(doc, set, rules, profile)

    fun going(doc: ScreenDocument, content: PaneContent, profile: DisplayProfile, memory: SetMemory): EditIntent? =
        plans.going(doc, content, profile, memory)?.op?.intent(doc, content)

    fun asked(doc: ScreenDocument, content: PaneContent, profile: DisplayProfile, memory: SetMemory): EditIntent? =
        plans.asked(doc, content, profile, memory)?.op?.intent(doc, content)

    private fun EditOp.intent(doc: ScreenDocument, content: PaneContent): EditIntent = when (this) {
        is EditOp.VisitSet -> EditIntent.VisitSet(set)
        is EditOp.Arrange -> intent(doc)
        else -> EditIntent.NewSet(content)
    }

    fun arrange(doc: ScreenDocument, next: Standing, new: Map<PaneId, PaneContent>, set: Int?): EditIntent.Arrange =
        plans.arrange(doc, next, new, set).intent(doc)

    private fun EditOp.Arrange.intent(doc: ScreenDocument) = EditIntent.Arrange(root, new, ground, set, doc.revision, tuck, moved, from, visit)
}
