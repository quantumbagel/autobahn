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
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject

/**
 * One explicitly started conversation; all state and callbacks run on the assistant's serial dispatcher.
 *
 * A connection that drops, or that Google says it will end ([TalkEvent.GoAway]), is replaced by a new one that carries
 * on where it was ([TalkEvent.Resumable]), for [RESUME_MS] at most. That never opens the microphone: what was being said
 * is lost, and the person presses Talk to say it again. A task keeps running across it, and also when the conversation
 * ends for any reason but the person's own.
 *
 * It takes turns: the microphone is closed while a reply plays. With `duplex` it is a [DuplexConversation] instead, which
 * needs an [audio] and a wire made for that and never becomes this one.
 */
internal class LiveConversation(
    private val parent: CoroutineScope,
    private val audio: LivePcm,
    /** Opens a connection; the handle, if any, is the conversation to carry on. */
    private val connect: (String?) -> TalkWire,
    private val actions: LiveActions,
    private val allowed: () -> Boolean,
    private val followUps: Boolean,
    private val state: (MicState, Boolean) -> Unit,
    private val transcript: (String, String) -> Unit,
    private val ended: (TalkNotice?, AudioProblem?) -> Unit,
    /** Something to say about a conversation that goes on. */
    private val notify: (TalkNotice) -> Unit = {},
    /** Returns once nothing else of the host's has the microphone. Before every capture. */
    private val free: suspend () -> Unit = {},
    duplex: Boolean = false,
) {
    private enum class Opened { READY, REFUSED, UNREACHABLE }

    private val scope = CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext[Job]))
    private val simultaneous: DuplexConversation? = if (!duplex) null else DuplexConversation(
        scope, parent, audio, connect, actions, allowed, state, transcript, ended, notify, free,
    )
    private var socket: TalkWire? = null
    private var ready = false
    private var closed = false
    private var link: Job? = null
    private var opened: CompletableDeferred<Opened>? = null
    private var resuming: Job? = null

    /** Trying again found nobody: whoever presses Talk now is better served without Gemini. */
    private var away = false

    /** The conversation as Google last named it. In memory only. */
    private var handle: String? = null
    private var leaving = false

    /** A running call whose connection is gone: its result is told ([untold]), not answered. */
    private var carried: String? = null
    private var untold: JsonObject? = null

    /** The person has to say something again: it was lost with a connection. */
    private var unsaid = false
    private var mic = MicState.REQUESTING
    private var capture: Job? = null

    /** The last capture. It is over only when the microphone is released, a little after [capture] was dropped. */
    var recording: Job? = null
        get() = if (simultaneous != null) simultaneous.recording else field
        private set
    private var playback: Job? = null
    private var queue: Channel<ByteArray>? = null
    private var timer: Job? = null
    private var action: Job? = null
    private var running: TalkEvent.Call? = null
    private var runningTurn = -1
    private var discardReply = false
    private val input = StringBuilder()
    private val output = StringBuilder()
    private var spoken = false
    private var acceptCall = false
    private var followUpArmed = false
    private var submittedText = ""
    private var turn = 0
    private var calls = 0
    private val seen = mutableSetOf<String>()
    private var playbackBytes = 0

    /** This turn of speech answers a waiting question: matched here by its transcript, never by the model. */
    private var answering = false
    private val answer = StringBuilder()
    private var deciding: Job? = null

    /** What the model makes of this turn is not wanted: it was an answer, or was cut short by a question. */
    private var unheard = false

    /** A running call the server gave up on while its question waited. The work goes on; nothing is reported to it. */
    private var forgotten: String? = null
    val capturing get() = simultaneous?.capturing ?: (capture != null || mic == MicState.REQUESTING)

    fun start() {
        if (simultaneous != null) return simultaneous.start()
        if (!permitted()) return
        update(MicState.REQUESTING)
        scope.launch {
            delay(5 * 60_000L)
            close(TalkNotice.LIVE_TIMED_OUT)
        }
        scope.launch {
            try {
                val answer = withTimeoutOrNull(30_000L) { audio.permission() }
                if (!permitted()) return@launch
                when (answer) {
                    MicAnswer.GRANTED -> Unit
                    MicAnswer.DENIED -> return@launch close(problem = AudioProblem.PERMISSION_DENIED)
                    MicAnswer.NEEDS_PHONE -> return@launch close(problem = AudioProblem.PERMISSION_NEEDS_PHONE)
                    null -> return@launch close(TalkNotice.LIVE_TIMED_OUT)
                }
                val outcome = withTimeoutOrNull(20_000L) { open(null) } ?: Opened.UNREACHABLE
                if (!permitted()) return@launch
                when (outcome) {
                    Opened.READY -> listen()
                    Opened.REFUSED -> close(TalkNotice.LIVE_CONNECTION)
                    Opened.UNREACHABLE -> close(TalkNotice.LIVE_UNREACHABLE)
                }
            } catch (e: CancellationException) {
                if (!closed) close()
                throw e
            } catch (_: Exception) {
                close(TalkNotice.LIVE_CONNECTION)
            }
        }
    }

    private suspend fun open(resume: String?): Opened {
        val outcome = CompletableDeferred<Opened>()
        val wire = connect(resume)
        opened = outcome
        socket = wire
        link = scope.launch {
            try {
                wire.events.collect {
                    // Nothing that an old connection still had queued counts for the new one.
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

    /** This connection is over. While one is being opened, whoever opens it decides what comes next. */
    private fun dropped(why: Opened = Opened.UNREACHABLE) {
        if (closed) return
        link?.cancel()
        link = null
        socket?.close()
        socket = null
        if (opened?.complete(why) == true || !ready) return
        // Words that were being said, or that nothing has come of yet.
        if (capture != null || answering || (acceptCall && queue == null)) {
            unsaid = true
            audio.failed()
        }
        reconnect(told = true)
    }

    /** Changes to a new connection while nobody speaks and nothing runs, before Google ends this one. */
    private fun renew() {
        if (!leaving || handle == null || running != null || !quiet()) return
        link?.cancel()
        socket?.close()
        socket = null
        reconnect(told = false)
    }

    private fun quiet() = ready && resuming == null && capture == null && playback == null && queue == null && !answering

    private fun reconnect(told: Boolean) {
        val before = resuming
        val listening = capture
        ready = false
        away = false
        leaving = false
        listening?.cancel()
        capture = null
        deciding?.cancel()
        answering = false
        unheard = false
        acceptCall = false
        followUpArmed = false
        carried = running?.id
        // What arrived of a reply is played to its end.
        queue?.close()
        queue = null
        timer?.cancel()
        publishText()
        update(if (playback != null) MicState.SPEAKING else MicState.OFF)
        if (told) notify(TalkNotice.LIVE_RECONNECTING)
        resuming = scope.launch {
            before?.cancelAndJoin()
            if (withTimeoutOrNull(RESUME_MS) { reopened() } != true) {
                if (permitted()) close(TalkNotice.LIVE_CONNECTION)
                return@launch
            }
            listening?.join()
            playback?.join()
            playback = null
            resuming = null
            val again = unsaid
            unsaid = false
            idle()
            if (again && !closed) notify(TalkNotice.LIVE_RESUMED)
        }
    }

    private suspend fun reopened(): Boolean {
        var wait = 0L
        while (permitted()) {
            delay(wait)
            wait = (wait * 2).coerceIn(1_000L, 8_000L)
            when (open(handle)) {
                Opened.READY -> return true
                // Google no longer has that conversation: a new one without what was said is better than none.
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

    private fun update(next: MicState) {
        mic = next
        if (!closed) state(mic, running != null)
    }

    private fun deadline(ms: Long) {
        if (resuming != null) return // Bounded on its own.
        timer?.cancel()
        timer = scope.launch {
            delay(ms)
            close(if (mic == MicState.OFF && running == null) null else TalkNotice.LIVE_TIMED_OUT)
        }
    }

    fun press() {
        if (simultaneous != null) return simultaneous.press()
        if (!permitted()) return
        when {
            // While a question waits, ending a capture must not end the work that asked it.
            capture != null && answering && mic != MicState.HEARING_SPEECH -> dropCapture()
            resuming != null -> if (away) close(TalkNotice.LIVE_UNREACHABLE) else notify(TalkNotice.LIVE_RECONNECTING)
            !ready || mic == MicState.REQUESTING -> close()
            mic == MicState.LISTENING -> close()
            mic == MicState.HEARING_SPEECH -> endCapture()
            else -> listen()
        }
    }

    /** Listens for a request, or for the answer when a question waits. [press] and an armed follow-up are the only ways in. */
    private fun listen() {
        if (!permitted() || !ready || resuming != null || capture != null) return
        val forAnswer = actions.confirming
        val last = stopPlayback()
        publishText()
        deciding?.cancel()
        answer.clear()
        answering = forAnswer
        unheard = forAnswer
        turn++
        submittedText = ""
        followUpArmed = false
        acceptCall = false
        spoken = false
        update(MicState.REQUESTING)
        deadline(CAPTURE_MS + 1_000)
        capture = scope.launch {
            try {
                last?.join()
                free()
                if (!permitted()) return@launch
                val pointer = EndPointer()
                var cut = false
                val finished = withTimeoutOrNull(CAPTURE_MS) {
                    audio.capture().takeWhile { bytes ->
                        currentCoroutineContext().ensureActive()
                        if (!permitted() || actions.confirming != forAnswer) return@takeWhile false
                        // The opening sound comes first, so "listening" is said when the microphone is really open.
                        if (mic == MicState.REQUESTING) update(MicState.LISTENING)
                        val was = pointer.heard
                        pointer.accept(bytes)
                        if (!was && pointer.heard) update(MicState.HEARING_SPEECH)
                        if (!spoken) {
                            if (socket?.begin() != true) cut = true
                            spoken = true
                        }
                        if (cut || socket?.audio(bytes) != true) cut = true
                        !cut && !pointer.done
                    }.collect {}
                    true
                }
                currentCoroutineContext().ensureActive()
                if (cut) return@launch dropped()
                capture = null
                when {
                    !permitted() -> Unit
                    // A question came up, or was answered by touch: what was being said belongs to neither.
                    actions.confirming != forAnswer || (forAnswer && !pointer.hasSpeech) -> drop()
                    finished == null -> close(TalkNotice.LIVE_TIMED_OUT)
                    !pointer.hasSpeech -> close(TalkNotice.LIVE_NO_SPEECH)
                    else -> finishInput()
                }
            } catch (e: CancellationException) {
                if (currentCoroutineContext().isActive) close(TalkNotice.LIVE_AUDIO)
                throw e
            } catch (_: Exception) {
                close(TalkNotice.LIVE_AUDIO)
            }
        }
        recording = capture
    }

    private fun dropCapture() {
        val job = capture ?: return
        scope.launch {
            job.cancelAndJoin()
            if (capture === job && permitted()) {
                capture = null
                drop()
            }
        }
    }

    /** Ends a turn of speech that nobody is to act on. The conversation and running work go on. */
    private fun drop() {
        if (spoken && socket?.finish() != true) return dropped()
        unheard = true
        answering = false
        acceptCall = false
        idle()
    }

    private fun decideSoon() {
        deciding?.cancel()
        deciding = scope.launch {
            delay(ANSWER_PAUSE_MS)
            decide()
        }
    }

    private fun decide() {
        if (!answering || capture != null) return
        answering = false
        val text = answer.toString().trim()
        if (text.isNotEmpty()) {
            transcript(text, "")
            actions.answer(text)
        }
        idle()
    }

    private fun endCapture() {
        val job = capture ?: return
        update(MicState.THINKING)
        scope.launch {
            job.cancelAndJoin()
            if (capture === job && permitted()) {
                capture = null
                finishInput()
            }
        }
    }

    private fun finishInput() {
        if (!spoken || socket?.finish() != true) return dropped()
        if (answering) {
            update(MicState.THINKING)
            deadline(120_000)
            deciding = scope.launch {
                delay(ANSWER_WAIT_MS)
                decide()
            }
            return
        }
        acceptCall = true
        followUpArmed = true
        update(MicState.THINKING)
        deadline(45_000)
    }

    private fun publishText() {
        discardReply = false
        if (input.isNotBlank() || output.isNotBlank()) transcript(input.toString().trim(), output.toString().trim())
        input.clear()
        output.clear()
    }

    private fun stopPlayback(): Job? {
        val old = playback
        playback = null
        old?.cancel()
        queue?.cancel()
        queue = null
        playbackBytes = 0
        return old
    }

    private fun play(bytes: ByteArray) {
        if (capture != null) return // Never play a trailing chunk into a new capture.
        if (queue == null) {
            val last = playback
            val channel = Channel<ByteArray>(128)
            queue = channel
            playbackBytes = 0
            update(MicState.SPEAKING)
            deadline(95_000)
            playback = scope.launch {
                try {
                    last?.join()
                    audio.play(channel.receiveAsFlow())
                } catch (e: CancellationException) {
                    if (currentCoroutineContext().isActive) close(TalkNotice.LIVE_AUDIO)
                    throw e
                } catch (_: Exception) {
                    close(TalkNotice.LIVE_AUDIO)
                }
            }
        }
        playbackBytes += bytes.size
        if (playbackBytes > 4_320_000 || queue?.trySend(bytes)?.isSuccess != true) close(TalkNotice.LIVE_AUDIO)
    }

    private fun complete() {
        if (capture != null) return
        if (input.isNotBlank()) submittedText = input.toString()
        if (acceptCall && actions.concernsWorkflow(submittedText)) notify(TalkNotice.WORKFLOW_NOT_SENT)
        acceptCall = false
        publishText()
        val player = playback
        if (queue == null || player == null) {
            if (player == null) idle()
            return
        }
        queue?.close()
        queue = null
        scope.launch {
            player.join()
            if (!permitted() || player !== playback) return@launch
            playback = null
            if (player.isCancelled) return@launch close(TalkNotice.LIVE_AUDIO)
            idle()
            // An acknowledgement while the agent is still working is not the final answer.
            if (running == null) {
                // A question is answered on purpose: only a press opens the microphone for it.
                if (followUps && followUpArmed && !actions.confirming) listen()
                followUpArmed = false
            }
        }
    }

    private fun idle() {
        update(MicState.OFF)
        deadline(if (running == null) 45_000L else 120_000L)
        tellResult()
        renew()
    }

    /** Gives Gemini the result of a task whose call is gone, once nobody speaks. */
    private fun tellResult() {
        val result = untold ?: return
        if (!quiet()) return
        if (socket?.tell(lateResult(result)) == true) untold = null else dropped()
    }

    // Non-blocking calls let the voice model start a reply before it knows the outcome. Drop the whole
    // speculative reply, even if the task finishes halfway through a sentence. A confirmation is live news.
    private fun acceptReply(): Boolean {
        if (unheard || capture != null) return false
        if (running != null && runningTurn == turn && !actions.confirming) discardReply = true
        return !discardReply
    }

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

            // Only a duplex wire has these, and it is never given to this conversation.
            is TalkEvent.InputStarted, is TalkEvent.FinalInput -> Unit
            is TalkEvent.Input -> when {
                answering -> {
                    if (answer.length < 512) answer.append(event.text.take(512 - answer.length))
                    if (capture == null) decideSoon()
                }

                unheard -> Unit
                input.length < 4096 -> input.append(event.text.take(4096 - input.length))
            }

            is TalkEvent.Output -> if (acceptReply() && output.length < 4096) output.append(event.text.take(4096 - output.length))
            is TalkEvent.Pcm -> if (acceptReply()) play(event.bytes)
            TalkEvent.TurnComplete -> if (!unheard) complete() else if (capture == null) {
                decide()
                unheard = false
            }
            TalkEvent.Interrupted -> {
                discardReply = false
                stopPlayback()
                output.clear()
                if (capture == null) idle()
            }

            is TalkEvent.Call -> call(event)
            // Speaking an answer can make the server drop the call that waits for it. The person did not.
            is TalkEvent.Cancel -> if (running?.id in event.ids) {
                if (answering || actions.confirming) forgotten = running?.id else cancelAction(false)
            }
            TalkEvent.Refused -> dropped(Opened.REFUSED)
            TalkEvent.Failed -> dropped()
        }
    }

    /** A question of the running task came up: Gemini says that one waits, where the model can be told before the task ends. */
    fun question(kind: ConsequenceKind) {
        if (simultaneous != null) return simultaneous.question(kind)
        val call = running?.takeIf { it.id != forgotten && it.id != carried } ?: return
        if (permitted()) socket?.progress(call.id, call.name, questionResponse(kind))
    }

    private fun respond(call: TalkEvent.Call, result: JsonObject) {
        if (call.id == forgotten) return
        if (permitted() && socket?.respond(call.id, call.name, result) != true) dropped()
    }

    /** The result of a task: the answer to its call, or told later if that call's connection is gone. */
    private fun report(call: TalkEvent.Call, result: JsonObject) {
        if (call.id == forgotten) return
        if (call.id != carried && socket?.respond(call.id, call.name, result) == true) return
        untold = result
        if (call.id == carried) tellResult() else dropped()
    }

    private fun call(call: TalkEvent.Call) {
        if (++calls > 64) return close(TalkNotice.LIVE_TIMED_OUT)
        if (!seen.add(call.id) || !acceptCall || capture != null) return respond(call, obj("status" to "not_permitted"))
        if ((call.name != DELEGATE || call.args.isNotEmpty()) && actions.concernsWorkflow(input.toString())) {
            acceptCall = false
            notify(TalkNotice.WORKFLOW_NOT_SENT)
            return respond(call, obj("status" to "not_permitted"))
        }
        if (call.name == CANCEL && call.args.isEmpty()) {
            acceptCall = false
            val busy = running != null || actions.busy
            // A task left by an earlier conversation is stopped the same way.
            if (running == null && busy) actions.stop() else cancelAction(true)
            return respond(call, obj("status" to if (busy) "cancel_requested" else "idle"))
        }
        if (actions.confirming || running != null) return respond(call, obj("status" to "busy"))
        acceptCall = false
        running = call
        runningTurn = turn
        update(mic)
        deadline(120_000)
        val started = turn
        val initial = input.toString()
        action = parent.launch {
            try {
                // Transcription can trail a tool call. Never borrow a later utterance or use generated arguments.
                if (call.name == DELEGATE && initial.isBlank()) delay(350)
                if (!permitted() || running !== call) return@launch
                val text =
                    if (started != turn) initial else input.toString().ifBlank { submittedText.ifBlank { initial } }
                val response = actions.run(call, text.trim())
                currentCoroutineContext().ensureActive()
                if (!permitted() || running !== call) return@launch
                running = null
                update(mic)
                report(call, response)
                if (capture == null && playback == null) deadline(45_000L)
            } catch (e: CancellationException) {
                if (running === call && !closed) close()
                throw e
            } catch (_: Exception) {
                close(TalkNotice.LIVE_CONNECTION)
            }
        }
    }

    private fun cancelAction(reply: Boolean) {
        val call = running ?: return
        running = null
        actions.stop()
        action?.cancel()
        update(mic)
        if (reply && call.id != carried) respond(call, obj("status" to "cancelled"))
    }

    private companion object {
        /** An answer is short: this long after its last words it is complete, and without any it was not heard. */
        const val ANSWER_PAUSE_MS = 700L
        const val ANSWER_WAIT_MS = 5_000L

        /** The longest request ([EndPointer]: 30 s), with the opening sound before it. */
        const val CAPTURE_MS = 32_000L

        /** How long a lost connection is tried again: long enough for a tunnel, not for a trip. */
        const val RESUME_MS = 45_000L

        /** Ends the person did not ask for and would not notice. */
        val BROKEN = setOf(TalkNotice.LIVE_CONNECTION, TalkNotice.LIVE_AUDIO, TalkNotice.LIVE_TIMED_OUT)
    }

    fun close(notice: TalkNotice? = null, problem: AudioProblem? = null) {
        if (simultaneous != null) return simultaneous.close(notice, problem)
        if (closed) return
        closed = true
        // The person's Stop ends their task too. A lost connection, a call, silence or a time limit only ends the talking.
        if (notice == null) cancelAction(false) else running = null
        scope.cancel()
        socket?.close()
        if (notice in BROKEN || problem != null) audio.failed()
        audio.close()
        capture = null
        queue?.cancel()
        ended(notice, problem)
    }
}
