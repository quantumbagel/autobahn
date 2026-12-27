// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.automation

import java.io.IOException
import java.nio.file.Path

/**
 * The real file system with failure injection and counting: [failNext] makes the next call of one [Step] throw (for
 * [Step.WRITE] after writing [partialBytes] bytes, for [Step.FSYNC] after writing everything), as a full disk, a
 * refused permission or a crash between two steps would. [log] lists every call in order.
 */
class FaultyFiles(private val real: StoreFiles = StoreFiles.SYSTEM) : StoreFiles {
    enum class Step { READ, WRITE, FSYNC, RENAME, DELETE, MKDIRS }

    val log = ArrayList<String>()
    var bytesWritten = 0L
        private set
    var writes = 0
        private set
    var reads = 0
        private set

    private val failures = HashMap<Step, ArrayDeque<String>>()

    /** Partial bytes a failing [Step.WRITE] leaves in the file it was writing, as an interrupted write would. */
    var partialBytes = 0

    /** Steps whose every later call fails. */
    private val broken = HashMap<Step, String>()

    fun failNext(step: Step, message: String = "injected ${step.name.lowercase()} failure") {
        failures.getOrPut(step) { ArrayDeque() }.addLast(message)
    }

    private val skips = HashMap<Step, Int>()

    /** The [n]th call of [step] from now fails (once); the calls before it succeed. */
    fun failNth(step: Step, n: Int, message: String = "injected ${step.name.lowercase()} failure") {
        skips[step] = n - 1
        failNext(step, message)
    }

    private fun take(step: Step): String? {
        broken[step]?.let { return it }
        val skip = skips[step] ?: 0
        if (skip > 0 && failures[step]?.isNotEmpty() == true) {
            skips[step] = skip - 1
            return null
        }
        return failures[step]?.removeFirstOrNull()
    }

    fun breakStep(step: Step, message: String = "injected ${step.name.lowercase()} failure") {
        broken[step] = message
    }

    private fun maybeFail(step: Step) {
        take(step)?.let { throw IOException(it) }
    }

    override fun exists(path: Path): Boolean = real.exists(path)

    override fun read(path: Path): ByteArray {
        log += "read ${path.fileName}"
        maybeFail(Step.READ)
        reads++
        return real.read(path)
    }

    override fun createDirectories(dir: Path) {
        maybeFail(Step.MKDIRS)
        real.createDirectories(dir)
    }

    override fun writeSynced(path: Path, bytes: ByteArray) {
        log += "write ${path.fileName}"
        val writeFailure = take(Step.WRITE)
        if (writeFailure != null) {
            if (partialBytes > 0) real.writeSynced(path, bytes.copyOf(minOf(partialBytes, bytes.size)))
            throw IOException(writeFailure)
        }
        val syncFailure = take(Step.FSYNC)
        real.writeSynced(path, bytes)
        if (syncFailure != null) throw IOException(syncFailure)
        writes++
        bytesWritten += bytes.size
    }

    override fun rename(from: Path, to: Path) {
        log += "rename ${from.fileName} ${to.fileName}"
        maybeFail(Step.RENAME)
        real.rename(from, to)
    }

    override fun delete(path: Path) {
        log += "delete ${path.fileName}"
        maybeFail(Step.DELETE)
        real.delete(path)
    }
}
