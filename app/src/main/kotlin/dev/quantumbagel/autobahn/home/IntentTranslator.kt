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
        is EditIntent.DockPane -> EditOp.DockPane(intent.pane, intent.edge)
        is EditIntent.MinimizePane -> EditOp.MinimizePane(intent.pane)
        is EditIntent.RestorePane -> EditOp.RestorePane(intent.pane)
        is EditIntent.MoveDivider -> EditOp.ResizeDivider(intent.divider, intent.deltaDp)
        is EditIntent.BalanceDivider -> EditOp.BalanceDivider(intent.divider)
        is EditIntent.ClosePane -> EditOp.ClosePane(intent.pane)
        is EditIntent.Arrange -> EditOp.Arrange(intent.root, intent.new, intent.ground, intent.set)
        is EditIntent.VisitSet -> EditOp.VisitSet(intent.set)
        is EditIntent.NewSet -> EditOp.NewSet(intent.content, intent.shown)
        is EditIntent.CloseSet -> EditOp.CloseSet(intent.set)
        is EditIntent.MoveSet -> EditOp.MoveSet(intent.set, intent.to)
        is EditIntent.CloseApp -> EditOp.CloseApp(intent.pane)
        is EditIntent.TakeBack -> EditOp.RestoreRevision(intent.offer.before)
        EditIntent.AddWindow -> EditOp.AddPane(dev.quantumbagel.autobahn.core.screen.PaneContent.Empty)
        is EditIntent.Fullscreen -> EditOp.Fullscreen(intent.pane)
        EditIntent.ExitFullscreen -> EditOp.ExitFullscreen
        is EditIntent.Pin -> EditOp.PinShortcut(intent.packageName, intent.label)
        is EditIntent.Unpin -> EditOp.UnpinShortcut(intent.itemId)
        EditIntent.Undo -> EditOp.Undo
        EditIntent.Save -> EditOp.Save
        is EditIntent.SaveAs -> EditOp.SaveAs(intent.name)
        is EditIntent.SwitchTo -> EditOp.SwitchTo(intent.name)
        is EditIntent.UpdateScreen -> EditOp.SaveAs(intent.name)
        is EditIntent.RevertScreen -> EditOp.SwitchTo(intent.name)
        is EditIntent.RestoreSaved -> EditOp.PutNamedScreen(intent.name, intent.layout, replace = true)
        is EditIntent.RenameScreen -> EditOp.RenameScreen(intent.from, intent.to)
        is EditIntent.DeleteScreen -> EditOp.DeleteScreen(intent.name)
        EditIntent.Reset -> EditOp.Reset
        is EditIntent.SetTheme -> EditOp.SetTheme(intent.theme)
        is EditIntent.SetDock -> EditOp.SetDockPosition(intent.position)
        EditIntent.UseDefaultDock -> EditOp.UseDefaultDock
        is EditIntent.Resize -> EditOp.ResizeDivider(intent.divider, intent.deltaDp)
        is EditIntent.SetShapeArrangement -> EditOp.SetShapeArrangement(intent.shape, intent.root)
        is EditIntent.UseLayout -> EditOp.ReplaceScreen(intent.layout)
    }

    /**
     * Divider drags preview as temporary changes; everything else is saved when it commits. [source] is TOUCH for the
     * person's own taps and SYSTEM for what the app does on its own (restoring a car's preferences). An intent that names
     * the revision it was made on is judged on that one instead of [baseRevision].
     */
    fun request(intent: EditIntent, baseRevision: Long, source: EditSource = EditSource.TOUCH): EditRequest =
        EditRequest(
            newRequestId(), source, shownRevision(intent) ?: baseRevision, op(intent),
            temporary = intent is EditIntent.Resize,
            confirmed = (intent is EditIntent.DeleteScreen && intent.confirmed) || intent is EditIntent.RestoreSaved,
        )

    private fun shownRevision(intent: EditIntent): Long? = when (intent) {
        is EditIntent.MoveDivider -> intent.shownRevision
        is EditIntent.BalanceDivider -> intent.shownRevision
        is EditIntent.Arrange -> intent.shownRevision
        is EditIntent.TakeBack -> intent.offer.at
        else -> null
    }
}
