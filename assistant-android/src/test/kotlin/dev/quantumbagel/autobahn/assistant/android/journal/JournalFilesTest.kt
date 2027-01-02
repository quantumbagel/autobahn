// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.journal

import dev.quantumbagel.autobahn.assistant.android.FakeCipher
import dev.quantumbagel.autobahn.assistant.android.MemoryStorage
import dev.quantumbagel.autobahn.assistant.android.TEST_KEY
import dev.quantumbagel.autobahn.assistant.android.RecordingHttp
import dev.quantumbagel.autobahn.assistant.android.provider.CredentialVault
import dev.quantumbagel.autobahn.assistant.android.provider.ProviderTarget
import dev.quantumbagel.autobahn.assistant.android.provider.VaultChatProvider
import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.journal.Journal
import dev.quantumbagel.autobahn.assistant.journal.Noted
import dev.quantumbagel.autobahn.assistant.session.UserInput
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.TimeUnit

/** What happens to a recording on the phone: it stays bounded, ends rather than harm anything, and goes when it is deleted. */
@OptIn(ExperimentalCoroutinesApi::class)
class JournalFilesTest {
    @get:Rule
    val temp = TemporaryFolder()
    private val folder get() = File(temp.root, "journal")
    private val shared get() = File(temp.root, "shared")
    private val sent = ArrayList<File>()
    private var at = 1_767_100_000_000
    private var free = Long.MAX_VALUE

    private fun files(limits: JournalLimits = JournalLimits(), withoutKeys: (String) -> String = { it }) =
        JournalFiles(folder, shared, { mapOf("version" to "test") }, { sent += it }, limits, now = { at }, free = { free }, withoutKeys)

    private fun journal(files: JournalFiles) = Journal(wall = { at }).apply {
        conversation = "a-c1"
        to(files)
    }

    private fun names() = folder.list().orEmpty().sorted()

    @Test
    fun `a file for each conversation, each with its own first line, and the oldest go first`() {
        val files = files(JournalLimits(bytes = 40_000, fileBytes = 10_000))
        val journal = journal(files)
        repeat(12) { n ->
            journal.conversation = "a-c$n"
            at += 60_000
            repeat(8) { journal.note(Noted.YOU) { mapOf("text" to "x".repeat(1_000)) } }
            files.flush(5_000)
            // Files of one test are as old as the clock says.
            File(folder, names().last()).setLastModified(at)
        }
        val kept = files.kept()
        assertTrue("${kept.size} of 12 stay", kept.size in 2..5)
        assertTrue("${kept.sumOf { it.bytes }}", kept.sumOf { it.bytes } <= 40_000)
        assertTrue("the newest first", kept.first().id.endsWith("a-c11.jsonl"))
        kept.forEach { r -> assertTrue(File(folder, r.id).readLines().first().contains("\"what\":\"start\"")) }

        // A long conversation goes on in another file, which can be read by itself.
        repeat(20) { journal.note(Noted.YOU) { mapOf("text" to "y".repeat(1_000)) } }
        files.flush(5_000)
        assertTrue("${names()}", names().any { it.endsWith("a-c11.2.jsonl") })
        assertTrue(File(folder, names().last()).readLines().first().contains("\"what\":\"start\""))

        folder.listFiles()!!.forEach { it.setLastModified(at) }
        at += TimeUnit.DAYS.toMillis(20)
        journal.conversation = "b-c1"
        journal.note(Noted.YOU)
        files.flush(5_000)
        assertEquals("two weeks are over", 1, files.kept().size)
    }

    @Test
    fun `a full phone or a folder that can't be written ends the recording and nothing else`() {
        val files = files()
        val journal = journal(files)
        journal.note(Noted.YOU)
        files.flush(5_000)
        free = 1_000
        journal.conversation = "a-c2"
        journal.note(Noted.YOU)
        files.flush(5_000)
        assertEquals(RecordingProblem.FULL, files.problem.value)
        assertEquals("what was there stays", 1, files.kept().size)
        journal.note(Noted.YOU)
        free = Long.MAX_VALUE
        files.again()
        journal.note(Noted.YOU)
        files.flush(5_000)
        assertEquals(null, files.problem.value)
        assertEquals(2, files.kept().size)

        val blocked = JournalFiles(temp.newFile("a-file"), shared, { emptyMap() }, {}, free = { Long.MAX_VALUE })
        journal.to(blocked)
        journal.note(Noted.YOU)
        blocked.flush(5_000)
        assertEquals(RecordingProblem.FAILED, blocked.problem.value)
    }

    @Test
    fun `sharing lends one copy, and deleting takes that too, with pictures beside a recording`() {
        val files = files()
        val journal = journal(files)
        journal.note(Noted.YOU) { mapOf("text" to "hello") }
        files.flush(5_000)
        val id = files.kept().single().id
        File(folder, id.removeSuffix(".jsonl")).apply { mkdirs() }.resolve("1.png").writeBytes(ByteArray(5_000))
        val recording = files.kept().single()
        assertTrue("they count", recording.bytes > 5_000)
        assertNull(ReviewedRecording.preview(folder, recording.copy(id = "../../somewhere/else.jsonl")))
        val preview = requireNotNull(ReviewedRecording.preview(folder, recording))
        assertFalse("review alone leaves no shareable file", shared.exists())
        files.share(preview.reviewed)
        files.flush(5_000)
        assertEquals(listOf(id), sent.map { it.name })
        val first = sent.single()
        assertEquals(shared, first.parentFile?.parentFile)
        assertEquals(preview.blocks.joinToString(""), first.readText())

        // A queued entry may be written after the UI's metadata check and before the copy.
        journal.note(Noted.YOU) { mapOf("text" to "not reviewed") }
        files.share(preview.reviewed)
        files.flush(5_000)
        assertEquals(listOf(first), sent)
        assertEquals(preview.blocks.joinToString(""), first.readText())
        val latest = requireNotNull(ReviewedRecording.preview(folder, files.kept().single()))
        files.share(latest.reviewed)
        files.flush(5_000)
        assertEquals(2, sent.size)
        assertFalse("an old URI must never expose a later share", first.exists())
        assertEquals(latest.blocks.joinToString(""), sent.last().readText())

        var done = false
        files.deleteAll { done = true }
        files.flush(5_000)
        assertTrue(done && names().isEmpty() && !shared.exists())
        // It still records, into a file that begins as every other does.
        journal.note(Noted.YOU) { mapOf("text" to "again") }
        files.flush(5_000)
        assertEquals(1, File(folder, names().single()).readLines().count { "\"what\":\"start\"" in it })
    }

    @Test
    fun `the key that a request goes out with is in no recording`() = runTest {
        val vault = CredentialVault(MemoryStorage(), FakeCipher()).apply { set(TEST_KEY) }
        // The service is no help: it says the key back in what it answers.
        val http = RecordingHttp().apply { lines = listOf("""data: {"choices":[{"delta":{"content":"Your Authorization: Bearer $TEST_KEY was fine."}}]}""", "data: [DONE]") }
        val rig = AssistantRig(
            { testScheduler.currentTime }, backgroundScope,
            provider = VaultChatProvider(http, { ProviderTarget("https://llm.example.test/v1/chat", "model-x") }, vault),
        )
        val files = files(withoutKeys = vault::takenOutOf)
        rig.metrics.journal.to(files)
        rig.session.submit(UserInput.Typed("hello"))
        files.flush(5_000)
        assertEquals("Bearer $TEST_KEY", http.requests.single().headers["Authorization"])
        val text = folder.listFiles()!!.single().readText()
        assertTrue(text, "was fine" in text)
        assertFalse(text, TEST_KEY in text)
    }
}
