// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.policy

import org.junit.Assert.assertArrayEquals
import dev.quantumbagel.autobahn.vehicle.automation.FaultyFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files

/** What a power cut or a full disk can do to the per-car gear file, and what survives it. */
class GearDeliveryDurabilityTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun anEarlierKeptFileIsNeverReplacedByALaterOne() {
        val dir = folder.root.toPath()
        val path = dir.resolve("gear.json")
        Files.write(path, "{ first damage".toByteArray())
        FileGearDeliveryStore.open(path)
        Files.write(path, "{ second damage".toByteArray())
        val second = FileGearDeliveryStore.open(path)

        assertArrayEquals("{ first damage".toByteArray(), Files.readAllBytes(dir.resolve("gear.json.unreadable")))
        assertArrayEquals("{ second damage".toByteArray(), Files.readAllBytes(dir.resolve("gear.json.unreadable-2")))
        assertTrue(second.loadProblem!!, "gear.json.unreadable-2" in second.loadProblem!!)
        assertEquals(emptySet<String>(), second.keys())
    }

    @Test
    fun aWriteIsForcedToStorageInATemporaryFileBeforeItReplacesTheFile() {
        val files = FaultyFiles()
        val path = folder.root.toPath().resolve("gear.json")
        val r = GearDeliveryResolver(FileGearDeliveryStore.open(path, files))
        assertTrue(r.setSetting("a/b/1", GearDeliverySetting.PERIODIC))
        // FaultyFiles' writeSynced is StoreFiles' "write, then fsync"; only then is the temporary file renamed.
        assertEquals(listOf("write gear.json.tmp", "rename gear.json.tmp gear.json"), files.log)
    }

    @Test
    fun aCutBetweenTheWriteAndTheRenameKeepsWhatWasSavedBefore() {
        val files = FaultyFiles()
        val path = folder.root.toPath().resolve("gear.json")
        assertTrue(GearDeliveryResolver(FileGearDeliveryStore.open(path, files)).setSetting("a/b/1", GearDeliverySetting.PERIODIC))
        val before = Files.readAllBytes(path)

        for (step in listOf(FaultyFiles.Step.WRITE, FaultyFiles.Step.FSYNC, FaultyFiles.Step.RENAME)) {
            files.partialBytes = 7
            files.failNext(step)
            val r = GearDeliveryResolver(FileGearDeliveryStore.open(path, files))
            assertFalse(step.name, r.setSetting("a/b/1", GearDeliverySetting.ON_CHANGE))
            assertEquals(step.name, GearDeliverySetting.PERIODIC, r.setting("a/b/1"))
            assertArrayEquals(step.name, before, Files.readAllBytes(path))
            assertEquals(step.name, GearDeliverySetting.PERIODIC, GearDeliveryResolver(FileGearDeliveryStore.open(path)).setting("a/b/1"))
        }
    }

    @Test
    fun aDamagedFileThatCannotBeMovedAsideIsNeverWrittenOver() {
        val files = FaultyFiles()
        val path = folder.root.toPath().resolve("gear.json")
        Files.write(path, "{ damaged".toByteArray())
        files.failNext(FaultyFiles.Step.RENAME)
        val store = FileGearDeliveryStore.open(path, files)
        assertTrue(store.loadProblem!!, "could not be moved aside" in store.loadProblem!!)
        assertFalse(GearDeliveryResolver(store).setSetting("a/b/1", GearDeliverySetting.PERIODIC))
        assertArrayEquals("{ damaged".toByteArray(), Files.readAllBytes(path))
    }

    @Test
    fun aFileWrittenByTheEarlierWriterStillLoads() {
        val path = folder.root.toPath().resolve("gear.json")
        Files.write(path, "{\"schema\":1,\"cars\":{\"a/b/1\":{\"setting\":\"on_change\",\"learned\":\"periodic\"}}}".toByteArray())
        val r = GearDeliveryResolver(FileGearDeliveryStore.open(path))
        assertEquals(GearDeliverySetting.ON_CHANGE, r.setting("a/b/1"))
        assertEquals(LearnedDelivery.PERIODIC, r.learned("a/b/1"))
    }
}
