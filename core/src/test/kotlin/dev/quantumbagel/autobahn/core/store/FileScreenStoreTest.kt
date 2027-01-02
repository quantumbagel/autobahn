// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.store

import dev.quantumbagel.autobahn.core.FakeClock
import dev.quantumbagel.autobahn.core.Parsed
import dev.quantumbagel.autobahn.core.app
import dev.quantumbagel.autobahn.core.edit.ANY
import dev.quantumbagel.autobahn.core.edit.CapabilityCheck
import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.edit.EditRequest
import dev.quantumbagel.autobahn.core.edit.EditResult
import dev.quantumbagel.autobahn.core.edit.EditSource
import dev.quantumbagel.autobahn.core.edit.ScreenEditor
import dev.quantumbagel.autobahn.core.edit.Stage
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.id
import dev.quantumbagel.autobahn.core.rowDoc
import dev.quantumbagel.autobahn.core.screen.DefaultScreens
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.ScreenCodec
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import dev.quantumbagel.autobahn.core.screen.ThemeRef
import dev.quantumbagel.autobahn.core.screen.Pane
import dev.quantumbagel.autobahn.core.screen.SetShelf
import dev.quantumbagel.autobahn.core.screen.Tucked
import dev.quantumbagel.autobahn.core.screen.allSets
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
        ScreenEditor(store, TestTiles.registry(), clock, { DisplayProfiles.WIDE_CAR })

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
    fun theScreenAndUndoSurviveProcessDeath() {
        val first = editor(open())
        first.run(EditOp.SetTheme(ThemeRef(textScale = 1.3)))
        first.run(EditOp.AddPane(tile("vehicle")))
        val before = first.live

        // Drop every in-memory object; only the directory remains.
        val reopened = open()
        assertEquals(LoadReport.Loaded, reopened.loadReport)
        val second = editor(reopened)
        assertEquals(before, second.live)
        assertTrue(second.undoAvailable)
        second.run(EditOp.Undo)

        assertEquals(1.3, second.live.theme.textScale, 0.0)
        assertEquals(2, second.live.layout.panes.size)
    }

    /** Until 31 December 2026 a file could also hold layouts under names, and say which of them was on screen. */
    @Test
    fun aFileWithSavedLayoutsOpensWithItsSetsAndWithoutTheNames() {
        val e = editor(open())
        e.run(EditOp.NewSet(tile("media")))
        e.run(EditOp.AddPane(tile("vehicle"), beside = e.live.layout.ids.single()))
        val written = String(Files.readAllBytes(main()))
        val layout = ScreenCodec.json.encodeToString(ScreenLayout.serializer(), e.live.layout)
        val old = written.replaceFirst("{", "{\"named\":[{\"name\":\"Weekend\",\"layout\":$layout}],")
            .replace("\"schemaVersion\":1", "\"schemaVersion\":1,\"activeScreen\":\"Weekend\"")
        Files.write(main(), old.toByteArray())

        val store = open()
        assertEquals(LoadReport.Loaded, store.loadReport)
        val again = editor(store)
        assertEquals(e.live, again.live)
        assertEquals(2, again.live.allSets.size)
        assertTrue(again.run(EditOp.Undo) is EditResult.Committed)
        assertFalse("Weekend" in String(Files.readAllBytes(main())))
        assertEquals(again.live, editor(open()).live)
    }

    /** 0.1.0-rc1 knew nothing tucked: an app that was put away was open in no set. */
    @Test
    fun aFileOfTheFirstReleaseOpensWithEverythingInIt() {
        fun editor(store: ScreenStore) = ScreenEditor(store, TestTiles.registry(), clock, { DisplayProfiles.WIDE_CAR }, capability = CapabilityCheck.ANY)
        val e = editor(open())
        e.run(EditOp.AddPane(app("com.example.maps")))
        e.run(EditOp.NewSet(app("com.example.music")))
        e.run(EditOp.AddPane(app("com.example.mail"), beside = e.live.layout.ids.single()))
        e.run(EditOp.Arrange(LayoutNode.Leaf(e.live.layout.ids.first())))
        val written = String(Files.readAllBytes(main()))
        val old = Regex(",?\"tucked\":\\[]").replace(written, "")
        assertTrue("tucked" in written && "tucked" !in old)
        Files.write(main(), old.toByteArray())

        val store = open()
        assertEquals(LoadReport.Loaded, store.loadReport)
        val again = editor(store)
        assertEquals(e.live, again.live)
        assertEquals(listOf(app("com.example.mail")), again.live.sets.resting.map { it.content })
        assertEquals(2, again.live.allSets.size)
        assertTrue("and its Undo", again.run(EditOp.Undo) is EditResult.Committed)
        assertEquals(2, again.live.layout.panes.size)
    }

    @Test
    fun aLegacyWindowNoLongerHidesItsSetOrLeavesAnInvisibleMember() {
        val pair = rowDoc(app("com.example.maps"), app("com.example.music"))
        val screen = pair.layout
        val player = screen.panes.last()
        val hidden = pair.copy(layout = ScreenLayout.single(screen.panes.first()),
            sets = SetShelf(tucked = listOf(Tucked(listOf(player.id), screen))))
        val upgraded = (ScreenCodec.decode(ScreenCodec.encode(hidden)) as Parsed.Ok).value
        assertEquals(listOf(screen.panes.first()), upgraded.allSets.single().members)
        assertEquals(listOf(player), upgraded.sets.resting)
        val other = Pane(dev.quantumbagel.autobahn.core.screen.PaneId("other"), app("com.example.mail"))
        val covered = pair.copy(layout = ScreenLayout.single(other),
            sets = SetShelf(tucked = listOf(Tucked(screen.ids, screen, screen.ids.first(), player.id))))
        val legacy = ScreenCodec.encode(covered).replace("\"id\":\"other\"", "\"id\":\"other\",\"untilPutAway\":true")
        assertTrue("untilPutAway" in legacy)
        val recovered = (ScreenCodec.decode(legacy) as Parsed.Ok).value
        assertEquals(screen, recovered.layout)
        assertEquals(player.id, recovered.fullscreen)
        assertEquals(listOf(other), recovered.sets.resting)
    }

    @Test
    fun aTruncatedFileIsKeptAsideAndTheLastGoodScreenComesFromTheBackup() {
        val e = editor(open())
        e.run(EditOp.SetTheme(ThemeRef(textScale = 1.15)))
        e.run(EditOp.SetTheme(ThemeRef(textScale = 1.3)))
        val bytes = Files.readAllBytes(main())
        val truncated = bytes.copyOf(bytes.size / 2)
        Files.write(main(), truncated)

        // A look at it finds the same screen, and leaves the repair and its report to whoever opens it.
        assertEquals(1.15, FileScreenStore.peek(dir)!!.theme.textScale, 0.0)
        assertArrayEquals(truncated, Files.readAllBytes(main()))

        val store = open()
        val report = store.loadReport as LoadReport.Recovered
        assertTrue(report.problem, report.problem.contains("damaged"))
        assertTrue(report.recoveredFrom, report.recoveredFrom.contains("backup"))
        assertEquals(1.15, store.read().head.document.theme.textScale, 0.0)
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
        assertEquals("Your saved windows are from a newer version of the app", report.problem)
        assertEquals(newer, String(Files.readAllBytes(report.keptAs!!)))
    }

    @Test
    fun aScreenFromANewerSchemaInsideTheFileIsReported() {
        open()
        val text = String(Files.readAllBytes(main())).replace("\"schemaVersion\":1", "\"schemaVersion\":4")
        Files.write(main(), text.toByteArray())
        val report = open().loadReport as LoadReport.Recovered
        assertEquals("Your saved windows are from a newer version of the app", report.problem)
    }

    @Test
    fun aFailedWriteChangesNothingAndTheEditIsRejectedAtExecution() {
        val store = open()
        val e = editor(store)
        Files.createDirectories(dir.resolve(FileScreenStore.TEMP))
        val r = e.run(EditOp.SetTheme(ThemeRef(textScale = 1.5))) as EditResult.Rejected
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
}
