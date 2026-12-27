// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.live

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RealtimeProtocolTest {
    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

    private fun pcm(vararg samples: Int) =
        ByteArray(samples.size * 2) { (samples[it / 2] shr (8 * (it % 2))).toByte() }

    @Test
    fun onlyPlainSecureAddressesAreValid() {
        for (good in listOf(
            "wss://api.openai.com/v1/realtime", "WSS://voice.example.test:8443/v1/realtime", "wss://voice.example.test",
        )) assertTrue(good, validRealtimeEndpoint(good))
        for (bad in listOf(
            "", "wss://", "wss:///v1", "ws://voice.example.test/v1", "https://voice.example.test/v1", "voice.example.test",
            "wss://user@voice.example.test/v1", "wss://user:pass@voice.example.test/v1",
            "wss://voice.example.test/v1?key=x", "wss://voice.example.test/v1?", "wss://voice.example.test/v1#x",
            "wss://voice.example.test/v1#", "wss://voice.example.test:99999/v1", "wss://voice.example.test/a b",
            " wss://voice.example.test/v1", "wss://voice.example.test\\@other.test/", "wss:voice.example.test",
        )) assertFalse(bad, validRealtimeEndpoint(bad))
    }

    @Test
    fun theModelIsOneEncodedQueryParameter() {
        val url = realtimeAddress("wss://voice.example.test/v1/realtime", " a&b=c#d ")
        assertEquals("a&b=c#d", url.queryParameter("model"))
        assertEquals(1, url.querySize)
        assertEquals("/v1/realtime", url.encodedPath)
        assertThrows(IllegalArgumentException::class.java) { realtimeAddress("ws://voice.example.test/", "m") }
        assertThrows(IllegalArgumentException::class.java) { realtimeAddress("wss://voice.example.test/", " ") }
    }

    @Test
    fun setupIsTheGaSessionWithServerTurnsAndPlainJsonSchema() {
        val declaration = json(
            """{"name":"media_control","description":"Media","parameters":{"type":"OBJECT","properties":{
                "type":{"type":"STRING","enum":["PLAY"]},"list":{"type":"ARRAY","items":{"type":"INTEGER"}}},
                "required":["type"]}}""",
        )
        val bare = json("""{"name":"$DELEGATE","description":"Delegate"}""")
        assertEquals(
            json(
                """{"type":"session.update","session":{"type":"realtime","output_modalities":["audio"],
                "instructions":"Be brief","audio":{
                "input":{"format":{"type":"audio/pcm","rate":24000},"transcription":{"model":"gpt-4o-transcribe"},
                "turn_detection":{"type":"server_vad","silence_duration_ms":500,"create_response":false,
                "interrupt_response":true}},
                "output":{"format":{"type":"audio/pcm","rate":24000},"voice":"marin"}},
                "tools":[{"type":"function","name":"media_control","description":"Media","parameters":{"type":"object",
                "properties":{"type":{"type":"string","enum":["PLAY"]},"list":{"type":"array",
                "items":{"type":"integer"}}},"required":["type"]}},
                {"type":"function","name":"$DELEGATE","description":"Delegate",
                "parameters":{"type":"object","properties":{}}}],"tool_choice":"auto"}}""",
            ),
            json(RealtimeProtocol("marin", "Be brief", listOf(declaration, bare)).setup()),
        )
        val plain = RealtimeProtocol("", "", emptyList()).setup()
        for (absent in listOf("voice", "instructions", "tools", "tool_choice")) assertFalse(absent, "\"$absent\"" in plain)
    }

    @Test
    fun aServerThatChangesTheTurnTakingIsNotAccepted() {
        val protocol = RealtimeProtocol("", "", emptyList())
        val session = json(protocol.setup()).getValue("session").toString()
        assertTrue(protocol.accepted(json(session)))
        for ((from, to) in listOf(
            "\"create_response\":false" to "\"create_response\":true",
            "\"interrupt_response\":true" to "\"interrupt_response\":false",
            "\"server_vad\"" to "\"semantic_vad\"",
            "24000" to "16000",
            "\"transcription\":{\"model\":\"gpt-4o-transcribe\"}" to "\"transcription\":null",
        )) {
            val changed = session.replace(from, to)
            assertFalse(from, changed == session)
            assertFalse(to, protocol.accepted(json(changed)))
        }
        assertFalse(protocol.accepted(JsonObject(emptyMap())))
    }

    @Test
    fun aResultIsAStringAndNewsIsNotAResult() {
        val protocol = RealtimeProtocol("", "", emptyList())
        val result = JsonObject(mapOf("status" to JsonPrimitive("completed")))
        assertEquals(
            json(
                """{"type":"conversation.item.create","item":{"type":"function_call_output","call_id":"c",
                "output":"{\"status\":\"completed\"}"}}""",
            ),
            json(protocol.result("c", result)),
        )
        assertFalse("function_call_output" in protocol.progress(DELEGATE, result))
    }

    @Test
    fun resamplesThreeForTwo() {
        assertArrayEquals(pcm(0, 200, 400, 600, 800, 1000), RealtimeResampler().accept(pcm(300, 600, 900, 1200)))
        assertEquals(48_000, RealtimeResampler().accept(ByteArray(32_000)).size)
        val extremes = RealtimeResampler().accept(pcm(-32768, 32767, -32768, -32768))
        assertArrayEquals(pcm(0, -21845, -10923, 32767, -10923, -32768), extremes)
    }

    @Test
    fun chunksLeaveNoSeam() {
        val samples = IntArray(1_001) { (it * 7919) % 60_000 - 30_000 }
        val whole = RealtimeResampler().accept(pcm(*samples))
        val pieces = RealtimeResampler()
        var joined = ByteArray(0)
        var from = 0
        var size = 1
        while (from < samples.size) {
            val to = minOf(samples.size, from + size++)
            joined += pieces.accept(pcm(*samples.copyOfRange(from, to)))
            from = to
        }
        assertArrayEquals(whole, joined)
        pieces.reset()
        assertArrayEquals(whole, pieces.accept(pcm(*samples)))
    }
}
