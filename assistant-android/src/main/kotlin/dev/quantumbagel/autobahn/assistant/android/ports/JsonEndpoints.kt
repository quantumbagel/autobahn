// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ports

import dev.quantumbagel.autobahn.assistant.android.provider.ConnectionTester
import dev.quantumbagel.autobahn.assistant.android.provider.CredentialVault
import dev.quantumbagel.autobahn.assistant.android.provider.EndpointPolicy
import dev.quantumbagel.autobahn.assistant.android.provider.Unreachable
import dev.quantumbagel.autobahn.assistant.android.provider.VaultState
import dev.quantumbagel.autobahn.assistant.json.AssistantJson
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpPort
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpRequest
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpResponse
import java.net.URI
import java.net.URLEncoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** One POST to a service or to a server of the person's own, answered in JSON, with a key or token from its own vault. */
internal class JsonEndpoint(
    private val http: HttpPort,
    private val endpoint: () -> String?,
    private val token: CredentialVault,
    private val what: String,
    private val requiresKey: Boolean = false,
    private val timeoutMs: Long = 15_000,
    /** The settings page its key is on. */
    private val page: String = "Search",
    private val headers: (String) -> Map<String, String> = { mapOf("Authorization" to "Bearer $it") },
) {
    sealed interface Outcome {
        data object NotConfigured : Outcome

        data class Failed(val reason: String, val status: Int? = null) : Outcome

        data class Ok(val root: JsonObject) : Outcome
    }

    val configured: Boolean get() = endpoint()?.let(EndpointPolicy::isAllowed) == true &&
        (!requiresKey || token.isConfigured)

    suspend fun call(body: JsonObject): Outcome = send("application/json", AssistantJson.encodeToString(JsonElement.serializer(), body))

    /** The same with the fields of a form, for a server that reads no JSON. */
    suspend fun call(form: Map<String, String>): Outcome =
        send("application/x-www-form-urlencoded", form.entries.joinToString("&") { (name, value) -> "$name=${URLEncoder.encode(value, "UTF-8")}" })

    private suspend fun send(type: String, text: String): Outcome =
        withTimeoutOrNull(timeoutMs) { exchange(type, text) } ?: Outcome.Failed("the $what service timed out")

    private suspend fun exchange(type: String, text: String): Outcome {
        val url = endpoint()?.trim()?.takeIf(EndpointPolicy::isAllowed) ?: return Outcome.NotConfigured
        val base = mapOf("Content-Type" to type, "Accept" to "application/json")
        // A token the person stored but that can no longer be opened fails the call; it is never silently left out.
        val broken =
            Outcome.Failed("the access token for $what can no longer be opened. Enter it again in Assistant settings, $page")
        if (token.state.value is VaultState.Unreadable || token.state.value is VaultState.RemovalUnverified) return broken
        val response: HttpResponse = try {
            if (token.isConfigured) {
                token.use { secret ->
                    http.post(HttpRequest(url, base + headers(secret.reveal()), text))
                } ?: return broken
            } else {
                if (requiresKey) return Outcome.NotConfigured
                http.post(HttpRequest(url, base, text))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return Outcome.Failed("couldn't reach the $what service (${unreachableWords(ConnectionTester.classify(e))})")
        }
        when (response.status) {
            401, 403 -> return Outcome.Failed("the $what service refused access. Check the credential and API access", response.status)
            429 -> return Outcome.Failed("the $what service reached a rate or quota limit", response.status)
            !in 200..299 -> return Outcome.Failed("the $what service answered with an error", response.status)
        }
        val root = runCatching { AssistantJson.parseToJsonElement(response.body) as? JsonObject }.getOrNull()
            ?: return Outcome.Failed("the $what service's answer wasn't in the expected format")
        return Outcome.Ok(root)
    }
}

/** Why a service could not be reached, in words (the enum name is not for people). */
internal fun unreachableWords(why: Unreachable): String = when (why) {
    Unreachable.NO_SUCH_HOST -> "the address wasn't found"
    Unreachable.REFUSED -> "the connection was refused"
    Unreachable.TIMED_OUT -> "it didn't answer in time"
    Unreachable.TLS -> "a secure connection failed"
    Unreachable.NETWORK -> "no connection"
}

internal fun httpUrl(text: String?): String? {
    val t = text?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (t.length > 2048) return null
    val uri = runCatching { URI(t) }.getOrNull() ?: return null
    return t.takeIf { uri.host != null && uri.rawUserInfo == null && uri.scheme?.lowercase() in setOf("http", "https") }
}
