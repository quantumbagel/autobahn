// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.live

import dev.quantumbagel.autobahn.assistant.android.provider.BoundCredential
import dev.quantumbagel.autobahn.assistant.android.provider.CredentialVault
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.utf8Size
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds

private const val ENDPOINT = "wss://generativelanguage.googleapis.com/ws/" +
        "google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
private const val MAX_MESSAGE = 256 * 1024
private const val MAX_QUEUED_BYTES = 512 * 1024

internal fun connectGemini(
    vault: CredentialVault,
    model: String,
    voice: String,
    instruction: String,
    declarations: List<JsonObject>,
    handle: String? = null,
): TalkWire {
    check(vault.isConfigured) { "Gemini credential unavailable" }
    return GeminiSocket(vault, GeminiProtocol(model, voice, instruction, declarations, handle))
}

/** The microphone stays open throughout. Throws [DuplexUnavailable] for a model that would wait for its calls. */
internal fun connectGeminiDuplex(
    vault: CredentialVault,
    model: String,
    voice: String,
    instruction: String,
    declarations: List<JsonObject>,
    handle: String? = null,
    transcriber: TurnTranscriber? = null,
): TalkWire {
    check(vault.isConfigured) { "Gemini credential unavailable" }
    return GeminiSocket(vault, GeminiProtocol(model, voice, instruction, declarations, handle, duplex = true), transcriber = transcriber)
}

// OkHttp normalizes wss to https. Keep the key out of the socket's original Request (including toString),
// and open the vault only on the HTTP worker, immediately before the single upgrade request.
private val upgrade = Request.Builder().url(ENDPOINT).build()

internal fun geminiUpgrade(request: Request): Request {
    if (request.url != upgrade.url) throw IOException("Invalid Gemini destination")
    try {
        request.tag(BoundCredential::class.java)?.use(request.url.toString()) { secret ->
            val key = secret.reveal()
            if (key.isNotEmpty() && key.length <= CredentialVault.MAX_LENGTH && key.all { it in '!'..'~' }) {
                return request.newBuilder().tag(BoundCredential::class.java, null)
                    .header("x-goog-api-key", key).build()
            }
        }
    } catch (_: Exception) {
        // Neither storage failures nor header validation exceptions may escape with their original details.
    }
    throw IOException("Gemini credential unavailable")
}

// retryOnConnectionFailure(false) alone still permits a 503 with Retry-After: 0. WebSockets skip
// network interceptors and reset the client's event listener, so install this on the actual call.
private object NoFollowUp : EventListener() {
    override fun followUpDecision(call: Call, networkResponse: Response, nextRequest: Request?) {
        if (nextRequest != null) call.cancel()
    }
}

internal val geminiClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .fastFallback(false)
        .pingInterval(15, TimeUnit.SECONDS)
        .webSocketCloseTimeout(2, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            chain.call().addEventListener(NoFollowUp)
            chain.proceed(geminiUpgrade(chain.request()))
        }
        .build()
}

/** Listener callbacks and caller writes share one lock so activity and cancellation cannot race a send. */
internal class GeminiSocket(
    vault: CredentialVault,
    private val protocol: GeminiProtocol,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    factory: WebSocket.Factory = WebSocket.Factory { request, listener ->
        geminiClient.newWebSocket(
            request,
            listener
        )
    },
    private val transcriber: TurnTranscriber? = null,
) : WebSocketListener(), TalkWire {
    override val duplex get() = protocol.duplex
    private val turns = if (protocol.duplex) GeminiTurns(supplied = transcriber != null) else null
    private val recognition = if (duplex && transcriber != null) CoroutineScope(dispatcher) else null
    private var decoding: Job? = null
    private var clipTurn: String? = null
    private val clips = recognition?.let { TurnAudio(::speechStarted, ::transcribe) }
    private val opening = CoroutineScope(dispatcher)
    private val inbox = Channel<TalkEvent>(64)
    override val events = inbox.receiveAsFlow()
    private val pending = mutableMapOf<String, String>()
    private var socket: WebSocket? = null
    private var ready = false
    private var active = false
    private var stopped = false

    /** Something at the other end spoke: a failure from here on is an answer, not a missing network. */
    private var answered = false

    init {
        // Bound before anything is queued: a late worker must not open a key that was stored for another provider.
        val credential = vault.bind(upgrade.url.toString())
        opening.launch {
            delay(20.seconds)
            synchronized(this@GeminiSocket) {
                answered = false // It opened, but nobody is there.
                if (!ready) stop(failed = true)
            }
        }
        opening.launch {
            try {
                val request = upgrade.newBuilder().tag(BoundCredential::class.java, credential).build()
                val connecting = factory.newWebSocket(request, this@GeminiSocket)
                // onOpen/onFailure can win the race with newWebSocket returning.
                synchronized(this@GeminiSocket) {
                    if (stopped) connecting.cancel() else socket = connecting
                }
            } catch (_: Exception) {
                stop(failed = true)
            }
        }
    }

    @Synchronized
    override fun onOpen(webSocket: WebSocket, response: Response) {
        if (stopped) return
        socket = webSocket
        answered = true
        send { protocol.setup() }
    }

    override fun onMessage(webSocket: WebSocket, text: String) = receive {
        require(text.length <= MAX_MESSAGE && text.utf8Size() <= MAX_MESSAGE)
        text
    }

    override fun onMessage(webSocket: WebSocket, bytes: ByteString) = receive {
        require(bytes.size <= MAX_MESSAGE)
        bytes.toByteArray().decodeToString(throwOnInvalidSequence = true)
    }

    private inline fun receive(message: () -> String) {
        try {
            val batch = geminiMessage(message())
            synchronized(this) {
                if (stopped) return
                if (turns != null && batch.input != null) {
                    check(ready)
                    turns.heard(batch.input.text, batch.input.finished).forEach(::deliver)
                }
                for (event in batch.events) {
                    if (stopped) return
                    if (event == TalkEvent.Ready) {
                        check(!ready)
                        ready = true
                        opening.cancel()
                    } else {
                        check(ready)
                    }
                    when (event) {
                        is TalkEvent.Call -> {
                            check(pending.size < 64 && event.id !in pending)
                            pending[event.id] = event.name
                        }

                        is TalkEvent.Cancel -> event.ids.forEach(pending::remove)
                        else -> Unit
                    }
                    if (turns == null) deliver(event) else turns.accept(event).forEach(::deliver)
                }
            }
        } catch (_: Exception) {
            stop(failed = true)
        }
    }

    /** Caller holds the lock. */
    private fun deliver(event: TalkEvent) = check(inbox.trySend(event).isSuccess)

    /** Called under the socket lock. Invalidate the previous request before any later words can arrive. */
    private fun speechStarted() {
        decoding?.cancel()
        val event = checkNotNull(turns).speechStarted()
        clipTurn = event.turn
        deliver(event)
    }

    private fun transcribe(pcm: ByteArray) {
        val id = checkNotNull(clipTurn)
        decoding = checkNotNull(recognition).launch {
            val text = try {
                withTimeoutOrNull(4500L) { if (pcm.isEmpty()) null else transcriber?.transcribe(pcm) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            synchronized(this@GeminiSocket) {
                if (!active || stopped || clipTurn != id) return@synchronized
                val final = turns?.recognized(id, text) ?: return@synchronized
                if (!inbox.trySend(final).isSuccess) stop(failed = true)
            }
        }.also { it.invokeOnCompletion { pcm.fill(0) } }
    }

    private fun clearClip() {
        clipTurn = null
        decoding?.cancel()
        decoding = null
        clips?.clear()
        if (clips != null) turns?.abandon()
    }

    @Synchronized
    override fun begin(): Boolean {
        if (!ready || active || stopped) return false
        if (!duplex && !send { protocol.activity(start = true) }) return false
        active = true
        return true
    }

    @Synchronized
    override fun audio(pcm16: ByteArray): Boolean {
        if (!active || pcm16.size !in 2..32_000 || pcm16.size % 2 != 0) return false
        return send {
            clips?.accept(pcm16)
            protocol.audio(pcm16)
        }
    }

    @Synchronized
    override fun finish(): Boolean {
        if (!active || !send { if (duplex) protocol.streamEnd() else protocol.activity(start = false) }) return false
        active = false
        clearClip()
        return true
    }

    @Synchronized
    override fun respond(id: String, name: String, result: JsonObject): Boolean {
        if (pending[id] != name) return false
        pending.remove(id)
        turns?.prompted()
        return send { protocol.response(id, name, result) }
    }

    @Synchronized
    override fun progress(id: String, name: String, result: JsonObject): Boolean {
        if (!protocol.reportsProgress || pending[id] != name) return false
        turns?.prompted()
        return send { protocol.response(id, name, result, more = true) }
    }

    @Synchronized
    override fun tell(text: String): Boolean {
        if (duplex) {
            turns?.prompted()
            return ready && send { protocol.text(text) }
        }
        if (!begin()) return false
        return send { protocol.text(text) } && finish()
    }

    private inline fun send(encode: () -> String): Boolean {
        val target = socket ?: return false
        try {
            val message = encode()
            val size = message.utf8Size()
            if (size <= MAX_MESSAGE && target.queueSize() <= MAX_QUEUED_BYTES - size && target.send(message)) {
                return true
            }
        } catch (_: Exception) {
            // No payload, request, close reason or cause is safe to log.
        }
        stop(failed = true)
        return false
    }

    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = stop(failed = true)
    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = stop(failed = true)
    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
        if (response != null) synchronized(this) { answered = true }
        stop(failed = true)
    }

    override fun close() = stop(failed = false)

    @Synchronized
    private fun stop(failed: Boolean) {
        if (stopped) return
        stopped = true
        val target = socket
        socket = null
        opening.cancel()
        clearClip()
        recognition?.cancel()
        pending.clear()
        // Discard stale audio and unconsumed tool calls. Even a full queue must deliver the terminal failure.
        while (inbox.tryReceive().isSuccess) { /* drain */
        }
        if (failed) inbox.trySend(if (answered && !ready) TalkEvent.Refused else TalkEvent.Failed)
        inbox.close()
        if (target == null) return
        // Never flush queued microphone data after the user closes the session.
        if (failed || !ready || target.queueSize() != 0L || !target.close(1000, null)) target.cancel()
    }
}
