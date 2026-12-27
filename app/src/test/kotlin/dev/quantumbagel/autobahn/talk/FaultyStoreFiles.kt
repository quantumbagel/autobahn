// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.talk

import dev.quantumbagel.autobahn.vehicle.automation.StoreFiles
import java.io.IOException
import java.nio.file.Path

/**
 * The real file system with one step made to fail on demand ([broken]), as a full disk, a refused permission or a
 * crash between steps would, and a count of reads and writes for the startup tests.
 */
open class FaultyStoreFiles(private val real: StoreFiles = StoreFiles.SYSTEM) : StoreFiles {
    enum class Step { READ, WRITE, FSYNC, RENAME }

    var broken: Step? = null
    var message = "write failed: ENOSPC (No space left on device)"
    val reads = ArrayList<String>()
    val writes = ArrayList<String>()

    private fun fail(step: Step) {
        if (broken == step) throw IOException(message)
    }

    override fun exists(path: Path): Boolean = real.exists(path)

    override fun read(path: Path): ByteArray {
        reads += path.fileName.toString()
        fail(Step.READ)
        return real.read(path)
    }

    override fun createDirectories(dir: Path) = real.createDirectories(dir)

    override fun writeSynced(path: Path, bytes: ByteArray) {
        writes += path.fileName.toString()
        if (broken == Step.WRITE) {
            // An interrupted write: half the bytes reach the temporary file.
            real.writeSynced(path, bytes.copyOf(bytes.size / 2))
            throw IOException(message)
        }
        real.writeSynced(path, bytes)
        fail(Step.FSYNC)
    }

    override fun rename(from: Path, to: Path) {
        fail(Step.RENAME)
        real.rename(from, to)
    }

    override fun delete(path: Path) = real.delete(path)
}
