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
import org.junit.Test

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
    fun `a bound credential opens only the secret it was bound to, for its own destination`() {
        vault.set(TEST_KEY)
        val bound = vault.bind("https://a.example.test/")
        assertNull(bound.use("https://b.example.test/") { it.reveal() })
        assertEquals(SecretProblem.BLANK, vault.set(" "))
        assertEquals(TEST_KEY, bound.use("https://a.example.test/") { it.reveal() })
        assertFalse(bound.toString().contains("1234"))

        vault.remove()
        assertNull(bound.use("https://a.example.test/") { it.reveal() })
        vault.set(TEST_KEY)
        assertNull("not even the same key again", bound.use("https://a.example.test/") { it.reveal() })
        assertEquals(TEST_KEY, vault.bind("https://a.example.test/").use("https://a.example.test/") { it.reveal() })
    }

    @Test(timeout = 10_000)
    fun `a secret cannot be replaced between the check of a bound credential and its opening`() {
        var onRead: (() -> Unit)? = null
        val shared = CredentialVault(object : SecretStorage by storage {
            override fun read(): ByteArray? {
                onRead?.also { onRead = null }?.invoke()
                return storage.read()
            }
        }, cipher)
        shared.set(TEST_KEY)
        val bound = shared.bind("https://a.example.test/")
        val replacing = Thread { shared.set("test-credential-other-1234") }
        onRead = {
            replacing.start()
            // Blocked by the vault's lock; without one it would run to its end here and its key would be read below.
            while (replacing.state != Thread.State.BLOCKED && replacing.state != Thread.State.TERMINATED) Thread.sleep(1)
        }
        assertEquals(TEST_KEY, bound.use("https://a.example.test/") { it.reveal() })
        replacing.join()
        assertNull(bound.use("https://a.example.test/") { it.reveal() })
        assertEquals("test-credential-other-1234", shared.use { it.reveal() })
    }

    @Test
    fun `exported settings and stored preferences hold no key`() {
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
        val exported = store.export().toString()
        assertFalse(exported.contains(TEST_KEY))
        assertFalse("queries may carry tokens", exported.contains("token=abc"))
        assertFalse(exported.contains("api-version"))
        assertTrue(exported.contains("\"secrets_included\":false"))
        assertTrue(exported.contains("https://llm.example.test/v1/chat/completions"))
        assertFalse(kv.dump().contains(TEST_KEY))

        val reloaded = AssistantSettingsStore(kv).state.value
        assertEquals("model-x", reloaded.provider.model)
        assertTrue(reloaded.granted("org.example.music", Grant.CONTROL))
        assertFalse(reloaded.granted("org.example.music", Grant.SHARE_SCREEN))
    }

    @Test
    fun `when to ask is kept on this phone only and asks where it can't be read`() {
        val kv = InMemoryKeyValueStore()
        val store = AssistantSettingsStore(kv)
        assertEquals("nothing changes for who never chose", AskingPreset.ASK_FIRST, store.state.value.asking.preset)
        val before = store.export().toString()
        store.update { it.copy(asking = it.asking.with(AskingPreset.NEVER).copy(whileLocked = true)) }
        store.setGrant("org.example.music", Grant.CONTROL, true)
        store.setGrant("org.example.music", Grant.CONTROL, false)
        assertEquals("never in an export", before, store.export().toString())

        val reloaded = AssistantSettingsStore(kv)
        assertEquals(store.state.value.asking, reloaded.state.value.asking)
        val permissions = AppPermissions(reloaded.grantStore)
        assertTrue("turned off by the person, so asked about", permissions.withdrawn("org.example.music", Grant.CONTROL))
        assertFalse(permissions.withdrawn("org.example.music", Grant.SHARE_SCREEN))

        kv.keys().filter { it.startsWith("asking.") }.forEach { kv.put(it, "?") }
        val unreadable = AssistantSettingsStore(kv).state.value.asking
        assertEquals(AskingPreset.ASK_FIRST, unreadable.preset)
        assertFalse(unreadable.whileLocked)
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
            TEST_KEY
        )
    }
}
