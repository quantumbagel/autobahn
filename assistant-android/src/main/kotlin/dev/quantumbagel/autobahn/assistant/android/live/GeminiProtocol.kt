// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.live

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.util.Base64

private const val EXTENDED_THINKING = "gemini-3.8-live-extended-thinking"

private fun modelId(model: String) = model.trim().removePrefix("models/")

// https://ai.google.dev/gemini-api/docs/live-tools#async-function-calling
// Use default thinking. 3.1 Flash Live is synchronous only; don't guess capabilities for unknown IDs.
private fun callsWithoutBlocking(id: String) =
    id == EXTENDED_THINKING || id == "gemini-live-1" || id == "gemini-4-live" ||
            id == "gemini-3.8-live" || id.startsWith("gemini-2.5-flash-native-audio-")

/** Whether [model] goes on listening and talking while a call runs, which duplex needs. False for unknown models. */
internal fun geminiSupportsDuplex(model: String): Boolean = callsWithoutBlocking(modelId(model))

/** v1beta BidiGenerateContent JSON, not the Live Interactions or OpenAI protocol. */
internal class GeminiProtocol(
    model: String,
    private val voice: String,
    private val instruction: String,
    private val declarations: List<JsonObject>,
    /** Carries on the conversation of an earlier connection ([TalkEvent.Resumable]); null starts a new one. */
    private val handle: String? = null,
    /** The microphone stays open and Google finds the turns; otherwise the app marks each one. */
    val duplex: Boolean = false,
) {
    private val id = modelId(model)
    private val extendedThinking = id == EXTENDED_THINKING
    private val async = callsWithoutBlocking(id)

    init {
        if (duplex && !async) throw DuplexUnavailable()
    }

    fun setup(): String = buildJsonObject {
        require(id.isNotBlank() && '/' !in id && voice.isNotBlank())
        putJsonObject("setup") {
            put("model", "models/$id")
            putJsonObject("generationConfig") {
                putJsonArray("responseModalities") { add("AUDIO") }
                putJsonObject("speechConfig") {
                    putJsonObject("voiceConfig") {
                        putJsonObject("prebuiltVoiceConfig") { put("voiceName", voice) }
                    }
                }
            }
            if (instruction.isNotBlank()) putJsonObject("systemInstruction") {
                putJsonArray("parts") { addJsonObject { put("text", instruction) } }
            }
            putJsonObject("realtimeInputConfig") {
                putJsonObject("automaticActivityDetection") { put("disabled", !duplex) }
                if (duplex) put("activityHandling", "START_OF_ACTIVITY_INTERRUPTS")
            }
            // Asked for in every setup, so that Google names a handle to resume by.
            putJsonObject("sessionResumption") { handle?.let { put("handle", it) } }
            putJsonObject("inputAudioTranscription") {}
            putJsonObject("outputAudioTranscription") {}
            if (declarations.isNotEmpty()) putJsonArray("tools") {
                addJsonObject {
                    putJsonArray("functionDeclarations") {
                        for (declaration in declarations) {
                            declaration.identifier("name") // Reject wrappers before sending setup.
                            addJsonObject {
                                for ((key, value) in declaration) if (key != "behavior") put(key, value)
                                if (async) put("behavior", "NON_BLOCKING")
                            }
                        }
                    }
                }
            }
        }
    }.toString()

    fun activity(start: Boolean): String = buildJsonObject {
        putJsonObject("realtimeInput") { putJsonObject(if (start) "activityStart" else "activityEnd") {} }
    }.toString()

    /** The microphone was closed. Only with Google's own turn detection. */
    fun streamEnd(): String = buildJsonObject {
        putJsonObject("realtimeInput") { put("audioStreamEnd", true) }
    }.toString()

    fun audio(bytes: ByteArray): String = buildJsonObject {
        putJsonObject("realtimeInput") {
            putJsonObject("audio") {
                put("mimeType", "audio/pcm;rate=16000")
                put("data", Base64.getEncoder().encodeToString(bytes))
            }
        }
    }.toString()

    /** Words from the app, for what can no longer be the answer to a call. Sent as a turn of its own. */
    fun text(words: String): String = buildJsonObject {
        putJsonObject("realtimeInput") { put("text", words) }
    }.toString()

    /** Whether a call can be answered in several parts. Only one that does not block the conversation can. */
    val reportsProgress: Boolean get() = async

    /** [more]: the call goes on and will be answered again. */
    fun response(id: String, name: String, result: JsonObject, more: Boolean = false): String = buildJsonObject {
        putJsonObject("toolResponse") {
            putJsonArray("functionResponses") {
                addJsonObject {
                    put("id", id)
                    put("name", name)
                    put("response", result)
                    if (more) put("willContinue", true)
                    if (async && !extendedThinking) put("scheduling", "WHEN_IDLE")
                }
            }
        }
    }.toString()
}

private const val MAX_HANDLE = 16 * 1024

private fun JsonObject.string(key: String): String? = get(key)?.jsonPrimitive?.let {
    require(it.isString)
    it.content
}

private fun JsonObject.identifier(key: String): String = requireNotNull(string(key)).also {
    require(it.isNotBlank() && it.length <= 512)
}

/** A piece of the input transcription. [finished]: Google marked it as the end; false also when it said nothing about that. */
internal data class GeminiInput(val text: String, val finished: Boolean) {
    override fun toString(): String = "GeminiInput(${text.length} characters, $finished)"
}

/** [input] is what [events] has as [TalkEvent.Input], with the end mark, which can also come without any text. */
internal class GeminiMessage(val events: List<TalkEvent>, val input: GeminiInput?)

internal fun geminiMessage(message: String): GeminiMessage {
    val root = Json.parseToJsonElement(message).jsonObject
    return GeminiMessage(events(root), input(root))
}

internal fun geminiEvents(message: String): List<TalkEvent> = geminiMessage(message).events

/**
 * Google's SDK has Transcription.finished, "the end of the transcription"; the v1beta reference does not list it. Nothing else
 * stands in for it: turnComplete, generationComplete and voiceActivity have no promised order against the transcription.
 */
private fun input(root: JsonObject): GeminiInput? {
    val piece = root["serverContent"]?.jsonObject?.get("inputTranscription")?.jsonObject ?: return null
    val finished = piece["finished"] as? JsonPrimitive
    return GeminiInput(piece.string("text").orEmpty(), finished?.isString == false && finished.booleanOrNull == true)
}

/** Decode a whole message before dispatching any calls. Metadata can accompany the message union. */
private fun events(root: JsonObject): List<TalkEvent> = buildList {
    require("error" !in root)
    root["setupComplete"]?.let {
        require(it is JsonObject)
        add(TalkEvent.Ready)
    }
    root["sessionResumptionUpdate"]?.jsonObject?.let { update ->
        // While it works on a reply or a call there is no new handle; the last one still holds what came before.
        val handle = update.string("newHandle")
        if (update["resumable"]?.jsonPrimitive?.boolean == true && !handle.isNullOrBlank()) {
            require(handle.length <= MAX_HANDLE)
            add(TalkEvent.Resumable(handle))
        }
    }
    if ("goAway" in root) add(TalkEvent.GoAway)
    root["serverContent"]?.jsonObject?.let { content ->
        content["inputTranscription"]?.jsonObject?.string("text")?.let { add(TalkEvent.Input(it)) }
        content["outputTranscription"]?.jsonObject?.string("text")?.let { add(TalkEvent.Output(it)) }
        content["modelTurn"]?.jsonObject?.get("parts")?.jsonArray?.forEach { part ->
            val data = part.jsonObject["inlineData"]?.jsonObject ?: return@forEach
            val mime = requireNotNull(data.string("mimeType")).replace(" ", "").lowercase()
            require(mime == "audio/pcm;rate=24000" || mime == "audio/pcm;rate=24000;channels=1")
            val bytes = Base64.getDecoder().decode(requireNotNull(data.string("data")))
            require(bytes.isNotEmpty() && bytes.size % 2 == 0)
            add(TalkEvent.Pcm(bytes))
        }
        if (content["interrupted"]?.jsonPrimitive?.boolean == true) add(TalkEvent.Interrupted)
        // generationComplete is earlier than turnComplete and can be absent after barge-in.
        if (content["turnComplete"]?.jsonPrimitive?.boolean == true) add(TalkEvent.TurnComplete)
    }
    root["toolCall"]?.jsonObject?.let { tool ->
        val calls = tool.getValue("functionCalls").jsonArray
        require(calls.size in 1..64)
        for (item in calls) {
            val call = item.jsonObject
            add(
                TalkEvent.Call(
                    call.identifier("id"),
                    call.identifier("name"),
                    call["args"]?.jsonObject ?: JsonObject(emptyMap())
                )
            )
        }
    }
    root["toolCallCancellation"]?.jsonObject?.let { cancellation ->
        val ids = cancellation.getValue("ids").jsonArray
        require(ids.size in 1..64)
        add(TalkEvent.Cancel(ids.mapTo(mutableSetOf()) {
            require(it is JsonPrimitive && it.isString && it.content.isNotBlank() && it.content.length <= 512)
            it.content
        }))
    }
}
