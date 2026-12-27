// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.live

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.util.Base64

private const val RATE = 24_000

/** Its words are what a task is started with, so not the smallest one. */
private const val TRANSCRIBER = "gpt-4o-transcribe"

/** The end of a turn. [RealtimeProtocol.SILENCE] has to be longer. */
private const val SILENCE_MS = 500

/** Metadata that the server repeats in the response it was asked for with. */
internal const val REALTIME_REQUEST = "autobahn_request"

/** Starts the event_id of messages that may come too late. An error about one of them is no fault. */
internal const val REALTIME_OPTIONAL = "optional-"

internal fun JsonObject.realtimeText(key: String): String? =
    (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

internal fun JsonObject.realtimeId(key: String): String = requireNotNull(realtimeText(key)).also {
    require(it.isNotBlank() && it.length <= 512)
}

/** Client messages of the OpenAI Realtime GA protocol, not of its beta. */
internal class RealtimeProtocol(
    private val voice: String,
    private val instruction: String,
    private val declarations: List<JsonObject>,
) {
    /**
     * The server finds the turns and stops its reply when the person speaks. It does not start replies: the response it
     * would create does not say which turn it answers. One asked for by [reply] does.
     */
    fun setup(): String = buildJsonObject {
        put("type", "session.update")
        putJsonObject("session") {
            put("type", "realtime")
            putJsonArray("output_modalities") { add("audio") }
            if (instruction.isNotBlank()) put("instructions", instruction)
            putJsonObject("audio") {
                putJsonObject("input") {
                    put("format", pcm)
                    putJsonObject("transcription") { put("model", TRANSCRIBER) }
                    putJsonObject("turn_detection") {
                        put("type", "server_vad")
                        put("silence_duration_ms", SILENCE_MS)
                        put("create_response", false)
                        put("interrupt_response", true)
                    }
                }
                putJsonObject("output") {
                    put("format", pcm)
                    if (voice.isNotBlank()) put("voice", voice.trim())
                }
            }
            if (declarations.isNotEmpty()) {
                putJsonArray("tools") { declarations.forEach { add(tool(it)) } }
                put("tool_choice", "auto")
            }
        }
    }.toString()

    /** Whether the server took over what the duplex contract depends on. */
    fun accepted(session: JsonObject): Boolean {
        val audio = session["audio"] as? JsonObject ?: return false
        val input = audio["input"] as? JsonObject ?: return false
        val output = audio["output"] as? JsonObject ?: return false
        val vad = input["turn_detection"] as? JsonObject ?: return false
        return session.realtimeText("type") == "realtime" && isPcm(input["format"]) && isPcm(output["format"]) &&
                input["transcription"] is JsonObject && vad.realtimeText("type") == "server_vad" &&
                (vad["create_response"] as? JsonPrimitive)?.booleanOrNull == false &&
                (vad["interrupt_response"] as? JsonPrimitive)?.booleanOrNull == true
    }

    /** [pcm24]: signed little-endian mono PCM16 at 24 kHz. */
    fun audio(pcm24: ByteArray): String = buildJsonObject {
        put("type", "input_audio_buffer.append")
        put("audio", Base64.getEncoder().encodeToString(pcm24))
    }.toString()

    /**
     * Asks for a response. Without [answersPerson] it only reports something from the app and gets no tools: nobody asked
     * for what it would call.
     */
    fun reply(request: String, answersPerson: Boolean): String = buildJsonObject {
        put("type", "response.create")
        put("event_id", "reply-$request")
        putJsonObject("response") {
            putJsonObject("metadata") { put(REALTIME_REQUEST, request) }
            if (!answersPerson) put("tool_choice", "none")
        }
    }.toString()

    fun cancel(response: String): String = buildJsonObject {
        put("type", "response.cancel")
        put("event_id", "${REALTIME_OPTIONAL}cancel")
        put("response_id", response)
    }.toString()

    /** The person heard only the first [heardMs] of this. */
    fun truncate(item: String, content: Int, heardMs: Long): String = buildJsonObject {
        put("type", "conversation.item.truncate")
        put("event_id", "${REALTIME_OPTIONAL}truncate")
        put("item_id", item)
        put("content_index", content)
        put("audio_end_ms", heardMs)
    }.toString()

    fun result(call: String, result: JsonObject): String = item {
        put("type", "function_call_output")
        put("call_id", call)
        put("output", result.toString())
    }

    /** A call takes one output only, so news about it is a message. */
    fun progress(name: String, news: JsonObject): String = message("system", "$name is still running: $news")

    /** Not a system message: a result can carry text from outside. */
    fun text(words: String): String = message("user", words)

    private fun message(role: String, words: String) = item {
        put("type", "message")
        put("role", role)
        putJsonArray("content") {
            addJsonObject {
                put("type", "input_text")
                put("text", words)
            }
        }
    }

    private fun item(content: JsonObjectBuilder.() -> Unit): String = buildJsonObject {
        put("type", "conversation.item.create")
        putJsonObject("item", content)
    }.toString()

    companion object {
        /** One second at 24 kHz. Server VAD measures sound, not time: without it a turn cut off by pausing never ends. */
        val SILENCE = ByteArray(2 * RATE)

        private val pcm = buildJsonObject {
            put("type", "audio/pcm")
            put("rate", RATE)
        }

        private val noParameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {}
        }

        private fun isPcm(format: JsonElement?): Boolean = format is JsonObject &&
                format.realtimeText("type") == "audio/pcm" && (format["rate"] as? JsonPrimitive)?.intOrNull == RATE

        private fun tool(declaration: JsonObject): JsonObject {
            val description = declaration.realtimeText("description")
            return buildJsonObject {
                put("type", "function")
                put("name", declaration.realtimeId("name"))
                if (description != null) put("description", description)
                put("parameters", schema(declaration["parameters"] ?: noParameters))
            }
        }

        /** The declarations name types as Gemini does (OBJECT); JSON Schema has them in lower case. */
        private fun schema(element: JsonElement): JsonElement {
            if (element !is JsonObject) return element
            return JsonObject(
                element.mapValues { (key, value) ->
                    when {
                        key == "type" && value is JsonPrimitive -> JsonPrimitive(value.content.lowercase())
                        key == "properties" && value is JsonObject -> JsonObject(value.mapValues { schema(it.value) })
                        key == "items" -> schema(value)
                        else -> value
                    }
                },
            )
        }
    }
}

/** Mono PCM16 from 16 to 24 kHz by linear interpolation, one input sample late, without seams between chunks. */
internal class RealtimeResampler {
    private var last = 0
    private var odd = false

    fun reset() {
        last = 0
        odd = false
    }

    fun accept(pcm16: ByteArray): ByteArray {
        val count = pcm16.size / 2
        val out = ByteArray(2 * (count + if (odd) count / 2 else (count + 1) / 2))
        var at = 0
        fun write(sample: Int) {
            out[at++] = sample.toByte()
            out[at++] = (sample shr 8).toByte()
        }
        for (i in 0 until count) {
            val next = (pcm16[2 * i].toInt() and 0xff) or (pcm16[2 * i + 1].toInt() shl 8)
            // Three output samples fall on every two input intervals: at 0 and 2/3 of the first, at 1/3 of the second.
            if (odd) {
                write((2 * last + next) / 3)
            } else {
                write(last)
                write((last + 2 * next) / 3)
            }
            last = next
            odd = !odd
        }
        return out
    }
}
