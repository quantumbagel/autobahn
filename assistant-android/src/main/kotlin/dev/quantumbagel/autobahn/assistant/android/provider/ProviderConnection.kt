// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.provider

import dev.quantumbagel.autobahn.assistant.json.AssistantJson
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.provider.FailureKind
import dev.quantumbagel.autobahn.assistant.provider.InputMode
import dev.quantumbagel.autobahn.assistant.provider.ModelMessage
import dev.quantumbagel.autobahn.assistant.provider.ReplySettings
import dev.quantumbagel.autobahn.assistant.tool.ToolDeclaration
import dev.quantumbagel.autobahn.assistant.provider.ModelEvent
import dev.quantumbagel.autobahn.assistant.provider.ModelProvider
import dev.quantumbagel.autobahn.assistant.provider.ModelRequest
import dev.quantumbagel.autobahn.assistant.provider.ModelSink
import dev.quantumbagel.autobahn.assistant.provider.chat.ChatCompletionsConfig
import dev.quantumbagel.autobahn.assistant.provider.chat.ChatCompletionsProvider
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpPort
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpRequest
import dev.quantumbagel.autobahn.assistant.provider.chat.reasoningEffort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/** Why an endpoint could not be reached. */
enum class Unreachable { NO_SUCH_HOST, REFUSED, TIMED_OUT, TLS, NETWORK }

/** The typed answer of "Test connection". No variant carries the key or the response body. */
sealed interface ConnectionTestResult {
    data object Ok : ConnectionTestResult

    data class Unauthorized(val status: Int) : ConnectionTestResult

    data class Unreachable(val why: dev.quantumbagel.autobahn.assistant.android.provider.Unreachable) :
        ConnectionTestResult

    /** It answered, but not in the chat-completions shape (or too much). */
    data object Malformed : ConnectionTestResult

    /**
     * The endpoint and key work, but this model refused a request with tools (function calling), which every assistant
     * turn sends, or the effort that goes with them: choose another model. [status] is the HTTP status.
     */
    data class ToolsRefused(val status: Int) : ConnectionTestResult

    /** Any other HTTP status (404 wrong path, 429 rate limit, 5xx); [status] is shown to the person. */
    data class UnexpectedStatus(val status: Int) : ConnectionTestResult

    /** Endpoint, model or key missing, or the endpoint is not allowed. Nothing was sent. */
    data object NotConfigured : ConnectionTestResult
}

/** What the person entered for their provider. No field has a default value in code. */
data class ProviderTarget(val endpoint: String, val model: String, val streaming: Boolean)

/**
 * "Test connection": one short chat request ("ping") to the person's endpoint with their key. It may incur a small
 * charge on their account, which the settings screen says next to the button. Like every real turn, it declares a tool
 * (one trivial function) and carries the model's [reasoningEffort], so a model that takes text but refuses either fails
 * here, as [ConnectionTestResult.ToolsRefused], rather than on the first real turn. Not streamed: the test only needs the
 * answer's shape.
 */
class ConnectionTester(private val http: HttpPort) {
    suspend fun test(target: ProviderTarget?, vault: CredentialVault): ConnectionTestResult {
        if (target == null || target.model.isBlank() || !EndpointPolicy.isAllowed(target.endpoint)) {
            return ConnectionTestResult.NotConfigured
        }
        val body = AssistantJson.encodeToString(
            JsonElement.serializer(),
            JsonObject(
                obj(
                    "model" to target.model,
                    "messages" to JsonArray(listOf(obj("role" to "user", "content" to "ping"))),
                    "stream" to false,
                    "tools" to JsonArray(listOf(PING_TOOL)),
                    "tool_choice" to "auto",
                ) + reasoningEffort(target.model)?.let { obj("reasoning_effort" to it) }.orEmpty(),
            ),
        )
        val response = try {
            vault.use { secret ->
                http.post(
                    HttpRequest(
                        target.endpoint,
                        mapOf("Authorization" to "Bearer ${secret.reveal()}", "Content-Type" to "application/json"),
                        body,
                    ),
                )
            } ?: return ConnectionTestResult.NotConfigured
        } catch (e: CancellationException) {
            throw e
        } catch (e: ResponseTooLargeException) {
            return ConnectionTestResult.Malformed
        } catch (e: Exception) {
            return ConnectionTestResult.Unreachable(classify(e))
        }
        return when (response.status) {
            in 200..299 -> {
                val root = runCatching { AssistantJson.parseToJsonElement(response.body) as? JsonObject }.getOrNull()
                if (root?.get("choices") is JsonArray) ConnectionTestResult.Ok else ConnectionTestResult.Malformed
            }

            401, 403 -> ConnectionTestResult.Unauthorized(response.status)
            // The request was understood, the tools or the effort were not.
            in 400..499 -> if (response.status != 429 && refusesTools(response.status, response.body)) {
                ConnectionTestResult.ToolsRefused(response.status)
            } else {
                ConnectionTestResult.UnexpectedStatus(response.status)
            }

            else -> ConnectionTestResult.UnexpectedStatus(response.status)
        }
    }

    companion object {
        /** A tool any tool-capable model accepts; the test never runs it. */
        private val PING_TOOL = obj(
            "type" to "function",
            "function" to obj(
                "name" to "connection_check",
                "description" to "Not used: declared only to check that the model accepts tools.",
                "parameters" to obj("type" to "object", "properties" to obj()),
            ),
        )

        /** Only the error object's own words are read (never shown): its message, type, code and param. */
        private fun refusesTools(status: Int, body: String): Boolean {
            val error = runCatching { AssistantJson.parseToJsonElement(body) as? JsonObject }.getOrNull()?.get("error")
            val words = when (error) {
                is JsonObject -> error.values.joinToString(" ") { it.toString() }
                null -> body.take(2_000)
                else -> error.toString()
            }.lowercase()
            // OpenRouter's 404 for a model that nobody serves with tools. Any other is an address or a model that isn't there.
            if (status == 404) return "support tool use" in words
            return "tool" in words || "function" in words || "effort" in words
        }

        fun classify(e: Throwable): Unreachable = when (e) {
            is UnknownHostException -> Unreachable.NO_SUCH_HOST
            is ConnectException, is NoRouteToHostException -> Unreachable.REFUSED
            is SocketTimeoutException -> Unreachable.TIMED_OUT
            is SSLException -> Unreachable.TLS
            else -> Unreachable.NETWORK
        }
    }
}

/**
 * The [ModelProvider] the session uses. It keeps one `:assistant` [ChatCompletionsProvider] per endpoint, model and
 * streaming choice, built with a **key supplier**: `ChatCompletionsConfig` calls it for every request and uses the
 * answer once, so no config or provider holds the key. The supplier opens the vault, reads the key and wipes the
 * vault's buffer; with no usable key it answers blank, and `:assistant` then fails that request as `AUTH` and sends
 * nothing. A changed endpoint or model in settings builds a new provider on the next request.
 */
class VaultChatProvider(
    private val http: HttpPort,
    private val target: () -> ProviderTarget?,
    private val vault: CredentialVault,
) : ModelProvider {
    private var current: Pair<ProviderTarget, ChatCompletionsProvider>? = null

    override suspend fun respond(request: ModelRequest, sink: ModelSink) {
        val t = target()
        val checked = t?.let { EndpointPolicy.check(it.endpoint) } as? EndpointCheck.Ok
        if (t == null || t.model.isBlank() || checked == null) {
            sink.emit(ModelEvent.Failure(FailureKind.NOT_CONFIGURED, "no provider is set up"))
            return
        }
        // The policy's normalised URL (scheme and host in lower case), so `HTTPS://...` cannot fail the config.
        val provider = try {
            providerFor(t.copy(endpoint = checked.url))
        } catch (e: IllegalArgumentException) {
            sink.emit(ModelEvent.Failure(FailureKind.NOT_CONFIGURED, "the provider settings are not usable"))
            return
        }
        provider.respond(request, sink)
    }

    private fun providerFor(t: ProviderTarget): ChatCompletionsProvider {
        current?.takeIf { it.first == t }?.let { return it.second }
        val config = ChatCompletionsConfig(
            t.endpoint,
            t.model,
            keySource = { vault.use { it.reveal() }.orEmpty() },
            streaming = t.streaming
        )
        return ChatCompletionsProvider(http, config).also { current = t to it }
    }
}

/** One real chat turn with a synthetic tool declaration. No session, registry, permissions or follow-up request. */
data class ToolCheck(val matched: Boolean, val elapsedMs: Long, val failure: FailureKind? = null)

internal suspend fun checkToolCalling(provider: ModelProvider): ToolCheck {
    val expected = obj("number" to 7)
    val request = ModelRequest(
        system = "This is a tool calling test. Call the supplied function exactly once.",
        messages = listOf(ModelMessage.User("Call sample_number with number 7.", InputMode.TYPED)),
        tools = listOf(ToolDeclaration("sample_number", "Report a sample integer.", obj(
            "type" to "object", "properties" to obj("number" to obj("type" to "integer")),
            "required" to listOf("number"), "additionalProperties" to false,
        ))),
        settings = ReplySettings(), context = obj(),
    )
    val start = System.nanoTime()
    var failure: FailureKind? = null
    var calls = 0
    var matches = false
    var ended = false
    try {
        withTimeoutOrNull(20_000) {
            provider.respond(request) { event ->
                when (event) {
                    is ModelEvent.Failure -> failure = event.kind
                    is ModelEvent.ToolCall -> {
                        calls++
                        matches = event.name == "sample_number" && event.argumentsJson.length <= 128 &&
                            runCatching { AssistantJson.parseToJsonElement(event.argumentsJson) }.getOrNull() == expected
                    }
                    ModelEvent.EndOfTurn -> ended = true
                    is ModelEvent.TextDelta -> Unit
                }
            }
        } ?: run { failure = FailureKind.TIMEOUT }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        failure = FailureKind.INTERNAL
    }
    return ToolCheck(ended && calls == 1 && matches && failure == null, (System.nanoTime() - start) / 1_000_000, failure)
}
