// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.settings

import dev.quantumbagel.autobahn.assistant.android.R
import dev.quantumbagel.autobahn.assistant.android.TEST_KEY
import dev.quantumbagel.autobahn.assistant.android.control.ServiceState
import dev.quantumbagel.autobahn.assistant.android.journal.JournalFiles
import dev.quantumbagel.autobahn.assistant.android.journal.ReviewedRecording
import dev.quantumbagel.autobahn.assistant.android.provider.ConnectionTestResult
import dev.quantumbagel.autobahn.assistant.android.settle
import dev.quantumbagel.autobahn.assistant.android.vault
import dev.quantumbagel.autobahn.assistant.gate.AppPermissions
import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.assistant.memory.InMemoryPreferenceStore
import dev.quantumbagel.autobahn.assistant.memory.LongTermMemory
import dev.quantumbagel.autobahn.assistant.people.PeopleBook
import dev.quantumbagel.autobahn.assistant.port.Contact
import dev.quantumbagel.autobahn.assistant.tool.PrivateData
import dev.quantumbagel.autobahn.assistant.ways.WayBook
import dev.quantumbagel.autobahn.core.Clock
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SettingsControllerTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val prefs = InMemoryKeyValueStore()
    private val vaults = CredentialField.entries.associateWith { vault() }
    private val people = PeopleBook(InMemoryPreferenceStore(), Clock { 0 })
    private val address = "https://one.example.test/v1"
    private val phone = object : SpecialAccessControls, SystemScreens {
        override fun mediaAccess() = false
        override fun assistedControl() = ServiceState.OFF
        override fun restrictedSettingsLikely() = false
        override fun notificationAccess() = false
        override fun accessibility() = Unit
        override fun appInfo() = Unit
    }

    private fun TestScope.controller(
        files: JournalFiles? = null,
        store: AssistantSettingsStore = AssistantSettingsStore(prefs),
        permissions: AppPermissions? = null,
        tester: suspend () -> ConnectionTestResult = { ConnectionTestResult.Ok },
    ) = SettingsController(
        store, vaults, LongTermMemory(InMemoryPreferenceStore(), Clock { 0 }), phone, phone, backgroundScope,
        tester = tester, permissions = { permissions }, people = people, ways = WayBook(InMemoryPreferenceStore()),
        recordings = files, privateData = PrivateData.entries.toSet(),
    )

    @Test
    fun aFailedOrInterruptedReplacementStaysOffUntilExplicitlyEnabled() = runTest {
        var result: ConnectionTestResult = ConnectionTestResult.Ok
        val controller = controller { delay(100); result }
        fun connect(model: String, key: String = "", url: String = address) =
            controller.onIntent(SettingsIntent.Connect(url, model, key))
        fun paused() {
            val saved = AssistantSettingsStore(prefs).state.value
            assertFalse(saved.enabled)
            assertFalse(saved.tested)
            assertFalse(controller.state.value.isSetUp)
        }

        connect("first", TEST_KEY)
        settle()
        assertTrue(controller.state.value.isSetUp)
        assertTrue(controller.state.value.settings.enabled)
        result = ConnectionTestResult.ToolsRefused(400)
        connect("second")
        paused()
        settle()
        assertEquals(result, controller.state.value.testResult)
        paused()
        controller.onIntent(SettingsIntent.SetEnabled(true))
        assertTrue(controller.state.value.settings.enabled)
        assertFalse(controller.state.value.isSetUp)

        result = ConnectionTestResult.Ok
        connect("first")
        settle()
        assertTrue(controller.state.value.isSetUp)
        connect("first", "another-key-same-tail-1234")
        settle(10)
        controller.onIntent(SettingsIntent.Open(SettingsPage.MAIN))
        settle()
        paused()

        connect("first")
        settle()
        result = ConnectionTestResult.Unauthorized(401)
        connect("first", TEST_KEY, "https://two.example.test/v1")
        settle()
        paused()
    }

    @Test
    fun sharingChoicesPrecedeSetupAndAllowingControlDoesNotShareTheScreen() = runTest {
        val app = "org.example.music"
        prefs.put("grant.$app", "CONTROL,SHARE_SCREEN")
        val store = AssistantSettingsStore(prefs)
        val live = AppPermissions(store.grantStore)
        assertFalse(live.controlGranted(app) || live.shareGranted(app))
        assertTrue(live.withdrawn(app, Grant.CONTROL) && live.withdrawn(app, Grant.SHARE_SCREEN))
        val controller = controller(store = store, permissions = live)
        val kept = setOf(PrivateData.MESSAGES, PrivateData.CALENDAR)
        kept.forEach { controller.onIntent(SettingsIntent.SetSharing(it, false)) }
        controller.onIntent(SettingsIntent.Connect(address, "first", TEST_KEY))
        settle()
        assertEquals(kept, controller.state.value.settings.onPhone)

        fun grant(which: Grant, on: Boolean) = controller.onIntent(SettingsIntent.SetGrant(app, which, on))
        grant(Grant.CONTROL, true)
        assertTrue(live.controlGranted(app))
        assertFalse(live.shareGranted(app))
        assertEquals(setOf(Grant.CONTROL), AssistantSettingsStore(prefs).state.value.grants[app])
        grant(Grant.SHARE_SCREEN, true)
        assertTrue(live.shareGranted(app))
        grant(Grant.SHARE_SCREEN, false)
        grant(Grant.CONTROL, false)
        grant(Grant.CONTROL, true)
        assertFalse(live.shareGranted(app))
        val reloaded = AppPermissions(AssistantSettingsStore(prefs).grantStore)
        assertTrue(reloaded.controlGranted(app))
        assertTrue(reloaded.withdrawn(app, Grant.SHARE_SCREEN))
        assertFalse(reloaded.shareGranted(app))

        grant(Grant.SHARE_SCREEN, true)
        controller.onIntent(SettingsIntent.Connect("https://two.example.test/v1", "first", TEST_KEY))
        settle()
        assertTrue(live.controlGranted(app))
        assertFalse("a new provider needs its own yes", live.shareGranted(app))
        assertFalse(AssistantSettingsStore(prefs).state.value.granted(app, Grant.SHARE_SCREEN))
    }

    @Test
    fun aPhoneWithoutNotificationSettingsExplainsWhereToAllowMusic() = runTest {
        val controller = controller()
        controller.onIntent(SettingsIntent.OpenNeed("music"))
        val row = controller.state.value.needs.single { it.need.id == "music" }
        assertEquals(R.string.assistant_music_access_unavailable, row.openFailure)
    }

    @Test
    fun recordingsAndNamesCanBeRemovedAfterLosingTheKeyAndRestarting() = runTest {
        val folder = temp.newFolder()
        val shared = mutableListOf<String>()
        val files = JournalFiles(folder, temp.newFolder(), { emptyMap() }, { shared += it.readText() })
        val first = controller(files)
        first.onIntent(SettingsIntent.Connect(address, "first", TEST_KEY))
        settle()
        first.onIntent(SettingsIntent.SetRecording(true))
        val file = File(folder, "example.jsonl")
        val line = "{\"what\":\"you\",\"text\":\"".padEnd(2_047) + "\uD83D\uDE99 sample\"}"
        file.writeText(line)
        people.learn("Cousin", Contact("one", "Taylor Example", emptyList()))
        first.onIntent(SettingsIntent.RemoveCredential(CredentialField.PROVIDER_KEY))

        val restarted = controller(files)
        assertTrue(restarted.state.value.settings.record)
        assertFalse(restarted.state.value.settings.enabled)
        assertTrue(restarted.state.value.memory.isEmpty())
        restarted.onIntent(SettingsIntent.Open(SettingsPage.PRIVACY))
        val recording = restarted.state.value.recordings.single()
        val preview = requireNotNull(ReviewedRecording.preview(folder, recording))
        assertEquals(line, preview.blocks.joinToString(""))
        assertFalse(preview.blocks.first().last().isHighSurrogate())
        val share = SettingsIntent.ShareRecording(preview.reviewed)
        assertFalse(share.toString().contains("sample"))
        restarted.onIntent(share)
        restarted.onIntent(SettingsIntent.SetRecording(false))
        val lastEntry = """{"what":"settings"}"""
        file.appendText("\n$lastEntry")
        restarted.onIntent(share)
        files.flush(5_000)
        assertTrue("an active or changed recording can't be shared", shared.isEmpty())
        val current = restarted.state.value.recordings.single()
        val latest = requireNotNull(ReviewedRecording.preview(folder, current))
        assertEquals("$line\n$lastEntry", latest.blocks.joinToString(""))
        val reviewed = SettingsIntent.ShareRecording(latest.reviewed)
        file.writeText(file.readText().replace("sample", "secret"))
        assertTrue(file.setLastModified(current.sinceMs))
        assertEquals("metadata alone is identical", current, files.kept().single())
        restarted.onIntent(reviewed)
        files.flush(5_000)
        settle()
        assertTrue(restarted.state.value.recordingChanged)
        assertTrue("different bytes require another review", shared.isEmpty())
        restarted.onIntent(SettingsIntent.ShareRecording(requireNotNull(ReviewedRecording.preview(folder, current)).reviewed))
        files.flush(5_000)
        assertEquals(listOf(file.readText()), shared)
        restarted.onIntent(SettingsIntent.DeleteRecordings)
        files.flush(5_000)
        settle()
        assertTrue(restarted.state.value.recordings.isEmpty())
        restarted.onIntent(SettingsIntent.Open(SettingsPage.MEMORY))
        assertEquals("Cousin", restarted.state.value.peopleNames.single().first)
        restarted.onIntent(SettingsIntent.ForgetAllMemory)
        assertTrue(people.names().isEmpty())
        assertFalse(AssistantSettingsStore(prefs).state.value.record)
    }
}
