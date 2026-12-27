// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.home

import dev.quantumbagel.autobahn.core.edit.CapabilityVerdict
import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.edit.EditResult
import dev.quantumbagel.autobahn.core.edit.EditSource
import dev.quantumbagel.autobahn.core.edit.Stage
import dev.quantumbagel.autobahn.core.geometry.DividerRef
import dev.quantumbagel.autobahn.core.importer.InstalledApps
import dev.quantumbagel.autobahn.core.screen.ComponentRef
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.ProblemCode
import dev.quantumbagel.autobahn.core.screen.ScreenProblem
import dev.quantumbagel.autobahn.core.screen.Side
import dev.quantumbagel.autobahn.core.screen.ThemeRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslationAndPresentationTest {
    private val p1 = PaneId("p1")
    private val p2 = PaneId("p2")

    @Test
    fun eachEditIntentBecomesExactlyOneTouchRequestOnTheShownRevision() {
        var n = 0
        val t = IntentTranslator { "id${++n}" }
        val ref = DividerRef(listOf(0), 1)
        val cases = listOf(
            EditIntent.ChooseContent(p1, PaneContent.Empty) to EditOp.ReplaceContent(p1, PaneContent.Empty),
            EditIntent.SwapPanes(p1, p2) to EditOp.SwapPanes(p1, p2),
            EditIntent.ClosePane(p2) to EditOp.ClosePane(p2),
            EditIntent.Fullscreen(p1) to EditOp.Fullscreen(p1),
            EditIntent.ExitFullscreen to EditOp.ExitFullscreen,
            EditIntent.Pin("com.example.music", "Music") to EditOp.PinShortcut("com.example.music", "Music"),
            EditIntent.Unpin("app:com.example.music") to EditOp.UnpinShortcut("app:com.example.music"),
            EditIntent.Undo to EditOp.Undo,
            EditIntent.Save to EditOp.Save,
            EditIntent.SaveAs("Weekend") to EditOp.SaveAs("Weekend"),
            EditIntent.SwitchTo("Weekend") to EditOp.SwitchTo("Weekend"),
            EditIntent.Reset to EditOp.Reset,
            EditIntent.SetTheme(ThemeRef(textScale = 1.3)) to EditOp.SetTheme(ThemeRef(textScale = 1.3)),
            EditIntent.SetDock(DockPosition.BOTTOM) to EditOp.SetDockPosition(DockPosition.BOTTOM),
            EditIntent.Resize(ref, 12.5) to EditOp.ResizeDivider(ref, 12.5),
            EditIntent.DockPane(p1, Side.END) to EditOp.DockPane(p1, Side.END),
            EditIntent.MinimizePane(p1) to EditOp.MinimizePane(p1),
            EditIntent.RestorePane(p1) to EditOp.RestorePane(p1),
            EditIntent.MoveDivider(ref, 12.5, shownRevision = 42) to EditOp.ResizeDivider(ref, 12.5),
            EditIntent.BalanceDivider(ref, shownRevision = 42) to EditOp.BalanceDivider(ref),
        )
        cases.forEachIndexed { i, (intent, op) ->
            val request = t.request(intent, baseRevision = 42)
            assertEquals(op, request.op)
            assertEquals("id${i + 1}", request.requestId)
            assertEquals(EditSource.TOUCH, request.source)
            assertEquals(42L, request.baseRevision)
            assertEquals("only a drag is temporary: $intent", intent is EditIntent.Resize, request.temporary)
        }
    }

    @Test
    fun aDividerIsJudgedOnTheRevisionThePersonSaw() {
        val t = IntentTranslator { "id" }
        val ref = DividerRef(emptyList(), 0)
        assertEquals(7L, t.request(EditIntent.MoveDivider(ref, 1.0, shownRevision = 7), baseRevision = 42).baseRevision)
        assertEquals(7L, t.request(EditIntent.BalanceDivider(ref, shownRevision = 7), baseRevision = 42).baseRevision)
    }

    @Test
    fun rejectionsKeepTheStagesSentenceAndNameTheDisplay() {
        val fit = EditResult.Rejected(
            "r", Stage.FIT, "Counter (pane p2) would be 100 × 90 dp on Compact car (800 × 480 dp); …",
            listOf(ScreenProblem(ProblemCode.TOO_SMALL, "Counter (pane p2) would be …", p2, "Compact car")),
        )
        val notice = RejectionPresenter.present(7, fit)
        assertEquals(Notice(7, NoticeKind.REJECTED_FIT, "Compact car", fit.reason), notice)
        assertFalse(notice.offerUndo)

        val expected = mapOf(
            Stage.REQUEST to NoticeKind.REJECTED_REQUEST,
            Stage.CAPABILITY to NoticeKind.REJECTED_CAPABILITY,
            Stage.DRIVING to NoticeKind.REJECTED_DRIVING,
            Stage.REVISION to NoticeKind.REJECTED_REVISION,
            Stage.EXECUTION to NoticeKind.SAVE_FAILED,
        )
        expected.forEach { (stage, kind) ->
            val n = RejectionPresenter.present(1, EditResult.Rejected("r", stage, "Because."))
            assertEquals(kind, n.kind)
            assertEquals("Because.", n.detail)
            assertNull(n.subject)
        }
    }

    @Test
    fun capabilityAllowsTilesAndInstalledShortcutsOnly() {
        val check = AppCapabilityCheck(InstalledApps { it == "com.example.music" }, FakeMessages)
        assertEquals(CapabilityVerdict.Supported, check.check(PaneContent.Tile("clock")))
        assertEquals(CapabilityVerdict.Supported, check.check(PaneContent.Empty))
        assertEquals(
            CapabilityVerdict.Supported,
            check.check(PaneContent.App("com.example.music", HostingMode.SHORTCUT)),
        )
        assertEquals(
            CapabilityVerdict.Unsupported("Gone is not installed"),
            check.check(PaneContent.App("com.example.gone", HostingMode.SHORTCUT, "Gone")),
        )
        HostingMode.entries.filter { it != HostingMode.SHORTCUT && it != HostingMode.EMBEDDED }.forEach { mode ->
            val v = check.check(PaneContent.App("com.example.music", mode, "Music"))
            assertEquals(CapabilityVerdict.Unsupported("Music in a pane arrives later"), v)
        }
        // Running in the pane: only with App windows on.
        assertEquals(
            CapabilityVerdict.Unsupported("Music needs App windows"),
            check.check(PaneContent.App("com.example.music", HostingMode.EMBEDDED, "Music")),
        )
        val on = AppCapabilityCheck(InstalledApps { it == "com.example.music" }, FakeMessages) { true }
        assertEquals(CapabilityVerdict.Supported, on.check(PaneContent.App("com.example.music", HostingMode.EMBEDDED)))
        assertTrue(check.check(PaneContent.Widget(ComponentRef("a.b", "a.b.W"))) is CapabilityVerdict.Unsupported)
    }
}
