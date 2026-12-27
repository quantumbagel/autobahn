// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.live

import dev.quantumbagel.autobahn.assistant.android.provider.BoundCredential
import dev.quantumbagel.autobahn.assistant.android.provider.CredentialVault
import dev.quantumbagel.autobahn.assistant.json.obj
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.utf8Size
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds

private const val MAX_MESSAGE = 256 * 1024
private const val MAX_QUEUED_BYTES = 512 * 1024

/** Replies arrive faster than they play, in many small pieces. */
private const val MAX_INBOX_EVENTS = 256
private const val MAX_INBOX_BYTES = 4 * 1024 * 1024
private const val MAX_ARGUMENTS = 16 * 1024
private const val MAX_PENDING = 64

/** Turns, replies and calls that one connection can name. */
private const val MAX_NAMES = 1024

/** 24 kHz PCM16. */
private const val BYTES_PER_MS = 48

/** A TLS WebSocket address without anything that could carry a secret or change the request: no user, query or fragment. */
internal fun validRealtimeEndpoint(endpoint: String): Boolean = realtimeUrl(endpoint) != null

/** OkHttp names wss https. */
private fun realtimeUrl(endpoint: String): HttpUrl? {
    if (endpoint.length > 2048) return null
    val uri = try {
        URI(endpoint)
    } catch (_: URISyntaxException) {
        return null
    }
    if (!uri.scheme.equals("wss", ignoreCase = true) || uri.host.isNullOrEmpty()) return null
    if (uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null) return null
    return "https${endpoint.substring("wss".length)}".toHttpUrlOrNull()
}

/** Duplex Talk by the OpenAI Realtime GA protocol. A new connection always starts a new conversation. */
internal fun connectRealtime(
    vault: CredentialVault,
    endpoint: String,
    model: String,
    voice: String,
    instruction: String,
    declarations: List<JsonObject>,
): TalkWire {
    check(vault.isConfigured) { "Realtime credential unavailable" }
    return RealtimeSocket(vault, realtimeAddress(endpoint, model), RealtimeProtocol(voice, instruction, declarations))
}

internal fun realtimeAddress(endpoint: String, model: String): HttpUrl {
    val url = requireNotNull(realtimeUrl(endpoint)) { "Invalid realtime endpoint" }
    val id = model.trim()
    require(id.length in 1..256 && id.none { it.isWhitespace() || it.isISOControl() }) { "Invalid realtime model" }
    return url.newBuilder().addQueryParameter("model", id).build()
}

/** As for Gemini, the key is in no Request the socket shows, and is read on the HTTP worker for this one request. */
internal fun realtimeUpgrade(request: Request): Request {
    if (!request.url.isHttps) throw IOException("Invalid realtime destination")
    try {
        request.tag(BoundCredential::class.java)?.use(request.url.toString()) { secret ->
            val key = secret.reveal()
            if (key.isNotEmpty() && key.length <= CredentialVault.MAX_LENGTH && key.all { it in '!'..'~' }) {
                return request.newBuilder().tag(BoundCredential::class.java, null)
                    .header("Authorization", "Bearer $key").build()
            }
        }
    } catch (_: Exception) {
        // Neither storage failures nor header validation exceptions may escape with their original details.
    }
    throw IOException("Realtime credential unavailable")
}

/** Also stops the 503 with Retry-After: 0 that OkHttp repeats in spite of retryOnConnectionFailure(false). */
private object NoRealtimeFollowUp : EventListener() {
    override fun followUpDecision(call: Call, networkResponse: Response, nextRequest: Request?) {
        if (nextRequest != null) call.cancel()
    }
}

internal val realtimeClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .fastFallback(false)
        .pingInterval(15, TimeUnit.SECONDS)
        .webSocketCloseTimeout(2, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            chain.call().addEventListener(NoRealtimeFollowUp)
            chain.proceed(realtimeUpgrade(chain.request()))
        }
        .build()
}

/**
 * The server takes one response at a time, so replies that are due wait here: for the end of the current one and for the
 * person to finish speaking. Results of calls go out at once and never hold up a turn.
 *
 * Listener callbacks and caller writes share one lock.
 */
internal class RealtimeSocket(
    vault: CredentialVault,
    address: HttpUrl,
    private val protocol: RealtimeProtocol,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    factory: WebSocket.Factory = WebSocket.Factory { request, listener ->
        realtimeClient.newWebSocket(request, listener)
    },
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) : WebSocketListener(), TalkWire {
    /** [whole]: not possibly the rest of something said before, whose words alone could mean the opposite. */
    private class Turn(val whole: Boolean) {
        var committed = false
        var final = false

        /** Its final words are known and not blank. */
        var worded = false
        var call: String? = null
    }

    /**
     * A response that was asked for. [turn] is the user turn it answers, null for news from the app; [latest] is the last
     * one the model knew of.
     */
    private class Reply(val request: String, var turn: String?, var latest: String?) {
        /** Null until the server created it. */
        var id: String? = null
        var spoke = false
        var muted = false
        var cancelled = false
    }

    /** Sound handed out, and when it plays if nothing holds it up: the model is told what was not heard. */
    private class Sound(val response: String, val item: String, val content: Int, var start: Long) {
        var bytes = 0L
        val length get() = bytes / BYTES_PER_MS
        val end get() = start + length
    }

    override val duplex get() = true
    private val opening = CoroutineScope(dispatcher)
    private val inbox = Channel<TalkEvent>(MAX_INBOX_EVENTS)
    private val inboxBytes = AtomicInteger()
    override val events: Flow<TalkEvent> = inbox.receiveAsFlow().onEach { inboxBytes.addAndGet(-weight(it)) }
    private val resampler = RealtimeResampler()
    private var socket: WebSocket? = null
    private var configured = false
    private var ready = false
    private var active = false
    private var stopped = false


    private val turns = mutableMapOf<String, Turn>()
    private var newest: String? = null

    /** The turn being spoken. */
    private var speaking: String? = null

    /** Nothing was said or done about the newest turn yet, so what is said next can belong to it. */
    private var unheeded = false

    private var reply: Reply? = null
    private var requests = 0
    private val replies = mutableSetOf<String>()

    /** A committed turn nobody replied to yet. */
    private var unanswered: String? = null

    /** The app added something to the conversation that the model should speak about. */
    private var news = false

    private val pending = mutableMapOf<String, String>()
    private val called = mutableSetOf<String>()
    private val sounds = ArrayList<Sound>()

    init {
        // Bound before anything is queued: a late worker must not open a key that was stored for another endpoint.
        val credential = vault.bind(address.toString())
        opening.launch {
            delay(20.seconds)
            synchronized(this@RealtimeSocket) {
                if (!ready) stop(TalkEvent.Failed)
            }
        }
        opening.launch {
            try {
                val request = Request.Builder().url(address).tag(BoundCredential::class.java, credential).build()
                val connecting = factory.newWebSocket(request, this@RealtimeSocket)
                // onOpen/onFailure can win the race with newWebSocket returning.
                synchronized(this@RealtimeSocket) {
                    if (stopped) connecting.cancel() else socket = connecting
                }
            } catch (_: Exception) {
                stop(TalkEvent.Failed)
            }
        }
    }

    // ------------------------------------------------------------------ from the server

    @Synchronized
    override fun onOpen(webSocket: WebSocket, response: Response) {
        if (stopped) return
        socket = webSocket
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
            val event = Json.parseToJsonElement(message()).jsonObject
            synchronized(this) { if (!stopped) accept(event) }
        } catch (_: Exception) {
            stop(TalkEvent.Refused) // Before Ready: it answers, but not as a server this can talk to.
        }
    }

    /** Caller holds the lock, here and in everything below that is private. */
    private fun accept(event: JsonObject) {
        when (val type = requireNotNull(event.realtimeText("type"))) {
            "error" -> {
                val error = event.getValue("error").jsonObject
                if (!ready && passing(error)) stop(TalkEvent.Failed) else check(harmless(error))
            }

            "session.created" -> {
                check(!configured)
                configured = true
                send { protocol.setup() }
            }

            "session.updated" -> if (!ready) {
                check(configured && protocol.accepted(event.getValue("session").jsonObject))
                ready = true
                opening.cancel()
                emit(TalkEvent.Ready)
            }

            else -> if (ready) converse(type, event)
        }
    }

    private fun converse(type: String, event: JsonObject) {
        when (type) {
            "input_audio_buffer.speech_started" -> started(event.realtimeId("item_id"))
            "input_audio_buffer.committed" -> committed(event.realtimeId("item_id"))
            "conversation.item.input_audio_transcription.completed" ->
                said(event.realtimeId("item_id"), requireNotNull(event.realtimeText("transcript")))

            "conversation.item.input_audio_transcription.failed" -> said(event.realtimeId("item_id"), "")
            "response.created" -> created(event.getValue("response").jsonObject)
            "response.output_audio.delta" -> current(event)?.let { sound(it, event) }
            "response.output_audio_transcript.delta" -> current(event)?.let { current ->
                val text = requireNotNull(event.realtimeText("delta"))
                if (current.muted || text.isEmpty()) return
                spoke(current)
                emit(TalkEvent.Output(text, current.id))
            }

            "response.output_item.done" -> current(event)?.let { called(it, event.getValue("item").jsonObject) }
            "response.done" -> done(event.getValue("response").jsonObject)
        }
    }

    /** A cancellation can cross the end of what it cancels. Any other error means something asked for will not happen. */
    private fun harmless(error: JsonObject): Boolean = ready &&
            (error.realtimeText("event_id")?.startsWith(REALTIME_OPTIONAL) == true ||
                    error.realtimeText("code") == "response_cancel_not_active")

    /** Trouble of the server's own, which can be over at the next attempt. */
    private fun passing(error: JsonObject): Boolean =
        listOfNotNull(error.realtimeText("type"), error.realtimeText("code"))
            .any { it == "server_error" || it.startsWith("rate_limit") }

    private fun current(event: JsonObject): Reply? =
        event.realtimeId("response_id").let { id -> reply?.takeIf { it.id == id } }

    private fun started(id: String) {
        check(id !in turns && turns.size < MAX_NAMES)
        turns[id] = Turn(whole = !unheeded)
        unheeded = true
        newest = id
        speaking = id
        unanswered = null // The reply to this turn answers what was said before it too.
        emit(TalkEvent.InputStarted(id))
    }

    private fun committed(id: String) {
        if (id !in turns) started(id)
        val turn = turns.getValue(id)
        if (turn.committed) return
        turn.committed = true
        if (speaking == id) speaking = null
        if (id == newest) unanswered = id
        proceed()
    }

    private fun said(id: String, text: String) {
        val turn = turns[id] ?: return
        if (turn.final) return
        turn.final = true
        turn.worded = text.isNotBlank()
        heed(id)
        emit(TalkEvent.FinalInput(id, text))
    }

    private fun spoke(current: Reply) {
        current.spoke = true
        if (current.latest == newest) unheeded = false
    }

    /** A call only counts once it can be acted on: until its turn has words, new speech makes the conversation drop it. */
    private fun heed(id: String) {
        val turn = turns[id] ?: return
        val call = turn.call ?: return
        if (id == newest && turn.whole && turn.worded && call in pending) unheeded = false
    }

    private fun created(response: JsonObject) {
        // Only what was asked for: the server agreed not to reply on its own.
        val current = checkNotNull(reply)
        check(current.id == null && replies.size < MAX_NAMES)
        val id = response.realtimeId("id")
        check(replies.add(id))
        current.id = id
        val request = (response["metadata"] as? JsonObject)?.realtimeText(REALTIME_REQUEST)
        if (request != current.request) {
            current.turn = null
            current.latest = null
        }
        // The person spoke while this was asked for. The server interrupts only what it had created by then.
        if (speaking != null || unanswered != null) cancel(current)
    }

    private fun sound(current: Reply, event: JsonObject) {
        if (current.muted) return
        val bytes = Base64.getDecoder().decode(requireNotNull(event.realtimeText("delta")))
        require(bytes.isNotEmpty() && bytes.size % 2 == 0)
        val item = event.realtimeId("item_id")
        val content = (event["content_index"] as? JsonPrimitive)?.intOrNull ?: 0
        val now = clock()
        val last = sounds.lastOrNull()
        sounds.removeAll { it !== last && it.end <= now }
        val sound = if (last != null && last.item == item && last.content == content) {
            last.start += (now - last.end).coerceAtLeast(0) // It ran dry and goes on now.
            last
        } else {
            Sound(current.id.orEmpty(), item, content, maxOf(now, last?.end ?: now)).also(sounds::add)
        }
        sound.bytes += bytes.size
        spoke(current)
        emit(TalkEvent.Pcm(bytes, current.id))
    }

    private fun called(current: Reply, item: JsonObject) {
        // The arguments of a call that was cut off are not what the model meant.
        if (item.realtimeText("type") != "function_call" || item.realtimeText("status") != "completed") return
        val id = item.realtimeId("call_id")
        val name = item.realtimeId("name")
        check(pending.size < MAX_PENDING && called.size < MAX_NAMES && called.add(id))
        val args = arguments(item.realtimeText("arguments").orEmpty())
        if (args == null) {
            answer(id, obj("status" to "invalid_arguments"))
            return
        }
        pending[id] = name
        val turn = current.turn?.takeIf { turns[it]?.whole == true }
        if (turn != null) {
            turns.getValue(turn).call = id
            heed(turn)
        }
        emit(TalkEvent.Call(id, name, args, turn))
    }

    /** The model writes these, so nonsense is its mistake and not a fault of the connection. */
    private fun arguments(text: String): JsonObject? = when {
        text.isBlank() -> JsonObject(emptyMap())
        text.length > MAX_ARGUMENTS -> null
        else -> try {
            Json.parseToJsonElement(text) as? JsonObject
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun done(response: JsonObject) {
        val id = response.realtimeId("id")
        val ended = reply?.takeIf { it.id == id } ?: return
        reply = null
        val end = when (response.realtimeText("status")) {
            "completed", "incomplete" -> TalkEvent.TurnComplete
            "cancelled" -> TalkEvent.Interrupted
            else -> error("Response failed") // Ending the connection is shown; silence would look like listening.
        }
        // The end of a reply nobody heard of would be taken for the end of the one that still plays.
        if (ended.spoke) emit(end)
        proceed()
    }

    // ------------------------------------------------------------------ to the server

    /** Asks for the reply that is due, if the model may speak now. False when that could not be sent. */
    private fun proceed(): Boolean {
        val turn = unanswered
        if (reply != null || speaking != null || (turn == null && !news)) return true
        unanswered = null
        news = false
        val request = (++requests).toString()
        reply = Reply(request, turn, newest)
        return send { protocol.reply(request, answersPerson = turn != null) }
    }

    private fun announce(): Boolean {
        news = true
        return proceed()
    }

    private fun answer(call: String, result: JsonObject): Boolean =
        send { protocol.result(call, result) } && announce()

    private fun cancel(current: Reply) {
        val id = current.id ?: return
        current.muted = true
        if (current.cancelled) return
        current.cancelled = true
        send { protocol.cancel(id) }
    }

    @Synchronized
    override fun begin(): Boolean {
        if (!ready || active || stopped) return false
        resampler.reset()
        active = true
        return true
    }

    @Synchronized
    override fun audio(pcm16: ByteArray): Boolean {
        if (!active || pcm16.size !in 2..32_000 || pcm16.size % 2 != 0) return false
        return send { protocol.audio(resampler.accept(pcm16)) }
    }

    @Synchronized
    override fun finish(): Boolean {
        if (!active || !send { protocol.audio(RealtimeProtocol.SILENCE) }) return false
        active = false
        return true
    }

    @Synchronized
    override fun respond(id: String, name: String, result: JsonObject): Boolean {
        if (pending[id] != name) return false
        pending.remove(id)
        return answer(id, result)
    }

    @Synchronized
    override fun progress(id: String, name: String, result: JsonObject): Boolean {
        if (pending[id] != name) return false
        return send { protocol.progress(name, result) } && announce()
    }

    @Synchronized
    override fun tell(text: String): Boolean = ready && send { protocol.text(text) } && announce()

    @Synchronized
    override fun interrupt(response: String): Boolean {
        if (!ready || stopped) return false
        reply?.takeIf { it.id == response }?.let(::cancel)
        // Replies that came after it, which the listener did not get to yet, are not meant.
        val count = sounds.indexOfLast { it.response == response } + 1
        val now = clock()
        for (sound in sounds.take(count)) {
            if (sound.end <= now) continue
            val heard = (now - sound.start).coerceAtLeast(0)
            if (!send { protocol.truncate(sound.item, sound.content, heard) }) return false
        }
        sounds.subList(0, count).clear()
        var next = now
        for (sound in sounds) {
            sound.start = next
            next = sound.end
        }
        return !stopped
    }

    private fun weight(event: TalkEvent): Int = when (event) {
        is TalkEvent.Pcm -> event.bytes.size
        is TalkEvent.Output -> 2 * event.text.length
        is TalkEvent.FinalInput -> 2 * event.text.length
        else -> 0
    }

    private fun emit(event: TalkEvent) {
        check(inboxBytes.addAndGet(weight(event)) <= MAX_INBOX_BYTES && inbox.trySend(event).isSuccess)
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
        stop(TalkEvent.Failed)
        return false
    }

    // ------------------------------------------------------------------ the end

    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = closed(code)
    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = closed(code)

    /** Only policy violation, unauthorized and forbidden say that trying again is no use. */
    private fun closed(code: Int) =
        stop(if (code == 1008 || code == 3000 || code == 3003) TalkEvent.Refused else TalkEvent.Failed)

    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
        val passing = when (response?.code) {
            null, 101, 408, 429, in 500..599 -> true
            else -> false
        }
        stop(if (passing) TalkEvent.Failed else TalkEvent.Refused)
    }

    override fun close() = stop(null)

    /** [why] is null when the app closes it. A session that had started is never refused. */
    @Synchronized
    private fun stop(why: TalkEvent?) {
        if (stopped) return
        stopped = true
        val target = socket
        socket = null
        opening.cancel()
        pending.clear()
        sounds.clear()
        // Discard stale audio and unconsumed tool calls. Even a full queue must deliver the terminal failure.
        while (inbox.tryReceive().isSuccess) { /* drain */
        }
        if (why != null) inbox.trySend(if (ready) TalkEvent.Failed else why)
        inbox.close()
        if (target == null) return
        // Never flush queued microphone data after the user closes the session.
        if (why != null || !ready || target.queueSize() != 0L || !target.close(1000, null)) target.cancel()
    }
}
