// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.talk

import dev.quantumbagel.autobahn.assistant.android.journal.JournalFiles
import dev.quantumbagel.autobahn.assistant.android.journal.RecordingProblem
import dev.quantumbagel.autobahn.assistant.android.settings.SettingsIntent
import dev.quantumbagel.autobahn.assistant.android.settings.SettingsPage
import dev.quantumbagel.autobahn.assistant.android.ui.TalkIntent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** "Record what happens" from its switch to the file, through the real runtime and the phone's own ports. */
class RecordingTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun nothingIsWrittenUntilItIsTurnedOnAndAFullPhoneTurnsItOff() = runTest {
        val folder = File(temp.root, "journal")
        var free = Long.MAX_VALUE
        lateinit var files: JournalFiles
        val rig = TalkRig(this, temp.newFolder().toPath(), phone = RigPhone(recordings = { facts -> JournalFiles(folder, File(temp.root, "shared"), facts, {}, free = { free }).also { files = it } })).ready()
        fun ask(words: String) {
            rig.host.openTalk(TalkSurfaceKind.PHONE)
            rig.step()
            rig.phoneRecognizer.ready()
            rig.phoneRecognizer.result(words)
            rig.step()
            files.flush(5_000)
        }
        ask("why is the sky blue")
        rig.host.closeTalk()
        rig.step()
        assertFalse("off by default", folder.exists())

        rig.runtime.onSettingsIntent(SettingsIntent.SetRecording(true))
        rig.step()
        ask("why do leaves turn red")
        val lines = folder.listFiles()!!.single().readLines()
        for (told in listOf("\"service\":\"llm.example.test\"", "\"model\":\"model-x\"", "\"provider_key\":true", "\"access\":{")) assertTrue("$told in ${lines[0]}", told in lines[0])
        val text = lines.joinToString("\n")
        assertFalse(RIG_KEY in text)
        for (step in listOf("\"control\":\"talk\"", "phone, on_device", "why do leaves turn red", "\"what\":\"request\"", "\"what\":\"answer\"", "\"what\":\"turn\"")) assertTrue(step, step in text)

        // The page says how much there is.
        rig.runtime.onSettingsIntent(SettingsIntent.Open(SettingsPage.RECORDING))
        rig.step()
        assertEquals(1, rig.runtime.settings.value.recordings.size)

        // Without room it ends, Talk goes on, and the page says why.
        free = 0
        rig.runtime.onTalkIntent(TalkIntent.End)
        rig.step()
        ask("and why yellow")
        rig.step()
        val now = rig.runtime.settings.value
        assertEquals(RecordingProblem.FULL, now.recordingProblem)
        assertFalse(now.settings.record)
        assertTrue(rig.endpoint.requests.any { "and why yellow" in it.body })
    }
}
