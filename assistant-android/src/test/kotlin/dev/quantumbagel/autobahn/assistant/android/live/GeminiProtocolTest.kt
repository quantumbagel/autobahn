// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.live

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiProtocolTest {
    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject
    private val declaration = json(
        """{"name":"ask_agent","description":"Delegate","parameters":{"type":"OBJECT","properties":{"q":{"type":"STRING"}}}}""",
    )
    private val protocol = GeminiProtocol("models/gemini-live-1", "Kore", "Be brief.", listOf(declaration))

    @Test
    fun nativeAudioSetupUsesGoogleDeclarationsAndManualVad() {
        assertEquals(
            json(
                """{"setup":{
                    "model":"models/gemini-live-1",
                    "generationConfig":{"responseModalities":["AUDIO"],"speechConfig":{
                        "voiceConfig":{"prebuiltVoiceConfig":{"voiceName":"Kore"}}}},
                    "systemInstruction":{"parts":[{"text":"Be brief."}]},
                    "sessionResumption":{},
                    "inputAudioTranscription":{},"outputAudioTranscription":{},
                    "realtimeInputConfig":{"automaticActivityDetection":{"disabled":true}},
                    "tools":[{"functionDeclarations":[{"name":"ask_agent","description":"Delegate",
                        "parameters":{"type":"OBJECT","properties":{"q":{"type":"STRING"}}},"behavior":"NON_BLOCKING"}]}]
                }}""",
            ),
            json(protocol.setup()),
        )
        assertFalse("behavior" in declaration)
        val minimal =
            json(GeminiProtocol("custom-model", "Aoede", "", emptyList()).setup()).getValue("setup").jsonObject
        assertEquals("models/custom-model", minimal.getValue("model").jsonPrimitive.content)
        assertFalse("tools" in minimal || "systemInstruction" in minimal)
    }

    @Test
    fun nonBlockingResultIsStructuredAndScheduledAtIdleOnlyWhereSupported() {
        val result = json("""{"answer":[1,true],"nested":{"a":"b"}}""")
        assertEquals(
            json("""{"toolResponse":{"functionResponses":[{"id":"abc","name":"ask_agent","response":$result,"scheduling":"WHEN_IDLE"}]}}"""),
            json(protocol.response("abc", "ask_agent", result)),
        )
        for ((model, async, scheduled) in listOf(
            Triple("gemini-2.5-flash-native-audio-preview-12-2025", true, true),
            Triple("gemini-3.1-flash-live-preview", false, false),
            Triple("gemini-3.8-live-extended-thinking", true, false),
            Triple("gemini-4-live", true, true),
            Triple("custom-model", false, false),
        )) {
            val codec = GeminiProtocol(model, "Kore", "", listOf(declaration))
            assertEquals(model, async, "NON_BLOCKING" in codec.setup())
            assertEquals(model, scheduled, "scheduling" in codec.response("abc", "ask_agent", result))
        }
    }

    @Test
    fun startPcmAndEndAreThreeSeparateRealtimeInputs() {
        assertEquals(json("""{"realtimeInput":{"activityStart":{}}}"""), json(protocol.activity(true)))
        assertEquals(
            json("""{"realtimeInput":{"audio":{"mimeType":"audio/pcm;rate=16000","data":"AID/fw=="}}}"""),
            json(protocol.audio(byteArrayOf(0, -128, -1, 127))),
        )
        assertEquals(json("""{"realtimeInput":{"activityEnd":{}}}"""), json(protocol.activity(false)))
    }

    @Test
    fun multiPartAudioIsUnmodifiedAndTranscriptsAndTurnFlagsAreIndependent() {
        val events = geminiEvents(
            """{"serverContent":{
                "inputTranscription":{"text":"where"},"outputTranscription":{"text":" here"},
                "modelTurn":{"parts":[{"text":"not a transcript","thought":true},
                    {"inlineData":{"mimeType":"audio/pcm;rate=24000","data":"AID/fw=="}},
                    {"inlineData":{"mimeType":"audio/pcm; rate=24000","data":"AAE="}}]},
                "interrupted":true,"turnComplete":true},"usageMetadata":{}}""",
        )
        assertEquals(6, events.size)
        assertEquals(TalkEvent.Input("where"), events[0])
        assertEquals(TalkEvent.Output(" here"), events[1])
        assertArrayEquals(byteArrayOf(0, -128, -1, 127), (events[2] as TalkEvent.Pcm).bytes)
        assertArrayEquals(byteArrayOf(0, 1), (events[3] as TalkEvent.Pcm).bytes)
        assertEquals(listOf(TalkEvent.Interrupted, TalkEvent.TurnComplete), events.takeLast(2))
        assertTrue(geminiEvents("""{"serverContent":{"generationComplete":true}}""").isEmpty())
        assertTrue(geminiEvents("""{"usageMetadata":{"totalTokenCount":12}}""").isEmpty())
    }

    @Test
    fun aHandleResumesAndOnlyAUsableOneIsKept() {
        val resumed = json(GeminiProtocol("m", "Kore", "", emptyList(), handle = "h-1").setup()).getValue("setup").jsonObject
        assertEquals(json("""{"handle":"h-1"}"""), resumed.getValue("sessionResumption"))
        assertEquals(
            listOf(TalkEvent.Resumable("h-2")),
            geminiEvents("""{"sessionResumptionUpdate":{"newHandle":"h-2","resumable":true}}"""),
        )
        assertFalse("a handle is not for logs", "h-2" in TalkEvent.Resumable("h-2").toString())
        for (update in listOf("""{"resumable":false}""", """{"newHandle":"","resumable":true}""", """{"newHandle":"h"}""")) {
            assertTrue(geminiEvents("""{"sessionResumptionUpdate":$update}""").isEmpty())
        }
        assertEquals(listOf(TalkEvent.GoAway), geminiEvents("""{"goAway":{"timeLeft":"9.5s"}}"""))
        assertEquals(json("""{"realtimeInput":{"text":"done"}}"""), json(protocol.text("done")))
    }

    @Test
    fun parseAllCallsAndCancellationIds() {
        val args = json("""{"q":"go","values":[true,2]}""")
        assertEquals(
            listOf(TalkEvent.Call("1", "ask_agent", args), TalkEvent.Call("2", "stop", JsonObject(emptyMap()))),
            geminiEvents("""{"toolCall":{"functionCalls":[{"id":"1","name":"ask_agent","args":$args},{"id":"2","name":"stop"}]}}"""),
        )
        assertEquals(
            listOf(TalkEvent.Cancel(setOf("1", "2"))),
            geminiEvents("""{"toolCallCancellation":{"ids":["2","1","2"]}}"""),
        )
    }
}
