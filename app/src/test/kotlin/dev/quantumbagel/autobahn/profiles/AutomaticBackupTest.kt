// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.profiles

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.LocalDate

class AutomaticBackupTest {
    private class Folder : BackupFolder {
        val files = linkedMapOf<String, String>()
        var reachable = true
        var writes = 0

        override fun name(): String = if (reachable) "Backups" else throw IOException("gone")

        override fun write(replacing: String?, fileName: String, bytes: ByteArray): String {
            if (!reachable) throw IOException("gone")
            writes++
            files[fileName] = String(bytes)
            return replacing ?: fileName
        }

        override fun delete(file: String) {
            files.remove(file) ?: throw IOException("not there")
        }
    }

    private class Store(var record: AutomaticBackupRecord? = null) : AutomaticBackupStore {
        override fun load() = record
        override fun save(record: AutomaticBackupRecord?) {
            this.record = record
        }
    }

    private val folder = Folder()
    private val store = Store()

    /** What is in the backup, and the sign that it may have changed. */
    private val content = MutableStateFlow("one")
    private var ready = true
    private var day = LocalDate.of(2026, 12, 24)

    private fun TestScope.backup() = AutomaticBackup(
        scope = backgroundScope,
        io = StandardTestDispatcher(testScheduler),
        store = store,
        folderAt = { folder },
        export = { if (ready) content.value.toByteArray() else error("Home has not opened its layouts yet") },
        changes = content,
        nowMillis = { testScheduler.currentTime },
        today = { day },
        quietMillis = 1_000,
    ).also { it.start(); runCurrent() }

    private fun TestScope.change(to: String, wait: Long = 1_001) {
        content.value = to
        advanceTimeBy(wait)
        runCurrent()
    }

    private fun name(day: LocalDate) = "autobahn-backup-$day.json"

    @Test
    fun nothingIsWrittenUntilAFolderIsPickedAndThenAtOnce() = runTest {
        val b = backup()
        change("two")
        assertEquals(0, folder.writes)
        assertEquals(AutomaticBackupUi(), b.state.value)
        b.use("tree")
        runCurrent()
        assertEquals(mapOf(name(day) to "two"), folder.files)
        assertEquals("Backups", b.state.value.folder)
        assertEquals(testScheduler.currentTime, b.state.value.writtenAtMillis)
    }

    @Test
    fun manyChangesInARowAreOneFileAndNoChangeIsNone() = runTest {
        backup().use("tree")
        runCurrent()
        for (step in 1..20) change("edit $step", wait = 100)
        assertEquals(1, folder.writes)
        advanceTimeBy(1_001)
        assertEquals(2, folder.writes)
        assertEquals("edit 20", folder.files.values.single())
        change("other")
        change("edit 20")
        assertEquals(4, folder.writes)

        // A restart finds everything as it was written.
        val again = backup()
        advanceTimeBy(5_000)
        assertEquals(4, folder.writes)
        assertEquals("Backups", again.state.value.folder)
    }

    @Test
    fun theLastFiveDaysAreKeptAndOneThePersonRemovedIsNoTrouble() = runTest {
        val b = backup()
        b.use("tree")
        runCurrent()
        val first = day
        repeat(7) { n ->
            day = first.plusDays(n + 1L)
            if (n == 5) folder.files.remove(name(first.plusDays(1)))
            change("day $n")
        }
        assertEquals((3L..7L).map { name(first.plusDays(it)) }, folder.files.keys.toList())
        assertEquals(5, store.record!!.files.size)
        assertFalse(b.state.value.failed)
    }

    @Test
    fun aFolderThatCannotBeReachedIsSaidAndTheNextChangeTriesAgain() = runTest {
        val b = backup()
        b.use("tree")
        runCurrent()
        val written = b.state.value.writtenAtMillis
        folder.reachable = false
        change("two")
        assertTrue(b.state.value.failed)
        assertEquals("the last good one is still told", written, b.state.value.writtenAtMillis)
        folder.reachable = true
        // Back to what the last file has: it is written all the same, because the last try failed.
        change("one")
        assertFalse(b.state.value.failed)
        assertEquals("one", folder.files.values.single())
    }

    @Test
    fun aFolderThatNeverWorkedSaysSoAtOnce() = runTest {
        folder.reachable = false
        val b = backup()
        b.use("tree")
        runCurrent()
        assertEquals(AutomaticBackupUi(folder = "", failed = true), b.state.value)
    }

    @Test
    fun turningItOffStopsItAndLeavesTheFiles() = runTest {
        val b = backup()
        b.use("tree")
        runCurrent()
        b.turnOff()
        change("two")
        assertEquals(1, folder.writes)
        assertEquals(1, folder.files.size)
        assertNull(store.record)
        assertNull(b.state.value.folder)
    }

    @Test
    fun beforeHomeHasOpenedItsLayoutsThereIsNothingToWriteAndNothingFailed() = runTest {
        store.record = AutomaticBackupRecord("tree", "Backups")
        ready = false
        val b = backup()
        advanceTimeBy(1_001)
        assertEquals(0, folder.writes)
        assertFalse(b.state.value.failed)
        ready = true
        change("two")
        assertEquals(1, folder.writes)
    }
}
