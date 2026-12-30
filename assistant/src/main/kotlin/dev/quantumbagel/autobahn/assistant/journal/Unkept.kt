// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.journal

import dev.quantumbagel.autobahn.assistant.json.AssistantJson
import dev.quantumbagel.autobahn.assistant.prompt.LoginCodes
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Takes out of a line of a recording what must never be kept: keys, tokens, passwords, login codes, card numbers, and screens that
 * ask for a password or a payment. This is the only place that does, so every line goes through it ([JournalLines]).
 *
 * It can't know a password by its looks. So where the person's words are about one, none of the turn's words are kept, only what
 * was done. In doubt it takes out too much. It remembers the codes it took out, because the next line may repeat one without
 * saying what it is. Not thread-safe.
 */
internal class Unkept {
    /** Codes that were taken out, as the pattern that finds them again. */
    private val codes = LinkedHashMap<String, Regex>()

    /** [value] and everything in it. Whatever stands in it counts as said together. */
    fun clean(value: JsonElement): JsonElement {
        val all = texts(value).joinToString("\n")
        return walk(value, null, if (LoginCodes.mentions(all)) all else null)
    }

    /** [value] of a turn that is about a password: what was done, and none of the words. */
    fun mute(value: JsonElement, key: String? = null, kept: Set<String> = DONE): JsonElement = when (value) {
        // The names in a call's arguments are the model's choice.
        is JsonObject -> JsonObject(value.mapValues { (k, v) -> mute(v, k, if (k == "args") STEP else kept) })
        is JsonArray -> JsonArray(value.map { mute(it, key, kept) })
        is JsonPrimitive -> inside(value)?.let { mute(it, key, kept) } ?: if (
            value is JsonNull || value.content.isEmpty() || value.content == "true" || value.content == "false" || key in kept || number(value, key)
        ) value else GONE
    }

    /** What a model or a service sends is often JSON in a string, with names of its own to look at. */
    private fun inside(value: JsonPrimitive): JsonElement? {
        if (!value.isString || value.content.trimStart().firstOrNull().let { it != '{' && it != '[' }) return null
        return runCatching { AssistantJson.parseToJsonElement(value.content) }.getOrNull().takeIf { it is JsonObject || it is JsonArray }
    }

    private fun number(value: JsonPrimitive, key: String?) = !value.isString && (key in OWN || key.orEmpty().endsWith("_ms"))

    /** [around] is what came with it, where that is about a code. */
    private fun walk(value: JsonElement, key: String?, around: String?): JsonElement = when (value) {
        is JsonObject -> asksForSecret(value)?.let { JsonObject(mapOf("not_kept" to JsonPrimitive("a screen with a $it field"))) }
            ?: JsonObject(value.mapValues { (k, v) -> if (secretName(k) && v !is JsonNull) GONE else walk(v, k, around ?: k.takeIf(::namesCode)) })

        is JsonArray -> JsonArray(value.map { walk(it, key, around) })
        is JsonNull -> value
        is JsonPrimitive -> if (value.isString) inside(value)?.let { walk(it, key, around) } ?: string(value.content, key, around) else {
            // A code can be a bare number too.
            val content = value.content
            if (own(content, key) || content.none(Char::isDigit) || text(content, around) == content) value else GONE
        }
    }

    private fun string(text: String, key: String?, around: String?): JsonElement {
        // Autobahn's own ids have small letters in them.
        if (own(text, key) && !(around != null && CODE_LIKE.matches(text))) return JsonPrimitive(withoutKeys(text, named = true))
        if (aboutPassword(text)) return GONE
        return JsonPrimitive(text(text, around).let { if (it.length > LONGEST) it.take(LONGEST) + " […and ${it.length - LONGEST} more]" else it })
    }

    private fun text(raw: String, around: String?): String {
        var out = withoutKeys(raw)
        out = LONG_NUMBER.replace(out) { if (cardOrAccount(it.value)) MARK else it.value }
        if (around != null) {
            val hidden = LoginCodes.hide(out, around).replace(LoginCodes.HIDDEN, MARK)
            if (hidden != out) remember(out, hidden)
            out = hidden
        }
        return codes.values.fold(out) { text, code -> code.replace(text, MARK) }
    }

    /** What [before] had and [after] hasn't, if it looks like a code and not like a year. */
    private fun remember(before: String, after: String) {
        for (token in (TOKEN.findAll(before) + DIGITS.findAll(before)).map { it.value }) {
            val digits = token.count(Char::isDigit)
            if (token in after || YEAR.matches(token) || digits < 3 && (digits == 0 || token.length < 5)) continue
            val plain = token.filter(Char::isLetterOrDigit)
            codes[plain] = Regex("(?<![\\p{L}\\p{N}])" + plain.toList().joinToString("[ .\\u00a0-]?") { Regex.escape(it.toString()) } + "(?![\\p{L}\\p{N}])")
        }
        while (codes.size > MOST_CODES) codes.remove(codes.keys.first())
    }

    /** What code itself writes under such a name: an id, a time, a kind. An outsider's number under one is no id. */
    private fun own(value: String, key: String?): Boolean =
        (key in OWN || key in DONE || key.orEmpty().endsWith("_ms")) && ID.matches(value) &&
                (key.orEmpty().endsWith("_ms") || key in COUNTS || !(value.length >= 4 && value.all(Char::isDigit)))

    /** The kind of secret a screen asks for ([dev.quantumbagel.autobahn.assistant.port.UiNode.sensitive]). Of such a screen nothing is kept. */
    private fun asksForSecret(value: JsonObject): String? = value.values.filterIsInstance<JsonArray>().firstNotNullOfOrNull { list ->
        list.firstNotNullOfOrNull { ((it as? JsonObject)?.get("sensitive") as? JsonPrimitive)?.takeIf { s -> s !is JsonNull }?.content }
    }

    private val codeNames = HashMap<String, Boolean>()

    /** `{"code": 482913}`: only the name says what the number is. */
    private fun namesCode(name: String) = codeNames.getOrPut(name) { LoginCodes.mentions(name.replace('_', ' ')) }

    companion object {
        const val MARK = "[not kept]"
        private val GONE = JsonPrimitive(MARK)
        private const val LONGEST = 20_000
        private const val MOST_CODES = 200

        /** The person's own [words] are about a password, or give a code away. */
        fun givesSecret(words: String): Boolean = aboutPassword(words) || LoginCodes.mentions(words) && GIVEN.containsMatchIn(words.lowercase())

        private fun aboutPassword(text: String) = PASSWORD.containsMatchIn(text.lowercase())

        /** [text] without keys and tokens, for what code wrote itself. [named]: it is an id, which can be long and mixed. */
        fun withoutKeys(text: String, named: Boolean = false): String =
            (if (named) SECRETS.dropLast(1) else SECRETS).fold(text) { t, secret -> secret.replace(t) { it.groupValues[1] + MARK } }

        fun texts(value: JsonElement): List<String> = when (value) {
            is JsonObject -> value.values.flatMap(::texts)
            is JsonArray -> value.flatMap(::texts)
            is JsonPrimitive -> if (value.isString) listOf(value.content) else emptyList()
        }

        private fun secretName(name: String) = name.lowercase().filter(Char::isLetterOrDigit) in SECRET_NAMES

        /** Kept also where no word is: what was done, and how it went. A person's or an app's words are never under these. */
        private val DONE = setOf(
            "what", "conversation", "call", "tool", "status", "stage", "by", "mode", "op", "action", "how", "why", "cause", "kind", "end", "state", "was", "counter", "node", "role",
            "package", "run_id", "look", "failure", "way", "control", "display", "during", "signal", "bound",
        )

        /** The same of a step in an app. */
        private val STEP = setOf("op", "action", "node")

        /** As [DONE], but a hint to what it was about. */
        private val OWN = setOf(
            "id", "ref", "result_id", "item_id", "window", "pane", "app", "model", "turn", "request", "revision", "version", "commit",
            "tool_call_id", "at", "up", "prompt_tokens", "completion_tokens", "cached_tokens", "x_dp", "y_dp", "width_dp", "height_dp",
            "pane_generation", "cost_used", "cost_budget", "n", "heard", "of", "requests", "calls", "steps", "worked", "steps_in_apps", "http_status",
        )
        private val CODE_LIKE = Regex("(?=.*[0-9])[A-Z0-9-]{3,16}")
        private val COUNTS = setOf(
            "at", "up", "turn", "request", "revision", "prompt_tokens", "completion_tokens", "cached_tokens", "x_dp", "y_dp", "width_dp", "height_dp", "heard", "of", "requests", "calls",
            "steps", "worked", "steps_in_apps", "http_status",
        )
        private val ID = Regex("[A-Za-z0-9._:/+-]{1,128}")

        private val SECRET_NAMES = setOf(
            "authorization", "proxyauthorization", "apikey", "xapikey", "xgoogapikey", "accesstoken", "refreshtoken", "idtoken", "authtoken", "bearer", "token", "secret",
            "clientsecret", "password", "passwd", "passwort", "passphrase", "passcode", "pwd", "pin", "otp", "cvv", "cvc", "credential", "credentials", "cookie", "setcookie",
            "privatekey", "signature", "thoughtsignature",
        )

        /** In small letters, like the text it is looked for in: to Java, a pattern without regard to case is so for a to z only. */
        private val PASSWORD = Regex(
            "pass ?word|passphrase|pass ?code|passwort|kennwort|mot de passe|contraseñ|(?<!\\p{L})senha|palavra-passe|wachtwoord|hasł[oa]|lösenord|passord|salasana|heslo|jelsz[oó]|şifre|lozink|geslo|парол|密码|密碼|" +
                    "סיסמ|كلمة المرور|पासवर्ड|รหัสผ่าน|kata sandi|mật khẩu|" +
                    "パスワード|비밀번호|parola d.ordine|(?<!\\p{L})(cvv|cvc)(?!\\p{L})|security code|(card|kreditkarten?) ?(number|nummer)|n[uú]mero de (la )?tarjeta|numéro de (la )?carte",
        )

        /** "My code is…", which can go on in words: "four eight two one". */
        private val GIVEN = Regex("(?<!\\p{L})(is|ist|lautet|est|es|è|é|to|enter|type)(?!\\p{L})|[:=]")

        private val SECRETS = listOf(
            Regex("(?i)(\\b(?:bearer|basic)\\s+)[A-Za-z0-9._~+/=-]{8,}"),
            Regex("()-----BEGIN [^-]+-----[\\s\\S]*?(?:-----END [^-]+-----|\\z)"),
            Regex("()\\beyJ[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{4,}(?:\\.[A-Za-z0-9_-]*)?"),
            Regex("()\\b(?:sk|pk|rk|gsk|xai|tvly|hf|ghp|gho|ghs|ghu|ghr|glpat|github_pat|xox[abeprs])[_-][A-Za-z0-9._-]{10,}"),
            Regex("()\\b(?:AIza[A-Za-z0-9_-]{20,}|ya29\\.[A-Za-z0-9._-]{10,}|(?:AKIA|ASIA)[A-Z0-9]{12,})"),
            Regex("(://)[^/\\s:@]+:[^/\\s@]+(?=@)"),
            Regex(
                "(?i)((?<![\\p{L}\\p{N}])(?:[a-z]+[_-])?(?:api[_-]?key|key|token|secret|passwd|pwd|sig|signature|auth|session(?:id)?|sid|code|otp|pin)[\"']?\\s*[=:]\\s*[\"']?)" +
                        "(?=[^\\s&\"']*(?-i:[0-9A-Z]))[^\\s&\"',;]{6,}",
            ),
            // Nothing that a person says or reads looks like this.
            Regex("()(?<![A-Za-z0-9_-])(?=[A-Za-z0-9_-]*[a-z])(?=[A-Za-z0-9_-]*[A-Z])(?=[A-Za-z0-9_-]*[0-9])[A-Za-z0-9_-]{32,}"),
        )

        private val LONG_NUMBER = Regex("(?<![\\p{L}\\p{N}])(?:[A-Z]{2}\\d{2}(?:[ -]?[A-Z0-9]{4}){3,7}(?:[ -]?[A-Z0-9]{1,3})?|\\d(?:[ -]?\\d){12,18})(?![\\p{L}\\p{N}])")
        private val TOKEN = Regex("[\\p{L}\\p{N}]+(?:[ .\\u00a0-]\\p{N}+)*")
        private val DIGITS = Regex("\\p{Nd}{4,}")
        private val YEAR = Regex("(19|20)\\d\\d")

        /** By the check digit of card numbers, so that a time in milliseconds stays. An account number starts with its country. */
        private fun cardOrAccount(text: String): Boolean {
            if (text[0].isLetter()) return true
            val digits = text.filter(Char::isDigit).map { it - '0' }
            return digits.first() in 2..6 && digits.reversed().mapIndexed { i, d -> if (i % 2 == 0) d else (d * 2).let { if (it > 9) it - 9 else it } }.sum() % 10 == 0
        }
    }
}
