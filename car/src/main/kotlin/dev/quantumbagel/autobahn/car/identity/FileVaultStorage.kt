// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.identity

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * The vault as one file in [directory] (on Android: `noBackupFilesDir/car-identity`, app-private, excluded from
 * backup and device transfer). A write goes to a temporary file, is synced, then renamed over the old one, so a crash
 * or a full disk leaves the previous identity in place.
 */
class FileVaultStorage(private val directory: File, private val name: String = "identity.vault") : VaultStorage {
    private val file get() = File(directory, name)
    private val temp get() = File(directory, "$name.tmp")

    @Synchronized
    override fun read(): ByteArray? = file.takeIf { it.isFile }?.readBytes()

    @Synchronized
    override fun writeAtomically(bytes: ByteArray) {
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("cannot create the vault directory")
        val t = temp
        try {
            FileOutputStream(t).use { out ->
                out.write(bytes)
                out.flush()
                out.fd.sync()
            }
            Files.move(t.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            if (t.exists()) t.delete()
        }
    }

    @Synchronized
    override fun delete(): Boolean {
        temp.delete()
        file.delete()
        return !file.exists() && !temp.exists()
    }

    @Synchronized
    override fun exists(): Boolean = file.exists()
}
