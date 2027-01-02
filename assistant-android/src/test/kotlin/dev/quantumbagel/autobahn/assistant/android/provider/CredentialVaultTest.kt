// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.provider

import dev.quantumbagel.autobahn.assistant.android.FakeCipher
import dev.quantumbagel.autobahn.assistant.android.MemoryStorage
import dev.quantumbagel.autobahn.assistant.android.TEST_KEY
import dev.quantumbagel.autobahn.assistant.android.settings.AssistantSettingsStore
import dev.quantumbagel.autobahn.assistant.android.settings.CredentialField
import dev.quantumbagel.autobahn.assistant.android.settings.InMemoryKeyValueStore
import dev.quantumbagel.autobahn.assistant.android.settings.SettingsIntent
import dev.quantumbagel.autobahn.assistant.gate.AppPermissions
import dev.quantumbagel.autobahn.assistant.gate.AskingPreset
import dev.quantumbagel.autobahn.assistant.gate.Grant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import dev.quantumbagel.autobahn.core.Clock
import org.junit.Test
import kotlinx.coroutines.test.runTest
import dev.quantumbagel.autobahn.assistant.android.control.ServiceState
import dev.quantumbagel.autobahn.assistant.android.settings.KeyValueStore
import dev.quantumbagel.autobahn.assistant.android.settings.SettingsController
import dev.quantumbagel.autobahn.assistant.android.settings.SpecialAccessControls
import dev.quantumbagel.autobahn.assistant.android.settings.SystemScreens
import dev.quantumbagel.autobahn.assistant.memory.InMemoryPreferenceStore
import dev.quantumbagel.autobahn.assistant.memory.LongTermMemory
import dev.quantumbagel.autobahn.assistant.people.PeopleBook
import dev.quantumbagel.autobahn.assistant.ways.WayBook

class CredentialVaultTest {
    private val storage = MemoryStorage()
    private val cipher = FakeCipher()
    private val vault = CredentialVault(storage, cipher)

    @Test
    fun `set, replace and remove change the state and what can be opened`() {
        assertEquals(VaultState.Empty, vault.state.value)
        assertFalse(vault.isConfigured)
        assertNull(vault.use { it.reveal() })

        assertNull(vault.set("  $TEST_KEY \n"))
        assertTrue(vault.isConfigured)
        assertEquals(VaultState.Configured("\u2022\u2022\u2022\u20221234"), vault.state.value)
        assertEquals(TEST_KEY, vault.use { it.reveal() })

        assertNull(vault.set("test-credential-other-9876"))
        assertEquals(VaultState.Configured("\u2022\u2022\u2022\u20229876"), vault.state.value)
        assertEquals("test-credential-other-9876", vault.use { it.reveal() })

        vault.remove()
        assertEquals(VaultState.Empty, vault.state.value)
        assertNull(storage.bytes)
        assertEquals(1, cipher.destroyed)
        assertNull(vault.use { it.reveal() })
    }

    @Test
    fun `remove is verified - file and key are read back gone`() {
        vault.set(TEST_KEY)
        assertEquals(RemoveResult.Removed, vault.remove())
        assertNull(storage.bytes)
        assertEquals(false, cipher.keyExists())
        assertEquals(VaultState.Empty, vault.state.value)
        assertEquals(VaultState.Empty, CredentialVault(storage, cipher).state.value)
    }

    @Test
    fun `a file that cannot be deleted is reported, holds no key material, and the key is not used`() {
        vault.set(TEST_KEY)
        storage.failDelete = true
        assertEquals(RemoveResult.Unverified(fileRemains = true, keyRemains = false), vault.remove())
        assertEquals(VaultState.RemovalUnverified(fileRemains = true, keyRemains = false), vault.state.value)
        assertFalse(vault.isConfigured)
        assertNull("a removed key is never opened again", vault.use { it.reveal() })
        assertFalse(
            "the remaining file was overwritten",
            String(storage.bytes!!, Charsets.ISO_8859_1).contains(TEST_KEY)
        )
        assertEquals(
            "after a restart it reads as empty, not as configured",
            VaultState.Empty,
            CredentialVault(storage, cipher).state.value
        )
    }

    @Test
    fun `a key that cannot be destroyed or a store that cannot be written is reported, never shown as removed`() {
        vault.set(TEST_KEY)
        cipher.failDestroy = true
        assertEquals(RemoveResult.Unverified(fileRemains = false, keyRemains = true), vault.remove())
        assertEquals(VaultState.RemovalUnverified(fileRemains = false, keyRemains = true), vault.state.value)
        assertNull(vault.use { it.reveal() })

        val s2 = MemoryStorage()
        val c2 = FakeCipher()
        val v2 = CredentialVault(s2, c2)
        v2.set(TEST_KEY)
        s2.failWrite = true
        s2.failDelete = true
        c2.failDestroy = true
        val r = v2.remove()
        assertEquals(RemoveResult.Unverified(fileRemains = true, keyRemains = true), r)
        assertNull("still refused in this process", v2.use { it.reveal() })
        assertFalse(r.toString().contains(TEST_KEY))

        // Removing again once the platform recovers verifies it.
        s2.failWrite = false
        s2.failDelete = false
        c2.failDestroy = false
        assertEquals(RemoveResult.Removed, v2.remove())
        assertEquals(VaultState.Empty, v2.state.value)
        // A new key after a removal works again.
        v2.set("test-credential-new-4321")
        assertEquals("test-credential-new-4321", v2.use { it.reveal() })
    }

    @Test
    fun `a reopened vault knows the mask without opening the key`() {
        vault.set(TEST_KEY)
        cipher.broken = false
        val reopened = CredentialVault(storage, cipher)
        assertEquals(VaultState.Configured("\u2022\u2022\u2022\u20221234"), reopened.state.value)
    }

    @Test
    fun `the mask shows at most four characters and at most a quarter of the key`() {
        assertEquals("\u2022\u2022\u2022\u2022", CredentialVault.maskOf("abc"))
        assertEquals("\u2022\u2022\u2022\u2022gh", CredentialVault.maskOf("abcdefgh"))
        assertEquals("\u2022\u2022\u2022\u20221234", CredentialVault.maskOf(TEST_KEY))
    }

    @Test
    fun `bad input is refused and nothing is stored`() {
        assertEquals(SecretProblem.BLANK, vault.set("   "))
        assertEquals(SecretProblem.CONTAINS_WHITESPACE, vault.set("two words"))
        assertEquals(SecretProblem.TOO_LONG, vault.set("x".repeat(CredentialVault.MAX_LENGTH + 1)))
        assertNull(storage.bytes)
        assertEquals(VaultState.Empty, vault.state.value)
    }

    @Test
    fun `a key that can no longer be opened is reported unreadable, not as configured`() {
        vault.set(TEST_KEY)
        cipher.broken = true
        assertNull(vault.use { it.reveal() })
        assertEquals(VaultState.Unreadable, vault.state.value)
        assertEquals(VaultState.Unreadable, CredentialVault(storage, cipher).state.value)
        // The key of a feature that is gone is removed like this, without a vault that would open it.
        assertEquals(RemoveResult.Removed, CredentialVault.erase(storage, cipher))
        assertNull(storage.bytes)
        assertEquals(false, cipher.keyExists())
    }

    @Test
    fun `the key never appears in stored bytes, toString or exception messages`() {
        vault.set(TEST_KEY)
        val stored = String(storage.bytes!!, Charsets.ISO_8859_1)
        assertFalse(stored.contains(TEST_KEY))
        assertFalse(stored.contains("1234"))

        val texts = ArrayList<String>()
        texts += vault.toString()
        texts += vault.state.value.toString()
        vault.use { secret ->
            texts += secret.toString()
            texts += "$secret"
        }
        texts += SettingsIntent.SetCredential(CredentialField.PROVIDER_KEY, TEST_KEY).toString()

        val failing = CredentialVault(object : dev.quantumbagel.autobahn.assistant.android.provider.SecretStorage {
            override fun read(): ByteArray? = null
            override fun write(bytes: ByteArray) = throw java.io.IOException("disk full while writing")
            override fun delete() = Unit
        }, cipher)
        val e = runCatching { failing.set(TEST_KEY) }.exceptionOrNull()
        assertTrue(e is VaultException)
        texts += e!!.toString()
        texts += e.stackTraceToString()

        texts.forEach { assertFalse("leaked in: $it", it.contains(TEST_KEY)) }
    }

    @Test
    fun `the secret buffer is wiped after use`() {
        vault.set(TEST_KEY)
        var kept: Secret? = null
        vault.use { kept = it }
        assertEquals("\u0000".repeat(TEST_KEY.length), kept!!.reveal())
    }

    @Test
    fun `stored preferences hold no key`() {
        val kv = InMemoryKeyValueStore()
        val store = AssistantSettingsStore(kv)
        store.update {
            it.copy(
                enabled = true,
                provider = it.provider.copy(
                    endpoint = "https://llm.example.test/v1/chat/completions?api-version=2",
                    model = "model-x"
                ),
                searchEndpoint = "https://search.example.test/q?token=abc",
            )
        }
        store.setGrant("org.example.music", Grant.CONTROL, true)
        vault.set(TEST_KEY)
        assertFalse(kv.dump().contains(TEST_KEY))

        val reloaded = AssistantSettingsStore(kv).state.value
        assertEquals("model-x", reloaded.provider.model)
        assertTrue(reloaded.granted("org.example.music", Grant.CONTROL))
        assertFalse(reloaded.granted("org.example.music", Grant.SHARE_SCREEN))
    }

    @Test
    fun `a key is stored only once the address it was given for is on disk`() = runTest {
        // Otherwise a phone that dies in between finds the new key beside the old address, and sends it there.
        class Disk(private val kept: InMemoryKeyValueStore = InMemoryKeyValueStore()) : KeyValueStore by kept {
            var waits = false
            var full = false
            override fun put(key: String, value: String?) {
                if (kept.get(key) != value) waits = true
                kept.put(key, value)
            }

            override fun flush(): Boolean {
                if (!full) waits = false
                return !full
            }
        }

        val disk = Disk()
        val waited = ArrayList<Boolean>()
        val vaults = CredentialField.entries.associateWith {
            val kept = MemoryStorage()
            CredentialVault(object : SecretStorage by kept {
                override fun write(bytes: ByteArray) {
                    waited += disk.waits
                    kept.write(bytes)
                }
            }, FakeCipher())
        }
        val provider = vaults.getValue(CredentialField.PROVIDER_KEY)
        val controller = SettingsController(
            AssistantSettingsStore(disk), vaults, LongTermMemory(InMemoryPreferenceStore(), Clock { 0 }),
            object : SpecialAccessControls {
                override fun mediaAccess() = false
                override fun assistedControl() = ServiceState.OFF
                override fun restrictedSettingsLikely() = false
            },
            object : SystemScreens {
                override fun notificationAccess() = false
                override fun accessibility() = Unit
                override fun appInfo() = Unit
            },
            backgroundScope, tester = { ConnectionTestResult.Ok }, permissions = { null },
            people = PeopleBook(InMemoryPreferenceStore()), ways = WayBook(InMemoryPreferenceStore()),
        )
        controller.onIntent(SettingsIntent.Connect("https://one.example.test/v1", "model-x", TEST_KEY))
        controller.onIntent(SettingsIntent.SetCredential(CredentialField.PROVIDER_KEY, TEST_KEY))
        assertTrue(provider.isConfigured)
        assertEquals("the address came first, every time", listOf(false, false), waited)

        disk.full = true
        controller.onIntent(SettingsIntent.Connect("https://two.example.test/v1", "model-x", TEST_KEY))
        assertFalse("an address that can't be kept gets no key", provider.isConfigured)
        assertEquals(CredentialField.PROVIDER_KEY to SecretProblem.STORAGE, controller.state.value.credentialProblem)
    }

    @Test
    fun `when to ask is kept and asks where it can't be read`() {
        val kv = InMemoryKeyValueStore()
        val store = AssistantSettingsStore(kv)
        assertEquals("the rule, for who never chose", AskingPreset.WHAT_MATTERS, store.state.value.asking.preset)
        store.update { it.copy(asking = it.asking.with(AskingPreset.EVERYTHING)) }
        assertEquals(AskingPreset.EVERYTHING, AssistantSettingsStore(kv).state.value.asking.preset)
        store.update { it.copy(asking = it.asking.with(AskingPreset.NEVER)) }
        store.setGrant("org.example.music", Grant.CONTROL, true)
        store.setGrant("org.example.music", Grant.CONTROL, false)

        val reloaded = AssistantSettingsStore(kv)
        assertEquals(store.state.value.asking, reloaded.state.value.asking)
        val permissions = AppPermissions(reloaded.grantStore)
        assertTrue("turned off by the person, so asked about", permissions.withdrawn("org.example.music", Grant.CONTROL))
        assertFalse(permissions.withdrawn("org.example.music", Grant.SHARE_SCREEN))

        kv.keys().filter { it.startsWith("asking.") }.forEach { kv.put(it, "?") }
        val unreadable = AssistantSettingsStore(kv).state.value.asking
        assertEquals("what was chosen and can't be read asks", AskingPreset.EVERYTHING, unreadable.preset)
    }

    @Test
    fun `endpoint policy matches what the provider adapter accepts`() {
        assertTrue(EndpointPolicy.check("https://llm.example.test/v1/chat") is EndpointCheck.Ok)
        assertEquals(
            EndpointCheck.Ok("http://127.0.0.1:8080/v1", loopback = true),
            EndpointPolicy.check("http://127.0.0.1:8080/v1")
        )
        assertEquals(
            EndpointCheck.Invalid(EndpointProblem.NOT_HTTPS),
            EndpointPolicy.check("http://llm.example.test/v1")
        )
        assertEquals(
            EndpointCheck.Invalid(EndpointProblem.HAS_CREDENTIALS),
            EndpointPolicy.check("https://user:pw@llm.example.test/")
        )
        assertEquals(EndpointCheck.Invalid(EndpointProblem.NOT_A_URL), EndpointPolicy.check("ftp://llm.example.test/"))
        assertEquals(EndpointCheck.Invalid(EndpointProblem.BLANK), EndpointPolicy.check(" "))
        // What passes here must not make :assistant's config constructor throw.
        dev.quantumbagel.autobahn.assistant.provider.chat.ChatCompletionsConfig(
            "http://localhost:11434/v1/chat/completions",
            "m",
            { TEST_KEY },
        )
    }
}
