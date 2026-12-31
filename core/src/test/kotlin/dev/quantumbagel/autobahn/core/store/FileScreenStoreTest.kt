// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.store

import dev.quantumbagel.autobahn.core.FakeClock
import dev.quantumbagel.autobahn.core.app
import dev.quantumbagel.autobahn.core.edit.DrivingCheck
import dev.quantumbagel.autobahn.core.edit.UNRESTRICTED
import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.edit.EditRequest
import dev.quantumbagel.autobahn.core.edit.EditResult
import dev.quantumbagel.autobahn.core.edit.EditSource
import dev.quantumbagel.autobahn.core.edit.ScreenEditor
import dev.quantumbagel.autobahn.core.edit.Stage
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.id
import dev.quantumbagel.autobahn.core.pane
import dev.quantumbagel.autobahn.core.rowDoc
import dev.quantumbagel.autobahn.core.screen.DefaultScreens
import dev.quantumbagel.autobahn.core.screen.ThemeRef
import dev.quantumbagel.autobahn.core.tile
import dev.quantumbagel.autobahn.core.tile.TestTiles
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.Path

class FileScreenStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val clock = FakeClock()
    private val start = rowDoc(tile("clock"), tile("trip"))
    private val dir: Path by lazy { folder.root.toPath().resolve("Autobahn") }
    private var n = 0

    private fun open() = FileScreenStore.open(dir, clock) { start }

    private fun editor(store: ScreenStore) =
        ScreenEditor(store, TestTiles.registry(), clock, { DisplayProfiles.WIDE_CAR }, DrivingCheck.UNRESTRICTED)

    private fun ScreenEditor.run(op: EditOp): EditResult =
        submit(EditRequest("r${++n}", EditSource.TOUCH, live.revision, op))

    private fun main(): Path = dir.resolve(FileScreenStore.MAIN)

    @Test
    fun aFreshDirectoryGetsTheDefaultScreenOnDiskAndNoTemporaryFileStays() {
        val store = open()
        assertEquals(LoadReport.Fresh, store.loadReport)
        assertTrue(Files.exists(main()))
        editor(store).run(EditOp.SwapPanes(id("a"), id("b")))
        assertFalse(Files.exists(dir.resolve(FileScreenStore.TEMP)))
        assertTrue(Files.exists(dir.resolve(FileScreenStore.BACKUP)))
    }

    @Test
    fun theScreenUndoAndNamedScreensSurviveProcessDeath() {
        val first = editor(open())
        first.run(EditOp.SetTheme(ThemeRef(accent = "#224466")))
        first.run(EditOp.AddPane(tile("vehicle")))
        first.run(EditOp.SaveAs("Weekend"))
        val before = first.live

        // Drop every in-memory object; only the directory remains.
        val reopened = open()
        assertEquals(LoadReport.Loaded, reopened.loadReport)
        val second = editor(reopened)
        assertEquals(before, second.live)
        assertTrue(second.undoAvailable)
        assertEquals(listOf("Weekend"), second.namedScreens)
        second.run(EditOp.Undo)
        second.run(EditOp.Undo)

        assertEquals("#224466", second.live.theme.accent)
        assertEquals(2, second.live.layout.panes.size)
    }

    @Test
    fun aTruncatedFileIsKeptAsideAndTheLastGoodScreenComesFromTheBackup() {
        val e = editor(open())
        e.run(EditOp.SetTheme(ThemeRef(accent = "#111111")))
        e.run(EditOp.SetTheme(ThemeRef(accent = "#222222")))
        val bytes = Files.readAllBytes(main())
        val truncated = bytes.copyOf(bytes.size / 2)
        Files.write(main(), truncated)

        val store = open()
        val report = store.loadReport as LoadReport.Recovered
        assertTrue(report.problem, report.problem.contains("damaged"))
        assertTrue(report.recoveredFrom, report.recoveredFrom.contains("backup"))
        assertEquals("#111111", store.read().head.document.theme.accent)
        assertArrayEquals(truncated, Files.readAllBytes(report.keptAs!!))
        // The recovered state is written back, so the next open is clean.
        assertEquals(LoadReport.Loaded, open().loadReport)
    }

    @Test
    fun anUnreadableFileWithoutBackupFallsBackToTheDefaultAndSaysSo() {
        Files.createDirectories(dir)
        Files.write(main(), "{\"storeFormat\":1,\"history\":[{\"document\":{\"schemaVersion\":1".toByteArray())
        val store = open()
        val report = store.loadReport as LoadReport.Recovered
        assertEquals("the default layout", report.recoveredFrom)
        assertEquals(start, store.read().head.document)
        assertTrue(Files.exists(report.keptAs!!))
    }

    @Test
    fun aFileFromANewerAutobahnIsNotOverwritten() {
        Files.createDirectories(dir)
        val newer = "{\"storeFormat\":9,\"history\":[]}"
        Files.write(main(), newer.toByteArray())
        val report = open().loadReport as LoadReport.Recovered
        assertEquals("Your saved layouts are from a newer version of the app", report.problem)
        assertEquals(newer, String(Files.readAllBytes(report.keptAs!!)))
    }

    @Test
    fun aScreenFromANewerSchemaInsideTheFileIsReported() {
        open()
        val text = String(Files.readAllBytes(main())).replace("\"schemaVersion\":1", "\"schemaVersion\":4")
        Files.write(main(), text.toByteArray())
        val report = open().loadReport as LoadReport.Recovered
        assertEquals("Your saved layouts are from a newer version of the app", report.problem)
    }

    @Test
    fun aFailedWriteChangesNothingAndTheEditIsRejectedAtExecution() {
        val store = open()
        val e = editor(store)
        Files.createDirectories(dir.resolve(FileScreenStore.TEMP))
        val r = e.run(EditOp.SetTheme(ThemeRef(accent = "#333333"))) as EditResult.Rejected
        assertEquals(Stage.EXECUTION, r.stage)
        assertEquals(start, e.live)
        Files.delete(dir.resolve(FileScreenStore.TEMP))
        assertEquals(start, open().read().head.document)
    }

    @Test
    fun aMissingMainFileIsRecoveredFromTheBackup() {
        val e = editor(open())
        e.run(EditOp.Reset)
        Files.delete(main())
        val store = open()
        assertTrue(store.loadReport is LoadReport.Recovered)
        assertEquals(start, store.read().head.document)
        assertFalse(DefaultScreens.empty().sameContentAs(store.read().head.document))
    }

    /** Development builds wrote four of the windows, and the whole layout beside them. */
    @Test
    fun aLayoutOfMoreThanFourWindowsFromADevelopmentBuildOpensWhole() {
        val five = (1..5).map { "p$it" }
        fun layout(ids: List<String>, more: String = "") = """{"panes":${ids.map { """{"id":"$it","content":{"kind":"app","packageName":"com.example.$it","mode":"embedded"}}""" }},
            "wide":{"kind":"split","axis":"row","children":${ids.map { """{"kind":"pane","pane":"$it"}""" }}}$more}"""
        Files.createDirectories(dir)
        Files.write(main(), """{"storeFormat":1,"history":[{"document":{"schemaVersion":1,"revision":1,"layout":${layout(five.take(4), ""","whole":${layout(five)}""")},
            "rail":{"dock":"start","shortcuts":[],"autoDock":true}},"origin":"edit"}],"revisionFloor":65}""".toByteArray())
        assertEquals(five, open().read().head.document.layout.ids.map { it.value })
    }
}
