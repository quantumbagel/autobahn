// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.provider

import java.net.URI

enum class EndpointProblem {
    BLANK,
    NOT_A_URL,

    /** Plain http to anything but this device. */
    NOT_HTTPS,

    /** `user:password@host`: credentials never go in a URL. */
    HAS_CREDENTIALS,
}

sealed interface EndpointCheck {
    /** [url] is the trimmed URL with its scheme and host in lower case (`HTTPS://Example.org/v1` is `https://example.org/v1`). */
    data class Ok(val url: String, val loopback: Boolean) : EndpointCheck

    data class Invalid(val problem: EndpointProblem) : EndpointCheck
}

/**
 * The rule for every user-entered endpoint (provider, search, places): `https://`; in **debug builds only** also
 * `http://localhost` or `http://127.0.0.1` with a path, for development on the device itself (the debug network
 * security config permits cleartext to exactly those two names). Release builds refuse every plain http address.
 * Anything allowed here is also accepted by `:assistant`'s `ChatCompletionsConfig`, so it never makes that constructor
 * throw.
 */
object EndpointPolicy {
    private val LOOPBACK = Regex("127(\\.[0-9]{1,3}){3}")
    private val LOCAL = Regex("http://(localhost|127\\.0\\.0\\.1)(:[0-9]+)?/.*")

    /** [loopbackHttp] is the build's rule ([BuildPolicy]); tests pass it to check both. */
    fun check(text: String, loopbackHttp: Boolean = BuildPolicy.LOOPBACK_HTTP): EndpointCheck {
        val t = text.trim()
        if (t.isEmpty()) return EndpointCheck.Invalid(EndpointProblem.BLANK)
        val uri = try {
            URI(t)
        } catch (e: Exception) {
            return EndpointCheck.Invalid(EndpointProblem.NOT_A_URL)
        }
        val scheme = uri.scheme?.lowercase() ?: return EndpointCheck.Invalid(EndpointProblem.NOT_A_URL)
        if (uri.host.isNullOrEmpty()) return EndpointCheck.Invalid(EndpointProblem.NOT_A_URL)
        if (uri.rawUserInfo != null) return EndpointCheck.Invalid(EndpointProblem.HAS_CREDENTIALS)
        // Scheme and host are case-insensitive; everything downstream (the provider config, the loopback rule) is not.
        val host = uri.host
        val afterScheme = t.substring(uri.scheme.length)
        val normal = scheme + afterScheme.replaceFirst(host, host.lowercase())
        return when {
            scheme == "https" -> EndpointCheck.Ok(normal, loopback = false)
            scheme == "http" && loopbackHttp && LOCAL.matches(normal) -> EndpointCheck.Ok(normal, loopback = true)
            scheme == "http" -> EndpointCheck.Invalid(EndpointProblem.NOT_HTTPS)
            else -> EndpointCheck.Invalid(EndpointProblem.NOT_A_URL)
        }
    }

    fun isAllowed(text: String): Boolean = check(text) is EndpointCheck.Ok

    /** The server at [url] runs on this phone, so it is there without any network. */
    fun onThisPhone(url: String): Boolean {
        val host = runCatching { URI(url.trim()).host }.getOrNull()?.lowercase() ?: return false
        return host == "localhost" || host == "[::1]" || LOOPBACK.matches(host)
    }

    /** The server at [url] is one of Google's. */
    fun isGoogle(url: String): Boolean =
        runCatching { URI(url.trim()).host }.getOrNull()?.lowercase()?.let { it == "googleapis.com" || it.endsWith(".googleapis.com") } == true

    /**
     * The name of a query parameter that looks like a credential (`key`, `api_key`, `token`, `sig`, ...), or null.
     * Such an endpoint still works, but the value is stored in plain preferences with the endpoint, not in the vault;
     * the settings page says so (security review N5). Never refuses anything.
     */
    fun queryCredential(text: String): String? {
        val query = runCatching { URI(text.trim()).rawQuery }.getOrNull() ?: return null
        return query.split('&').map { it.substringBefore('=').lowercase() }.firstOrNull { name ->
            name in CREDENTIAL_NAMES || CREDENTIAL_PARTS.any { name.contains(it) }
        }
    }

    private val CREDENTIAL_NAMES = setOf("key", "sig", "signature", "code", "auth")
    private val CREDENTIAL_PARTS = listOf("apikey", "api_key", "api-key", "token", "secret", "password", "passwd")

    /** The URL without query and fragment, for exported profiles (a query may carry a token). */
    fun withoutQuery(text: String): String = runCatching {
        val u = URI(text.trim())
        URI(u.scheme, null, u.host, u.port, u.path, null, null).toString()
    }.getOrDefault("")
}
