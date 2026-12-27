// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.live

import dev.quantumbagel.autobahn.assistant.android.FakeCipher
import dev.quantumbagel.autobahn.assistant.android.MemoryStorage
import dev.quantumbagel.autobahn.assistant.android.provider.BoundCredential
import dev.quantumbagel.autobahn.assistant.android.provider.CredentialVault
import dev.quantumbagel.autobahn.assistant.android.provider.SecretCipher
import dev.quantumbagel.autobahn.assistant.android.vault
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.encodeUtf8
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.UUID

class GeminiSocketTest {
    private val marker = UUID.randomUUID().toString()
    private val protocol = GeminiProtocol("gemini-live-1", "Kore", "", emptyList())
    private val result = JsonObject(emptyMap())

    /** Never calls a real WebSocket factory. Callbacks are driven explicitly, including after shutdown. */
    private class Peer : WebSocket, WebSocket.Factory {
        lateinit var listener: WebSocketListener
        private lateinit var original: Request
        var attempts = 0
        var cancelled = false
        var closeCode: Int? = null
        var backlog = 0L
        var writable = true
        val writes = mutableListOf<String>()

        override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket {
            attempts++
            original = request
            this.listener = listener
            return this
        }

        fun open() {
            val response = Response.Builder().request(original).protocol(Protocol.HTTP_1_1)
                .code(101).message("Switching Protocols").build()
            listener.onOpen(this, response)
        }

        fun ready() {
            open()
            listener.onMessage(this, """{"setupComplete":{}}""".encodeUtf8())
        }

        fun text(message: String) = listener.onMessage(this, message)
        override fun request() = original
        override fun queueSize() = backlog
        override fun send(text: String) = writable && writes.add(text)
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

    private fun TestScope.connect(peer: Peer, key: String = marker): TalkWire {
        val wire = GeminiSocket(vault(key), protocol, StandardTestDispatcher(testScheduler), peer)
        assertEquals(0, peer.attempts)
        testScheduler.runCurrent()
        assertEquals(1, peer.attempts)
        return wire
    }

    @Test
    fun fixedUpgradeOnlyAddsKeyToHeaderOnHttpWorker() = runTest {
        val peer = Peer()
        val wire = connect(peer)
        val original = peer.request()
        assertFalse(original.toString().contains(marker))
        assertNull(original.header("x-goog-api-key"))
        val upgrade = geminiUpgrade(original)
        assertEquals(
            "https://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent",
            upgrade.url.toString(),
        )
        assertTrue(upgrade.header("x-goog-api-key") == marker)
        assertNull(upgrade.url.query)
        assertFalse(geminiClient.followRedirects || geminiClient.followSslRedirects || geminiClient.retryOnConnectionFailure)
        val other = original.newBuilder().url("https://example.invalid/").build()
        assertThrows(IOException::class.java) { geminiUpgrade(other) }
        peer.open()
        assertFalse(peer.writes.single().contains(marker))
        wire.close()
        assertTrue(peer.cancelled)
    }

    @Test
    fun aQueuedUpgradeNeverOpensAReplacementKey() = runTest {
        val replacement = "replacement-credential-" + marker.takeLast(4)
        assertEquals(CredentialVault.maskOf(marker), CredentialVault.maskOf(replacement))
        for (removed in listOf(true, false)) for (requested in listOf(true, false)) {
            val cipher = CountingCipher()
            val vault = CredentialVault(MemoryStorage(), cipher).apply { set(marker) }
            val peer = Peer()
            val wire = GeminiSocket(vault, protocol, StandardTestDispatcher(testScheduler), peer)
            if (requested) testScheduler.runCurrent()
            assertEquals(if (requested) 1 else 0, peer.attempts)
            if (removed) vault.remove()
            vault.set(replacement)
            testScheduler.runCurrent()
            val stale = assertThrows(IOException::class.java) { geminiUpgrade(peer.request()) }
            assertEquals("nothing was decrypted", 0, cipher.opened)
            assertNull(stale.cause)
            for (text in listOf(stale.toString(), peer.request().toString())) {
                assertFalse(marker in text || replacement in text)
            }
            wire.close()
        }
    }

    @Test
    fun theKeyIsOpenedOnlyByTheWorkerAndOnlyForTheDestinationItWasBoundTo() = runTest {
        val cipher = CountingCipher()
        val vault = CredentialVault(MemoryStorage(), cipher).apply { set(marker) }
        val peer = Peer()
        val wire = GeminiSocket(vault, protocol, StandardTestDispatcher(testScheduler), peer)
        testScheduler.runCurrent()
        val elsewhere = peer.request().newBuilder()
            .tag(BoundCredential::class.java, vault.bind("https://voice.example.test/")).build()
        assertThrows(IOException::class.java) { geminiUpgrade(elsewhere) }
        assertEquals(0, cipher.opened)
        val upgrade = geminiUpgrade(peer.request())
        assertEquals(1, cipher.opened)
        assertTrue(upgrade.header("x-goog-api-key") == marker)
        assertNull(upgrade.tag(BoundCredential::class.java))
        wire.close()
    }

    @Test
    fun noMissingOrInvalidCredentialDetailsEscape() = runTest {
        val missing = assertThrows(IllegalStateException::class.java) {
            connectGemini(vault(), "model", "voice", "", emptyList())
        }
        assertNull(missing.cause)
        val peer = Peer()
        val wire = connect(peer, marker + 'é')
        val invalid = assertThrows(IOException::class.java) { geminiUpgrade(peer.request()) }
        assertFalse(invalid.toString().contains(marker))
        assertNull(invalid.cause)
        wire.close()
    }

    @Test
    fun setupGatesManualTurnsAndCleanCloseIsFinal() = runTest {
        val peer = Peer()
        val wire = connect(peer)
        assertFalse(wire.begin())
        peer.open()
        assertEquals(listOf(protocol.setup()), peer.writes)
        assertFalse(wire.begin())
        peer.text("""{"setupComplete":{"sessionId":"s"}}""")
        assertEquals(TalkEvent.Ready, wire.events.first())
        val pcm = byteArrayOf(1, 2)
        assertFalse(wire.audio(pcm))
        assertTrue(wire.begin())
        assertFalse(wire.begin())
        assertFalse(wire.audio(byteArrayOf()))
        assertFalse(wire.audio(byteArrayOf(1)))
        assertFalse(wire.audio(ByteArray(32_002)))
        assertTrue(wire.audio(pcm))
        assertTrue(wire.finish())
        assertFalse(wire.finish())
        assertEquals(
            listOf(protocol.setup(), protocol.activity(true), protocol.audio(pcm), protocol.activity(false)),
            peer.writes
        )
        wire.close()
        wire.close()
        peer.listener.onFailure(peer, IOException(marker), null)
        peer.text("""{"serverContent":{"turnComplete":true}}""")
        assertFalse(wire.begin())
        assertEquals(1000, peer.closeCode)
        assertTrue(wire.events.toList().isEmpty())
    }

    @Test
    fun asyncCallsSurviveTurnEndButNotCancellationOrDuplicateResponses() = runTest {
        val peer = Peer()
        val wire = connect(peer)
        peer.ready()
        peer.text("""{"toolCall":{"functionCalls":[{"id":"a","name":"agent"},{"id":"b","name":"agent"}]}}""")
        peer.text("""{"serverContent":{"turnComplete":true}}""")
        peer.text("""{"toolCallCancellation":{"ids":["a"]}}""")
        assertEquals(
            listOf(
                TalkEvent.Ready, TalkEvent.Call("a", "agent", result), TalkEvent.Call("b", "agent", result),
                TalkEvent.TurnComplete, TalkEvent.Cancel(setOf("a"))
            ),
            wire.events.take(5).toList(),
        )
        assertFalse(wire.respond("a", "agent", result))
        assertFalse(wire.respond("b", "wrong", result))
        assertFalse("news of a call that is over", wire.progress("a", "agent", result))
        assertTrue("news does not end the call", wire.progress("b", "agent", result))
        assertTrue(wire.respond("b", "agent", result))
        assertFalse(wire.respond("b", "agent", result))
        assertFalse(wire.progress("b", "agent", result))
        val news = protocol.response("b", "agent", result, more = true)
        assertTrue(news, "\"willContinue\":true" in news)
        assertEquals(listOf(protocol.setup(), news, protocol.response("b", "agent", result)), peer.writes)
        wire.close()
    }

    @Test
    fun malformedOrOversizedFramesAndProviderErrorsFailClosed() = runTest {
        for (frame in listOf(
            "{", " ".repeat(256 * 1024) + "{}", """{"error":{"message":"$marker"}}""",
            """{"toolCall":{"functionCalls":[{"name":"agent"}]}}""",
            """{"serverContent":{"modelTurn":{"parts":[{"inlineData":{"mimeType":"audio/pcm;rate=16000","data":"AAE="}}]}}}""",
            """{"serverContent":{"modelTurn":{"parts":[{"inlineData":{"mimeType":"audio/pcm;rate=24000","data":"AA=="}}]}}}""",
            """{"serverContent":{"modelTurn":{"parts":[{"inlineData":{"mimeType":"audio/pcm;rate=24000","data":"!"}}]}}}""",
        )) {
            val peer = Peer()
            val wire = connect(peer)
            peer.ready()
            peer.text(frame)
            assertTrue(peer.cancelled)
            assertEquals(listOf(TalkEvent.Failed), wire.events.toList())
        }
    }

    @Test
    fun stalledSetupTimesOutWithoutRetryAndEarlyCloseCancelsConnection() = runTest {
        val peer = Peer()
        val wire = connect(peer)
        peer.open()
        testScheduler.advanceUntilIdle()
        assertTrue(peer.cancelled)
        assertEquals(1, peer.attempts)
        assertEquals(listOf(TalkEvent.Failed), wire.events.toList())
        val early = Peer()
        val closed = connect(early)
        closed.close()
        early.ready()
        assertTrue(early.cancelled)
        assertTrue(early.writes.isEmpty())
        assertTrue(closed.events.toList().isEmpty())
    }

    @Test
    fun closeWithMicrophoneBacklogCancelsInsteadOfDraining() = runTest {
        val peer = Peer()
        val wire = connect(peer)
        peer.ready()
        assertTrue(wire.begin())
        assertTrue(wire.audio(ByteArray(320)))
        peer.backlog = 500
        wire.close()
        assertTrue(peer.cancelled)
        assertNull(peer.closeCode)
        assertFalse(wire.audio(ByteArray(320)))
        assertFalse(wire.finish())
        assertTrue(wire.events.toList().isEmpty())
    }

    @Test
    fun outboundLimitCountsUtf8BytesAndRefusesRatherThanTruncates() = runTest {
        val peer = Peer()
        val wire = connect(peer)
        peer.ready()
        peer.text("""{"toolCall":{"functionCalls":[{"id":"a","name":"agent"}]}}""")
        val large = JsonObject(mapOf("result" to JsonPrimitive("é".repeat(131_072))))
        assertFalse(wire.respond("a", "agent", large))
        assertEquals(listOf(protocol.setup()), peer.writes)
        assertTrue(peer.cancelled)
        assertEquals(listOf(TalkEvent.Failed), wire.events.toList())
    }

    @Test
    fun networkFailureOrRemoteCloseIsOneSanitizedTerminalEvent() = runTest {
        for (failure in listOf(true, false)) {
            val peer = Peer()
            val wire = connect(peer)
            if (failure) peer.listener.onFailure(peer, IOException(marker), null)
            else peer.listener.onClosing(peer, 1008, marker)
            peer.listener.onClosed(peer, 1008, marker)
            assertTrue(peer.cancelled)
            assertEquals(listOf(TalkEvent.Failed), wire.events.toList())
            assertFalse(wire.begin())
        }
    }

    @Test
    fun aServerThatAnswersAndWillNotStartIsToldFromOneThatIsNotThere() = runTest {
        val rejected = Peer()
        val wrongKey = connect(rejected)
        val no = Response.Builder().request(rejected.request()).protocol(Protocol.HTTP_1_1).code(403).message("no").build()
        rejected.listener.onFailure(rejected, IOException(marker), no)
        assertEquals(listOf(TalkEvent.Refused), wrongKey.events.toList())

        val closing = Peer()
        val oldHandle = connect(closing)
        closing.open()
        closing.listener.onClosing(closing, 1008, marker)
        assertEquals(listOf(TalkEvent.Refused), oldHandle.events.toList())
    }

    @Test
    fun wordsFromTheAppAreATurnOfTheirOwnAndNeverInsideSpeech() = runTest {
        val peer = Peer()
        val wire = connect(peer)
        peer.ready()
        peer.writes.clear()
        assertTrue(wire.tell("done"))
        assertEquals(listOf(protocol.activity(true), protocol.text("done"), protocol.activity(false)), peer.writes)
        assertTrue(wire.begin())
        assertFalse(wire.tell("not now"))
        assertTrue(wire.finish())
        wire.close()
    }

    @Test
    fun rejectsBackpressureAndDeliversFailureEvenIfConsumerStalls() = runTest {
        for (refused in listOf(true, false)) {
            val peer = Peer()
            val wire = connect(peer)
            peer.ready()
            if (refused) peer.writable = false else peer.backlog = 512 * 1024L
            assertFalse(wire.begin())
            assertTrue(peer.cancelled)
            assertEquals(listOf(TalkEvent.Failed), wire.events.toList())
        }
        val slow = Peer()
        val wire = connect(slow)
        slow.ready()
        repeat(70) { slow.text("""{"serverContent":{"inputTranscription":{"text":"part"}}}""") }
        assertTrue(slow.cancelled)
        assertEquals(listOf(TalkEvent.Failed), wire.events.toList())
    }
}
