// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.edit

import dev.quantumbagel.autobahn.core.FakeClock
import dev.quantumbagel.autobahn.core.app
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.id
import dev.quantumbagel.autobahn.core.rowDoc
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.store.InMemoryScreenStore
import dev.quantumbagel.autobahn.core.tile
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** An app that cannot run here now keeps its window when a layout is brought back whole. */
class MissingAppTest {
    private val music = app("org.example.music", label = "Music")
    private var installed = true
    private var n = 0
    private val editor = ScreenEditor(
        store = InMemoryScreenStore(rowDoc(tile("clock"), tile("trip")), FakeClock()),
        registry = TileRegistry.builtIn(),
        clock = FakeClock(),
        activeProfile = { DisplayProfiles.TABLET },
        driving = DrivingCheck.UNRESTRICTED,
        capability = { c ->
            if (c is PaneContent.App && !installed) CapabilityVerdict.Unsupported("Music isn't installed.")
            else CapabilityVerdict.Supported
        },
    )

    private fun run(op: EditOp) = editor.submit(EditRequest("r${++n}", EditSource.TOUCH, editor.live.revision, op))
    private fun committed(op: EditOp) = run(op).let { assertTrue("$it", it is EditResult.Committed) }

    private fun musicSavedThenUninstalled() {
        committed(EditOp.ReplaceContent(id("b"), music))
        committed(EditOp.PinShortcut("org.example.music", "Music"))
        committed(EditOp.SaveAs("Weekend"))
        committed(EditOp.ReplaceContent(id("b"), tile("vehicle")))
        committed(EditOp.UnpinShortcut("app:org.example.music"))
        committed(EditOp.SaveAs("Work"))
        installed = false
    }

    @Test
    fun switchingUndoAndRestoreBringTheWindowBack() {
        musicSavedThenUninstalled()
        committed(EditOp.SwitchTo("Weekend"))
        assertEquals(music, editor.live.layout.content(id("b")))
        val weekend = editor.live.revision
        committed(EditOp.SwitchTo("Work"))
        committed(EditOp.Undo)
        assertEquals(music, editor.live.layout.content(id("b")))
        committed(EditOp.SwitchTo("Work"))
        committed(EditOp.RestoreRevision(weekend))
        assertEquals(music, editor.live.layout.content(id("b")))
    }

    @Test
    fun undoGoesPastAPinWhoseAppIsGone() {
        musicSavedThenUninstalled()
        repeat(2) { committed(EditOp.Undo) }
        assertEquals(listOf("org.example.music"), editor.live.rail.shortcuts.map { it.packageName })
    }

    @Test
    fun aBackupKeepsItAndPuttingTheAppSomewhereIsStillRefused() {
        installed = false
        val layout = editor.live.layout.withContent(id("a"), music)
        val plain = run(EditOp.ReplaceScreen(layout)) as EditResult.Rejected
        assertEquals(Stage.CAPABILITY, plain.stage)
        committed(EditOp.ReplaceScreen(layout, keepsMissingApps = true))
        assertEquals(music, editor.live.layout.content(id("a")))

        for (op in listOf(EditOp.ReplaceContent(id("b"), music), EditOp.AddPane(music), EditOp.PinShortcut("org.example.music", "Music"))) {
            committed(EditOp.ReplaceContent(id("a"), PaneContent.Empty))
            val r = run(op) as EditResult.Rejected
            assertEquals("Music isn't installed.", r.reason)
        }
    }

    @Test
    fun aTileThisBuildDoesNotKnowIsNotAnApp() {
        val unknown = editor.live.layout.withContent(id("a"), tile("headlines"))
        val r = run(EditOp.ReplaceScreen(unknown, keepsMissingApps = true)) as EditResult.Rejected
        assertEquals(Stage.CAPABILITY, r.stage)
    }
}
