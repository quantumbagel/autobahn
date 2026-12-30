// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.store

import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.Parsed
import dev.quantumbagel.autobahn.core.screen.NamedScreen
import dev.quantumbagel.autobahn.core.screen.ScreenCodec
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import dev.quantumbagel.autobahn.core.screen.withoutTiles
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

/** What happened when a [FileScreenStore] opened its directory. */
sealed interface LoadReport {
    /** Nothing was stored yet; the default screen was written. */
    data object Fresh : LoadReport

    data object Loaded : LoadReport

    /**
     * The main file could not be read ([problem]). It was kept aside as [keptAs] and the store opened from
     * [recoveredFrom] (the backup, or the default screen when no backup was readable).
     */
    data class Recovered(val problem: String, val recoveredFrom: String, val keptAs: Path?) : LoadReport
}

/**
 * A [ScreenStore] in one JSON file under a caller-supplied directory, using only `java.nio`.
 *
 * Every commit writes the whole state to `screens.json.tmp`, forces it to disk, copies the current `screens.json` to
 * `screens.json.bak`, then atomically renames the temporary file over `screens.json`. A reader therefore sees either
 * the old or the new file, never a torn one. On open, an unreadable `screens.json` is moved aside to
 * `screens.json.corrupt-<millis>` (never deleted) and the backup is used; the problem is reported in [loadReport].
 */
class FileScreenStore private constructor(
    private val directory: Path,
    private var state: StoreState,
    val loadReport: LoadReport,
) : ScreenStore {

    override fun read(): StoreState = state

    override fun commit(transaction: StoreTransaction): CommitResult {
        val result = StoreRules.apply(state, transaction)
        if (result !is CommitResult.Committed) return result
        return try {
            write(directory, result.state)
            state = result.state
            result
        } catch (e: IOException) {
            CommitResult.Failed("could not write ${directory.resolve(MAIN)}: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    // A reservation changes no screen, so it must not replace the backup of the last real change.
    override fun reserveRevisions(upTo: Long): Boolean =
        upTo <= state.revisionFloor || replace(state.copy(revisionFloor = upTo), backup = false)

    override fun putNamed(named: List<NamedScreen>): Boolean = replace(state.copy(named = named), backup = true)

    private fun replace(next: StoreState, backup: Boolean): Boolean = try {
        write(directory, next, backup)
        state = next
        true
    } catch (e: IOException) {
        false
    }

    companion object {
        const val MAIN: String = "screens.json"
        const val BACKUP: String = "screens.json.bak"
        const val TEMP: String = "screens.json.tmp"
        const val CORRUPT_PREFIX: String = "screens.json.corrupt-"

        /** Why a store file was not used, as the start of a sentence the app finishes ("… Opened your last backup instead."). */
        private const val DAMAGED: String = "Your saved layouts are damaged"
        private const val NEWER: String = "Your saved layouts are from a newer version of the app"

        private fun newerDocument(document: JsonElement): Boolean =
            ((document as? JsonObject)?.get("schemaVersion") as? JsonPrimitive)?.intOrNull
                ?.let { it > ScreenDocument.CURRENT_SCHEMA_VERSION } == true

        /** The current file format; a newer one is treated as unreadable (and kept aside, not overwritten). */
        const val STORE_FORMAT: Int = 1

        /**
         * Opens (creating if needed) the store in [directory]. Never throws for bad content; I/O errors creating the
         * directory or writing the first file do throw, as there is then no store to return. What is stored opens without the
         * tiles that [tiles] doesn't have, and a saved layout that held nothing else is gone.
         */
        fun open(directory: Path, clock: Clock, tiles: TileRegistry = TileRegistry.EMPTY, default: () -> ScreenDocument): FileScreenStore {
            Files.createDirectories(directory)
            val main = directory.resolve(MAIN)
            if (Files.exists(main)) {
                when (val parsed = readState(main, tiles)) {
                    is Parsed.Ok -> return FileScreenStore(directory, parsed.value, LoadReport.Loaded)
                    is Parsed.Invalid -> {
                        val kept = directory.resolve(CORRUPT_PREFIX + clock.nowMillis())
                        Files.move(main, kept, StandardCopyOption.REPLACE_EXISTING)
                        return recover(directory, clock, tiles, default, parsed.reason, kept)
                    }
                }
            }
            if (Files.exists(directory.resolve(BACKUP))) {
                return recover(directory, clock, tiles, default, "Your saved layouts were missing", null)
            }
            val initial = StoreRules.initial(default(), clock)
            write(directory, initial)
            return FileScreenStore(directory, initial, LoadReport.Fresh)
        }

        private fun recover(
            directory: Path,
            clock: Clock,
            tiles: TileRegistry,
            default: () -> ScreenDocument,
            problem: String,
            kept: Path?
        ): FileScreenStore {
            val backup = directory.resolve(BACKUP)
            val fromBackup = if (Files.exists(backup)) readState(backup, tiles).valueOrNull() else null
            val state = fromBackup ?: StoreRules.initial(default(), clock)
            write(directory, state)
            val from = if (fromBackup != null) "your last backup" else "the default layout"
            return FileScreenStore(directory, state, LoadReport.Recovered(problem, from, kept))
        }

        private fun readState(path: Path, tiles: TileRegistry): Parsed<StoreState> {
            val text = try {
                String(Files.readAllBytes(path), Charsets.UTF_8)
            } catch (e: IOException) {
                return Parsed.Invalid("Your saved layouts couldn't be read")
            }
            val file = try {
                ScreenCodec.json.decodeFromString(StoreFile.serializer(), text)
            } catch (e: IllegalArgumentException) {
                return Parsed.Invalid(DAMAGED)
            }
            if (file.storeFormat > STORE_FORMAT) {
                return Parsed.Invalid(NEWER)
            }
            if (file.history.isEmpty()) return Parsed.Invalid(DAMAGED)
            val history = file.history.map { entry ->
                when (val doc = ScreenCodec.decodeElement(entry.document, tiles)) {
                    is Parsed.Invalid -> return Parsed.Invalid(if (newerDocument(entry.document)) NEWER else DAMAGED)
                    is Parsed.Ok -> HistoryEntry(
                        doc.value,
                        entry.origin,
                        entry.source,
                        entry.requestId,
                        entry.undoTarget,
                        entry.undoSteps,
                        entry.createdAtMillis
                    )
                }
            }
            if (history.zipWithNext().any { (a, b) -> b.revision <= a.revision }) {
                return Parsed.Invalid(DAMAGED)
            }
            val named = file.named.mapNotNull { screen -> screen.layout.withoutTiles(tiles)?.let { NamedScreen(screen.name, it) } }
            return Parsed.Ok(StoreState(withRealSteps(history), named, maxOf(0L, file.revisionFloor)))
        }

        /** Undo passes over a step that changes nothing: what it did was about a tile that is gone. */
        private fun withRealSteps(history: List<HistoryEntry>): List<HistoryEntry> = history.map { entry ->
            var step = entry
            while (step.undoSteps > 0) {
                val target = history.lastOrNull { it.revision == step.undoTarget }?.takeIf { it.document.sameContentAs(entry.document) } ?: break
                step = step.copy(undoTarget = target.undoTarget, undoSteps = minOf(step.undoSteps - 1, target.undoSteps))
            }
            step
        }

        private fun write(directory: Path, state: StoreState, backup: Boolean = true) {
            val file = StoreFile(
                storeFormat = STORE_FORMAT,
                history = state.history.map {
                    EntryFile(
                        ScreenCodec.encodeToElement(it.document),
                        it.origin,
                        it.source,
                        it.requestId,
                        it.undoTarget,
                        it.undoSteps,
                        it.createdAtMillis
                    )
                },
                named = state.named.map { NamedFile(it.name, it.layout) },
                revisionFloor = state.revisionFloor,
            )
            val bytes = ScreenCodec.json.encodeToString(StoreFile.serializer(), file).toByteArray(Charsets.UTF_8)
            val temp = directory.resolve(TEMP)
            val main = directory.resolve(MAIN)
            FileChannel.open(
                temp,
                StandardOpenOption.CREATE,
                StandardOpenOption.WRITE,
                StandardOpenOption.TRUNCATE_EXISTING
            ).use { ch ->
                val buffer = ByteBuffer.wrap(bytes)
                while (buffer.hasRemaining()) ch.write(buffer)
                ch.force(true)
            }
            if (backup && Files.exists(main)) Files.copy(
                main,
                directory.resolve(BACKUP),
                StandardCopyOption.REPLACE_EXISTING
            )
            try {
                Files.move(temp, main, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (e: AtomicMoveNotSupportedException) {
                Files.move(temp, main, StandardCopyOption.REPLACE_EXISTING)
            }
            syncDirectory(directory)
        }

        /** Makes the rename durable where the platform allows opening a directory; elsewhere it is best effort. */
        private fun syncDirectory(directory: Path) {
            try {
                FileChannel.open(directory, StandardOpenOption.READ).use { it.force(true) }
            } catch (e: IOException) {
                // Not supported on every platform; the file itself was already forced.
            }
        }
    }
}

@Serializable
private data class StoreFile(
    val storeFormat: Int,
    val history: List<EntryFile>,
    val named: List<NamedFile> = emptyList(),
    val revisionFloor: Long = 0,
)

@Serializable
private data class EntryFile(
    val document: JsonElement,
    val origin: Origin,
    val source: String? = null,
    val requestId: String? = null,
    val undoTarget: Long? = null,
    val undoSteps: Int = 0,
    val createdAtMillis: Long = 0,
)

@Serializable
private data class NamedFile(val name: String, val layout: ScreenLayout)
