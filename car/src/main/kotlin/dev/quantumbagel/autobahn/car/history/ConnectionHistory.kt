// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.history

import android.content.Context
import dev.quantumbagel.autobahn.car.identity.FileVaultStorage
import dev.quantumbagel.autobahn.car.identity.VaultStorage
import dev.quantumbagel.autobahn.link.wire.Fields
import dev.quantumbagel.autobahn.link.wire.ProtoWriter
import dev.quantumbagel.autobahn.link.wire.WireError
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.IOException

/**
 * The last [LIMIT] attempts to connect, newest first, in one app-private file that is never backed up. It exists so a
 * person can see and share what went wrong; losing it costs nothing, so a file that cannot be read starts over and one
 * that cannot be written is kept in memory. Blocking: call off the main thread.
 */
class ConnectionHistory internal constructor(private val storage: VaultStorage) {
    private val _records = MutableStateFlow<List<ConnectionRecord>>(emptyList())

    /** Empty until [load] has run once. */
    val records: StateFlow<List<ConnectionRecord>> = _records.asStateFlow()
    private var loaded = false

    @Synchronized
    fun load() {
        if (loaded) return
        loaded = true
        _records.value = try {
            storage.read()?.let { Fields(it).messages(1, ConnectionRecord::decode).filterNotNull().take(LIMIT) }.orEmpty()
        } catch (_: IOException) {
            emptyList()
        } catch (_: WireError) {
            emptyList()
        }
    }

    @Synchronized
    fun add(record: ConnectionRecord) {
        load()
        _records.value = (listOf(record) + _records.value).take(LIMIT)
        try {
            storage.writeAtomically(ProtoWriter.encode { _records.value.forEach { bytes(1, it.encode()) } })
        } catch (_: IOException) {
            // Still in memory for this process; the next attempt writes again.
        }
    }

    /** Forgets everything. True when the file is gone. */
    @Synchronized
    fun clear(): Boolean {
        loaded = true
        _records.value = emptyList()
        return storage.delete()
    }

    companion object {
        const val LIMIT: Int = 50

        @Volatile
        private var instance: ConnectionHistory? = null

        /** One history for the process: the service writes it, the Car page shows it. Opens nothing until used. */
        fun of(context: Context): ConnectionHistory = instance ?: synchronized(this) {
            instance ?: ConnectionHistory(
                FileVaultStorage(File(context.applicationContext.noBackupFilesDir, "car-history"), "attempts.bin"),
            ).also { instance = it }
        }
    }
}
