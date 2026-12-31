// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.app

import dev.quantumbagel.autobahn.vehicle.automation.StoreFiles
import dev.quantumbagel.autobahn.vehicle.automation.replace
import java.io.IOException
import java.nio.file.Path

/**
 * One failure as it is kept: when, in which version, the kinds of the exceptions (outermost first) and where in
 * Autobahn's code. That includes the libraries in it, because a release has some of Autobahn's code in their classes, where
 * R8 put it (docs/RELEASE.md). Never an exception's message, which can quote what the app was showing, and never another
 * app's or the system's frames. [ended]: the process ended with it; otherwise Autobahn carried on.
 */
data class CrashRecord(
    val atMillis: Long,
    val version: String,
    val ended: Boolean,
    val kinds: List<String>,
    val frames: List<String>,
) {
    companion object {
        private const val OWN = "dev.quantumbagel.autobahn."
        private val LIBRARIES = listOf("androidx.", "android.support.", "kotlin.", "kotlinx.", "rikka.", "moe.shizuku.")

        /** Of Autobahn's own, and as many of the libraries', so that those of a long way through Compose push none of ours out. */
        private const val MAX_FRAMES = 12
        private const val MAX_KINDS = 4

        fun of(e: Throwable, atMillis: Long, version: String, ended: Boolean): CrashRecord {
            val chain = generateSequence(e) { it.cause }.take(MAX_KINDS).toList()
            // The cause is where it went wrong; what wrapped it is only on the way.
            val stacks = chain.asReversed().map(::frames)
            val frames = stacks.firstOrNull { s -> s.any(::own) } ?: stacks.firstOrNull { it.isNotEmpty() }.orEmpty()
            return CrashRecord(
                atMillis, version, ended, chain.map { it.javaClass.name },
                frames.map { "${it.className.removePrefix(OWN)}.${it.methodName}:${it.lineNumber}" },
            )
        }

        private fun own(f: StackTraceElement) = f.className.startsWith(OWN)

        private fun frames(t: Throwable): List<StackTraceElement> {
            var own = 0
            var others = 0
            return t.stackTrace.filter { f ->
                if (own(f)) own++ < MAX_FRAMES else LIBRARIES.any { f.className.startsWith(it) } && others++ < MAX_FRAMES
            }
        }
    }
}

/**
 * The last [KEPT] failures in a small file, newest first. Written while the process is ending, so it is plain text (one
 * line each) through [files] and nothing that would have to be set up first. An unreadable line is left out.
 */
class CrashLog(private val file: Path, private val files: StoreFiles = StoreFiles.SYSTEM) {
    @Synchronized
    fun read(): List<CrashRecord> = try {
        if (files.exists(file)) files.read(file).decodeToString().lineSequence().mapNotNull(::parse).toList() else emptyList()
    } catch (e: IOException) {
        emptyList()
    }

    /** False when it could not be stored; the failure itself is never replaced by one of keeping it. */
    @Synchronized
    fun add(record: CrashRecord): Boolean = write((listOf(record) + read()).take(KEPT))

    @Synchronized
    fun clear(): Boolean = write(emptyList())

    private fun write(records: List<CrashRecord>): Boolean = try {
        files.replace(file, records.joinToString("") { line(it) + "\n" }.encodeToByteArray())
        true
    } catch (e: IOException) {
        false
    }

    private fun line(r: CrashRecord): String = listOf(
        r.atMillis.toString(), if (r.ended) ENDED else CARRIED_ON, r.version,
        r.kinds.joinToString(LIST), r.frames.joinToString(LIST),
    ).joinToString(FIELD) { it.replace(BREAKS, " ") }

    private fun parse(line: String): CrashRecord? {
        val f = line.split(FIELD)
        if (f.size != 5) return null
        val at = f[0].toLongOrNull() ?: return null
        val ended = when (f[1]) {
            ENDED -> true
            CARRIED_ON -> false
            else -> return null
        }
        return CrashRecord(at, f[2], ended, items(f[3]), items(f[4]))
    }

    private fun items(text: String): List<String> = text.split(LIST).filter { it.isNotEmpty() }

    companion object {
        const val KEPT: Int = 20
        private const val FIELD = "\t"
        private const val LIST = "|"
        private const val ENDED = "ended"
        private const val CARRIED_ON = "kept"
        private val BREAKS = Regex("[\\t\\r\\n]")
    }
}
