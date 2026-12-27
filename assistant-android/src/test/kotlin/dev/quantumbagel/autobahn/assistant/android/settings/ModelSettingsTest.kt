// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.settings

import dev.quantumbagel.autobahn.assistant.android.FakeCipher
import dev.quantumbagel.autobahn.assistant.android.MemoryStorage
import dev.quantumbagel.autobahn.assistant.android.TEST_KEY
import dev.quantumbagel.autobahn.assistant.android.provider.ConnectionTestResult
import dev.quantumbagel.autobahn.assistant.android.provider.CredentialVault
import dev.quantumbagel.autobahn.assistant.android.provider.EndpointPolicy
import dev.quantumbagel.autobahn.assistant.android.provider.EndpointProblem
import dev.quantumbagel.autobahn.assistant.android.provider.SecretProblem
import dev.quantumbagel.autobahn.assistant.android.provider.ToolCheck
import dev.quantumbagel.autobahn.assistant.android.provider.VaultState
import dev.quantumbagel.autobahn.assistant.memory.InMemoryPreferenceStore
import dev.quantumbagel.autobahn.assistant.memory.LongTermMemory
import dev.quantumbagel.autobahn.core.Clock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelSettingsTest {
    private val task = CredentialField.PROVIDER_KEY
    private val live = CredentialField.GEMINI_LIVE_KEY
    private val liveSecret = "synthetic-google-credential-1234"
    private val custom = "https://private.example.test/custom/chat/completions"
    private val claude = "https://api.anthropic.com/v1/chat/completions"
    private val kv = InMemoryKeyValueStore()
    private val storage = CredentialField.entries.associateWith { MemoryStorage() }
    private val vaults = storage.mapValues { CredentialVault(it.value, FakeCipher()) }

    private fun controller(
        scope: CoroutineScope,
        store: AssistantSettingsStore = AssistantSettingsStore(kv),
        test: suspend () -> ConnectionTestResult = { error("Unexpected connection test") },
        tools: suspend () -> ToolCheck = { error("Unexpected tool test") },
    ) = SettingsController(
        store, vaults, LongTermMemory(InMemoryPreferenceStore(), Clock { 0 }),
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
        scope = scope, tester = test, checkTools = tools, apps = { emptyList() }, permissions = { null },
    )

    @Test
    fun `old custom setup stays on Android until opt in and live preferences round trip separately`() = runTest {
        kv.put("provider.endpoint", custom)
        kv.put("provider.model", "org/my-custom-model")
        kv.put("provider.voice", "android-voice")
        kv.put("provider.streaming", "false")
        val old = kv.dump()
        val c = controller(backgroundScope)
        c.onIntent(SettingsIntent.Open(SettingsPage.PROVIDER))
        c.onIntent(SettingsIntent.Open(SettingsPage.VOICE))
        val p = ProviderSettings(custom, "org/my-custom-model", false, "android-voice")
        assertEquals(AssistantSettings(provider = p), c.state.value.settings)
        assertEquals(old, kv.dump())
        assertEquals("gemini-3.8-live", c.state.value.settings.liveModel)
        assertEquals("Kore", c.state.value.settings.liveVoice)
        assertFalse(c.state.value.settings.geminiLive)
        assertFalse(c.state.value.settings.liveFollowUps)
        c.onIntent(SettingsIntent.SetGeminiLive(true))
        c.onIntent(SettingsIntent.SetLiveModel(" models/my-live-id "))
        c.onIntent(SettingsIntent.SetLiveModel("models/"))
        c.onIntent(SettingsIntent.SetLiveModel("https://wrong.example.test/"))
        c.onIntent(SettingsIntent.SetLiveVoice("Puck"))
        c.onIntent(SettingsIntent.SetLiveFollowUps(true))
        val saved = AssistantSettings(
            provider = p, geminiLive = true, liveModel = "models/my-live-id",
            liveVoice = "Puck", liveFollowUps = true
        )
        assertEquals(saved, AssistantSettingsStore(kv).state.value)
        c.onIntent(SettingsIntent.SetGeminiLive(false))
        assertEquals(saved.copy(geminiLive = false), AssistantSettingsStore(kv).state.value)
        assertTrue("an install from before the sounds has them", c.state.value.settings.sounds)
        c.onIntent(SettingsIntent.SetSounds(false))
        assertEquals(saved.copy(geminiLive = false, sounds = false), AssistantSettingsStore(kv).state.value)
    }

    @Test
    fun `live and task keys stay in their own vaults and never enter settings or export`() = runTest {
        val store = AssistantSettingsStore(kv)
        val c = controller(backgroundScope, store)
        c.onIntent(SettingsIntent.SetTaskProvider("$custom?token=query-secret#fragment", "task-id"))
        c.onIntent(SettingsIntent.SetGeminiLive(true))
        c.onIntent(SettingsIntent.SetLiveModel("my-live-model"))
        c.onIntent(SettingsIntent.SetLiveVoice("Aoede"))
        c.onIntent(SettingsIntent.SetLiveFollowUps(true))
        val setLive = SettingsIntent.SetCredential(live, liveSecret)
        c.onIntent(setLive)
        assertTrue(c.state.value.liveConfigured)
        assertFalse(c.state.value.taskConfigured)
        c.onIntent(SettingsIntent.SetCredential(task, TEST_KEY))
        assertTrue(c.state.value.taskConfigured)
        assertEquals(TEST_KEY, vaults.getValue(task).use { it.reveal() })
        assertEquals(liveSecret, vaults.getValue(live).use { it.reveal() })
        val export = store.export()
        assertEquals(JsonPrimitive(custom), export.getValue("provider").jsonObject["endpoint"])
        assertEquals(JsonPrimitive(true), export["gemini_live"])
        assertEquals(JsonPrimitive("my-live-model"), export["live_model"])
        assertEquals(JsonPrimitive("Aoede"), export["live_voice"])
        assertEquals(JsonPrimitive(true), export["live_follow_ups"])
        assertEquals(JsonPrimitive(false), export["secrets_included"])
        assertFalse(export.toString().contains("query-secret"))
        for (text in listOf(kv.dump(), export.toString(), setLive.toString(), c.state.value.toString())) {
            assertFalse(text.contains(TEST_KEY))
            assertFalse(text.contains(liveSecret))
        }
        c.onIntent(SettingsIntent.RemoveCredential(live))
        assertTrue(c.state.value.settings.geminiLive)
        assertFalse(c.state.value.liveConfigured)
        assertTrue(c.state.value.taskConfigured)
        c.onIntent(setLive)
        c.onIntent(SettingsIntent.RemoveCredential(task))
        assertEquals(liveSecret, vaults.getValue(live).use { it.reveal() })
        assertFalse(c.state.value.taskConfigured)
    }

    @Test
    fun `key first can bind once but a new endpoint or clearing requires verified removal`() = runTest {
        val c = controller(backgroundScope)
        c.onIntent(SettingsIntent.SetCredential(task, TEST_KEY))
        c.onIntent(SettingsIntent.SetEndpoint(EndpointField.PROVIDER, custom))
        c.onIntent(SettingsIntent.SetModel("custom-id"))
        val original = ProviderSettings(custom, "custom-id")
        assertEquals(original, c.state.value.settings.provider)
        for (url in listOf("", "$custom/other", "$custom?v=2", claude)) {
            c.onIntent(SettingsIntent.SetEndpoint(EndpointField.PROVIDER, url))
            assertTrue(c.state.value.taskAddressBlocked)
            assertEquals(original, c.state.value.settings.provider)
        }
        c.onIntent(SettingsIntent.SetTaskProvider(claude, "other"))
        c.onIntent(SettingsIntent.SetCredential(task, "wrong-provider-key"))
        assertEquals(original, AssistantSettingsStore(kv).state.value.provider)
        assertEquals(TEST_KEY, vaults.getValue(task).use { it.reveal() })
        c.onIntent(SettingsIntent.SetTaskProvider(custom, "updated"))
        assertEquals(original.copy(model = "updated"), c.state.value.settings.provider)
        storage.getValue(task).failDelete = true
        c.onIntent(SettingsIntent.RemoveCredential(task))
        assertTrue(c.state.value.credentials[task] is VaultState.RemovalUnverified)
        c.onIntent(SettingsIntent.SetTaskProvider(claude, "other"))
        assertEquals(custom, c.state.value.settings.provider.endpoint)
        storage.getValue(task).failDelete = false
        c.onIntent(SettingsIntent.RemoveCredential(task))
        c.onIntent(SettingsIntent.SetTaskProvider(claude, "other"))
        assertEquals(ProviderSettings(claude, "other"), c.state.value.settings.provider)
        assertEquals(VaultState.Empty, c.state.value.credentials[task])
    }

    @Test
    fun `presets are exact offline choices and custom edits cannot bypass endpoint policy`() = runTest {
        assertEquals(claude, TaskPreset.CLAUDE.endpoint)
        assertEquals(TaskPreset.CUSTOM, TaskPreset.forEndpoint("$claude?version=custom"))
        for (preset in TaskPreset.entries) {
            val url = preset.endpoint ?: continue
            assertEquals(preset, TaskPreset.forEndpoint(url))
            assertTrue(EndpointPolicy.isAllowed(url))
            assertTrue(preset.suggestions.isNotEmpty())
        }
        val c = controller(backgroundScope)
        c.onIntent(SettingsIntent.SetTaskProvider(custom, "kept"))
        c.onIntent(SettingsIntent.SetTaskProvider("http://insecure.example.test/", "wrong"))
        assertEquals(EndpointProblem.NOT_HTTPS, c.state.value.endpointProblems[EndpointField.PROVIDER])
        c.onIntent(SettingsIntent.SetTaskProvider("https://name:password@example.test/", "wrong"))
        assertEquals(EndpointProblem.HAS_CREDENTIALS, c.state.value.endpointProblems[EndpointField.PROVIDER])
        assertEquals(ProviderSettings(custom, "kept"), c.state.value.settings.provider)
    }

    @Test
    fun `only current explicit task tests run and stale clicks and late answers are ignored`() = runTest {
        var connections = 0
        var checks = 0
        val finish = CompletableDeferred<Unit>()
        val c = controller(backgroundScope, test = {
            connections++
            withContext(NonCancellable) { finish.await() }
            ConnectionTestResult.Ok
        }, tools = { checks++; ToolCheck(true, 1L) })
        c.onIntent(SettingsIntent.Open(SettingsPage.PROVIDER))
        c.onIntent(SettingsIntent.SetTaskProvider(custom, "task-id"))
        c.onIntent(SettingsIntent.SetGeminiLive(true))
        c.onIntent(SettingsIntent.SetCredential(live, liveSecret))
        c.onIntent(SettingsIntent.TestConnection)
        testScheduler.runCurrent()
        assertEquals(0, connections)
        val revision = c.state.value.modelRevision
        c.onIntent(SettingsIntent.SetTaskProvider(claude, "new-id"))
        c.onIntent(ModelPageAction(revision, SettingsIntent.SetCredential(task, "stale-key")))
        assertFalse(c.state.value.taskConfigured)
        c.onIntent(SettingsIntent.SetCredential(task, TEST_KEY))
        c.onIntent(ModelPageAction(revision, SettingsIntent.TestConnection))
        c.onIntent(SettingsIntent.TestTools)
        testScheduler.runCurrent()
        assertEquals(0, connections)
        assertEquals(0, checks)
        c.onIntent(SettingsIntent.TestConnection)
        testScheduler.runCurrent()
        assertEquals(1, connections)
        assertTrue(c.state.value.testing)
        c.onIntent(SettingsIntent.SetLiveModel("another-live-id"))
        finish.complete(Unit)
        testScheduler.runCurrent()
        assertFalse(c.state.value.testing)
        assertNull(c.state.value.testResult)
        c.onIntent(SettingsIntent.SetEnabled(true))
        c.onIntent(SettingsIntent.TestTools)
        testScheduler.runCurrent()
        assertEquals(1, checks)
        assertTrue(c.state.value.toolCheck!!.matched)
        c.onIntent(SettingsIntent.Open(SettingsPage.VOICE))
        c.onIntent(SettingsIntent.TestConnection)
        c.onIntent(SettingsIntent.TestTools)
        testScheduler.runCurrent()
        assertEquals(1, connections)
        assertEquals(1, checks)
        assertNull(c.state.value.toolCheck)
    }

    @Test
    fun `one step saves, tests and turns the assistant on, and only a passing test does`() = runTest {
        var answer: ConnectionTestResult = ConnectionTestResult.Unauthorized(401)
        val c = controller(backgroundScope, test = { answer })
        val connect = SettingsIntent.Connect(" $claude ", "claude-sonnet-4-6", " $TEST_KEY\n")
        c.onIntent(connect)
        assertTrue(c.state.value.testing)
        testScheduler.runCurrent()
        assertEquals(answer, c.state.value.testResult)
        assertFalse("a refused key turns nothing on", c.state.value.settings.enabled)
        assertTrue("but it is saved", c.state.value.taskConfigured)
        assertEquals(TEST_KEY, vaults.getValue(task).use { it.reveal() })

        answer = ConnectionTestResult.Ok
        c.onIntent(SettingsIntent.Connect(claude, "claude-sonnet-4-6", ""))
        testScheduler.runCurrent()
        assertTrue("the saved key is enough", c.state.value.settings.enabled)
        assertTrue(AssistantSettingsStore(kv).state.value.enabled)
        for (text in listOf(connect.toString(), kv.dump(), c.state.value.toString())) assertFalse(text.contains(TEST_KEY))
    }

    @Test
    fun `Example Sonnet is the new setup default and replacing Flash Lite leaves Gemini Live alone`() = runTest {
        val preset = TaskPreset.forEndpoint(ProviderSettings().endpoint)
        assertEquals(TaskPreset.EXAMPLE, preset)
        val endpoint = checkNotNull(preset.endpoint)
        val model = preset.suggestions.first()
        assertEquals("https://llm.example.com/v1/chat/completions", endpoint)
        assertEquals("claude-sonnet-5-6", model)

        val c = controller(backgroundScope, test = { ConnectionTestResult.Ok })
        val google = checkNotNull(TaskPreset.GEMINI.endpoint)
        c.onIntent(SettingsIntent.Connect(google, "gemini-3.5-flash-lite", TEST_KEY))
        testScheduler.runCurrent()
        c.onIntent(SettingsIntent.SetGeminiLive(true))
        c.onIntent(SettingsIntent.SetCredential(live, liveSecret))
        val before = c.state.value.settings
        assertEquals(TaskPreset.GEMINI, TaskPreset.forEndpoint(before.provider.endpoint))
        c.onIntent(SettingsIntent.Connect(endpoint, model, ""))
        testScheduler.runCurrent()
        assertEquals(before, c.state.value.settings)

        val newKey = "synthetic-example-credential"
        c.onIntent(SettingsIntent.Connect(endpoint, model, newKey))
        testScheduler.runCurrent()
        assertEquals(before.copy(provider = ProviderSettings(endpoint, model)), AssistantSettingsStore(kv).state.value)
        assertEquals(newKey, vaults.getValue(task).use { it.reveal() })
        assertEquals(liveSecret, vaults.getValue(live).use { it.reveal() })
        assertTrue(c.state.value.liveConfigured)
    }

    @Test
    fun `another service never gets the old key`() = runTest {
        var tested = 0
        val c = controller(backgroundScope, test = { tested++; ConnectionTestResult.Ok })
        c.onIntent(SettingsIntent.Connect(claude, "claude-sonnet-4-6", TEST_KEY))
        testScheduler.runCurrent()
        assertEquals(1, tested)
        c.onIntent(SettingsIntent.Connect(custom, "local", ""))
        testScheduler.runCurrent()
        assertEquals(SecretProblem.BLANK, c.state.value.credentialProblem?.second)
        assertEquals("nothing changed and nothing was sent", claude, c.state.value.settings.provider.endpoint)
        assertEquals(1, tested)

        storage.getValue(task).failDelete = true
        c.onIntent(SettingsIntent.Connect(custom, "local", "another-key-5678"))
        testScheduler.runCurrent()
        assertEquals(SecretProblem.STORAGE, c.state.value.credentialProblem?.second)
        assertEquals("the old key may still be there", claude, c.state.value.settings.provider.endpoint)
        assertEquals(1, tested)

        storage.getValue(task).failDelete = false
        c.onIntent(SettingsIntent.Connect(custom, "local", "another-key-5678"))
        testScheduler.runCurrent()
        assertEquals(ProviderSettings(custom, "local"), c.state.value.settings.provider)
        assertEquals("another-key-5678", vaults.getValue(task).use { it.reveal() })
        assertEquals(2, tested)
    }

    @Test
    fun `what is wrong with the address or the key is said before anything is changed or sent`() = runTest {
        val c = controller(backgroundScope)
        c.onIntent(SettingsIntent.Connect("http://insecure.example.test/", "m", TEST_KEY))
        assertEquals(EndpointProblem.NOT_HTTPS, c.state.value.endpointProblems[EndpointField.PROVIDER])
        c.onIntent(SettingsIntent.Connect(claude, "m", "two words"))
        assertEquals(SecretProblem.CONTAINS_WHITESPACE, c.state.value.credentialProblem?.second)
        assertTrue("a corrected address clears its problem", c.state.value.endpointProblems.isEmpty())
        testScheduler.runCurrent()
        assertEquals(AssistantSettings(), c.state.value.settings)
        assertEquals(VaultState.Empty, c.state.value.credentials[task])
        for (preset in TaskPreset.entries) {
            val hasKeyPage = preset != TaskPreset.CUSTOM && preset != TaskPreset.EXAMPLE
            assertEquals("$preset", hasKeyPage, preset.keyPage != null)
        }
    }
}
