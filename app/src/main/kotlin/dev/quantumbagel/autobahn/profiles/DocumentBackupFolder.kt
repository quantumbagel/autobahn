// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.profiles

import android.content.ContentResolver
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.content.edit
import androidx.core.net.toUri
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.FileNotFoundException
import java.io.IOException

/** The folder behind a `OpenDocumentTree` address, through Android's documents. Call off the main thread. */
class DocumentBackupFolder(private val resolver: ContentResolver, address: String) : BackupFolder {
    private val tree: Uri = address.toUri()
    private val root: Uri get() = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))

    override fun name(): String = io {
        resolver.query(root, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }.orEmpty()
    }

    override fun write(replacing: String?, fileName: String, bytes: ByteArray): String = io {
        if (replacing != null) try {
            ProfileFiles.write(resolver, replacing.toUri(), bytes)
            return@io replacing
        } catch (e: FileNotFoundException) {
            // Removed or moved by hand since: a new one takes its place.
        }
        val created = DocumentsContract.createDocument(resolver, root, "application/json", fileName)
            ?: throw IOException("the folder made no file")
        ProfileFiles.write(resolver, created, bytes)
        created.toString()
    }

    override fun delete(file: String) = io { DocumentsContract.deleteDocument(resolver, file.toUri()); Unit }

    /** Document providers are other apps: a grant that is gone or a provider that is not there is a failure like any other. */
    private inline fun <T> io(block: () -> T): T = try {
        block()
    } catch (e: SecurityException) {
        throw IOException(e)
    } catch (e: IllegalArgumentException) {
        throw IOException(e)
    } catch (e: IllegalStateException) {
        throw IOException(e)
    }

    companion object {
        private const val ACCESS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

        /** Keeps access to a folder just picked across restarts, and gives up the one to the folder used before. */
        fun keepAccess(resolver: ContentResolver, picked: Uri) {
            try {
                resolver.takePersistableUriPermission(picked, ACCESS)
            } catch (e: SecurityException) {
                // It works until the next restart, and then says that the folder cannot be reached.
            }
            release(resolver, except = picked)
        }

        fun release(resolver: ContentResolver, except: Uri? = null) {
            resolver.persistedUriPermissions.map { it.uri }.filter { it != except && DocumentsContract.isTreeUri(it) }
                .forEach { resolver.releasePersistableUriPermission(it, ACCESS) }
        }
    }
}

class SharedPreferencesAutomaticBackupStore(open: () -> SharedPreferences) : AutomaticBackupStore {
    private val prefs by lazy(open)

    override fun load(): AutomaticBackupRecord? = prefs.getString(RECORD, null)?.let {
        try {
            json.decodeFromString(AutomaticBackupRecord.serializer(), it)
        } catch (e: SerializationException) {
            null
        }
    }

    override fun save(record: AutomaticBackupRecord?) = prefs.edit {
        if (record == null) remove(RECORD)
        else putString(RECORD, json.encodeToString(AutomaticBackupRecord.serializer(), record))
    }

    companion object {
        const val FILE: String = "autobahn-automatic-backup"
        private const val RECORD = "record"
        private val json = Json { ignoreUnknownKeys = true }
    }
}
