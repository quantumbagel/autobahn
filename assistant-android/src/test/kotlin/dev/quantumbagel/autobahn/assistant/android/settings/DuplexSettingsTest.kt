// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.settings

import dev.quantumbagel.autobahn.assistant.android.FakeCipher
import dev.quantumbagel.autobahn.assistant.android.MemoryStorage
import dev.quantumbagel.autobahn.assistant.android.TEST_KEY
import dev.quantumbagel.autobahn.assistant.android.live.realtimeAddress
import dev.quantumbagel.autobahn.assistant.android.provider.CredentialVault
import dev.quantumbagel.autobahn.assistant.android.provider.SecretProblem
import dev.quantumbagel.autobahn.assistant.android.provider.SecretStorage
import dev.quantumbagel.autobahn.assistant.android.provider.VaultState
import dev.quantumbagel.autobahn.assistant.memory.InMemoryPreferenceStore
import dev.quantumbagel.autobahn.assistant.memory.LongTermMemory
import dev.quantumbagel.autobahn.core.Clock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DuplexSettingsTest {
    private val field = CredentialField.DUPLEX_KEY
    private val server = "wss://voice.example.test/v1/realtime"
    private val other = "wss://other.example.test/v1/realtime"
    private val secret = "synthetic-duplex-credential-5678"
    private val gemini = SettingsIntent.SaveDuplex(DuplexProvider.GEMINI, "", "gemini-live-1", "Puck")
    private val realtime = SettingsIntent.SaveDuplex(DuplexProvider.REALTIME, server, "org/voice-model", "")
    private val kv = InMemoryKeyValueStore()
    private val storage = CredentialField.entries.associateWith { MemoryStorage() }
    private val vaults = storage.mapValues { CredentialVault(it.value, FakeCipher()) }
    private val changes = ArrayList<AssistantSettings>()

    /** Like SharedPreferences: what is put is on disk only after a flush, which can fail. */
    private class SlowStore(private val memory: InMemoryKeyValueStore = InMemoryKeyValueStore()) : KeyValueStore by memory {
        private var disk = emptyMap<String, String?>()
        var full = false

        override fun flush(): Boolean {
            if (!full) disk = memory.keys().associateWith(memory::get)
            return !full
        }

        fun afterRestart(): AssistantSettings {
            val left = InMemoryKeyValueStore()
            for ((key, value) in disk) left.put(key, value)
            return AssistantSettingsStore(left).state.value
        }
    }

    private fun controller(
        scope: CoroutineScope,
        kv: KeyValueStore = this.kv,
        vaults: Map<CredentialField, CredentialVault> = this.vaults,
    ) = SettingsController(
        AssistantSettingsStore(kv), vaults, LongTermMemory(InMemoryPreferenceStore(), Clock { 0 }),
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
        scope = scope, tester = { error("Unexpected connection test") }, checkTools = { error("Unexpected tool test") },
        apps = { emptyList() }, permissions = { null }, onChanged = { changes += it },
    )

    private fun SettingsController.send(vararg intents: SettingsIntent) = intents.forEach(::onIntent)

    private val SettingsController.settings get() = state.value.settings

    private fun key() = vaults.getValue(field).use { it.reveal() }

    @Test
    fun `duplex is off by default and leaves Gemini Live and the task model alone`() = runTest {
        val c = controller(backgroundScope)
        assertEquals(DuplexProvider.OFF, c.settings.duplexProvider)
        c.send(
            SettingsIntent.SetTaskProvider("https://task.example.test/v1/chat/completions", "task-id"),
            SettingsIntent.SetCredential(CredentialField.PROVIDER_KEY, TEST_KEY),
            SettingsIntent.SetGeminiLive(true), SettingsIntent.SetLiveVoice("Aoede"),
            SettingsIntent.SetLiveResearchAnswers(true),
        )
        val before = c.settings
        c.send(realtime, SettingsIntent.SetCredential(field, secret), SettingsIntent.SetDuplex(true))
        val on = before.copy(
            duplexProvider = DuplexProvider.REALTIME, duplexEndpoint = server, duplexModel = "org/voice-model",
        )
        assertEquals(on, c.settings)
        assertEquals(on, AssistantSettingsStore(kv).state.value)
        assertEquals(TEST_KEY, vaults.getValue(CredentialField.PROVIDER_KEY).use { it.reveal() })
        assertEquals(VaultState.Empty, vaults.getValue(CredentialField.GEMINI_LIVE_KEY).state.value)
        c.send(SettingsIntent.SetGeminiLive(false))
        assertEquals("the older mode is a separate choice", DuplexProvider.REALTIME, c.settings.duplexProvider)
        c.send(SettingsIntent.SetDuplex(false))
        assertEquals(on.copy(duplexProvider = DuplexProvider.OFF, geminiLive = false), AssistantSettingsStore(kv).state.value)
        assertEquals("off keeps the setup and its key", secret, key())
    }

    @Test
    fun `turning it on needs a saved setup and a key`() = runTest {
        val c = controller(backgroundScope)
        c.send(SettingsIntent.SetDuplex(true), SettingsIntent.SetCredential(field, secret))
        assertEquals(AssistantSettings(), c.settings)
        assertEquals("a key for nobody in particular is not kept", VaultState.Empty, c.state.value.credentials[field])
        c.send(gemini, SettingsIntent.SetDuplex(true))
        assertFalse(c.state.value.duplexConfigured)
        assertEquals(DuplexProvider.OFF, c.settings.duplexProvider)
        c.send(SettingsIntent.SetCredential(field, secret))
        assertTrue(c.state.value.duplexConfigured)
        assertEquals("saving is not the opt-in", DuplexProvider.OFF, c.settings.duplexProvider)
        c.send(SettingsIntent.SetDuplex(true))
        assertEquals(DuplexProvider.GEMINI, c.settings.duplexProvider)
    }

    @Test
    fun `a setup that cannot be duplex is refused whole`() = runTest {
        val c = controller(backgroundScope)
        c.send(gemini, SettingsIntent.SetCredential(field, secret), SettingsIntent.SetDuplex(true))
        val before = c.settings
        c.send(
            gemini.copy(model = "gemini-3.1-flash-live-preview"),
            gemini.copy(model = "gemini-2.5-flash-native-audio-/../x"),
            gemini.copy(voice = ""),
            gemini.copy(provider = DuplexProvider.OFF),
            realtime.copy(endpoint = ""),
            realtime.copy(endpoint = "not an address"),
            realtime.copy(model = " "),
            realtime.copy(model = "two words"),
        )
        assertEquals(before, c.settings)
        assertEquals("a refused setup does not cost the key", secret, key())
    }

    @Test
    fun `another protocol or address loses the key and the opt in`() = runTest {
        val c = controller(backgroundScope)
        for (next in listOf(realtime, realtime.copy(endpoint = other), gemini)) {
            c.send(if (next == gemini) realtime else gemini)
            if (next.endpoint == other) c.send(realtime)
            c.send(SettingsIntent.SetCredential(field, secret), SettingsIntent.SetDuplex(true))
            assertTrue(c.settings.duplexProvider != DuplexProvider.OFF)
            c.send(next)
            assertEquals(DuplexProvider.OFF, c.settings.duplexProvider)
            assertEquals(next.provider, c.settings.duplexTarget)
            assertEquals(next.endpoint, c.settings.duplexEndpoint)
            assertEquals(VaultState.Empty, c.state.value.credentials[field])
            assertNull(key())
            c.send(SettingsIntent.SetDuplex(true))
            assertEquals(DuplexProvider.OFF, c.settings.duplexProvider)
        }
    }

    @Test
    fun `turned off, the key still belongs to its address`() = runTest {
        val c = controller(backgroundScope)
        c.send(realtime, SettingsIntent.SetCredential(field, secret))
        c.send(realtime.copy(endpoint = " $server ", voice = "calm"))
        assertEquals(secret, key())
        c.send(gemini)
        assertNull(key())
    }

    @Test
    fun `an old key that may remain keeps its address, with duplex off`() = runTest {
        val c = controller(backgroundScope)
        c.send(realtime, SettingsIntent.SetCredential(field, secret), SettingsIntent.SetDuplex(true))
        val before = c.settings
        storage.getValue(field).failDelete = true
        changes.clear()
        c.send(realtime.copy(endpoint = other))
        val off = before.copy(duplexProvider = DuplexProvider.OFF)
        assertEquals(off, c.settings)
        assertEquals(off, AssistantSettingsStore(kv).state.value)
        assertEquals("the runtime hears of it", off, changes.first())
        assertEquals("the setup is still the old one's", DuplexProvider.REALTIME, c.settings.duplexTarget)
        assertTrue(c.state.value.credentials[field] is VaultState.RemovalUnverified)
        assertFalse(c.state.value.duplexConfigured)
        assertNull("not used any more either way", key())
        storage.getValue(field).failDelete = false
        c.send(realtime.copy(endpoint = other))
        assertEquals(other, c.settings.duplexEndpoint)
        assertEquals(DuplexProvider.OFF, c.settings.duplexProvider)
        assertEquals(VaultState.Empty, c.state.value.credentials[field])
    }

    @Test
    fun `the opt in is off on disk before the key goes and the address is there before a new key`() = runTest {
        val slow = SlowStore()
        val file = MemoryStorage()
        val found = ArrayList<AssistantSettings>()
        // Removing a key writes too: a marker over the old one.
        val watched = object : SecretStorage by file {
            override fun write(bytes: ByteArray) {
                found += slow.afterRestart()
                file.write(bytes)
            }
        }
        val c = controller(backgroundScope, slow, vaults + (field to CredentialVault(watched, FakeCipher())))
        c.send(realtime, SettingsIntent.SetCredential(field, secret), SettingsIntent.SetDuplex(true))
        slow.flush()
        assertEquals(DuplexProvider.REALTIME, slow.afterRestart().duplexProvider)
        c.send(realtime.copy(endpoint = other), SettingsIntent.SetCredential(field, "another-key-5678"))
        assertEquals(listOf(server, server, other), found.map { it.duplexEndpoint })
        assertEquals(List(3) { DuplexProvider.OFF }, found.map { it.duplexProvider })
    }

    @Test
    fun `when the settings cannot be written no key is removed or taken`() = runTest {
        val slow = SlowStore()
        val c = controller(backgroundScope, slow)
        c.send(realtime, SettingsIntent.SetCredential(field, secret), SettingsIntent.SetDuplex(true))
        val before = c.settings
        slow.full = true
        c.send(realtime.copy(endpoint = other))
        assertEquals(before.copy(duplexProvider = DuplexProvider.OFF), c.settings)
        assertEquals(field to SecretProblem.STORAGE, c.state.value.credentialProblem)
        c.send(SettingsIntent.SetCredential(field, "another-key-5678"))
        assertEquals(field to SecretProblem.STORAGE, c.state.value.credentialProblem)
        assertEquals(secret, key())
        slow.full = false
        c.send(realtime.copy(endpoint = other))
        assertNull(c.state.value.credentialProblem)
        assertEquals(other, c.settings.duplexEndpoint)
        assertNull(key())
    }

    @Test
    fun `a key the sockets would refuse is not saved`() = runTest {
        val c = controller(backgroundScope)
        c.send(realtime)
        for ((text, problem) in listOf(
            " " to SecretProblem.BLANK,
            "two words" to SecretProblem.CONTAINS_WHITESPACE,
            "cl\u00e9-synthetic" to SecretProblem.CONTAINS_WHITESPACE,
            "synthetic\u2013key" to SecretProblem.CONTAINS_WHITESPACE,
            "x".repeat(CredentialVault.MAX_LENGTH + 1) to SecretProblem.TOO_LONG,
        )) {
            c.send(SettingsIntent.SetCredential(field, text))
            assertEquals(field to problem, c.state.value.credentialProblem)
            assertEquals(VaultState.Empty, c.state.value.credentials[field])
        }
        c.send(SettingsIntent.SetCredential(field, " !synthetic~key \n"))
        assertNull(c.state.value.credentialProblem)
        assertEquals("!synthetic~key", key())
    }

    @Test
    fun `realtime takes the model IDs its socket takes`() {
        for ((model, valid) in listOf(
            "m" to true, " org/voice-model " to true, "m".repeat(256) to true,
            "m".repeat(257) to false, " " to false, "two words" to false, "a\u0000b" to false,
        )) {
            assertEquals(valid, validDuplexModel(DuplexProvider.REALTIME, model))
            assertEquals(valid, runCatching { realtimeAddress(server, model) }.isSuccess)
        }
    }

    @Test
    fun `another model or voice at the same address keeps the key and the opt in`() = runTest {
        val c = controller(backgroundScope)
        c.send(realtime, SettingsIntent.SetCredential(field, secret), SettingsIntent.SetDuplex(true))
        changes.clear()
        c.send(realtime.copy(model = " next-model ", voice = " calm "))
        assertEquals(DuplexProvider.REALTIME, c.settings.duplexProvider)
        assertEquals("next-model" to "calm", c.settings.duplexModel to c.settings.duplexVoice)
        assertEquals(secret, key())
        assertEquals("the runtime hears of it", listOf(c.settings), changes)
    }

    @Test
    fun `without its key duplex stays chosen and unusable instead of becoming another mode`() = runTest {
        val c = controller(backgroundScope)
        c.send(gemini, SettingsIntent.SetCredential(field, secret), SettingsIntent.SetDuplex(true))
        c.send(SettingsIntent.RemoveCredential(field))
        assertEquals(DuplexProvider.GEMINI, c.settings.duplexProvider)
        assertFalse(c.state.value.duplexConfigured)
        c.send(SettingsIntent.SetDuplex(true))
        assertFalse(c.state.value.duplexConfigured)
    }

    @Test
    fun `an opt in clicked for the old address does not reach the new one`() = runTest {
        val c = controller(backgroundScope)
        c.send(realtime, SettingsIntent.SetCredential(field, secret))
        val seen = c.state.value.modelRevision
        c.send(realtime.copy(endpoint = other), SettingsIntent.SetCredential(field, "another-key-5678"))
        c.send(ModelPageAction(seen, SettingsIntent.SetDuplex(true)))
        assertEquals(DuplexProvider.OFF, c.settings.duplexProvider)
    }

    @Test
    fun `the key and the opt in never leave with the settings`() = runTest {
        val c = controller(backgroundScope)
        c.send(realtime, SettingsIntent.SetCredential(field, secret), SettingsIntent.SetDuplex(true))
        for (text in listOf(kv.dump(), c.state.value.toString(), realtime.toString())) assertFalse(text.contains(secret))
        assertFalse(realtime.toString().contains(server))
        kv.put("duplex.endpoint", "$server?token=query-secret")
        val export = AssistantSettingsStore(kv).export()
        assertEquals(JsonPrimitive(server), export["duplex_endpoint"])
        assertEquals(JsonPrimitive("org/voice-model"), export["duplex_model"])
        assertFalse(export.keys.any { it == "duplex_provider" })
        for (gone in listOf(secret, "query-secret")) assertFalse(export.toString().contains(gone))
        assertEquals("voice.example.test", duplexRecipient(DuplexProvider.REALTIME, "$server?token=query-secret"))
    }
}
