// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.journal

import dev.quantumbagel.autobahn.assistant.json.AssistantJson
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.json.toJson
import dev.quantumbagel.autobahn.assistant.port.AppScreen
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
 * Turns the entries of a [Journal] into the lines of a file: one JSON object each, with everything as it was said and shown.
 *
 * A request repeats the whole conversation. So a message, the instructions and a tool's declaration are written in full the first time
 * a file has them, as a part with a name, and by that name afterwards. Every file can be read by itself.
 *
 * It does the work that would cost a turn time, so it runs where the file is written. Not thread-safe.
 *
 * @param facts what the first line of a file says of the app, the phone and the settings. Read when a file begins.
 */
class JournalLines(private val facts: () -> Map<String, Any?> = { emptyMap() }) {
    /** What this file has in full already: a hash of it -> its name. For a tool: its name -> the hash. */
    private val parts = HashMap<String, String>()
    private val declared = HashMap<String, String>()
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
        return line(Entry(Noted.START, next.atMs, next.upMs, next.conversation, null, null, null, mapOf("format" to FORMAT) + known))
    }

    fun line(entry: Entry): String {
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
        val rest = entry.fields.filterValues { it !is ModelRequest && it != null }.mapValues { open(plain(it.value)) }
        return AssistantJson.encodeToString(JsonElement.serializer(), JsonObject(head + sent?.let(::request).orEmpty() + rest))
    }

    // ---- a request

    private fun request(sent: ModelRequest): Map<String, JsonElement> {
        val new = LinkedHashMap<String, JsonElement>()
        fun part(whole: JsonElement): JsonPrimitive =
            JsonPrimitive(parts.getOrPut(sha(whole.toString())) { "p${parts.size + 1}".also { name -> new[name] = open(whole) } })

        val messages = sent.messages.map { part(message(it)) }
        val tools = sent.tools.filter { t -> sha(t.toString()).let { declared.put(t.name, it) != it } }
        return buildMap {
            put("instructions", part(JsonPrimitive(sent.system)))
            put("messages", JsonArray(messages))
            put("context", sent.context)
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

    /** What a model or a service sends is often JSON in a string. As JSON it can be read. */
    private fun open(value: JsonElement): JsonElement = when (value) {
        is JsonObject -> JsonObject(value.mapValues { open(it.value) })
        is JsonArray -> JsonArray(value.map(::open))
        is JsonPrimitive -> value.takeIf { it.isString && it.content.trimStart().firstOrNull().let { c -> c == '{' || c == '[' } }
            ?.let { runCatching { AssistantJson.parseToJsonElement(it.content) }.getOrNull() }?.takeIf { it !is JsonPrimitive }?.let(::open) ?: value
    }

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
    private fun screen(s: AppScreen): JsonObject = plain(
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

    companion object {
        private const val UI_NODE = "ui_node"

        /** What `tools/assistant_log.py` reads. It goes up when an old reader would get something wrong. */
        const val FORMAT: Int = 1
    }
}
