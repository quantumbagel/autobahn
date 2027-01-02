// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.journal

import dev.quantumbagel.autobahn.assistant.journal.Entry
import dev.quantumbagel.autobahn.assistant.journal.Journal
import dev.quantumbagel.autobahn.assistant.journal.JournalLines
import dev.quantumbagel.autobahn.assistant.journal.JournalSink
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.DataInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** [bytes] includes any pictures beside the journal. Only the [fileBytes] of the journal itself are shared. */
data class Recording(val id: String, val sinceMs: Long, val bytes: Long, val fileBytes: Long = bytes)

/** The share request carries a fingerprint of what was displayed, never the conversation. */
class ReviewedRecording private constructor(val recording: Recording, private val digest: ByteArray) {
    internal class Preview(val reviewed: ReviewedRecording, val blocks: List<String>)

    internal fun verifiedBytes(folder: File): ByteArray? =
        read(folder, recording)?.takeIf { MessageDigest.isEqual(digest, fingerprint(it)) }

    companion object {
        private fun fingerprint(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)

        // The writer rolls over after finishing an entry. Bound the read itself even if the file grows.
        private fun read(folder: File, recording: Recording): ByteArray? {
            val file = File(folder, recording.id)
            if (file.name != recording.id || !file.name.endsWith(".jsonl") || !Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS)) return null
            if (recording.fileBytes !in 1L..(JournalLimits().fileBytes * 2) || file.length() != recording.fileBytes) return null
            val bytes = ByteArray(recording.fileBytes.toInt())
            DataInputStream(Files.newInputStream(file.toPath(), NOFOLLOW_LINKS)).use {
                it.readFully(bytes)
                if (it.read() != -1) return null
            }
            return bytes
        }

        /** Split long requests for Android's text layout. Keep every character, including line breaks. */
        internal fun preview(folder: File, recording: Recording): Preview? = runCatching {
            val bytes = read(folder, recording) ?: return null
            val text = bytes.decodeToString(throwOnInvalidSequence = true)
            if (text.isBlank()) return null
            val blocks = buildList {
                var start = 0
                while (start < text.length) {
                    var end = minOf(text.length, start + 2_048)
                    if (end < text.length && text[end - 1].isHighSurrogate()) end--
                    add(text.substring(start, end))
                    start = end
                }
            }
            Preview(ReviewedRecording(recording, fingerprint(bytes)), blocks)
        }.getOrNull()
    }
}

/** Why nothing more is recorded. */
enum class RecordingProblem {
    /** The phone has hardly any room left. */
    FULL,

    /** A file couldn't be written. */
    FAILED,
}

/** The recordings that are kept, for the settings page. */
interface Recordings {
    val problem: StateFlow<RecordingProblem?>

    /** Newest first. Reads the folder. */
    fun kept(): List<Recording>

    /** All of them, and the copy that was shared last. [done] comes on another thread. */
    fun deleteAll(done: () -> Unit)

    /** Show Android's share sheet only for exactly the bytes the person reviewed. */
    fun share(reviewed: ReviewedRecording, unavailable: () -> Unit = {})
}

data class JournalLimits(
    /** What wasn't written to for this long goes. */
    val days: Int = 14,
    /** The oldest go first once there is more than this. */
    val bytes: Long = 100L * 1024 * 1024,
    /** A longer conversation goes on in another file, so that its beginning can go while it still runs. */
    val fileBytes: Long = 8L * 1024 * 1024,
    /** So much always stays free on the phone. */
    val leaveFree: Long = 200L * 1024 * 1024,
    /** Entries that wait to be written. More than that are left out, and counted. */
    val waiting: Int = 2_000,
)

/**
 * Writes a [Journal] into files in [folder], one for each conversation, a line for each entry. A line is with Android as soon as it is
 * written, so if Autobahn ends all of a sudden, only what still waited is lost.
 *
 * Everything happens on a thread of its own: [put] only hands over. A phone without room, or any other failure, ends the recording,
 * says so in [problem] and touches nothing else.
 *
 * Pictures of an app's screen belong into a folder beside a file, with its name without `.jsonl`: whatever deletes, counts or prunes a
 * recording here takes that folder with it.
 *
 * @param shared where the copy lies that another app may read.
 * @param send shows the share sheet for that copy.
 * @param withoutKeys a line without Autobahn's own keys. Everything else stands in a recording as it was said and shown.
 */
class JournalFiles(
    private val folder: File,
    private val shared: File,
    facts: () -> Map<String, Any?>,
    private val send: (File) -> Unit,
    private val limits: JournalLimits = JournalLimits(),
    private val now: () -> Long = System::currentTimeMillis,
    private val free: (File) -> Long = File::getUsableSpace,
    private val withoutKeys: (String) -> String = { it },
) : JournalSink, Recordings {
    private val queue = LinkedBlockingQueue<Runnable>()
    private val writer = ThreadPoolExecutor(1, 1, 10, TimeUnit.SECONDS, queue) { work ->
        Thread(work, "assistant-journal").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }.apply { allowCoreThreadTimeOut(true) }
    private val problems = MutableStateFlow<RecordingProblem?>(null)
    override val problem: StateFlow<RecordingProblem?> = problems.asStateFlow()

    // Only the writer's thread uses these.
    private val lines = JournalLines(facts)
    private var out: FileOutputStream? = null
    private var file: File? = null
    private var conversation: String? = null
    private var written = 0L
    private var part = 0
    private var following = false

    @Volatile
    private var lost = 0

    override fun put(entry: Entry) {
        if (problems.value != null) return
        if (queue.size >= limits.waiting) lost++ else writer.execute { write(entry) }
    }

    /** Tries again after a [problem]. */
    fun again() {
        problems.value = null
    }

    /** Waits until everything handed over so far is written, but not longer than [ms]. */
    fun flush(ms: Long) {
        runCatching { writer.submit {}.get(ms, TimeUnit.MILLISECONDS) }
    }

    private fun write(entry: Entry) {
        if (problems.value != null) return
        try {
            // Somebody can have deleted it over USB. What is written to it then is nowhere.
            if (out == null || entry.conversation != conversation || written >= limits.fileBytes || file?.exists() != true) open(entry)
            val line = try {
                lines.line(entry)
            } catch (e: Exception) {
                // The recording goes on without it, and says so.
                """{"at":${entry.atMs},"up":${entry.upMs},"what":"error","where":"journal","left_out":"${entry.what.name.lowercase()}","stack":"${e.javaClass.simpleName}"}"""
            }
            append(line)
            if (lost > 0) {
                append("""{"at":${entry.atMs},"up":${entry.upMs},"what":"error","where":"journal","lost":$lost}""")
                lost = 0
            }
        } catch (_: IOException) {
            fail(if (free(folder) < limits.leaveFree) RecordingProblem.FULL else RecordingProblem.FAILED)
        } catch (_: SecurityException) {
            fail(RecordingProblem.FAILED)
        }
    }

    private fun append(line: String) {
        val bytes = (withoutKeys(line) + "\n").toByteArray()
        checkNotNull(out).write(bytes)
        written += bytes.size
    }

    private fun open(first: Entry) {
        close()
        part = if (first.conversation == conversation) part + 1 else 1
        conversation = first.conversation
        folder.mkdirs()
        prune()
        if (free(folder) < limits.leaveFree) throw IOException("no room")
        val name = NAME.format(Instant.ofEpochMilli(first.atMs)) + "-" + first.conversation.filter { it.isLetterOrDigit() || it == '-' } + if (part > 1) ".$part" else ""
        out = FileOutputStream(File(folder, name + END).also { file = it }, true)
        written = 0
        append(lines.first(first))
    }

    private fun close() {
        runCatching { out?.close() }
        out = null
    }

    private fun fail(why: RecordingProblem) {
        close()
        if (problems.value == null) problems.value = why
    }

    private fun prune() {
        val oldest = now() - TimeUnit.DAYS.toMillis(limits.days.toLong())
        var bytes = 0L
        for (file in files().sortedByDescending { it.lastModified() }) {
            bytes += size(file)
            if (file.lastModified() < oldest || bytes > limits.bytes - limits.fileBytes) remove(file)
        }
    }

    private fun files(): List<File> = folder.listFiles().orEmpty().filter { it.name.endsWith(END) }

    private fun pictures(file: File) = File(folder, file.name.removeSuffix(END))

    private fun size(file: File) = file.length() + pictures(file).walkTopDown().filter { it.isFile }.sumOf { it.length() }

    private fun remove(file: File) {
        pictures(file).deleteRecursively()
        file.delete()
    }

    override fun kept(): List<Recording> = files().map { f ->
        val since = runCatching { Instant.from(NAME.parse(f.name.take(LENGTH))).toEpochMilli() }.getOrDefault(f.lastModified())
        Recording(f.name, since, size(f), f.length())
    }.sortedByDescending { it.sinceMs }

    override fun deleteAll(done: () -> Unit) = writer.execute {
        close()
        folder.deleteRecursively()
        shared.deleteRecursively()
        done()
    }

    override fun share(reviewed: ReviewedRecording, unavailable: () -> Unit) = writer.execute {
        val copy = runCatching {
            // Check after queued writes. Copy the checked bytes, without reopening the live journal.
            val bytes = reviewed.verifiedBytes(folder) ?: return@runCatching null
            shared.deleteRecursively()
            shared.mkdirs()
            // Never reuse a FileProvider URI. A recipient might still hold its previous grant.
            val dir = Files.createTempDirectory(shared.toPath(), "share-")
            Files.write(dir.resolve(reviewed.recording.id), bytes, CREATE_NEW).toFile()
        }.getOrNull()
        if (copy != null) send(copy) else unavailable()
    }

    /** If Autobahn crashes, the reason is the last line. Whoever dealt with crashes before still does. */
    fun follow(journal: Journal) {
        if (following) return
        following = true
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            try {
                if (journal.on) {
                    journal.failed("crash in ${thread.name}", e)
                    flush(CRASH_MS)
                }
            } finally {
                before?.uncaughtException(thread, e)
            }
        }
    }

    companion object {
        /** In the folder that Android never backs up. `tools/assistant_log.py` reads it there. */
        const val FOLDER = "assistant-journal"

        /** Under the app's cache; the one folder of recordings its file provider lends from. */
        const val SHARED = "shared-recordings"
        private const val END = ".jsonl"
        private const val PATTERN = "yyyyMMdd-HHmmss"
        private const val LENGTH = PATTERN.length
        private val NAME = DateTimeFormatter.ofPattern(PATTERN).withZone(ZoneOffset.UTC)
        private const val CRASH_MS = 1_000L
    }
}
