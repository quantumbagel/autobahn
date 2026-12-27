// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.profiles

import dev.quantumbagel.autobahn.app.keepRunning
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import java.io.IOException
import java.security.MessageDigest
import java.time.LocalDate

/** A folder the person picked for backups. Every failure, a permission that was taken away included, is an [IOException]. */
interface BackupFolder {
    /** What the folder is called. */
    fun name(): String

    /** Writes [bytes] over the file [replacing], or to a new one called [fileName], and returns the file's address. */
    fun write(replacing: String?, fileName: String, bytes: ByteArray): String

    fun delete(file: String)
}

/** One day's file: [file] is its address in the folder. */
@Serializable
data class BackupFile(val day: String, val file: String)

/** What is remembered between starts: the [folder]'s address, the [files] written there, oldest first, and the last one's content. */
@Serializable
data class AutomaticBackupRecord(
    val folder: String,
    val name: String,
    val files: List<BackupFile> = emptyList(),
    val digest: String? = null,
    val writtenAtMillis: Long? = null,
)

interface AutomaticBackupStore {
    fun load(): AutomaticBackupRecord?

    /** Null: automatic backup is off. */
    fun save(record: AutomaticBackupRecord?)
}

/** What the Backup page says. [folder] null: off. [failed]: the last try did not reach the folder; the next change tries again. */
data class AutomaticBackupUi(val folder: String? = null, val writtenAtMillis: Long? = null, val failed: Boolean = false)

/**
 * Writes the backup to a folder the person picked, a while after something in it changed. One file a day, over the same
 * day's, and the last [KEEP_DAYS] days are kept, so a mistake noticed late is still behind a file from before it. Nothing
 * runs while Autobahn does not: whatever changes, changes while it runs. Off until a folder is picked.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AutomaticBackup(
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val store: AutomaticBackupStore,
    private val folderAt: (String) -> BackupFolder,
    private val export: suspend () -> ByteArray,
    /** Emits when something that is in a backup may have changed; how often does not matter. */
    private val changes: Flow<*>,
    private val nowMillis: () -> Long,
    private val today: () -> LocalDate,
    private val quietMillis: Long = QUIET_MILLIS,
) {
    private val mutable = MutableStateFlow(AutomaticBackupUi())
    val state: StateFlow<AutomaticBackupUi> = mutable.asStateFlow()
    private val lock = Mutex()
    private var record: AutomaticBackupRecord? = null

    /** Call once, when what a backup is made of can be read. */
    fun start() {
        scope.launch(io) {
            lock.withLock {
                record = store.load()
                publish(failed = false)
            }
            keepRunning {
                changes.collectLatest {
                    if (state.value.folder == null) return@collectLatest
                    delay(quietMillis)
                    write()
                }
            }
        }
    }

    /** The person picked the folder at [address]: the first backup is written now, so a folder that does not work says so. */
    fun use(address: String) {
        scope.launch(io) {
            lock.withLock {
                val name = try {
                    folderAt(address).name()
                } catch (e: IOException) {
                    ""
                }
                remember(AutomaticBackupRecord(address, name))
                publish(failed = false)
            }
            write()
        }
    }

    /** The files that were written stay where they are. */
    fun turnOff() {
        scope.launch(io) {
            lock.withLock {
                remember(null)
                publish(failed = false)
            }
        }
    }

    /** Writes now if anything is different from the last file. */
    private suspend fun write() {
        val bytes = try {
            export()
        } catch (e: IllegalStateException) {
            return // Home has not opened its layouts yet. The change that opening them is comes here again.
        }
        lock.withLock {
            val now = record ?: return
            val digest = digest(bytes)
            if (digest == now.digest && !state.value.failed) return
            val day = today().toString()
            val folder = folderAt(now.folder)
            val file = try {
                folder.write(now.files.lastOrNull { it.day == day }?.file, "autobahn-backup-$day.json", bytes)
            } catch (e: IOException) {
                publish(failed = true)
                return
            }
            val files = now.files.filterNot { it.day == day } + BackupFile(day, file)
            for (old in files.dropLast(KEEP_DAYS)) try {
                folder.delete(old.file)
            } catch (e: IOException) {
                // The person moved or removed it: it is theirs, and no longer counted.
            }
            remember(now.copy(files = files.takeLast(KEEP_DAYS), digest = digest, writtenAtMillis = nowMillis()))
            publish(failed = false)
        }
    }

    private fun remember(next: AutomaticBackupRecord?) {
        record = next
        store.save(next)
    }

    private fun publish(failed: Boolean) {
        mutable.value = record?.let { AutomaticBackupUi(it.name, it.writtenAtMillis, failed) } ?: AutomaticBackupUi()
    }

    private fun digest(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    companion object {
        const val KEEP_DAYS: Int = 5

        /** Long enough for an editing session to end in one file. */
        const val QUIET_MILLIS: Long = 30_000
    }
}
