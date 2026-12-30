// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.store

import dev.quantumbagel.autobahn.core.FakeClock
import dev.quantumbagel.autobahn.core.app
import dev.quantumbagel.autobahn.core.edit.ANY
import dev.quantumbagel.autobahn.core.edit.CapabilityCheck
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
import dev.quantumbagel.autobahn.core.leaf
import dev.quantumbagel.autobahn.core.pane
import dev.quantumbagel.autobahn.core.rowDoc
import dev.quantumbagel.autobahn.core.screen.DefaultScreens
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import dev.quantumbagel.autobahn.core.screen.ThemeRef
import dev.quantumbagel.autobahn.core.screen.allSets
import dev.quantumbagel.autobahn.core.screen.isBare
import dev.quantumbagel.autobahn.core.screen.lastSet
import dev.quantumbagel.autobahn.core.screen.openPanes
import dev.quantumbagel.autobahn.core.tile
import dev.quantumbagel.autobahn.core.tile.TestTiles
import dev.quantumbagel.autobahn.core.tile.TileRegistry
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

    private fun open() = FileScreenStore.open(dir, clock, TestTiles.registry()) { start }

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

    /** A history of [layouts] as a build that still had widgets wrote it, each a step from the one before, and the layouts saved as [named]. */
    private fun fromBeforeWidgetsWent(layouts: List<String>, named: Map<String, String>): FileScreenStore {
        val history = layouts.mapIndexed { i, layout ->
            val undo = if (i == 0) "" else ""","undoTarget":$i,"undoSteps":$i"""
            """{"document":{"schemaVersion":1,"revision":${i + 1},$layout,"rail":{"dock":"start","autoDock":true}},"origin":"edit"$undo}"""
        }
        val saved = named.map { (name, layout) -> """{"name":"$name",$layout}""" }
        Files.createDirectories(dir)
        Files.write(main(), """{"storeFormat":1,"history":$history,"named":$saved}""".toByteArray())
        return FileScreenStore.open(dir, clock) { start }.also { assertEquals(LoadReport.Loaded, it.loadReport) }
    }

    private fun widget(id: String, tile: String) = """{"id":"$id","content":{"kind":"tile","tileId":"$tile","config":{"reading":"speed"}}}"""
    private fun appPane(id: String) = """{"id":"$id","content":{"kind":"app","packageName":"com.example.$id","mode":"embedded"}}"""
    private fun layoutOf(vararg panes: String, more: String = ""): String {
        val leaves = panes.map { """{"kind":"pane","pane":${it.substringAfter("\"id\":").substringBefore(",")}}""" }
        val root = leaves.singleOrNull() ?: """{"kind":"split","axis":"row","children":$leaves}"""
        return """"layout":{"panes":${panes.toList()},"wide":$root,"portrait":$root$more}"""
    }

    @Test
    fun widgetsAreLeftOutOfWhatWasStoredAndTheAppsBesideThemStay() {
        val rest = ""","sets":{"at":1,"previous":2,"ground":"clock","others":[
            {"id":2,${layoutOf(widget("speed", "vehicle"))}},
            {"id":3,${layoutOf(widget("time", "clock"), appPane("music"), more = ""","minimized":"music"""")}}],
            "resting":[${appPane("mail")}]}"""
        val store = fromBeforeWidgetsWent(
            listOf(layoutOf(appPane("clock")) + rest, layoutOf(appPane("clock"), widget("trip", "trip")) + rest + ""","fullscreen":"trip""""),
            mapOf("Drive" to layoutOf(widget("p1", "places"), appPane("maps")), "Numbers" to layoutOf(widget("p1", "vehicle"))),
        )
        val live = store.read().head.document
        assertEquals("the app has the whole room", ScreenLayout(listOf(pane("clock", app("com.example.clock"))), leaf("clock"), portrait = leaf("clock")), live.layout)
        assertEquals("the set that held only a widget is gone", listOf(1, 3), live.allSets.map { it.id })
        assertEquals("one that was put away is all there is in its set now", listOf(id("music")), live.lastSet!!.layout.shownPanes.map { it.id })
        assertEquals(setOf("clock", "music", "mail"), live.openPanes.map { it.id.value }.toSet())
        assertEquals("nothing is full screen", null, live.fullscreen)
        assertFalse("opening Trip is no step any more, so there is none to take back", store.read().undoAvailable)
        assertEquals(listOf("Drive"), store.read().named.map { it.name })

        val e = ScreenEditor(store, TileRegistry.EMPTY, clock, { DisplayProfiles.WIDE_CAR }, DrivingCheck.UNRESTRICTED, CapabilityCheck.ANY)
        assertTrue(e.run(EditOp.SwitchTo("Drive")) is EditResult.Committed)
        assertEquals(listOf(app("com.example.maps")), e.live.layout.panes.map { it.content })
        assertEquals("written without them it opens the same", e.live, FileScreenStore.open(dir, clock) { start }.read().head.document)
    }

    @Test
    fun aStoredScreenOfNothingButWidgetsOpensWithNothingOpen() {
        val only = layoutOf(widget("p1", "clock"), widget("p2", "trip"))
        val store = fromBeforeWidgetsWent(listOf("""$only,"activeScreen":"Numbers""""), mapOf("Numbers" to only))
        val live = store.read().head.document
        assertTrue(live.layout.isBare)
        assertEquals(1, live.allSets.size)
        assertEquals(null, live.activeScreen)
        assertTrue(store.read().named.isEmpty())
    }
}
