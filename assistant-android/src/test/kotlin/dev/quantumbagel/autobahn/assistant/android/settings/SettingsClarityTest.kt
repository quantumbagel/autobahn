// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.settings

import dev.quantumbagel.autobahn.assistant.android.FakeCipher
import dev.quantumbagel.autobahn.assistant.android.MemoryStorage
import dev.quantumbagel.autobahn.assistant.android.TEST_KEY
import dev.quantumbagel.autobahn.assistant.android.provider.ConnectionTestResult
import dev.quantumbagel.autobahn.assistant.android.provider.CredentialVault
import dev.quantumbagel.autobahn.assistant.android.provider.SecretProblem
import dev.quantumbagel.autobahn.assistant.android.provider.VaultState
import dev.quantumbagel.autobahn.assistant.memory.InMemoryPreferenceStore
import dev.quantumbagel.autobahn.assistant.memory.LongTermMemory
import dev.quantumbagel.autobahn.assistant.memory.Preference
import dev.quantumbagel.autobahn.assistant.memory.PreferenceStore
import dev.quantumbagel.autobahn.core.Clock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the settings pages rely on to say what is so: tokens, failed tests, voice modes and Android's switches. */
class SettingsClarityTest {
    private val task = CredentialField.PROVIDER_KEY
    private val token = CredentialField.SEARCH_TOKEN
    private val claude = "https://api.anthropic.com/v1/chat/completions"
    private val first = "https://one.example.test/search"
    private val second = "https://two.example.test/search"
    private val refused = ConnectionTestResult.Unauthorized(401)
    private val storage = CredentialField.entries.associateWith { MemoryStorage() }
    private val vaults = storage.mapValues { CredentialVault(it.value, FakeCipher()) }
    private var allowed = false
    private var answer: ConnectionTestResult = refused
    private var preferences: PreferenceStore = InMemoryPreferenceStore()

    private fun controller(scope: CoroutineScope) = SettingsController(
        AssistantSettingsStore(InMemoryKeyValueStore()), vaults, LongTermMemory(preferences, Clock { 0 }),
        access = object : SpecialAccessControls {
            override fun mediaAccess() = SpecialAccessState(grantedInAndroid = allowed)
            override fun setMediaAccessComponent(on: Boolean) = Unit
            override fun assistedControl() = SpecialAccessState(grantedInAndroid = allowed)
            override fun setAssistedControlComponent(on: Boolean) = Unit
            override fun restrictedSettingsLikely() = false
        },
        screens = object : SystemScreens {
            override fun notificationAccess() = Unit
            override fun accessibility() = Unit
            override fun appInfo() = Unit
        },
        scope = scope, tester = { answer }, apps = { emptyList() }, permissions = { null },
    )

    private fun SettingsController.send(vararg intents: SettingsIntent) = intents.forEach(::onIntent)

    private fun secret(field: CredentialField) = vaults.getValue(field).use { it.reveal() }

    @Test
    fun `a search token never follows to another address`() = runTest {
        val c = controller(backgroundScope)
        c.send(SettingsIntent.SetCredential(token, TEST_KEY))
        assertEquals("nobody could tell whose it is", VaultState.Empty, c.state.value.credentials[token])
        c.send(SettingsIntent.SetEndpoint(EndpointField.SEARCH, first), SettingsIntent.SetCredential(token, TEST_KEY))
        assertEquals(TEST_KEY, secret(token))
        c.send(SettingsIntent.SetEndpoint(EndpointField.SEARCH, " $first "))
        assertEquals("the same address keeps it", TEST_KEY, secret(token))
        c.send(SettingsIntent.SetEndpoint(EndpointField.SEARCH, "http://insecure.example.test/"))
        assertEquals("a refused address changes nothing", TEST_KEY, secret(token))
        c.send(SettingsIntent.SetEndpoint(EndpointField.PLACES, second))
        assertEquals("nor does the other kind's", TEST_KEY, secret(token))

        c.send(SettingsIntent.SetEndpoint(EndpointField.SEARCH, second))
        assertEquals(second, c.state.value.settings.searchEndpoint)
        assertEquals(VaultState.Empty, c.state.value.credentials[token])
        assertNull(secret(token))
        assertNull(c.state.value.credentialProblem)
    }

    @Test
    fun `clearing the address removes its token too`() = runTest {
        val c = controller(backgroundScope)
        c.send(SettingsIntent.SetEndpoint(EndpointField.SEARCH, first), SettingsIntent.SetCredential(token, TEST_KEY))
        c.send(SettingsIntent.SetEndpoint(EndpointField.SEARCH, ""), SettingsIntent.SetEndpoint(EndpointField.SEARCH, second))
        assertNull(secret(token))
        assertEquals(second, c.state.value.settings.searchEndpoint)
    }

    @Test
    fun `while a token may remain the address stays`() = runTest {
        val c = controller(backgroundScope)
        c.send(SettingsIntent.SetEndpoint(EndpointField.SEARCH, first), SettingsIntent.SetCredential(token, TEST_KEY))
        storage.getValue(token).failDelete = true
        c.send(SettingsIntent.SetEndpoint(EndpointField.SEARCH, second))
        assertEquals(first, c.state.value.settings.searchEndpoint)
        assertTrue(c.state.value.credentials[token] is VaultState.RemovalUnverified)
        assertEquals(token to SecretProblem.STORAGE, c.state.value.credentialProblem)
        storage.getValue(token).failDelete = false
        c.send(SettingsIntent.SetEndpoint(EndpointField.SEARCH, second))
        assertEquals(second, c.state.value.settings.searchEndpoint)
        assertNull(c.state.value.credentialProblem)
    }

    @Test
    fun `a key is removed without choosing its service`() = runTest {
        val c = controller(backgroundScope)
        val key = CredentialField.TAVILY_KEY
        c.send(SettingsIntent.SetCredential(key, TEST_KEY), SettingsIntent.RemoveCredential(key))
        assertEquals(VaultState.Empty, c.state.value.credentials[key])
        assertEquals(SearchMode.OFF, c.state.value.settings.webMode)
    }

    @Test
    fun `a search service without what it needs is not configured`() = runTest {
        val c = controller(backgroundScope)
        assertFalse(c.state.value.searchConfigured(SearchKind.WEB))
        c.send(SettingsIntent.SetSearchMode(SearchKind.WEB, SearchMode.DIRECT))
        assertFalse(c.state.value.searchConfigured(SearchKind.WEB))
        c.send(SettingsIntent.SetCredential(CredentialField.TAVILY_KEY, TEST_KEY))
        assertTrue(c.state.value.searchConfigured(SearchKind.WEB))
        c.send(SettingsIntent.SetSearchMode(SearchKind.WEB, SearchMode.CUSTOM))
        assertFalse(c.state.value.searchConfigured(SearchKind.WEB))
        c.send(SettingsIntent.SetEndpoint(EndpointField.SEARCH, first))
        assertTrue(c.state.value.searchConfigured(SearchKind.WEB))
    }

    @Test
    fun `a failed test is remembered on other pages until a test passes or the setup changes`() = runTest {
        val c = controller(backgroundScope)
        c.send(SettingsIntent.Connect(claude, "m", TEST_KEY))
        testScheduler.runCurrent()
        c.send(SettingsIntent.Open(SettingsPage.VOICE), SettingsIntent.Open(SettingsPage.MAIN))
        assertNull(c.state.value.testResult)
        assertEquals(refused, c.state.value.lastTestFailure)

        c.send(SettingsIntent.Connect(claude, "m", ""), SettingsIntent.Open(SettingsPage.VOICE))
        testScheduler.runCurrent()
        assertEquals("a test that was left says nothing new", refused, c.state.value.lastTestFailure)
        c.send(SettingsIntent.RemoveCredential(task))
        assertNull(c.state.value.lastTestFailure)

        c.send(SettingsIntent.Connect(claude, "m", TEST_KEY))
        testScheduler.runCurrent()
        assertEquals(refused, c.state.value.lastTestFailure)
        answer = ConnectionTestResult.Ok
        c.send(SettingsIntent.Connect(claude, "m", ""))
        testScheduler.runCurrent()
        assertNull(c.state.value.lastTestFailure)
        assertTrue(c.state.value.settings.enabled)
    }

    @Test
    fun `an assistant that is on says when its new key fails, and can still be turned off`() = runTest {
        val c = controller(backgroundScope)
        c.send(SettingsIntent.SetEnabled(true), SettingsIntent.Connect(claude, "m", TEST_KEY))
        testScheduler.runCurrent()
        assertTrue(c.state.value.taskConfigured)
        assertEquals(refused, c.state.value.testResult)
        assertTrue(c.state.value.settings.enabled)
        c.send(SettingsIntent.SetEnabled(false))
        assertFalse(c.state.value.settings.enabled)
        assertEquals(refused, c.state.value.lastTestFailure)
    }

    @Test
    fun `a voice service is used only when it is set up, and choosing one mode ends the other`() = runTest {
        val c = controller(backgroundScope)
        c.send(SettingsIntent.UseVoice(VoiceMode.GEMINI_LIVE), SettingsIntent.UseVoice(VoiceMode.DUPLEX))
        assertEquals(VoiceMode.ANDROID, c.state.value.settings.voiceMode)

        c.send(SettingsIntent.SetCredential(CredentialField.GEMINI_LIVE_KEY, TEST_KEY))
        assertEquals("a key alone starts nothing", VoiceMode.ANDROID, c.state.value.settings.voiceMode)
        c.send(SettingsIntent.UseVoice(VoiceMode.GEMINI_LIVE))
        assertEquals(VoiceMode.GEMINI_LIVE, c.state.value.settings.voiceMode)

        c.send(
            SettingsIntent.SaveDuplex(DuplexProvider.GEMINI, "", "gemini-3.8-live", "Kore"),
            SettingsIntent.SetCredential(CredentialField.DUPLEX_KEY, TEST_KEY),
        )
        assertEquals(VoiceMode.GEMINI_LIVE, c.state.value.settings.voiceMode)
        c.send(SettingsIntent.UseVoice(VoiceMode.DUPLEX))
        assertEquals(VoiceMode.DUPLEX, c.state.value.settings.voiceMode)

        // One press on the page carries one revision, so both halves have to be one intent.
        c.send(ModelPageAction(c.state.value.modelRevision, SettingsIntent.UseVoice(VoiceMode.ANDROID)))
        assertEquals(VoiceMode.ANDROID, c.state.value.settings.voiceMode)
        assertFalse(c.state.value.settings.geminiLive)
        assertTrue("the setup stays for the next time", c.state.value.duplexConfigured && c.state.value.liveConfigured)
    }

    @Test
    fun `Android's answer is read on refresh and on every visit`() = runTest {
        val c = controller(backgroundScope)
        c.send(SettingsIntent.Open(SettingsPage.MEDIA))
        allowed = true
        assertFalse(c.state.value.mediaAccess.grantedInAndroid)
        c.send(SettingsIntent.Refresh)
        assertTrue(c.state.value.mediaAccess.grantedInAndroid)
        allowed = false
        c.send(SettingsIntent.Open(SettingsPage.ASSISTED_CONTROL))
        assertFalse(c.state.value.assistedControl.grantedInAndroid)
    }

    @Test
    fun `a memory that cannot be stored is not blamed on its length`() = runTest {
        var full = false
        val memory = InMemoryPreferenceStore(listOf(Preference("favorite_music", "jazz", 0, 0)))
        preferences = object : PreferenceStore by memory {
            override fun save(preferences: List<Preference>) {
                if (full) throw java.io.IOException("disk full")
                memory.save(preferences)
            }
        }
        val c = controller(backgroundScope)
        c.send(SettingsIntent.EditMemory("favorite_music", " "))
        assertEquals(MemoryProblem.VALUE, c.state.value.memoryProblem)
        full = true
        c.send(SettingsIntent.ForgetMemory("favorite_music"))
        assertEquals(MemoryProblem.STORAGE, c.state.value.memoryProblem)
        full = false
        c.send(SettingsIntent.EditMemory("favorite_music", "rock"))
        assertNull(c.state.value.memoryProblem)
        assertEquals("Favorite music", memoryName(c.state.value.memory.single().key))
    }
}
