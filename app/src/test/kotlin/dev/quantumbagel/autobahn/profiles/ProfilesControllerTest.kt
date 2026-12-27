// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.profiles

import dev.quantumbagel.autobahn.carlink.CarPreferences
import dev.quantumbagel.autobahn.carlink.InMemoryCarPreferenceStore
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.geometry.FitValidator
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.importer.InstalledApps
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.home.AppCapabilityCheck
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.FakeMessages
import dev.quantumbagel.autobahn.home.HomeFixture
import dev.quantumbagel.autobahn.talk.SyntheticDrives
import dev.quantumbagel.autobahn.vehicle.automation.StoreFiles
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import dev.quantumbagel.autobahn.vehicle.replay.TimelinePlayer
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.nio.file.Path

class ProfilesControllerTest {
    @get:Rule
    val folder = TemporaryFolder()

    /** False: nothing can be written, as with full storage. */
    private var storage = true
    private val files = object : StoreFiles by StoreFiles.SYSTEM {
        override fun writeSynced(path: Path, bytes: ByteArray) {
            if (!storage) throw IOException("disk full")
            StoreFiles.SYSTEM.writeSynced(path, bytes)
        }
    }

    private fun TestScope.rig(): Pair<HomeFixture, ProfilesController> {
        val f = HomeFixture(this, installed = setOf("com.google.android.deskclock"))
        f.controller.start()
        runCurrent()
        val installed = InstalledApps { false }
        var request = 0
        val service = ProfileService(
            editor = { f.controller.editor },
            cars = CarPreferences(InMemoryCarPreferenceStore()),
            assistant = AssistantPreferencesPort.NONE,
            personal = FakePersonalSettings(),
            installed = installed,
            capability = AppCapabilityCheck(installed, FakeMessages) { false },
            fit = FitValidator(f.registry, LayoutSolver()),
            displays = { listOf(DisplayProfiles.WIDE_CAR, DisplayProfiles.COMPACT) },
            wallpaperExists = { false },
            backup = folder.root.toPath().resolve("before-import.json"),
            newRequestId = { "p" + ++request },
            files = files,
        )
        val c = ProfilesController(
            scope = backgroundScope,
            worker = f.controller.editorDispatcher,
            service = service,
            gate = { f.interactions.check() },
        )
        return f to c
    }

    @Test
    fun whileDrivingAnImportIsPreviewedAndChangesNothingUntilConfirmed() = runTest {
        val (f, c) = rig()
        f.send(EditIntent.SaveAs("Weekend"))
        runCurrent()
        val bytes = c.export()
        f.send(EditIntent.ChooseContent(f.state.document!!.layout.panes.first().id, PaneContent.Empty))
        runCurrent()
        val live = f.state.document
        TimelinePlayer(SyntheticDrives.DRIVE, f.vehicleClock, f.localMonitor).advanceBy(8_000)
        runCurrent()
        assertTrue(f.localMonitor.decision.value is DrivingDecision.Driving)

        c.openProfile(bytes)
        runCurrent()
        assertTrue("${c.state.value.stage}", c.state.value.stage is ProfileStage.ProfileReady)
        assertEquals("preview alone changes nothing", live, f.state.document)
        val preview = (c.state.value.stage as ProfileStage.ProfileReady).preview
        c.confirm(replaceExisting = true)
        runCurrent()
        assertTrue((c.state.value.stage as ProfileStage.Applied).refused.isEmpty())
        assertEquals(preview.live.layout, f.state.document!!.layout)
        assertTrue(f.state.drive.restricted)
    }

    @Test
    fun aForeignOrOversizedFileIsRefusedBeforeAnythingIsShown() = runTest {
        val (f, c) = rig()
        val live = f.state.document
        fun refusal(bytes: ByteArray): String {
            c.openProfile(bytes)
            runCurrent()
            return (c.state.value.stage as ProfileStage.Refused).reason
        }
        assertTrue(refusal(ByteArray(ProfileCodec.MAX_BYTES + 1) { ' '.code.toByte() }).contains("too large"))
        // Far larger than the cap: the same answer.
        assertTrue(refusal(ByteArray(4 * ProfileCodec.MAX_BYTES) { 'x'.code.toByte() }).contains("too large"))
        val deep = "[".repeat(ProfileCodec.MAX_DEPTH + 2) + "]".repeat(ProfileCodec.MAX_DEPTH + 2)
        assertTrue(refusal(deep.toByteArray()).contains("nested too deeply"))
        assertTrue(refusal("{not json".toByteArray()).contains("isn't a backup"))
        assertTrue(refusal("{\"hello\": 1}".toByteArray()).contains("isn't a backup"))
        // A layout file from some other tool is not a backup either.
        val foreign = "{\"schema_version\": 3, \"placements_json\": {\"placements\": [], \"screen\": {}}}"
        assertTrue(refusal(foreign.toByteArray()).contains("isn't a backup"))
        assertEquals("nothing changed", live, f.state.document)
        c.dismiss()
        assertEquals(ProfileStage.Idle, c.state.value.stage)
    }

    @Test
    fun openingThePageStartsNothing() = runTest {
        val (_, c) = rig()
        c.refresh()
        runCurrent()
        assertEquals(ProfilesUi(), c.state.value)
    }

    @Test
    fun anExportedProfileImportsAndTheBackupCanBeOpenedAfterwards() = runTest {
        val (f, c) = rig()
        f.send(
            EditIntent.SaveAs("Weekend"),
            EditIntent.ChooseContent(f.state.document!!.layout.panes.first().id, PaneContent.Empty)
        )
        runCurrent()
        val bytes = c.export()
        c.openProfile(bytes)
        runCurrent()
        val ready = c.state.value.stage as ProfileStage.ProfileReady
        assertEquals(listOf("Weekend"), ready.preview.replaced)
        c.refresh()
        runCurrent()
        assertEquals("the page opening again keeps the preview", ready, c.state.value.stage)
        c.confirm(replaceExisting = true)
        runCurrent()
        assertTrue("${c.state.value}", c.state.value.backupAvailable)
        c.openBackup()
        runCurrent()
        assertTrue((c.state.value.stage as ProfileStage.ProfileReady).fromBackup)
    }

    /** A backup of the default Home, and a Home that has since changed. */
    private fun TestScope.changedSinceBackup(): Triple<HomeFixture, ProfilesController, ByteArray> {
        val (f, c) = rig()
        f.send(EditIntent.SaveAs("Weekend"))
        runCurrent()
        val bytes = exportNow(c)
        f.send(EditIntent.ChooseContent(f.state.document!!.layout.panes.first().id, PaneContent.Empty))
        runCurrent()
        return Triple(f, c, bytes)
    }

    private fun TestScope.exportNow(c: ProfilesController): ByteArray {
        var bytes: ByteArray? = null
        backgroundScope.launch { bytes = c.export() }
        runCurrent()
        return checkNotNull(bytes)
    }

    private fun ProfilesController.applied() = state.value.stage as ProfileStage.Applied

    @Test
    fun withoutASafetyCopyNothingChangesAndNothingCanBeUndone() = runTest {
        val (f, c, bytes) = changedSinceBackup()
        val live = f.state.document
        c.openProfile(bytes)
        runCurrent()
        storage = false
        c.confirm(replaceExisting = true)
        runCurrent()
        val stage = c.state.value.stage
        assertTrue("$stage", stage is ProfileStage.Refused && "nothing was restored" in stage.reason)
        assertEquals(live, f.state.document)
        assertFalse(c.state.value.backupAvailable)
    }

    @Test
    fun undoTakesBackOnlyTheHomeLayoutAndOnlyOnce() = runTest {
        val (f, c, bytes) = changedSinceBackup()
        val before = f.state.document!!
        c.openProfile(bytes)
        runCurrent()
        c.confirm(replaceExisting = true)
        runCurrent()
        assertTrue("${c.applied()}", c.applied().undo is LayoutUndo.Offered)
        assertEquals(f.state.document!!.revision, (c.applied().undo as LayoutUndo.Offered).change.after)
        assertTrue(f.state.document!!.layout != before.layout)

        repeat(2) { c.undoLayout() }
        runCurrent()
        assertEquals(LayoutUndo.Done, c.applied().undo)
        assertEquals(before.layout, f.state.document!!.layout)
        assertEquals(before.rail, f.state.document!!.rail)
        c.undoLayout()
        runCurrent()
        assertEquals(before.layout, f.state.document!!.layout)
    }

    @Test
    fun undoNeverTakesBackALaterEdit() = runTest {
        val (f, c, bytes) = changedSinceBackup()
        c.openProfile(bytes)
        runCurrent()
        c.confirm(replaceExisting = true)
        runCurrent()
        f.send(EditIntent.ChooseContent(f.state.document!!.layout.panes.last().id, PaneContent.Empty))
        runCurrent()
        val edited = f.state.document
        c.undoLayout()
        runCurrent()
        assertEquals(LayoutUndo.TooLate, c.applied().undo)
        assertEquals(edited, f.state.document)
    }

    @Test
    fun aLayoutThePersonKeepsIsNotAFailure() = runTest {
        val (f, c, bytes) = changedSinceBackup()
        c.openProfile(bytes)
        runCurrent()
        c.confirm(replaceExisting = false)
        runCurrent()
        assertEquals(listOf("Weekend"), c.applied().kept)
        assertTrue("${c.applied()}", c.applied().complete)
        assertFalse(c.applied().toApprove)
    }

    @Test
    fun aRestoreIsItselfKeptSoTheEarlierSetupComesBackAndGoesAgain() = runTest {
        val (f, c, bytes) = changedSinceBackup()
        val mine = f.state.document!!.layout
        c.openProfile(bytes)
        runCurrent()
        c.confirm(replaceExisting = true)
        runCurrent()
        val restored = f.state.document!!.layout
        for (expected in listOf(mine, restored)) {
            c.openBackup()
            runCurrent()
            c.confirm(replaceExisting = false)
            runCurrent()
            assertEquals(expected, f.state.document!!.layout)
        }
    }

    @Test
    fun aSharedLayoutIsSentToItsOwnPage() = runTest {
        val (f, c) = rig()
        val layout = LayoutFileCodec.encode(LayoutFile(name = "Weekend", layout = f.state.document!!.layout))
        c.openProfile(layout)
        runCurrent()
        assertTrue("Layouts page" in (c.state.value.stage as ProfileStage.Refused).reason)
    }
}
