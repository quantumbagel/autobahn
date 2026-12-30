// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.journal

import dev.quantumbagel.autobahn.assistant.json.AssistantJson
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.json.toJson
import dev.quantumbagel.autobahn.assistant.port.AppScreen
import dev.quantumbagel.autobahn.assistant.prompt.LoginCodes
import dev.quantumbagel.autobahn.assistant.provider.ModelMessage
import dev.quantumbagel.autobahn.assistant.provider.ModelRequest
import dev.quantumbagel.autobahn.assistant.provider.ToolCallRequest
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.tool.sha
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Turns the entries of a [Journal] into the lines of a file: one JSON object each, without what must never be kept ([Unkept]).
 *
 * A request repeats the whole conversation. So a message, the instructions and a tool's declaration are written in full the first time
 * a file has them, as a part with a name, and by that name afterwards. Every file can be read by itself.
 *
 * It does the work that would cost a turn time, so it runs where the file is written. Not thread-safe.
 *
 * @param facts what the first line of a file says of the app, the phone and the settings. Read when a file begins.
 */
class JournalLines(private val facts: () -> Map<String, Any?> = { emptyMap() }) {
    private val unkept = Unkept()

    /** What this file has in full already: a hash of it -> its name. For a tool: its name -> the hash. */
    private val parts = HashMap<String, String>()
    private val declared = HashMap<String, String>()

    /** The person's words of this turn are about a password, or the assistant just asked for one. */
    private var secret = false
    private var secretAsked = false
    private var called: Entry? = null

    /** The first line of a new file, which goes before [next]. */
    fun first(next: Entry): String {
        parts.clear()
        declared.clear()
        val known = try {
            facts()
        } catch (e: Exception) {
            mapOf("not_noted" to e.javaClass.simpleName)
        }
        return write(Entry(Noted.START, next.atMs, next.upMs, next.conversation, null, null, null, mapOf("format" to FORMAT) + known), muted = false)
    }

    fun line(entry: Entry): String = write(entry, isSecret(entry))

    private fun write(entry: Entry, muted: Boolean): String {
        val head = linkedMapOf<String, JsonElement>(
            "at" to JsonPrimitive(entry.atMs), "up" to JsonPrimitive(entry.upMs), "what" to toJson(entry.what), "conversation" to JsonPrimitive(entry.conversation),
        )
        // Who notes something of a call may only know the call.
        if (entry.what == Noted.CALL) called = entry
        val of = if (entry.turn == null && entry.call != null) called?.takeIf { it.call == entry.call } ?: entry else entry
        of.turn?.let { head["turn"] = JsonPrimitive(it) }
        of.request?.let { head["request"] = JsonPrimitive(it) }
        entry.call?.let { head["call"] = JsonPrimitive(it) }
        val sent = entry.fields.values.firstNotNullOfOrNull { it as? ModelRequest }
        val rest = JsonObject(entry.fields.filterValues { it !is ModelRequest && it != null }.mapValues { plain(it.value) })
        val said = if (muted) unkept.mute(rest) else unkept.clean(rest)
        return AssistantJson.encodeToString(JsonElement.serializer(), JsonObject(head + sent?.let(::request).orEmpty() + (said as JsonObject)))
    }

    // ---- what is about a password

    private fun isSecret(entry: Entry): Boolean {
        when (entry.what) {
            Noted.HEARD, Noted.YOU -> {
                secret = secretAsked || Unkept.givesSecret(words(entry))
                // The utterance and the turn it starts are two entries.
                if (entry.what == Noted.YOU) secretAsked = false
            }

            // It says nothing of the turn: its words may be those of an utterance that goes on.
            Noted.EARLY -> return secret || secretAsked || Unkept.givesSecret(words(entry))
            Noted.ASKS, Noted.TURN -> if (asksForSecret(words(entry))) secretAsked = true
            else -> Unit
        }
        return secret
    }

    private fun words(entry: Entry) = Unkept.texts(JsonObject(entry.fields.mapValues { plain(it.value) })).joinToString("\n")

    private fun asksForSecret(words: String) = Unkept.givesSecret(words) || '?' in words && LoginCodes.mentions(words)

    // ---- a request

    private fun request(sent: ModelRequest): Map<String, JsonElement> {
        val new = LinkedHashMap<String, JsonElement>()
        fun part(whole: JsonElement, muted: Boolean = false, own: Boolean = false): JsonPrimitive {
            val hash = sha(whole.toString()) + if (muted) "-" else ""
            return JsonPrimitive(parts.getOrPut(hash) {
                "p${parts.size + 1}".also { name ->
                    new[name] = if (own) JsonPrimitive(Unkept.withoutKeys((whole as JsonPrimitive).content)) else if (muted) unkept.mute(whole) else unkept.clean(whole)
                }
            })
        }

        var muted = false
        var asked = false
        val messages = sent.messages.map { m ->
            when (m) {
                is ModelMessage.User -> {
                    muted = asked || Unkept.givesSecret(m.text)
                    asked = false
                }

                is ModelMessage.Assistant -> asked = asksForSecret(m.text)
                is ModelMessage.ToolOutput -> Unit
            }
            part(message(m), muted)
        }
        val tools = sent.tools.filter { t -> sha(t.toString()).let { declared.put(t.name, it) != it } }
        return buildMap {
            put("instructions", part(JsonPrimitive(sent.system), own = true))
            put("messages", JsonArray(messages))
            put("context", unkept.clean(sent.context))
            sent.preferences?.let { put("preferences", part(it)) }
            put("tools", JsonArray(sent.tools.map { JsonPrimitive(it.name) }))
            if (sent.answerOnly) put("answer_only", JsonPrimitive(true))
            if (tools.isNotEmpty()) put("new_tools", JsonArray(tools.map { obj("tool" to it.name, "about" to it.description, "parameters" to it.parameters) }))
            if (new.isNotEmpty()) put("new_parts", JsonObject(new))
        }
    }

    private fun message(m: ModelMessage): JsonObject = when (m) {
        is ModelMessage.User -> obj("role" to "user", "mode" to m.mode, "text" to m.text)
        is ModelMessage.Assistant -> obj("role" to "assistant", "text" to m.text, "calls" to m.toolCalls.map(::plain))
        is ModelMessage.ToolOutput -> obj("role" to "tool", "call" to m.callId, "tool" to m.name, "content" to m.content)
    }

    // ---- values

    private fun plain(value: Any?): JsonElement = when (value) {
        is Map<*, *> -> if (value is JsonElement) value else JsonObject(value.entries.filter { it.value != null }.associate { (k, v) -> k.toString() to plain(v) })
        is Iterable<*> -> if (value is JsonElement) value else JsonArray(value.map(::plain))
        is ToolCallRequest -> obj("call" to value.id, "tool" to value.name, "args" to value.argumentsJson)
        is ToolResult -> result(value)
        is AppScreen -> screen(value)
        else -> toJson(value)
    }

    /** All of it, also what no service is told. */
    private fun result(r: ToolResult): JsonObject = plain(
        mapOf(
            "result_id" to r.resultId, "status" to r.status, "message" to r.message, "verified" to r.verified, "unverified_reason" to r.unverifiedReason,
"items" to r.items.filter { it.kind != UI_NODE }.map { mapOf("id" to it.id, "kind" to it.kind, "fields" to JsonObject(it.fields), "app" to it.appContentOf) }.ifEmpty { null },
            "controls" to r.items.count { it.kind == UI_NODE }.takeIf { it > 0 },
            "facts" to r.facts.ifEmpty { null }, "data_facts" to r.dataFacts.ifEmpty { null },
            "sources" to r.sources.map { mapOf("url" to it.url, "title" to it.title) }.ifEmpty { null },
            "select" to r.select, "candidates" to r.clarification.map { mapOf("ref" to it.ref, "label" to it.label, "detail" to it.detail) }.ifEmpty { null },
            "question" to r.question, "card" to r.shown?.title,
        ),
    ) as JsonObject

    /**
     * Everything that was read, also the words of an app whose screen isn't shared (the call's result says whether it is). [look] is the
     * same only for the same screen: that a run goes in circles shows in it.
     */
    private fun screen(s: AppScreen): JsonObject {
        val asks = s.nodes.firstNotNullOfOrNull { it.sensitive }
        if (asks != null) return obj("package" to s.packageName, "not_kept" to "a screen with a ${asks.name.lowercase()} field")
        return plain(
            mapOf(
                "package" to s.packageName, "title" to s.title, "look" to sha(s.title + s.nodes.joinToString("\n")),
                "nodes" to s.nodes.map { n ->
                    mapOf(
                        "node" to n.id, "role" to n.role, "label" to n.label, "does" to n.actions.map { it.name.lowercase() }.ifEmpty { null },
                        "asks_for" to n.consequence, "behind" to n.behind.takeIf { it },
                    )
                },
            ),
        ) as JsonObject
    }

    companion object {
        private const val UI_NODE = "ui_node"

        /** What `tools/assistant_log.py` reads. It goes up when an old reader would get something wrong. */
        const val FORMAT: Int = 1
    }
}
