// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.provider

import dev.quantumbagel.autobahn.assistant.android.FakeCipher
import dev.quantumbagel.autobahn.assistant.android.MemoryStorage
import dev.quantumbagel.autobahn.assistant.android.RecordingHttp
import dev.quantumbagel.autobahn.assistant.android.TEST_KEY
import dev.quantumbagel.autobahn.assistant.android.ports.JsonWebSearch
import dev.quantumbagel.autobahn.assistant.android.settings.AssistantSettingsStore
import dev.quantumbagel.autobahn.assistant.android.settings.AssistantSettingsUiState
import dev.quantumbagel.autobahn.assistant.android.settings.CredentialField
import dev.quantumbagel.autobahn.assistant.android.settings.InMemoryKeyValueStore
import dev.quantumbagel.autobahn.assistant.android.settings.SettingsIntent
import dev.quantumbagel.autobahn.assistant.port.WebSearchResponse
import dev.quantumbagel.autobahn.assistant.provider.chat.ChatCompletionsConfig
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpRequest
import dev.quantumbagel.autobahn.core.Clock
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Item 5 (security review, lows and N4): nothing key-bearing reaches saved instance state or a `toString`, and a stored
 * token that cannot be opened fails the request instead of being silently left out.
 */
class KeyExposureTest {
    @Test
    fun `no key-bearing value prints its key`() {
        val vault = CredentialVault(MemoryStorage(), FakeCipher()).apply { set(TEST_KEY) }
        val texts = listOf(
            vault.toString(),
            vault.state.value.toString(),
            vault.use { it.toString() }!!,
            SettingsIntent.SetCredential(CredentialField.PROVIDER_KEY, TEST_KEY).toString(),
            AssistantSettingsUiState(credentials = mapOf(CredentialField.PROVIDER_KEY to vault.state.value)).toString(),
            ChatCompletionsConfig("https://llm.example.test/v1/chat", "model-x", { TEST_KEY }).toString(),
            ChatCompletionsConfig("https://llm.example.test/v1/chat", "model-x", TEST_KEY).toString(),
            HttpRequest(
                "https://llm.example.test/v1/chat",
                mapOf("Authorization" to "Bearer $TEST_KEY"),
                "{}"
            ).toString(),
            AssistantSettingsStore(InMemoryKeyValueStore()).export().toString(),
            vault.remove().toString(),
        )
        texts.forEach { assertFalse("leaked in: $it", it.contains(TEST_KEY)) }
    }

    @Test
    fun `no assistant UI keeps typed text in saved instance state`() {
        // Compose's rememberSaveable (and any other saved-state API) would put a typed key or utterance into the
        // Activity's saved state, which the platform may write to disk. None is used anywhere in this module.
        val main = File("src/main/kotlin").walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        assertTrue("source tree found", main.size > 10)
        val forbidden = listOf("rememberSaveable", "SavedStateHandle", "onSaveInstanceState", "Parcelable")
        val hits = main.flatMap { f -> forbidden.filter { f.readText().contains(it) }.map { "${f.name}: $it" } }
        assertEquals(emptyList<String>(), hits)
    }

    @Test
    fun `an unreadable stored token fails the request instead of sending it without the token`() = runTest {
        val cipher = FakeCipher()
        val token = CredentialVault(MemoryStorage(), cipher).apply { set("test-token-search-0001") }
        cipher.broken = true
        val http = RecordingHttp()
        val web = JsonWebSearch(http, { "https://search.example.test/api" }, token, Clock { 0 })
        val r = web.search("why do leaves turn red", 3) as WebSearchResponse.Unavailable
        assertTrue(r.reason, r.reason.contains("can no longer be opened"))
        assertTrue("nothing was sent", http.requests.isEmpty())
        // Once known unreadable, still refused.
        assertTrue(web.search("again", 3) is WebSearchResponse.Unavailable)
        assertTrue(http.requests.isEmpty())
        // A removed token means "no token": requests go without it, as the person chose.
        token.remove()
        cipher.broken = false
        web.search("q", 1)
        assertEquals(null, http.requests.single().headers["Authorization"])
    }
}
