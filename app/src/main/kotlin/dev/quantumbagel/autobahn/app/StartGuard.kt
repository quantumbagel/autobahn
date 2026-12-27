// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.app

import dev.quantumbagel.autobahn.vehicle.automation.StoreFiles
import dev.quantumbagel.autobahn.vehicle.automation.replace
import java.io.IOException
import java.nio.file.Path
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A start that has neither settled nor failed yet, by its process. */
data class RunningStart(val pid: Int, val atMillis: Long)

/**
 * Counts starts that failed in a row, and keeps which tiles were stopped. One small file, read once before anything
 * else is built; without it, or when it cannot be read, Autobahn starts as usual.
 *
 * A start fails when the process crashes before [settled]. One that ended without a word (Autobahn hung, or native code
 * crashed) is only known at the next [begin], which asks [endedBadly] about it. After [FAILURES] in a row the start is a
 * safe one ([safe]), and it stays so until the person says [startNormally] or Autobahn is updated.
 */
class StartGuard(
    private val file: Path,
    private val version: String,
    private val files: StoreFiles = StoreFiles.SYSTEM,
) {
    private data class Record(
        val version: String,
        val failed: Int = 0,
        val running: RunningStart? = null,
        val stopped: Set<String> = emptySet(),
    )

    private var record = Record(version)
    private var over = false
    private val stoppedFlow = MutableStateFlow<Set<String>>(emptySet())

    /** Tiles that took Autobahn down and are not drawn until the person tries them again. */
    val stopped: StateFlow<Set<String>> = stoppedFlow.asStateFlow()

    /** This start uses the built-in layout and leaves out what may have failed. Decided by [begin]. */
    @Volatile
    var safe: Boolean = false
        private set

    /** Reads what the last starts came to and says whether this one is a safe one. Writes nothing: [running] does. */
    @Synchronized
    fun begin(endedBadly: (RunningStart) -> Boolean = { false }): Boolean {
        val last = load()
        val again = last.running?.let { runCatching { endedBadly(it) }.getOrDefault(false) } == true
        // An update may be what repairs it, so it gets its own two tries.
        val failed = if (last.version != version) 0 else last.failed + if (again) 1 else 0
        record = Record(version, failed, stopped = last.stopped)
        stoppedFlow.value = last.stopped
        safe = failed >= FAILURES
        return safe
    }

    /** Notes the running start, so that its end can be asked about if it never says anything again. */
    @Synchronized
    fun running(start: RunningStart) {
        if (!over) store(record.copy(running = start))
    }

    /** The process is ending with a crash. Counts only while the start has not settled. */
    @Synchronized
    fun crashed() {
        if (over) return
        over = true
        store(record.copy(failed = record.failed + 1, running = null))
    }

    /** This start is good. A safe one stays counted: the next is safe too, until [startNormally]. */
    @Synchronized
    fun settled() {
        if (over) return
        over = true
        store(record.copy(failed = if (safe) record.failed else 0, running = null))
    }

    /** The next start is an ordinary one. If that fails too, the one after it is safe again. */
    @Synchronized
    fun startNormally(): Boolean {
        over = true
        return store(record.copy(failed = FAILURES - 1, running = null))
    }

    @Synchronized
    fun stop(tile: String) = keepStopped(record.stopped + tile)

    /** The person wants the tile back. */
    @Synchronized
    fun retry(tile: String) = keepStopped(record.stopped - tile)

    private fun keepStopped(tiles: Set<String>) {
        if (tiles == record.stopped) return
        stoppedFlow.value = tiles
        store(record.copy(stopped = tiles))
    }

    private fun store(next: Record): Boolean {
        record = next
        return try {
            files.replace(file, encode(next).encodeToByteArray())
            true
        } catch (e: IOException) {
            false
        }
    }

    private fun load(): Record = try {
        if (files.exists(file)) decode(files.read(file).decodeToString()) else Record(version)
    } catch (e: IOException) {
        Record(version)
    }

    private fun encode(r: Record): String = buildString {
        appendLine("version ${r.version}")
        appendLine("failed ${r.failed}")
        r.running?.let { appendLine("running ${it.pid} ${it.atMillis}") }
        r.stopped.forEach { appendLine("stopped $it") }
    }

    private fun decode(text: String): Record {
        var r = Record(version = "")
        for (line in text.lineSequence()) {
            val value = line.substringAfter(' ', "").trim()
            if (value.isEmpty()) continue
            when (line.substringBefore(' ')) {
                "version" -> r = r.copy(version = value)
                "failed" -> r = r.copy(failed = (value.toIntOrNull() ?: 0).coerceIn(0, MAX_COUNT))
                "stopped" -> r = r.copy(stopped = r.stopped + value)
                "running" -> {
                    val pid = value.substringBefore(' ').toIntOrNull()
                    val at = value.substringAfter(' ', "").toLongOrNull()
                    if (pid != null && at != null) r = r.copy(running = RunningStart(pid, at))
                }
            }
        }
        return r
    }

    companion object {
        const val FAILURES: Int = 2
        private const val MAX_COUNT = 1_000
    }
}
