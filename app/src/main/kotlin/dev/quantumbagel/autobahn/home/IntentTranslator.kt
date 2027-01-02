// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.home

import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.edit.EditRequest
import dev.quantumbagel.autobahn.core.edit.EditSource

/**
 * Touch intent to [EditRequest]: one op each, source TOUCH, based on the live revision the UI was showing. Nothing
 * here decides whether the edit is allowed; that is the editor's pipeline.
 */
class IntentTranslator(private val newRequestId: () -> String) {

    fun op(intent: EditIntent): EditOp = when (intent) {
        is EditIntent.ChooseContent -> EditOp.ReplaceContent(intent.pane, intent.content)
        is EditIntent.SwapPanes -> EditOp.SwapPanes(intent.first, intent.second)
        is EditIntent.Arrange -> EditOp.Arrange(intent.root, intent.new, intent.ground, intent.set, intent.moved, intent.from, intent.visit)
        is EditIntent.TakeOut -> EditOp.TakeOut(intent.pane, intent.set)
        is EditIntent.VisitSet -> EditOp.VisitSet(intent.set)
        is EditIntent.NewSet -> EditOp.NewSet(intent.content, intent.shown, intent.from, intent.before)
        is EditIntent.CloseSet -> EditOp.CloseSet(intent.set)
        is EditIntent.MoveSet -> EditOp.MoveSet(intent.set, intent.to)
        is EditIntent.CloseApp -> EditOp.CloseApp(intent.pane)
        is EditIntent.TakeBack -> EditOp.RestoreRevision(intent.offer.before)
        EditIntent.AddWindow -> EditOp.AddPane(dev.quantumbagel.autobahn.core.screen.PaneContent.Empty)
        is EditIntent.Fullscreen -> EditOp.Fullscreen(intent.pane)
        EditIntent.ExitFullscreen -> EditOp.ExitFullscreen
        EditIntent.Undo, is EditIntent.UndoNotice -> EditOp.Undo
        EditIntent.Reset -> EditOp.Reset
        is EditIntent.SetTheme -> EditOp.SetTheme(intent.theme)
        is EditIntent.SetDock -> EditOp.SetDockPosition(intent.position)
        EditIntent.UseDefaultDock -> EditOp.UseDefaultDock
        is EditIntent.UseLayout -> EditOp.ReplaceScreen(intent.layout)
    }

    /**
     * [source] is TOUCH for the
     * person's own taps and SYSTEM for what the app does on its own (restoring a car's preferences). An intent that names
     * the revision it was made on is judged on that one instead of [baseRevision].
     */
    fun request(intent: EditIntent, baseRevision: Long, source: EditSource = EditSource.TOUCH): EditRequest =
        EditRequest(newRequestId(), source, shownRevision(intent) ?: baseRevision, op(intent))

    private fun shownRevision(intent: EditIntent): Long? = when (intent) {
        is EditIntent.Arrange -> intent.shownRevision
        is EditIntent.NewSet -> intent.shownRevision
        is EditIntent.CloseSet -> intent.shownRevision
        is EditIntent.MoveSet -> intent.shownRevision
        is EditIntent.CloseApp -> intent.shownRevision
        is EditIntent.TakeOut -> intent.shownRevision
        is EditIntent.TakeBack -> intent.offer.at
        is EditIntent.UndoNotice -> intent.revision
        else -> null
    }
}
