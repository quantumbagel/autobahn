// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.live

import dev.quantumbagel.autobahn.assistant.android.audio.AudioProblem
import dev.quantumbagel.autobahn.assistant.android.audio.LivePcm
import dev.quantumbagel.autobahn.assistant.android.audio.MicAnswer
import dev.quantumbagel.autobahn.assistant.android.ui.TalkNotice
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.voice.MicState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import java.util.concurrent.atomic.AtomicInteger

/**
 * [LiveConversation] with the microphone open throughout, also while a reply plays and a task runs. The three are
 * independent: speaking over a reply ends that reply only, Talk pauses and reopens the microphone only, a task ends by a
 * cancel request in a turn of its own or by Stop ([close]), which needs no server.
 *
 * Something is done only for a call bound to the newest user turn, with that turn's final words, once
 * ([TalkEvent.FinalInput]). A waiting question is answered by touch alone: an open microphone hears passengers and the radio
 * too, and the provider's turns come too late to tell what was said after a press from what was said before it.
 *
 * While the microphone is open the state is LISTENING or HEARING_SPEECH, also during a reply: SPEAKING says it is closed.
 * As in turn-taking, a new connection does not reopen the microphone.
 */
internal class DuplexConversation(
    /** Of this conversation alone; cancelled when it ends. */
    private val scope: CoroutineScope,
    /** Runs the tasks, which outlast a conversation that breaks off. */
    private val parent: CoroutineScope,
    private val audio: LivePcm,
    private val connect: (String?) -> TalkWire,
    private val actions: LiveActions,
    private val allowed: () -> Boolean,
    private val state: (MicState, Boolean) -> Unit,
    private val transcript: (String, String) -> Unit,
    private val ended: (TalkNotice?, AudioProblem?) -> Unit,
    private val notify: (TalkNotice) -> Unit,
    private val free: suspend () -> Unit,
) {
    private enum class Opened { READY, REFUSED, UNREACHABLE }

    /** Something the person said. */
    private class Turn(val id: String) {
        /** Null until it is final. */
        var text: String? = null
        var replied = false
        var workflow = false

        /** Something was asked for in it, also when that was refused: it is not tried again later. */
        var used = false
        var started = false
        var cancelled = false
    }

    /** The sound of one reply. */
    private class Player(val response: String) {
        val sound = Channel<ByteArray>(Channel.UNLIMITED) // Bounded by [MAX_WAITING_BYTES].
        val waiting = AtomicInteger()
        var job: Job? = null
    }

    private var socket: TalkWire? = null
    private var ready = false
    private var closed = false
    private var link: Job? = null
    private var opened: CompletableDeferred<Opened>? = null
    private var resuming: Job? = null
    private var away = false
    private var handle: String? = null
    private var leaving = false
    private var unsaid = false
    private var shown: Pair<MicState, Boolean>? = null
    private var timer: Job? = null

    private var capture: Job? = null
    var recording: Job? = null
        private set
    private var starting = true
    private var voice = VoiceDetector()
    private var frames = 0

    /** The wire was told that the microphone opened. */
    private var begun = false

    /** Sound went out on this connection. Without any, nobody can have said anything. */
    private var sent = false
    private var heard = false

    private var turn: Turn? = null
    private val turns = mutableSetOf<String>()
    private val finals = mutableSetOf<String>()

    /** Calls of [turn] that came before its final words. */
    private val waiting = ArrayList<TalkEvent.Call>()
    private var patience: Job? = null
    private var calls = 0
    private val seen = mutableSetOf<String>()

    /** The reply being given, until the provider completes it; its sound can take longer. */
    private var reply: String? = null
    private var silenced = false
    private val replies = mutableSetOf<String>()
    private val output = StringBuilder()

    /** [output] is complete and waits for the words it answers. */
    private var held = false
    private var speaker: Player? = null
    private val players = ArrayList<Player>()
    private var lastPlayer: Job? = null

    private var action: Job? = null
    private var running: TalkEvent.Call? = null

    /** A running call that can no longer be answered. Its result is told instead. */
    private var lost: String? = null
    private var untold: JsonObject? = null
    private var telling: Job? = null

    val capturing get() = !closed && (starting || capture != null)

    fun start() {
        if (!permitted()) return
        update()
        scope.launch {
            delay(5 * 60_000L)
            close(TalkNotice.LIVE_TIMED_OUT)
        }
        scope.launch {
            try {
                when (withTimeoutOrNull(30_000L) { audio.permission() }) {
                    MicAnswer.GRANTED -> Unit
                    MicAnswer.DENIED -> return@launch close(problem = AudioProblem.PERMISSION_DENIED)
                    MicAnswer.NEEDS_PHONE -> return@launch close(problem = AudioProblem.PERMISSION_NEEDS_PHONE)
                    null -> return@launch close(TalkNotice.LIVE_TIMED_OUT)
                }
                if (!permitted()) return@launch
                val outcome = withTimeoutOrNull(20_000L) { open(null) }
                if (!permitted()) return@launch
                starting = false
                // Never LIVE_UNREACHABLE: the host answers that one by listening in another mode.
                if (outcome == Opened.READY) listen() else close(TalkNotice.LIVE_CONNECTION)
            } catch (e: CancellationException) {
                if (!closed) close()
                throw e
            } catch (_: DuplexUnavailable) {
                close(TalkNotice.LIVE_SETUP)
            } catch (_: Exception) {
                close(TalkNotice.LIVE_CONNECTION)
            }
        }
    }

    // ------------------------------------------------------------------ the connection

    private suspend fun open(resume: String?): Opened {
        val outcome = CompletableDeferred<Opened>()
        val wire = connect(resume)
        if (!wire.duplex) {
            wire.close()
            throw DuplexUnavailable()
        }
        opened = outcome
        socket = wire
        link = scope.launch {
            try {
                wire.events.collect {
                    currentCoroutineContext().ensureActive()
                    if (permitted()) receive(it)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Ends this connection like any other fault of it.
            }
            dropped()
        }
        return outcome.await()
    }

    private fun dropped(why: Opened = Opened.UNREACHABLE) {
        if (closed) return
        link?.cancel()
        link = null
        socket?.close()
        socket = null
        if (opened?.complete(why) == true || !ready) return
        if (capture != null || waiting.isNotEmpty()) {
            unsaid = true
            audio.failed()
        }
        reconnect(told = true)
    }

    /** Changes to a new connection while the microphone is closed and nothing runs, before the provider ends this one. */
    private fun renew() {
        if (!leaving || !ready || handle == null || resuming != null) return
        if (capture != null || players.isNotEmpty() || running != null) return
        link?.cancel()
        socket?.close()
        socket = null
        reconnect(told = false)
    }

    private fun reconnect(told: Boolean) {
        val before = resuming
        val listening = capture
        ready = false
        away = false
        leaving = false
        listening?.cancel()
        capture = null
        begun = false
        sent = false
        // Nothing said before is acted on after it, and names of turns and replies start over.
        turn = null
        turns.clear()
        finals.clear()
        waiting.clear()
        patience?.cancel()
        lost = running?.id
        // What arrived of a reply is played to its end.
        publishReply()
        reply = null
        replies.clear()
        speaker?.sound?.close()
        speaker = null
        timer?.cancel()
        resuming = scope.launch {
            before?.cancelAndJoin()
            val back = try {
                withTimeoutOrNull(RESUME_MS) { reopened() } == true
            } catch (_: DuplexUnavailable) {
                return@launch close(TalkNotice.LIVE_SETUP)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            if (!permitted()) return@launch
            if (!back) return@launch close(TalkNotice.LIVE_CONNECTION)
            listening?.join()
            resuming = null
            val again = unsaid
            unsaid = false
            // Also when nothing changed: it replaces the notice about reconnecting.
            shown = null
            update()
            touch()
            if (untold != null) tellSoon()
            if (again) notify(TalkNotice.LIVE_RESUMED)
        }
        update()
        if (told) notify(TalkNotice.LIVE_RECONNECTING)
    }

    private suspend fun reopened(): Boolean {
        var wait = 0L
        while (permitted()) {
            delay(wait)
            wait = (wait * 2).coerceIn(1_000L, 8_000L)
            when (open(handle)) {
                Opened.READY -> return true
                Opened.REFUSED -> if (handle == null) return false else handle = null
                Opened.UNREACHABLE -> away = true
            }
        }
        return false
    }

    private fun permitted(): Boolean {
        if (!closed && !allowed()) close()
        return !closed
    }

    private fun update() {
        if (closed) return
        val mic = when {
            starting || (capture != null && !begun) -> MicState.REQUESTING
            capture != null -> if (voice.speaking) MicState.HEARING_SPEECH else MicState.LISTENING
            players.isNotEmpty() -> MicState.SPEAKING
            else -> MicState.OFF
        }
        val next = mic to (running != null)
        if (next == shown) return
        shown = next
        state(next.first, next.second)
    }

    /** Something happened: the conversation stays open for a while longer. */
    private fun touch() {
        timer?.cancel()
        if (closed || resuming != null) return // Trying again is bounded on its own.
        timer = scope.launch {
            do {
                delay(if (running == null) IDLE_MS else IDLE_WORKING_MS)
            } while (voice.speaking && capture != null || players.isNotEmpty())
            close(
                when {
                    running != null -> TalkNotice.LIVE_TIMED_OUT
                    !heard -> TalkNotice.LIVE_NO_SPEECH
                    else -> null
                },
            )
        }
    }

    // ------------------------------------------------------------------ the microphone

    /** Talk opens a closed microphone, silences the reply that plays, or closes the microphone. The task goes on. */
    fun press() {
        if (!permitted()) return
        when {
            resuming != null -> if (away) close(TalkNotice.LIVE_CONNECTION) else notify(TalkNotice.LIVE_RECONNECTING)
            !ready || starting -> close()
            capture == null -> {
                silence()
                listen()
            }

            players.isNotEmpty() -> {
                silence()
                remind()
            }

            else -> pause()
        }
    }

    /** Who presses Talk for a waiting question learns that it is answered on the screen. */
    private fun remind() {
        if (!closed && actions.confirming) notify(TalkNotice.CONFIRMATION_PENDING)
    }

    private fun listen() {
        if (!permitted() || !ready || capture != null) return
        val last = recording
        voice = VoiceDetector()
        begun = false
        val job = scope.launch {
            try {
                last?.join()
                free()
                if (!permitted()) return@launch
                val stalled = launch {
                    // An open microphone always delivers something. One that does not is not listening.
                    do {
                        val before = frames
                        delay(STALLED_MS)
                    } while (frames != before)
                    close(TalkNotice.LIVE_AUDIO)
                }
                audio.capture().collect {
                    currentCoroutineContext().ensureActive()
                    if (permitted()) frame(it)
                }
                stalled.cancel()
                currentCoroutineContext().ensureActive()
                close(TalkNotice.LIVE_AUDIO)
            } catch (e: CancellationException) {
                if (currentCoroutineContext().isActive) close(TalkNotice.LIVE_AUDIO)
                throw e
            } catch (_: Exception) {
                close(TalkNotice.LIVE_AUDIO)
            }
        }
        capture = job
        recording = job
        update()
        touch()
    }

    private fun frame(bytes: ByteArray) {
        frames++
        if (!begun) {
            if (socket?.begin() != true) return dropped()
            begun = true
            update()
            remind()
        }
        val was = voice.speaking
        val sustained = voice.accept(bytes)
        if (voice.speaking) heard = true
        // Here and not when the provider notices: that takes a round trip, or a connection that is no longer there.
        if (sustained) {
            if (players.isNotEmpty()) silence()
            // A provider may have proposed a control during a pause in a longer local utterance.
            discardUnconfirmed()
        }
        if (was != voice.speaking) {
            update()
            touch()
        }
        if (socket?.audio(bytes) != true) return dropped()
        sent = true
    }

    private fun pause() {
        val job = capture ?: return
        // finish() can itself make the server send a delayed call. The press closed the microphone,
        // not the task already in progress; no further request belongs to this capture.
        sent = false
        turn = null
        discardUnconfirmed()
        job.cancel()
        scope.launch {
            job.join()
            if (capture !== job || !permitted()) return@launch
            capture = null
            if (begun && socket?.finish() != true) return@launch dropped()
            begun = false
            update()
            remind()
            touch()
            renew()
        }
    }

    // ------------------------------------------------------------------ what the person said


    private fun discardUnconfirmed() {
        if (waiting.isEmpty()) return
        // Even another call ID cannot use a later transcript to revive a superseded request.
        turn = null
        val stale = waiting.toList()
        waiting.clear()
        patience?.cancel()
        stale.forEach { respond(it, "please_repeat") }
    }

    private fun began(id: String) {
        if (!sent || !turns.add(id)) return
        patience?.cancel()
        discardUnconfirmed()
        if (players.isNotEmpty()) silence()
        if (held) publishReply()
        turn = Turn(id)
    }

    private fun said(event: TalkEvent.FinalInput) {
        if (event.turn !in turns || !finals.add(event.turn)) return
        val text = event.text.trim()
        val current = turn?.takeIf { it.id == event.turn }
        if (current == null) {
            // Too late to be acted on, but it was said.
            if (text.isNotEmpty()) transcript(text, "")
            return
        }
        current.text = text
        current.workflow = actions.concernsWorkflow(text)
        val answer = if (held) output.toString().trim() else ""
        if (held) publishNothing()
        if (text.isNotEmpty() || answer.isNotEmpty()) transcript(text, answer)
        patience?.cancel()
        val bound = waiting.toList()
        waiting.clear()
        for (call in bound) if (turn === current && !closed) act(call, current, text)
        checkHandoff(current)
        if (current.workflow && !current.used) {
            // Some providers never emit a response for a turn. Let a timely, bound call arrive, but don't
            // leave a command armed for the rest of the conversation.
            patience = scope.launch {
                delay(FINAL_MS)
                if (turn === current && !current.used) {
                    current.replied = true
                    checkHandoff(current)
                }
            }
        }
    }

    // A spoken acknowledgement isn't proof the app received a command. Never synthesize a side effect
    // from an unbound transcript. Retire the turn before offering a retry, so a late call can't race it.
    private fun checkHandoff(current: Turn) {
        if (turn === current && current.workflow && current.replied && !current.used) {
            current.used = true
            notify(TalkNotice.WORKFLOW_NOT_SENT)
        }
    }

    // ------------------------------------------------------------------ what the model says

    /** Whether [id] is the reply that is being given, or a new one, and may be heard. */
    private fun wanted(id: String?): Boolean {
        if (id == null) return false
        if (id != reply) {
            if (!replies.add(id)) return false
            finishReply()
            reply = id
            silenced = false
        }
        return !silenced
    }

    private fun play(event: TalkEvent.Pcm) {
        val response = event.response ?: return
        if (!wanted(response)) return
        val player = speaker ?: Player(response).also { speaker = it; play(it) }
        player.waiting.addAndGet(event.bytes.size)
        if (players.sumOf { it.waiting.get() } > MAX_WAITING_BYTES || !player.sound.trySend(event.bytes).isSuccess) {
            close(TalkNotice.LIVE_AUDIO)
        }
    }

    private fun play(player: Player) {
        val last = lastPlayer
        if (players.isEmpty()) voice.rest()
        players += player
        player.job = scope.launch {
            try {
                last?.join()
                audio.play(player.sound.receiveAsFlow().onEach { player.waiting.addAndGet(-it.size) })
                currentCoroutineContext().ensureActive()
                if (!players.remove(player)) return@launch
                update()
                touch()
                renew()
            } catch (e: CancellationException) {
                if (currentCoroutineContext().isActive) close(TalkNotice.LIVE_AUDIO)
                throw e
            } catch (_: Exception) {
                if (player in players) close(TalkNotice.LIVE_AUDIO)
            }
        }
        lastPlayer = player.job
        update()
    }

    /** Silence at once. Nothing more of these replies is played; tasks are not touched. */
    private fun silence() {
        if (players.isEmpty() && reply == null) return
        val interrupted = reply ?: players.last().response
        flush()
        silenced = true
        if (!held) output.clear()
        socket?.interrupt(interrupted)
        update()
        touch()
    }

    private fun flush() {
        val playing = players.toList()
        players.clear()
        speaker = null
        for (player in playing) {
            player.job?.cancel()
            player.sound.cancel()
        }
    }

    private fun finishReply() {
        if (reply == null) return
        reply = null
        speaker?.sound?.close()
        speaker = null
        // Shown after the words it answers, which can become final later.
        if (output.isNotBlank() && turn?.text == null && turn != null) held = true else publishReply()
    }

    private fun publishReply() {
        val text = output.toString().trim()
        publishNothing()
        if (text.isNotEmpty()) transcript("", text)
    }

    private fun publishNothing() {
        output.clear()
        held = false
    }

    // ------------------------------------------------------------------ tasks

    private fun receive(event: TalkEvent) {
        when (event) {
            TalkEvent.Ready -> if (!ready) {
                ready = true
                opened?.complete(Opened.READY)
            }

            is TalkEvent.Resumable -> handle = event.handle
            TalkEvent.GoAway -> {
                leaving = true
                renew()
            }

            is TalkEvent.Input -> Unit
            is TalkEvent.InputStarted -> began(event.turn)
            is TalkEvent.FinalInput -> said(event)
            is TalkEvent.Output -> if (wanted(event.response)) {
                if (held) publishReply()
                if (output.length < 4096) output.append(event.text.take(4096 - output.length))
            }

            is TalkEvent.Pcm -> play(event)
            TalkEvent.TurnComplete -> {
                val spoke = reply != null
                finishReply()
                if (spoke) turn?.let { current ->
                    current.replied = true
                    checkHandoff(current)
                }
            }
            TalkEvent.Interrupted -> {
                discardUnconfirmed()
                flush()
                if (!held) output.clear()
                reply = null
                update()
                touch()
            }

            is TalkEvent.Call -> call(event)
            is TalkEvent.Cancel -> {
                waiting.removeAll { it.id in event.ids }
                // Speaking can make the provider give up its calls. The person did not cancel anything by that.
                if (running?.id in event.ids) lost = running?.id
            }

            TalkEvent.Refused -> dropped(Opened.REFUSED)
            TalkEvent.Failed -> dropped()
        }
    }

    /** A question of the running task came up. */
    fun question(kind: ConsequenceKind) {
        val call = running?.takeIf { it.id != lost } ?: return
        if (permitted()) socket?.progress(call.id, call.name, questionResponse(kind))
    }

    /** False is no fault: the provider can have given up the call meanwhile. A wire that ended says so itself. */
    private fun respond(call: TalkEvent.Call, status: String) {
        if (permitted()) socket?.respond(call.id, call.name, obj("status" to status))
    }

    private fun call(call: TalkEvent.Call) {
        if (++calls > MAX_CALLS) return close(TalkNotice.LIVE_TIMED_OUT)
        // Answering a repeated name would end the call that really has it.
        if (!seen.add(call.id)) return
        val current = turn
        if (current == null || call.turn != current.id) return respond(call, "not_permitted")
        val text = current.text
        if (text != null) return act(call, current, text)
        if (waiting.size >= MAX_WAITING_CALLS) return respond(call, "not_permitted")
        waiting += call
        if (waiting.size > 1) return
        patience?.cancel()
        patience = scope.launch {
            delay(FINAL_MS)
            discardUnconfirmed()
        }
    }

    private fun act(call: TalkEvent.Call, turn: Turn, text: String) {
        if (text.isEmpty()) return respond(call, "please_repeat")
        if (turn.workflow && (call.name != DELEGATE || call.args.isNotEmpty())) {
            if (!turn.used) notify(TalkNotice.WORKFLOW_NOT_SENT)
            turn.used = true
            return respond(call, "not_permitted")
        }
        if (call.name == CANCEL && call.args.isEmpty()) {
            // "No, do this instead" cancels and asks in one turn, but no turn cancels what it asked for itself.
            if (turn.cancelled || turn.started) return respond(call, "not_permitted")
            turn.cancelled = true
            val busy = running != null || actions.busy
            if (running == null && busy) actions.stop() else cancelAction(true)
            return respond(call, if (busy) "cancel_requested" else "idle")
        }
        if (turn.used) return respond(call, "not_permitted")
        turn.used = true
        if (actions.confirming || running != null || actions.busy) return respond(call, "busy")
        turn.started = true
        running = call
        lost = null
        update()
        touch()
        action = parent.launch {
            val result = try {
                actions.run(call, text)
            } catch (e: CancellationException) {
                if (running === call && !closed) close()
                throw e
            } catch (_: Exception) {
                obj("status" to "error")
            }
            currentCoroutineContext().ensureActive()
            if (running !== call || !permitted()) return@launch
            running = null
            update()
            touch()
            report(call, result)
            renew()
        }
    }

    private fun report(call: TalkEvent.Call, result: JsonObject) {
        if (call.id != lost && socket?.respond(call.id, call.name, result) == true) return
        untold = result
        tellSoon()
    }

    /** Tells the result of a task whose call is gone, preferably when nobody speaks. */
    private fun tellSoon() {
        telling?.cancel()
        telling = scope.launch {
            withTimeoutOrNull(TELL_MS) {
                while (players.isNotEmpty() || (capture != null && voice.speaking)) delay(200)
            }
            val result = untold ?: return@launch
            // If not now, then after the reconnect that follows.
            if (ready && permitted() && socket?.tell(lateResult(result)) == true) untold = null
        }
    }

    private fun cancelAction(reply: Boolean) {
        val call = running ?: return
        running = null
        actions.stop()
        action?.cancel()
        update()
        if (reply && call.id != lost) respond(call, "cancelled")
    }

    fun close(notice: TalkNotice? = null, problem: AudioProblem? = null) {
        if (closed) return
        closed = true
        // The person's Stop ends their task too. Anything that went wrong only ends the talking.
        if (notice == null && problem == null) cancelAction(false) else running = null
        scope.cancel()
        socket?.close()
        socket = null
        if (problem != null || (notice != null && notice != TalkNotice.LIVE_NO_SPEECH)) audio.failed()
        audio.close()
        capture = null
        waiting.clear()
        flush()
        if (held) publishReply()
        ended(notice, problem)
    }

    private companion object {
        const val RESUME_MS = 45_000L
        const val IDLE_MS = 45_000L
        const val IDLE_WORKING_MS = 120_000L

        /** Also the longest the opening sound and the route may take. */
        const val STALLED_MS = 10_000L


        /** How long a call waits for the final words of its turn. */
        const val FINAL_MS = 5_000L
        const val TELL_MS = 10_000L
        const val MAX_CALLS = 64
        const val MAX_WAITING_CALLS = 8

        /** 90 s of 24 kHz PCM16 that was not played yet. */
        const val MAX_WAITING_BYTES = 4_320_000
    }
}
