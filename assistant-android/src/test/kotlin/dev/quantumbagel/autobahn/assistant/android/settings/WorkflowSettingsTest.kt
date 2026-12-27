// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.settings

import dev.quantumbagel.autobahn.assistant.android.FakeCipher
import dev.quantumbagel.autobahn.assistant.android.MemoryStorage
import dev.quantumbagel.autobahn.assistant.android.provider.CredentialVault
import dev.quantumbagel.autobahn.assistant.memory.InMemoryPreferenceStore
import dev.quantumbagel.autobahn.assistant.memory.LongTermMemory
import dev.quantumbagel.autobahn.assistant.memory.Preference
import dev.quantumbagel.autobahn.assistant.memory.PreferenceStore
import dev.quantumbagel.autobahn.assistant.workflow.Workflow
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowBook
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowOp
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowStep
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowStore
import dev.quantumbagel.autobahn.core.Clock
import kotlinx.coroutines.CoroutineScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import kotlin.coroutines.EmptyCoroutineContext

class WorkflowSettingsTest {
    private class Store(var entries: List<Workflow> = emptyList()) : WorkflowStore {
        var loads = 0
        var saves = 0
        var failLoad = false
        var failSave = false

        override fun load(): List<Workflow> {
            loads++
            if (failLoad) throw IOException("/secret/path")
            return entries
        }

        override fun save(entries: List<Workflow>) {
            if (failSave) throw IOException("/secret/path")
            saves++
            this.entries = entries
        }
    }

    private class Preferences(private val kept: InMemoryPreferenceStore) : PreferenceStore by kept {
        var failSave = false

        override fun save(preferences: List<Preference>) {
            if (failSave) throw IOException("/secret/path")
            kept.save(preferences)
        }
    }

    private val store = Store(listOf(workflow("Workbench"), workflow("Morning drive")))
    private val book = WorkflowBook(store)
    private val preferences = Preferences(InMemoryPreferenceStore(listOf(Preference("music", "jazz", 0, 0))))

    private fun workflow(name: String) = Workflow(name, listOf(WorkflowStep(WorkflowOp.CLOSE, "app:com.example.abacus")))

    private fun controller() = SettingsController(
        store = AssistantSettingsStore(InMemoryKeyValueStore()),
        vaults = CredentialField.entries.associateWith { CredentialVault(MemoryStorage(), FakeCipher()) },
        memory = LongTermMemory(preferences, Clock { 0 }),
        access = object : SpecialAccessControls {
            override fun mediaAccess() = SpecialAccessState()
            override fun setMediaAccessComponent(on: Boolean) = Unit
            override fun assistedControl() = SpecialAccessState()
            override fun setAssistedControlComponent(on: Boolean) = Unit
            override fun restrictedSettingsLikely() = false
        },
        screens = object : SystemScreens {
            override fun notificationAccess() = Unit
            override fun accessibility() = Unit
            override fun appInfo() = Unit
        },
        scope = CoroutineScope(EmptyCoroutineContext),
        tester = { error("Unexpected connection test") },
        apps = { emptyList() },
        permissions = { null },
        checkTools = { error("Unexpected tool test") },
        checkSearch = { error("Unexpected search") },
        workflows = book,
    )

    private fun onMemoryPage() = controller().apply { onIntent(SettingsIntent.Open(SettingsPage.MEMORY)) }

    private val SettingsController.names get() = state.value.workflows.map { it.name }

    @Test
    fun `workflows are read only for the Memory page`() {
        val c = controller()
        c.onIntent(SettingsIntent.Open(SettingsPage.VOICE))
        c.onIntent(SettingsIntent.Refresh)
        assertEquals(0, store.loads)
        c.onIntent(SettingsIntent.Open(SettingsPage.MEMORY))
        assertEquals(listOf("Workbench", "Morning drive"), c.names)
        c.onIntent(SettingsIntent.Open(SettingsPage.MAIN))
        assertTrue(c.names.isEmpty())
    }

    @Test
    fun `what Talk saved meanwhile shows on refresh and on the next visit`() {
        val c = onMemoryPage()
        book.add(workflow("Garage"))
        c.onIntent(SettingsIntent.Refresh)
        assertEquals(listOf("Workbench", "Morning drive", "Garage"), c.names)

        c.onIntent(SettingsIntent.Open(SettingsPage.MAIN))
        book.forget("Workbench")
        LongTermMemory(preferences, Clock { 0 }).remember("layout", "wide")
        c.onIntent(SettingsIntent.Open(SettingsPage.MEMORY))
        assertEquals(listOf("Morning drive", "Garage"), c.names)
        assertEquals(listOf("layout", "music"), c.state.value.memory.map { it.key })
    }

    @Test
    fun `a rename shows at once and a refused one says why and changes nothing`() {
        val c = onMemoryPage()
        c.onIntent(SettingsIntent.RenameWorkflow("Workbench", "Desk"))
        assertEquals(listOf("Desk", "Morning drive"), c.names)
        assertNull(c.state.value.workflowProblem)
        assertEquals(c.state.value.workflows, store.entries)

        for (refused in listOf("morning DRIVE", "open Maps", " ")) {
            c.onIntent(SettingsIntent.RenameWorkflow("Desk", refused))
            val problem = c.state.value.workflowProblem!!
            assertEquals("Desk", problem.workflow)
            assertTrue(problem.message.isNotBlank())
            assertEquals(listOf("Desk", "Morning drive"), c.names)
        }
        c.onIntent(SettingsIntent.RenameWorkflow("Desk", "DESK"))
        assertEquals(listOf("DESK", "Morning drive"), c.names)
        assertNull("a problem ends with the next change", c.state.value.workflowProblem)
    }

    @Test
    fun `forgetting one leaves the others and what is remembered`() {
        val c = onMemoryPage()
        c.onIntent(SettingsIntent.ForgetWorkflow("Workbench"))
        assertEquals(listOf("Morning drive"), c.names)
        assertEquals(listOf("music"), c.state.value.memory.map { it.key })
        c.onIntent(SettingsIntent.ForgetWorkflow("Workbench"))
        assertEquals("Workbench", c.state.value.workflowProblem?.workflow)
        c.onIntent(SettingsIntent.Open(SettingsPage.MEMORY))
        assertNull(c.state.value.workflowProblem)
    }

    /** Talk saves another workflow under the name of the one the person is looking at. */
    private fun replaceWorkbench(): Workflow {
        book.forget("Workbench")
        return Workflow("Workbench", listOf(WorkflowStep(WorkflowOp.RESTORE))).also(book::add)
    }

    @Test
    fun `a stale confirmation does not forget another workflow of the same name`() {
        val c = onMemoryPage()
        val confirmed = c.state.value.workflows.first()
        val other = replaceWorkbench()
        // The page is still the old one, and then a refresh comes before the press.
        for (refresh in listOf(false, true)) {
            if (refresh) c.onIntent(SettingsIntent.Refresh)
            c.onIntent(SettingsIntent.ForgetWorkflow("Workbench", confirmed))
            assertEquals(other, book.find("Workbench"))
            assertEquals("Workbench", c.state.value.workflowProblem?.workflow)
            assertTrue("what is there now is shown", other in c.state.value.workflows)
        }
        c.onIntent(SettingsIntent.ForgetWorkflow("Workbench", other))
        assertNull(c.state.value.workflowProblem)
        assertEquals(listOf("Morning drive"), c.names)
    }

    @Test
    fun `a stale rename changes nothing`() {
        val c = onMemoryPage()
        val selected = c.state.value.workflows.first()
        val other = replaceWorkbench()
        c.onIntent(SettingsIntent.RenameWorkflow("Workbench", "Desk", selected))
        assertEquals(other, book.find("Workbench"))
        assertNull(book.find("Desk"))
        assertEquals("Workbench", c.state.value.workflowProblem?.workflow)
    }

    @Test
    fun `a name alone stands for the workflow the page lists`() {
        val c = onMemoryPage()
        val other = replaceWorkbench()
        c.onIntent(SettingsIntent.ForgetWorkflow("Workbench"))
        assertEquals(other, book.find("Workbench"))
        c.onIntent(SettingsIntent.ForgetWorkflow("Workbench"))
        assertNull("now it is the listed one", book.find("Workbench"))
    }

    @Test
    fun `a rename never replaces a workflow saved since the page was read`() {
        val c = onMemoryPage()
        val selected = c.state.value.workflows.first()
        val garage = Workflow("Garage", listOf(WorkflowStep(WorkflowOp.RESTORE)))
        book.add(garage)
        c.onIntent(SettingsIntent.RenameWorkflow("Workbench", "garage", selected))
        assertEquals("Workbench", c.state.value.workflowProblem?.workflow)
        assertEquals(garage, book.find("Garage"))
        assertEquals(selected, book.find("Workbench"))
        assertEquals(listOf("Workbench", "Morning drive", "Garage"), c.names)
    }

    @Test
    fun `forget everything covers memory and workflows`() {
        val c = onMemoryPage()
        c.onIntent(SettingsIntent.ForgetAllMemory)
        assertTrue(c.names.isEmpty())
        assertTrue(c.state.value.memory.isEmpty())
        assertFalse(c.state.value.forgetAllFailed)
        assertTrue(store.entries.isEmpty())
        assertTrue(preferences.load().isEmpty())
    }

    @Test
    fun `when one of the two cannot be forgotten the other still is, and it is said`() {
        val c = onMemoryPage()
        preferences.failSave = true
        c.onIntent(SettingsIntent.ForgetAllMemory)
        assertTrue(c.state.value.forgetAllFailed)
        assertTrue(store.entries.isEmpty())
        assertEquals(listOf("music"), c.state.value.memory.map { it.key })

        preferences.failSave = false
        book.add(workflow("Garage"))
        store.failSave = true
        c.onIntent(SettingsIntent.ForgetAllMemory)
        assertTrue(c.state.value.forgetAllFailed)
        assertTrue(preferences.load().isEmpty())
        assertEquals(listOf("Garage"), c.names)

        store.failSave = false
        c.onIntent(SettingsIntent.ForgetAllMemory)
        assertFalse(c.state.value.forgetAllFailed)
        assertTrue(c.names.isEmpty())
    }

    @Test
    fun `an unreadable store is said, never written over, and ended only by forget everything`() {
        store.failLoad = true
        val c = onMemoryPage()
        assertTrue(c.state.value.workflowsUnreadable)
        assertEquals("the rest of the page works", listOf("music"), c.state.value.memory.map { it.key })
        c.onIntent(SettingsIntent.RenameWorkflow("Workbench", "Desk"))
        c.onIntent(SettingsIntent.ForgetWorkflow("Workbench"))
        assertTrue(c.state.value.workflowsUnreadable)
        assertEquals(0, store.saves)

        c.onIntent(SettingsIntent.ForgetAllMemory)
        assertFalse(c.state.value.workflowsUnreadable)
        assertFalse(c.state.value.forgetAllFailed)
        assertEquals(1, store.saves)
    }

    @Test
    fun `a failed save keeps the list and does not show the store's own error`() {
        val c = onMemoryPage()
        store.failSave = true
        c.onIntent(SettingsIntent.ForgetWorkflow("Workbench"))
        assertEquals(listOf("Workbench", "Morning drive"), c.names)
        assertEquals("Workbench", c.state.value.workflowProblem?.workflow)
        assertFalse(c.state.value.toString().contains("/secret/path"))
    }
}
