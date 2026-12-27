// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.automation

import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * The file operations the automation stores (the run ledger here, the app's rule file) use: the only place they touch
 * the file system, so a test can fail any step. Every failure is an [IOException] (a refused permission included).
 *
 * The system implementation uses only calls Android 10 (API 29, the app's minSdk) has: `java.io` streams and
 * `java.nio.file` calls from API 26. Not `Files.readString`/`writeString` (Java 11, Android API 36.1).
 */
interface StoreFiles {
    fun exists(path: Path): Boolean

    /** The whole file. */
    fun read(path: Path): ByteArray

    fun createDirectories(dir: Path)

    /** Creates or truncates [path], writes [bytes] and forces them to the storage device (fsync) before returning. */
    fun writeSynced(path: Path, bytes: ByteArray)

    /** Renames [from] over [to] in one step, replacing [to]; atomic where the file system can do it (ext4, f2fs). */
    fun rename(from: Path, to: Path)

    /** Deletes [path] if it exists. */
    fun delete(path: Path)

    companion object {
        val SYSTEM: StoreFiles = SystemStoreFiles
    }
}

/** Limit the ledger only, not other users of this seam. The system store checks before allocating the byte array. */
internal fun StoreFiles.readLedger(path: Path, limit: Int): ByteArray {
    if (this === SystemStoreFiles) SystemStoreFiles.checkSize(path, limit)
    return read(path).also {
        if (it.size > limit) throw UnreadableStoreException("run ledger exceeds $limit bytes")
    }
}

private object SystemStoreFiles : StoreFiles {
    fun checkSize(path: Path, limit: Int) = permitted(path) {
        if (Files.size(path) > limit) throw UnreadableStoreException("run ledger exceeds $limit bytes")
    }

    override fun exists(path: Path): Boolean = permitted(path) { Files.exists(path) }

    override fun read(path: Path): ByteArray = permitted(path) { Files.readAllBytes(path) }

    override fun createDirectories(dir: Path) {
        permitted(dir) { Files.createDirectories(dir) }
    }

    override fun writeSynced(path: Path, bytes: ByteArray) = permitted(path) {
        FileOutputStream(path.toFile()).use { out ->
            out.write(bytes)
            out.flush()
            out.fd.sync()
        }
    }

    override fun rename(from: Path, to: Path) {
        permitted(to) {
            try {
                Files.move(from, to, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (e: AtomicMoveNotSupportedException) {
                Files.move(from, to, StandardCopyOption.REPLACE_EXISTING)
            }
        }
    }

    override fun delete(path: Path) {
        permitted(path) { Files.deleteIfExists(path) }
    }

    /** A [SecurityException] from the platform becomes the [IOException] every caller already handles. */
    private inline fun <T> permitted(path: Path, block: () -> T): T = try {
        block()
    } catch (e: SecurityException) {
        throw AccessDeniedException(path.toString(), null, e.message)
    }
}

/**
 * Replaces [path] with [bytes]: writes `<name>.tmp` next to it, forces it to storage, then renames it over [path].
 * A failure at any step leaves [path] exactly as it was, and a process killed at any step leaves either the old file
 * or the new one (a leftover `.tmp` is never read, and the next write replaces it). The temporary file is removed after
 * a failure when that is possible. The directory entry itself is not fsynced (Java has no portable call for it).
 */
fun StoreFiles.replace(path: Path, bytes: ByteArray) {
    path.toAbsolutePath().parent?.let { createDirectories(it) }
    val temp = path.resolveSibling(path.fileName.toString() + ".tmp")
    try {
        writeSynced(temp, bytes)
        rename(temp, path)
    } catch (e: IOException) {
        try {
            delete(temp)
        } catch (cleanup: IOException) {
            e.addSuppressed(cleanup)
        }
        throw e
    }
}

/**
 * Moves an unusable [path] aside to `<name>.unreadable` (or `.unreadable-2`, `-3`, ... if that exists: an earlier
 * kept file is never replaced) and returns where it went. Nothing is deleted.
 */
fun StoreFiles.keepAside(path: Path): Path {
    val base = path.fileName.toString() + ".unreadable"
    val target = generateSequence(1) { it + 1 }
        .map { path.resolveSibling(if (it == 1) base else "$base-$it") }
        .first { !exists(it) }
    rename(path, target)
    return target
}

/**
 * Keeps [bytes] (the content of an unusable [path]) as `<name>.unreadable` (or `-2`, `-3`, ...) next to it, written with
 * [replace], and returns where. [path] itself is left as it is; the caller replaces it afterwards, so a crash in between
 * leaves the unusable file in place to be found again, never a gap.
 */
fun StoreFiles.keepCopy(path: Path, bytes: ByteArray): Path {
    val base = path.fileName.toString() + ".unreadable"
    val target = generateSequence(1) { it + 1 }
        .map { path.resolveSibling(if (it == 1) base else "$base-$it") }
        .first { !exists(it) }
    replace(target, bytes)
    return target
}

/** Why a store could not be written or read, for a person: what kind of problem, and the system's own words. */
data class StoreFailure(val kind: Kind, val detail: String) {
    enum class Kind {
        /** The storage is full (`ENOSPC`). */
        NO_SPACE,

        /** The system refused access to the file. */
        NOT_PERMITTED,

        /** The file could not be read, so nothing is written over it. */
        UNREADABLE,

        /** Any other I/O error. */
        IO,
    }

    companion object {
        fun of(e: IOException): StoreFailure {
            val words = listOfNotNull(e.message, e.cause?.message).joinToString(": ")
            val kind = when {
                e is UnreadableStoreException -> Kind.UNREADABLE
                e is AccessDeniedException -> Kind.NOT_PERMITTED
                words.contains("ENOSPC") || words.contains("No space left", ignoreCase = true) -> Kind.NO_SPACE
                words.contains("EACCES") || words.contains("Permission denied", ignoreCase = true) -> Kind.NOT_PERMITTED
                else -> Kind.IO
            }
            return StoreFailure(kind, words.ifEmpty { e::class.java.simpleName })
        }
    }
}

/** A store refuses to write because its file exists but could not be read (and could not be moved aside). */
class UnreadableStoreException(message: String) : IOException(message)
