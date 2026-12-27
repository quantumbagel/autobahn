// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ports

import dev.quantumbagel.autobahn.assistant.memory.JsonFilePreferenceStore
import dev.quantumbagel.autobahn.assistant.memory.LongTermMemory
import dev.quantumbagel.autobahn.assistant.memory.Preference
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.vehicle.automation.StoreFiles
import dev.quantumbagel.autobahn.vehicle.automation.UnreadableStoreException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.file.Path

/** The long-term memory file on a dash tablet that can lose power at any moment. */
class LongTermMemoryFileTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun file(): File = File(folder.root, "assistant/preferences.json")

    private fun names() = file().parentFile.list()!!.sorted()

    /** The real file system; [failing] (a step, or a step and its file) throws, as a power cut or a full disk would. */
    private class Files(var failing: String? = null) : StoreFiles {
        val log = ArrayList<String>()
        private val real = StoreFiles.SYSTEM
        private fun step(name: String, path: Path) {
            log += "$name ${path.fileName}"
            if (failing == name || failing == "$name ${path.fileName}") throw IOException("injected $name failure")
        }

        override fun exists(path: Path) = real.exists(path)
        override fun read(path: Path): ByteArray = real.read(path).also { step("read", path) }
        override fun createDirectories(dir: Path) = real.createDirectories(dir)
        override fun writeSynced(path: Path, bytes: ByteArray) {
            step("write+fsync", path)
            real.writeSynced(path, bytes)
        }

        override fun rename(from: Path, to: Path) {
            step("rename", from)
            real.rename(from, to)
        }

        override fun delete(path: Path) {
            step("delete", path)
            real.delete(path)
        }
    }

    private val clock = Clock { 1_000L }

    @Test
    fun anEarlierKeptUnreadableFileIsNeverReplaced() {
        file().parentFile.mkdirs()
        file().writeText("{ first damage")
        PreferenceFiles.store(folder.root).load()
        file().writeText("{ second damage")
        assertEquals(emptyList<Preference>(), PreferenceFiles.store(folder.root).load())

        val dir = file().parentFile
        assertArrayEquals("{ first damage".toByteArray(), File(dir, "preferences.json.unreadable").readBytes())
        assertArrayEquals("{ second damage".toByteArray(), File(dir, "preferences.json.unreadable-2").readBytes())
    }

    @Test
    fun aFileTheEarlierWriterWroteLoadsAndTheEarlierReaderReadsTheNewOne() {
        val path = file().toPath()
        JsonFilePreferenceStore(path).save(listOf(Preference("layout", "wide", 1, 2)))
        val store = PreferenceFiles.store(folder.root)
        assertEquals(listOf(Preference("layout", "wide", 1, 2)), store.load())

        LongTermMemory(store, clock).remember("music", "jazz")
        assertEquals(listOf("layout", "music"), JsonFilePreferenceStore(path).load().map { it.key })
    }

    @Test
    fun aSaveIsForcedToStorageBeforeItReplacesTheFile() {
        val files = Files()
        LongTermMemory(PreferenceFiles.store(folder.root, files), clock).remember("music", "jazz")
        assertEquals(listOf("write+fsync preferences.json.tmp", "rename preferences.json.tmp"), files.log)
    }

    @Test
    fun aCutBeforeTheRenameKeepsWhatWasRememberedBefore() {
        val files = Files()
        val memory = LongTermMemory(PreferenceFiles.store(folder.root, files), clock)
        memory.remember("music", "jazz")
        val before = file().readBytes()
        for (step in listOf("write+fsync", "rename")) {
            files.failing = step
            assertThrows(step, IOException::class.java) { memory.remember("layout", "wide") }
            assertArrayEquals(step, before, file().readBytes())
            files.failing = null
            assertEquals(step, listOf("music"), memory.view().map { it.key })
        }
    }

    @Test
    fun anUnreadableFileThatCannotBeMovedAsideIsNeverWrittenOver() {
        file().parentFile.mkdirs()
        file().writeText("{ damaged")
        val files = Files(failing = "rename")
        val memory = LongTermMemory(PreferenceFiles.store(folder.root, files), clock)
        assertEquals(emptyList<Preference>(), memory.view())
        assertThrows(UnreadableStoreException::class.java) { memory.remember("music", "jazz") }
        assertArrayEquals("{ damaged".toByteArray(), file().readBytes())
        files.failing = null

        // Once it can be moved aside, the memory starts empty and saves again; the damaged bytes are kept.
        assertEquals(emptyList<Preference>(), memory.view())
        memory.remember("music", "jazz")
        assertEquals(listOf("music"), memory.view().map { it.key })
        assertArrayEquals("{ damaged".toByteArray(), File(file().parentFile, "preferences.json.unreadable").readBytes())
    }

    @Test
    fun anEmptyInvalidOrTooLargeFileIsKeptAsideAndTheMemoryWorks() {
        val invalid = listOf(
            ByteArray(0),
            "[]".toByteArray(),
            "{\"format\":1}".toByteArray(),
            "{\"format\":1,\"preferences\":null}".toByteArray(),
            "{\"format\":1,\"preferences\":[{\"key\":\"music\"}]}".toByteArray(),
            "{\"format\":1,\"preferences\":[],\"x\":\"".toByteArray() + byteArrayOf(0xC3.toByte(), 0x28) + "\"}".toByteArray(),
            ByteArray(JsonFilePreferenceStore.MAX_BYTES + 1) { ' '.code.toByte() },
        )
        for ((i, bytes) in invalid.withIndex()) {
            file().parentFile.mkdirs()
            file().writeBytes(bytes)
            val files = Files()
            val memory = LongTermMemory(PreferenceFiles.store(folder.root, files), clock)
            assertEquals("$i", emptyList<Preference>(), memory.view())
            assertArrayEquals("$i", bytes, File(file().parentFile, "preferences.json.unreadable").readBytes())
            if (bytes.size > JsonFilePreferenceStore.MAX_BYTES) {
                assertEquals("never read", listOf("rename preferences.json"), files.log)
            }
            memory.remember("music", "jazz")
            assertEquals("$i", listOf("music"), memory.view().map { it.key })
            file().parentFile.deleteRecursively()
        }
    }

    @Test
    fun theLargestMemoryFits() {
        val memory = LongTermMemory(PreferenceFiles.store(folder.root), clock)
        // A control character inside takes six bytes, the most any character does.
        repeat(LongTermMemory.MAX_ENTRIES) { memory.remember("k".repeat(38) + (10 + it), "a" + "\u0001".repeat(198) + "b") }
        assertEquals(LongTermMemory.MAX_ENTRIES, LongTermMemory(PreferenceFiles.store(folder.root), clock).view().size)
    }

    @Test
    fun onlyForgettingEverythingDeletesWhatWasKeptAsideAndNothingElse() {
        val dir = file().parentFile.apply { mkdirs() }
        val memory = LongTermMemory(PreferenceFiles.store(folder.root), clock)
        repeat(3) {
            file().writeText("{ damage $it")
            memory.view()
        }
        val others = listOf(
            "places.json.unreadable", "preferences.json.bak", "preferences.json.unreadable-old", "preferences.json.unreadable.txt",
        )
        others.forEach { File(dir, it).writeText("not the memory's") }
        val kept = listOf("preferences.json.unreadable", "preferences.json.unreadable-2", "preferences.json.unreadable-3")

        memory.remember("music", "jazz")
        memory.edit("music", "blues")
        memory.forget("music")
        assertEquals((others + kept + "preferences.json").sorted(), names())

        memory.forgetAll()
        assertEquals((others + "preferences.json").sorted(), names())
        assertEquals(emptyList<Preference>(), memory.view())
    }

    @Test
    fun deletionFindsNumberedRecoveryFilesEvenAfterAGapAndLeavesNearMatchesAlone() {
        val dir = file().parentFile.apply { mkdirs() }
        val prefix = "preferences.json.unreadable-"
        val keep = listOf("1", "02", "3.bak", "-2", "2147483648").map { prefix + it }
        (keep + (prefix + "4")).forEach { File(dir, it).writeText("synthetic") }
        LongTermMemory(PreferenceFiles.store(folder.root), clock).forgetAll()
        assertEquals((keep + "preferences.json").sorted(), names())
    }

    @Test
    fun aKeptFileThatCannotBeDeletedIsAFailureAndTheNextTryFindsWhatIsLeft() {
        val dir = file().parentFile.apply { mkdirs() }
        for (stuck in listOf("", "-2", "-3")) {
            val files = Files()
            val memory = LongTermMemory(PreferenceFiles.store(folder.root, files), clock)
            repeat(3) {
                file().writeText("{ damage $it")
                memory.view()
            }
            memory.remember("music", "jazz")
            files.failing = "delete preferences.json.unreadable$stuck"
            repeat(2) { assertThrows(stuck, IOException::class.java) { memory.forgetAll() } }
            assertEquals(stuck, emptyList<Preference>(), memory.view())
            assertEquals(stuck, true, File(dir, "preferences.json.unreadable$stuck").exists())

            files.failing = null
            memory.forgetAll()
            assertEquals(stuck, listOf("preferences.json"), names())
        }
    }

    @Test
    fun forgettingEverythingAlsoReplacesAFileThatCouldNotBeMovedAside() {
        file().parentFile.mkdirs()
        file().writeText("{ damaged")
        val files = Files(failing = "rename")
        val memory = LongTermMemory(PreferenceFiles.store(folder.root, files), clock)
        memory.view()
        assertThrows(IOException::class.java) { memory.forgetAll() }
        assertArrayEquals("{ damaged".toByteArray(), file().readBytes())

        files.failing = null
        memory.forgetAll()
        assertEquals(listOf("preferences.json"), names())
        memory.remember("music", "jazz")
        assertEquals(listOf("music"), memory.view().map { it.key })
    }
}
