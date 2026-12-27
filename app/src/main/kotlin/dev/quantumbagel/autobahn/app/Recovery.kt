// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.app

import android.content.Context
import android.content.Intent
import android.os.Process
import android.os.StrictMode
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * What Autobahn does about its own failures, all of it on the phone: a small record of each ([log]), a safe start after
 * two failed ones ([safeStart]), and tiles that stay stopped once they took it down ([tiles]).
 */
class Recovery(
    val starts: StartGuard,
    val log: CrashLog,
    private val version: String,
    private val now: () -> Long = System::currentTimeMillis,
) {
    val tiles: TileGuard = TileGuard(starts)

    /** Decided before anything is built and the same for as long as the process lives. */
    val safeStart: Boolean get() = starts.safe

    private val written = ConcurrentHashMap<String, Long>()
    private val drawn = MutableStateFlow(false)

    /** The process is ending with [e]. Keeps the record and counts the start; must not throw. */
    fun crashed(e: Throwable, thread: Thread = Thread.currentThread()) {
        runCatching { starts.crashed() }
        val tile = runCatching { tiles.blame(e, thread) }.getOrNull()
        runCatching { log.add(CrashRecord.of(e, now(), version, ended = true, tile = tile)) }
    }

    /** Autobahn carries on after [e]. The same kind is kept once in [REPEAT_MS], so one that repeats fills nothing. */
    fun carriedOn(e: Throwable, tile: String? = null) {
        val record = CrashRecord.of(e, now(), version, ended = false, tile = tile)
        val key = record.kinds.first() + record.frames.firstOrNull().orEmpty()
        val last = written[key]
        if (last != null && record.atMillis - last < REPEAT_MS) return
        written[key] = record.atMillis
        log.add(record)
    }

    /** The car's picture failed and is drawn again; a tile that did it is stopped first. */
    fun pictureFailed(e: Throwable) = carriedOn(e, tiles.blame(e))

    /** Home was drawn: the start is good once it has lasted a moment. */
    fun homeDrawn() {
        drawn.value = true
    }

    /** Waits for the start to prove itself: a moment after Home was drawn, or longer without a screen. */
    suspend fun settle() {
        withTimeoutOrNull(NO_SCREEN_MS) { drawn.first { it } }
        delay(DRAWN_MS)
        starts.settled()
    }

    /** Keeps what ended the process, then lets Android end it as always. */
    fun install() {
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            crashed(e, thread)
            if (before != null) before.uncaughtException(thread, e) else Process.killProcess(Process.myPid())
        }
    }

    companion object {
        const val REPEAT_MS: Long = 60_000
        const val DRAWN_MS: Long = 10_000
        const val NO_SCREEN_MS: Long = 50_000
        private const val DIR = "health"

        /**
         * Reads the last starts' file (the one file read on the main thread before the first frame: everything after it
         * depends on the answer) and catches what fails from here on.
         */
        fun open(context: Context): Recovery {
            val policy = StrictMode.allowThreadDiskReads()
            try {
                val dir: Path = context.noBackupFilesDir.toPath().resolve(DIR)
                val version = version(context)
                val starts = StartGuard(dir.resolve("starts"), version)
                starts.begin { ExitReasons.endedBadly(context, it) }
                return Recovery(starts, CrashLog(dir.resolve("crashes")), version).also { it.install() }
            } finally {
                StrictMode.setThreadPolicy(policy)
            }
        }

        private fun version(context: Context): String = runCatching {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            "${info.versionName} (${info.longVersionCode})"
        }.getOrDefault("?")

        /** Ends this process and opens Autobahn again. */
        fun restart(context: Context) {
            val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)?.component ?: return
            context.startActivity(Intent.makeRestartActivityTask(launch))
            Process.killProcess(Process.myPid())
        }
    }
}
