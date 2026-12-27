// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.live

import dev.quantumbagel.autobahn.assistant.android.FakeCipher
import dev.quantumbagel.autobahn.assistant.android.MemoryStorage
import dev.quantumbagel.autobahn.assistant.android.provider.BoundCredential
import dev.quantumbagel.autobahn.assistant.android.provider.CredentialVault
import dev.quantumbagel.autobahn.assistant.android.provider.SecretCipher
import dev.quantumbagel.autobahn.assistant.android.vault
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.Base64

/** The realtime side of the duplex contract in [TalkWire], against scripted GA server events; no network. */
@OptIn(ExperimentalCoroutinesApi::class)
class RealtimeSocketTest {
    private val marker = "synthetic-realtime-credential-1234"
    private val none = JsonObject(emptyMap())
    private val completed = JsonObject(mapOf("status" to JsonPrimitive("completed")))
    private val protocol = RealtimeProtocol("marin", "", listOf(json("""{"name":"$DELEGATE","description":"Delegate"}""")))
    private var now = 0L

    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

    private inner class Peer : WebSocket, WebSocket.Factory {
        lateinit var listener: WebSocketListener
        private lateinit var original: Request
        val writes = mutableListOf<String>()
        var cancelled = false
        var closeCode: Int? = null
        var backlog = 0L

        override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket {
            original = request
            this.listener = listener
            return this
        }

        fun answer(code: Int) =
            Response.Builder().request(original).protocol(Protocol.HTTP_1_1).code(code).message("-").build()

        fun open() = listener.onOpen(this, answer(101))

        fun ready() {
            open()
            text("""{"type":"session.created","session":{"type":"realtime"}}""")
            text("""{"type":"session.updated","session":${json(protocol.setup()).getValue("session")}}""")
            writes.clear()
        }

        fun text(message: String) = listener.onMessage(this, message)

        fun speech(item: String) =
            text("""{"type":"input_audio_buffer.speech_started","item_id":"$item","audio_start_ms":0}""")

        fun commit(item: String) = text("""{"type":"input_audio_buffer.committed","item_id":"$item"}""")

        fun words(item: String, words: String) = text(
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"$item","content_index":0,
                "transcript":"$words"}""",
        )

        fun created(id: String, request: String) = text(
            """{"type":"response.created","response":{"id":"$id","status":"in_progress",
                "metadata":{"autobahn_request":"$request"}}}""",
        )

        fun sound(id: String, item: String, bytes: ByteArray) = text(
            """{"type":"response.output_audio.delta","response_id":"$id","item_id":"$item","output_index":0,
                "content_index":0,"delta":"${Base64.getEncoder().encodeToString(bytes)}"}""",
        )

        fun call(id: String, call: String, arguments: String = "{}", status: String = "completed") = text(
            """{"type":"response.output_item.done","response_id":"$id","output_index":0,"item":{"id":"i-$call",
                "type":"function_call","status":"$status","call_id":"$call","name":"$DELEGATE",
                "arguments":${JsonPrimitive(arguments)}}}""",
        )

        fun done(id: String, status: String = "completed") =
            text("""{"type":"response.done","response":{"id":"$id","status":"$status"}}""")

        fun sent(): List<String> = writes.toList().also { writes.clear() }

        override fun request() = original
        override fun queueSize() = backlog
        override fun send(text: String) = writes.add(text)
        override fun send(bytes: ByteString) = error("Expected a JSON text frame")
        override fun cancel() {
            cancelled = true
        }

        override fun close(code: Int, reason: String?): Boolean {
            closeCode = code
            return true
        }
    }

    private class CountingCipher(private val inner: SecretCipher = FakeCipher()) : SecretCipher by inner {
        var opened = 0
        override fun decrypt(sealed: ByteArray): ByteArray {
            opened++
            return inner.decrypt(sealed)
        }
    }

    /** Its connection is still queued. */
    private fun TestScope.queue(peer: Peer, vault: CredentialVault): TalkWire = RealtimeSocket(
        vault, realtimeAddress("wss://voice.example.test/v1/realtime", "gpt-realtime"), protocol,
        StandardTestDispatcher(testScheduler), peer,
    ) { now }

    private fun TestScope.connect(peer: Peer, key: String = marker): TalkWire {
        val wire = queue(peer, vault(key))
        testScheduler.runCurrent()
        return wire
    }

    private suspend fun TalkWire.next(count: Int) = events.take(count).toList()

    /** Ready, one turn with final words, and a reply to it that has begun. */
    private suspend fun answering(peer: Peer, wire: TalkWire) {
        peer.ready()
        peer.speech("u1")
        peer.commit("u1")
        peer.words("u1", "find a cafe")
        assertEquals(listOf(protocol.reply("1", answersPerson = true)), peer.sent())
        peer.created("r1", "1")
        assertEquals(
            listOf(TalkEvent.Ready, TalkEvent.InputStarted("u1"), TalkEvent.FinalInput("u1", "find a cafe")), wire.next(3),
        )
    }

    /** Finishes [turn] and lets the reply to it, the [request]th that was asked for, make the call [callId]. */
    private fun Peer.commitAndCall(turn: String, request: Int, callId: String) {
        commit(turn)
        assertEquals(protocol.reply("$request", answersPerson = true), sent().last())
        words(turn, "open Maps")
        created("r$request", "$request")
        call("r$request", callId)
    }

    /** The turn of every call so far, by the call's ID. */
    private fun TestScope.callTurns(wire: TalkWire): () -> Map<String, String?> {
        val seen = mutableListOf<TalkEvent>()
        backgroundScope.launch { wire.events.collect { seen += it } }
        return {
            testScheduler.runCurrent()
            seen.filterIsInstance<TalkEvent.Call>().associate { it.id to it.turn }
        }
    }

    @Test
    fun theRestOfOvertakenSpeechBindsNoCallUntilTheModelSpoke() = runTest {
        val peer = Peer()
        val wire = connect(peer)
        val calls = callTurns(wire)
        peer.ready()
        peer.speech("u1")
        peer.commit("u1")
        peer.words("u1", "Don't")
        peer.speech("u2") // The reply to u1 was asked for and is not created yet.
        peer.created("r1", "1")
        peer.done("r1", "cancelled")
        peer.commitAndCall("u2", 2, "c2")
        assertEquals(mapOf("c2" to null), calls())

        assertTrue(wire.respond("c2", DELEGATE, none))
        peer.speech("u3") // Nor is the rest of the rest trusted: that call was turned down.
        peer.done("r2", "cancelled")
        peer.commitAndCall("u3", 3, "c3")
        assertEquals(mapOf("c2" to null, "c3" to null), calls())

        assertTrue(wire.respond("c3", DELEGATE, none))
        peer.done("r3")
        assertEquals(listOf(protocol.reply("4", answersPerson = false)), peer.sent().takeLast(1))
        peer.created("r4", "4")
        peer.sound("r4", "a4", byteArrayOf(1, 2)) // "Please say that again."
        peer.done("r4")
        peer.speech("u5")
        peer.commitAndCall("u5", 5, "c5")
        assertEquals(mapOf("c2" to null, "c3" to null, "c5" to "u5"), calls())
        wire.close()
    }

    @Test
    fun aReplyThatEndedSilentlyLeavesTheSpeechUnanswered() = runTest {
        for (endsFirst in listOf(true, false)) {
            val peer = Peer()
            val wire = connect(peer)
            val calls = callTurns(wire)
            peer.ready()
            peer.speech("u1")
            peer.commit("u1")
            peer.words("u1", "Don't")
            peer.created("r1", "1")
            if (endsFirst) peer.done("r1", "cancelled")
            peer.speech("u2")
            if (!endsFirst) peer.done("r1", "cancelled")
            peer.commitAndCall("u2", 2, "c2")
            assertEquals(mapOf("c2" to null), calls())
            wire.close()
        }
    }

    @Test
    fun speechThatWaitedBehindNewsAndWasOvertakenBindsNoCall() = runTest {
        val peer = Peer()
        val wire = connect(peer)
        val calls = callTurns(wire)
        peer.ready()
        assertTrue(wire.tell("done"))
        peer.created("r1", "1")
        peer.sound("r1", "a1", byteArrayOf(1, 2))
        peer.speech("u1")
        peer.commit("u1")
        peer.sound("r1", "a1", byteArrayOf(1, 2)) // Still the news, not an answer to u1.
        peer.speech("u2")
        peer.done("r1", "cancelled")
        peer.commitAndCall("u2", 2, "c2")
        assertEquals(mapOf("c2" to null), calls())
        wire.close()
    }

    @Test
    fun aCallStillWaitingForItsWordsDoesNotAnswerTheSpeech() = runTest {
        for (worded in listOf(true, false)) {
            val peer = Peer()
            val wire = connect(peer)
            val calls = callTurns(wire)
            peer.ready()
            peer.speech("u1")
            peer.commit("u1")
            peer.created("r1", "1")
            peer.call("r1", "c1")
            if (worded) peer.words("u1", "find a cafe")
            peer.speech("u2")
            if (!worded) peer.words("u1", "Don't")
            peer.done("r1", "cancelled")
            peer.commitAndCall("u2", 2, "c2")
            assertEquals(mapOf("c1" to "u1", "c2" to if (worded) "u2" else null), calls())
            wire.close()
        }
    }

    @Test
    fun speakingOverAnAudibleReplyIsATurnOfItsOwn() = runTest {
        val peer = Peer()
        val wire = connect(peer)
        val calls = callTurns(wire)
        peer.ready()
        peer.speech("u1")
        peer.commit("u1")
        peer.words("u1", "how are you")
        peer.created("r1", "1")
        peer.sound("r1", "a1", ByteArray(48_000))
        assertTrue(wire.interrupt("r1"))
        peer.speech("u2")
        peer.done("r1", "cancelled")
        peer.commitAndCall("u2", 2, "c2")
        assertEquals(mapOf("c2" to "u2"), calls())
        wire.close()
    }

    @Test
    fun onlyAnAnswerThatWillNotChangeIsARefusal() = runTest {
        suspend fun ending(expected: TalkEvent, what: String, end: Peer.() -> Unit) {
            val peer = Peer()
            val wire = connect(peer)
            peer.end()
            assertEquals(what, listOf(expected), wire.events.toList())
        }

        fun error(type: String, code: String) =
            """{"type":"error","error":{"type":"$type","code":"$code","message":"$marker"}}"""

        for (code in listOf(408, 429, 500, 502, 503, 599)) {
            ending(TalkEvent.Failed, "HTTP $code") { listener.onFailure(this, IOException(marker), answer(code)) }
        }
        for (code in listOf(302, 400, 401, 403, 404)) {
            ending(TalkEvent.Refused, "HTTP $code") { listener.onFailure(this, IOException(marker), answer(code)) }
        }
        for (created in listOf(true, false)) {
            fun Peer.begun() {
                open()
                if (created) text("""{"type":"session.created","session":{}}""")
            }
            ending(TalkEvent.Failed, "dropped") {
                begun()
                listener.onFailure(this, IOException(marker), null)
            }
            for (code in listOf(1000, 1001, 1011, 1013)) ending(TalkEvent.Failed, "close $code") {
                begun()
                listener.onClosing(this, code, marker)
            }
            for (code in listOf(1008, 3000, 3003)) ending(TalkEvent.Refused, "close $code") {
                begun()
                listener.onClosing(this, code, marker)
            }
            ending(TalkEvent.Failed, "server error") {
                begun()
                text(error("server_error", "-"))
            }
            ending(TalkEvent.Failed, "rate limit") {
                begun()
                text(error("-", "rate_limit_exceeded"))
            }
            ending(TalkEvent.Refused, "wrong model") {
                begun()
                text(error("invalid_request_error", "model_not_found"))
            }
        }
    }

    @Test
    fun theKeyIsOnlyInTheBearerHeaderOfTheUpgrade() = runTest {
        val peer = Peer()
        val wire = connect(peer)
        val original = peer.request()
        assertFalse(marker in original.toString())
        assertNull(original.header("Authorization"))
        val upgrade = realtimeUpgrade(original)
        assertEquals("https://voice.example.test/v1/realtime?model=gpt-realtime", upgrade.url.toString())
        assertEquals("Bearer $marker", upgrade.header("Authorization"))
        assertEquals(setOf("Authorization"), upgrade.headers.names())
        assertFalse(realtimeClient.followRedirects || realtimeClient.followSslRedirects)
        assertFalse(realtimeClient.retryOnConnectionFailure)
        val plain = original.newBuilder().url("http://voice.example.test/").build()
        assertThrows(IOException::class.java) { realtimeUpgrade(plain) }
        wire.close()

        val odd = Peer()
        val invalid = connect(odd, marker + 'é')
        val failure = assertThrows(IOException::class.java) { realtimeUpgrade(odd.request()) }
        assertFalse(marker in failure.toString())
        assertNull(failure.cause)
        invalid.close()
        assertThrows(IllegalStateException::class.java) {
            connectRealtime(vault(), "wss://voice.example.test/", "m", "", "", emptyList())
        }
    }

    @Test
    fun aQueuedUpgradeNeverOpensAReplacementKey() = runTest {
        val replacement = "synthetic-replacement-credential-1234"
        assertEquals(CredentialVault.maskOf(marker), CredentialVault.maskOf(replacement))
        for (removed in listOf(true, false)) for (requested in listOf(true, false)) {
            val cipher = CountingCipher()
            val vault = CredentialVault(MemoryStorage(), cipher).apply { set(marker) }
            val peer = Peer()
            val wire = queue(peer, vault)
            if (requested) testScheduler.runCurrent()
            if (removed) vault.remove()
            vault.set(replacement)
            testScheduler.runCurrent()
            val stale = assertThrows(IOException::class.java) { realtimeUpgrade(peer.request()) }
            assertEquals("nothing was decrypted", 0, cipher.opened)
            assertNull(stale.cause)
            for (text in listOf(stale.toString(), peer.request().toString())) {
                assertFalse(marker in text || replacement in text)
            }
            wire.close()
        }
    }

    @Test
    fun theKeyIsOpenedOnlyByTheWorkerAndOnlyForTheEndpointItWasBoundTo() = runTest {
        val cipher = CountingCipher()
        val peer = Peer()
        val wire = queue(peer, CredentialVault(MemoryStorage(), cipher).apply { set(marker) })
        testScheduler.runCurrent()
        val elsewhere = peer.request().newBuilder()
            .url(realtimeAddress("wss://other.example.test/v1/realtime", "gpt-realtime")).build()
        assertThrows(IOException::class.java) { realtimeUpgrade(elsewhere) }
        assertEquals(0, cipher.opened)
        val upgrade = realtimeUpgrade(peer.request())
        assertEquals(1, cipher.opened)
        assertEquals("Bearer $marker", upgrade.header("Authorization"))
        assertNull(upgrade.tag(BoundCredential::class.java))
        wire.close()
    }

    @Test
    fun readyWaitsForTheServerToTakeOverTheSession() = runTest {
        val peer = Peer()
        val wire = connect(peer)
        peer.open()
        assertTrue(peer.writes.isEmpty())
        peer.text("""{"type":"session.created","session":{"type":"realtime"}}""")
        assertEquals(listOf(protocol.setup()), peer.sent())
        assertFalse(wire.begin())
        peer.text("""{"type":"session.updated","session":${json(protocol.setup()).getValue("session")}}""")
        assertEquals(listOf(TalkEvent.Ready), wire.next(1))
        assertTrue(wire.duplex)
        wire.close()
        assertEquals(1000, peer.closeCode)

        val other = Peer()
        val blocking = connect(other)
        other.open()
        other.text("""{"type":"session.created","session":{}}""")
        other.text("""{"type":"session.updated","session":{"type":"realtime"}}""")
        assertTrue(other.cancelled)
        assertEquals(listOf(TalkEvent.Refused), blocking.events.toList())
    }

    @Test
    fun theMicrophoneIsResampledAndEndsWithSilence() = runTest {
        val peer = Peer()
        val wire = connect(peer)
        peer.ready()
        val pcm = ByteArray(640) { 1 }
        assertFalse(wire.audio(pcm))
        assertTrue(wire.begin())
        assertFalse(wire.begin())
        assertFalse(wire.audio(ByteArray(3)))
        assertFalse(wire.audio(ByteArray(32_002)))
        assertTrue(wire.audio(pcm))
        assertTrue(wire.finish())
        assertFalse(wire.finish())
        assertEquals(
            listOf(protocol.audio(RealtimeResampler().accept(pcm)), protocol.audio(RealtimeProtocol.SILENCE)), peer.sent(),
        )
        wire.close()
    }

    @Test
    fun aCallIsBoundToTheTurnItsReplyAnswersAlsoBeforeTheFinalWords() = runTest {
        val peer = Peer()
        val wire = connect(peer)
        peer.ready()
        peer.speech("u1")
        assertTrue("not while the person speaks", peer.writes.isEmpty())
        peer.commit("u1")
        peer.created("r1", "1")
        peer.call("r1", "c1")
        peer.words("u1", "find a cafe")
        peer.words("u1", "something else")
        peer.done("r1")
        assertEquals(
            listOf(
                TalkEvent.Ready, TalkEvent.InputStarted("u1"), TalkEvent.Call("c1", DELEGATE, none, "u1"),
                TalkEvent.FinalInput("u1", "find a cafe"),
            ),
            wire.next(4),
        )
        wire.close()
        assertTrue(wire.events.toList().isEmpty())
    }

    @Test
    fun aReplyNobodyCanPlaceBindsNoTurn() = runTest {
        val peer = Peer()
        val wire = connect(peer)
        peer.ready()
        peer.speech("u1")
        peer.commit("u1")
        peer.created("r1", "someone-else")
        peer.call("r1", "c1")
        assertEquals(TalkEvent.Call("c1", DELEGATE, none, null), wire.next(3).last())
        wire.close()
    }

    @Test
    fun talkingGoesOnWhileATaskRunsAndItsResultIsSpokenLater() = runTest {
        val peer = Peer()
        val wire = connect(peer)
        answering(peer, wire)
        peer.call("r1", "c1")
        peer.done("r1")
        assertTrue("an unanswered call holds up nothing", peer.sent().isEmpty())

        peer.speech("u2")
        peer.commit("u2")
        peer.words("u2", "how are you")
        assertEquals(listOf(protocol.reply("2", answersPerson = true)), peer.sent())
        peer.created("r2", "2")
        peer.sound("r2", "a2", byteArrayOf(1, 2))

        assertFalse(wire.respond("c1", "wrong", completed))
        assertTrue(wire.progress("c1", DELEGATE, none))
        assertTrue(wire.respond("c1", DELEGATE, completed))
        assertFalse(wire.respond("c1", DELEGATE, completed))
        assertFalse(wire.progress("c1", DELEGATE, none))
        assertEquals(
            "one response at a time",
            listOf(protocol.progress(DELEGATE, none), protocol.result("c1", completed)), peer.sent(),
        )
        peer.done("r2")
        assertEquals(listOf(protocol.reply("3", answersPerson = false)), peer.sent())
        assertEquals(
            listOf(
                TalkEvent.Call("c1", DELEGATE, none, "u1"), TalkEvent.InputStarted("u2"),
                TalkEvent.FinalInput("u2", "how are you"), TalkEvent.Pcm(byteArrayOf(1, 2), "r2"), TalkEvent.TurnComplete,
            ),
            wire.next(5),
        )
        wire.close()
    }

    @Test
    fun newsWaitsForThePersonToFinishAndCallsFromItHaveNoTurn() = runTest {
        val peer = Peer()
        val wire = connect(peer)
        peer.ready()
        peer.speech("u1")
        assertTrue(wire.tell("done"))
        assertEquals(listOf(protocol.text("done")), peer.sent())
        peer.commit("u1")
        assertEquals("one reply for both", listOf(protocol.reply("1", answersPerson = true)), peer.sent())
        peer.created("r1", "1")
        peer.done("r1")
        assertTrue(peer.sent().isEmpty())

        assertTrue(wire.tell("more"))
        assertEquals(listOf(protocol.text("more"), protocol.reply("2", answersPerson = false)), peer.sent())
        peer.created("r2", "2")
        peer.call("r2", "c2")
        assertEquals(TalkEvent.Call("c2", DELEGATE, none, null), wire.next(3).last())
        wire.close()
    }

    @Test
    fun speakingOverAReplyCancelsOnlyTheReplyAndCutsWhatWasNotHeard() = runTest {
        val peer = Peer()
        val wire = connect(peer)
        answering(peer, wire)
        peer.call("r1", "c1")
        peer.sound("r1", "a1", ByteArray(48_000))
        now += 250
        assertTrue(wire.interrupt("r1"))
        assertTrue(wire.interrupt("r1"))
        assertEquals(listOf(protocol.cancel("r1"), protocol.truncate("a1", 0, 250)), peer.sent())
        peer.sound("r1", "a1", ByteArray(48_000))
        peer.text(
            """{"type":"error","error":{"type":"invalid_request_error","code":"response_cancel_not_active",
                "message":"-","event_id":"optional-cancel"}}""",
        )
        peer.done("r1", "cancelled")
        assertEquals(
            listOf(
                TalkEvent.Call("c1", DELEGATE, none, "u1"), TalkEvent.Pcm(ByteArray(48_000), "r1"), TalkEvent.Interrupted,
            ),
            wire.next(3),
        )
        assertTrue("the task was not cancelled", wire.respond("c1", DELEGATE, completed))
        wire.close()
    }

    @Test
    fun aReplyThatIsCompleteButStillPlaysIsOnlyCut() = runTest {
        val peer = Peer()
        val wire = connect(peer)
        answering(peer, wire)
        peer.sound("r1", "a1", ByteArray(48_000))
        peer.done("r1")
        now += 400
        assertTrue(wire.interrupt("r1"))
        assertEquals(listOf(protocol.truncate("a1", 0, 400)), peer.sent())
        now += 5_000
        assertTrue(wire.interrupt("r1"))
        assertTrue(peer.sent().isEmpty())
        wire.close()
    }

    @Test
    fun aReplyOvertakenBySpeechIsNeverHeard() = runTest {
        val peer = Peer()
        val wire = connect(peer)
        peer.ready()
        peer.speech("u1")
        peer.commit("u1")
        peer.speech("u2")
        peer.sent()
        peer.created("r1", "1")
        assertEquals(listOf(protocol.cancel("r1")), peer.sent())
        peer.sound("r1", "a1", byteArrayOf(1, 2))
        peer.commit("u2")
        assertTrue("the old response has to end first", peer.sent().isEmpty())
        peer.done("r1", "cancelled")
        assertEquals(listOf(protocol.reply("2", answersPerson = true)), peer.sent())
        peer.created("r2", "2")
        peer.sound("r2", "a2", byteArrayOf(3, 4))
        assertEquals(
            listOf(
                TalkEvent.Ready, TalkEvent.InputStarted("u1"), TalkEvent.InputStarted("u2"),
                TalkEvent.Pcm(byteArrayOf(3, 4), "r2"),
            ),
            wire.next(4),
        )
        wire.close()
    }

    @Test
    fun brokenCallsAreNotDelivered() = runTest {
        val peer = Peer()
        val wire = connect(peer)
        answering(peer, wire)
        peer.call("r1", "cut", arguments = "{\"a\":", status = "incomplete")
        assertTrue(peer.sent().isEmpty())
        peer.call("r1", "bad", arguments = "{\"a\":")
        assertEquals(
            listOf(protocol.result("bad", JsonObject(mapOf("status" to JsonPrimitive("invalid_arguments"))))), peer.sent(),
        )
        assertFalse(wire.respond("bad", DELEGATE, completed))
        peer.call("r1", "good", arguments = "{\"a\":1}")
        assertEquals(listOf(TalkEvent.Call("good", DELEGATE, json("{\"a\":1}"), "u1")), wire.next(1))
        wire.close()
    }

    @Test
    fun unrecognizedSpeechIsFinalAndBlankAndUnknownEventsAreIgnored() = runTest {
        val peer = Peer()
        val wire = connect(peer)
        peer.ready()
        peer.text("""{"type":"rate_limits.updated","rate_limits":[]}""")
        peer.words("unknown", "whose words")
        peer.speech("u1")
        peer.text(
            """{"type":"conversation.item.input_audio_transcription.failed","item_id":"u1","content_index":0,
                "error":{"message":"-"}}""",
        )
        assertEquals(
            listOf(TalkEvent.Ready, TalkEvent.InputStarted("u1"), TalkEvent.FinalInput("u1", "")), wire.next(3),
        )
        wire.close()
    }

    @Test
    fun faultsEndTheConnectionOnceAndWithoutDetails() = runTest {
        for (frame in listOf(
            "{", "[]", "{}", " ".repeat(256 * 1024) + "{}",
            """{"type":"error","error":{"type":"server_error","message":"$marker"}}""",
            """{"type":"response.created","response":{"id":"unasked"}}""",
            """{"type":"input_audio_buffer.speech_started"}""",
        )) {
            val peer = Peer()
            val wire = connect(peer)
            peer.ready()
            peer.text(frame)
            peer.listener.onFailure(peer, IOException(marker), null)
            assertTrue(peer.cancelled)
            assertEquals(listOf(TalkEvent.Failed), wire.events.toList())
            assertFalse(wire.begin())
            assertFalse(wire.tell("x"))
        }
    }

    @Test
    fun aRejectedKeyIsToldFromAServerThatIsNotThere() = runTest {
        val rejected = Peer()
        val wrongKey = connect(rejected)
        rejected.listener.onFailure(rejected, IOException(marker), rejected.answer(401))
        assertEquals(listOf(TalkEvent.Refused), wrongKey.events.toList())

        val absent = Peer()
        val offline = connect(absent)
        absent.listener.onFailure(absent, IOException(marker), null)
        assertEquals(listOf(TalkEvent.Failed), offline.events.toList())

        val silent = Peer()
        val stalled = connect(silent)
        silent.open()
        testScheduler.advanceUntilIdle()
        assertTrue(silent.cancelled)
        assertEquals(listOf(TalkEvent.Failed), stalled.events.toList())
    }

    @Test
    fun bothQueuesAreBounded() = runTest {
        val slow = Peer()
        val upload = connect(slow)
        slow.ready()
        assertTrue(upload.begin())
        slow.backlog = 512 * 1024L
        assertFalse(upload.audio(ByteArray(640)))
        assertTrue(slow.cancelled)
        assertEquals(listOf(TalkEvent.Failed), upload.events.toList())

        for ((count, size) in listOf(300 to 2, 40 to 150_000)) {
            val peer = Peer()
            val unread = connect(peer)
            peer.ready()
            peer.speech("u1")
            peer.commit("u1")
            peer.created("r1", "1")
            repeat(count) { peer.sound("r1", "a1", ByteArray(size)) }
            assertTrue(peer.cancelled)
            assertEquals(listOf(TalkEvent.Failed), unread.events.toList())
        }
    }

    @Test
    fun closingWithMicrophoneBacklogDoesNotSendIt() = runTest {
        val peer = Peer()
        val wire = connect(peer)
        peer.ready()
        assertTrue(wire.begin())
        peer.backlog = 500
        wire.close()
        assertTrue(peer.cancelled)
        assertNull(peer.closeCode)
        assertTrue(wire.events.toList().isEmpty())
    }
}
