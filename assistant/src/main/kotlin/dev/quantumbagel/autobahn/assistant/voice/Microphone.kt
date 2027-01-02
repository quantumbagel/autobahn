// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.voice

import dev.quantumbagel.autobahn.assistant.journal.Noted
import dev.quantumbagel.autobahn.assistant.metrics.AssistantMetrics
import dev.quantumbagel.autobahn.assistant.metrics.CancelCause
import dev.quantumbagel.autobahn.assistant.metrics.Counter
import kotlinx.coroutines.CancellationException
import dev.quantumbagel.autobahn.assistant.metrics.Histogram
import dev.quantumbagel.autobahn.core.Clock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** What the visible microphone indicator shows. */
enum class MicState {
    /** Not capturing. The only state after Stop, End, disconnect and reconnect. */
    OFF,

    /** Talk was pressed; waiting for the microphone permission and the capture to start. */
    REQUESTING,

    /** Capturing; no speech yet. */
    LISTENING,

    /** Capturing; speech is coming in. */
    HEARING_SPEECH,

    /** Capture closed; the assistant is working on the turn. */
    THINKING,

    /** The reply is playing. Capture is closed. */
    SPEAKING,

    /** A policy (a phone call, audio focus, a setting) forbids the microphone now. */
    MUTED_BY_POLICY,

    /** Capture failed or the permission is missing or was revoked. Talk tries again. */
    ERROR,
}

/** What the audio side reports. */
sealed interface AudioEvent {
    data object PermissionGranted : AudioEvent

    data object PermissionDenied : AudioEvent

    data object CaptureStarted : AudioEvent

    data object SpeechStarted : AudioEvent

    /** What the recognizer takes the words for so far. It may still change its mind. No generated toString: nobody keeps it. */
    class Hearing(val words: String) : AudioEvent

    /**
     * Whether nobody has made a sound for a moment ([now]), from a port that can tell. The capture goes on: people pause in the middle
     * of a sentence.
     */
    data class Quiet(val now: Boolean) : AudioEvent

    /** End of speech with the recognised words. [others] is what else it could have been, the likeliest first. */
    data class SpeechEnded(val transcript: String, val others: List<String> = emptyList()) : AudioEvent

    /** What [AudioPort.speak] was given has been heard up to its character [upTo], the end of a sentence. */
    data class Heard(val upTo: Int) : AudioEvent

    /** Nothing more of it is said. What was heard of it was told with [Heard] before. */
    data object PlaybackFinished : AudioEvent

    data class CaptureError(val reason: String) : AudioEvent

    data object PermissionLost : AudioEvent
}

/**
 * The microphone and speaker. The app implements it with the platform's audio APIs and posts [AudioEvent]s back to
 * [Microphone.onAudio] on the session's dispatcher.
 */
interface AudioPort {
    /** Whose microphone and speaker it uses now, and what recognizes the words, for the journal. */
    val way: String get() = ""

    /** Asks for the microphone permission (on the phone's screen); the answer arrives as an event. */
    fun requestPermission()

    fun openCapture()

    fun closeCapture()

    /** Asks the recogniser to finish the utterance now (Talk pressed while speaking). */
    fun finishUtterance()

    /** Says [text] sentence by sentence, and reports each one that was heard with [AudioEvent.Heard]. */
    fun speak(text: String, voice: String?)

    fun stopSpeaking()

    /**
     * The person wants to hear that work goes on, and nobody else took the sound from [startWaiting] in this request. False
     * while there is no such sound.
     */
    val fillsWaits: Boolean get() = false

    /** A quiet sound that repeats until [stopWaiting]: work goes on, and there is nothing to say yet. */
    fun startWaiting() = Unit

    fun stopWaiting() = Unit
}

/**
 * The microphone state machine, and the one source of the indicator's state. Capture opens only as a consequence of a
 * Talk press, or once by itself for the answer to a question that was just asked aloud because the person spoke ([listensFor]),
 * and always only while [captureAllowed] (the host's Talk surface is open and on screen): a permission answer is acted on
 * only in [MicState.REQUESTING], and a capture that starts after it was released is closed again at once. The ports
 * bind every asynchronous callback to the capture or reply it belongs to (a token) and drop it once that one was
 * closed; this machine additionally ignores any event that does not fit its state. Reconnecting does nothing; only a
 * new Talk does, because what was being said is gone then. Not thread-safe: drive it from one serialized dispatcher (the session's), and let the port deliver
 * events there too; a port that throws while being released cannot leave this machine thinking capture is closed
 * when it is open, because the flags are cleared first and every release step runs.
 */
class Microphone(
    private val audio: AudioPort,
    private val clock: Clock,
    private val metrics: AssistantMetrics,
    /** Where the wait for an answer is filled ([MicState.THINKING]); null: it is silent. */
    private val scope: CoroutineScope? = null,
) {
    private val mutable = MutableStateFlow(MicState.OFF)
    val state: StateFlow<MicState> = mutable.asStateFlow()

    private val hearingNow = MutableStateFlow<String?>(null)

    /** The words so far while the person speaks, to be shown. Null as soon as the microphone closes. */
    val hearing: StateFlow<String?> = hearingNow.asStateFlow()

    private val settledNow = MutableStateFlow(false)

    /**
     * The person seems to be done: [hearing] hasn't changed for a moment, and it is quiet where the port can tell. The microphone is
     * still open, and they may go on. Never while a waiting question is answered.
     */
    val settled: StateFlow<Boolean> = settledNow.asStateFlow()
    private var settling: Job? = null
    private var changedAtMs = 0L

    /** Null: this port doesn't say. */
    private var quiet: Boolean? = null

    /** Goes up with every capture that is asked for. */
    var captures: Long = 0
        private set

    /** True while this machine has asked the port to capture and not yet closed it. */
    var captureOpen: Boolean = false
        private set

    private var speaking = false
    private var talkAtMs = 0L

    /** Capture is for the answer to a waiting question, and the work that asked goes on waiting behind it. */
    private var answering = false

    /** What plays is a question of the work in progress, not its reply. */
    private var asking = false

    /** The work waits for the person's answer to a question. Until then nothing says that it goes on. */
    private var questionOpen = false

    /** The work in progress was asked for by voice, so the person listens for its answer. */
    private var spokenRequest = false
    private var company: Job? = null

    /** A short word that fills the wait plays, which isn't the reply. */
    private var filling = false

    /** The reply being said, or else the question of the work in progress, and how much of it was heard. */
    private var reply: String? = null
    private var asked: String? = null
    private var questionPlayback: CompletableDeferred<Boolean>? = null
    private var heard = 0

    /** How often in a row the microphone may have opened by itself, with this question, so that it opens for its answer. 0: it doesn't. */
    private var listensUpTo = 0

    /** How often it did since the person last pressed Talk, or since the work in progress asked something new. */
    private var openings = 0

    /** Ends the wait for an answer that doesn't come. */
    private var patience: Job? = null

    /** Ends a capture in which no new word comes any more. */
    private var wordless: Job? = null

    /** Ends what is being said when its end isn't reported: a speech engine can go away in the middle of a sentence. */
    private var playing: Job? = null

    /** The state after a capture ends without words, or with an answer. */
    private val resting: MicState get() = if (answering) MicState.THINKING else MicState.OFF

    /** What the recognizer took the words for as they came, and when, for the journal. Empty while that is off. */
    private val partials = ArrayList<Map<String, Any?>>()

    /**
     * Whether capture may open now: the host's Talk surface, which shows this machine's [state], is open and on screen.
     * Read at every step that could open the microphone (Talk, a permission answer, a capture start). The default
     * suits a host without such a surface.
     */
    var captureAllowed: () -> Boolean = { true }

    /** The last capture was opened by a question, not by a press. */
    var openedByQuestion: Boolean = false
        private set

    /** Clock time of the last end of speech, for the end-of-speech-to-reply metric. */
    var speechEndedAtMs: Long? = null
        private set

    /** Called with a finished utterance, the recognizer's first choice first; the session turns it into a speech turn. */
    var onUtterance: (List<String>) -> Unit = {}

    /**
     * Called with the words once they are [settled], and with null when they turn out not to be all, or the capture ends without a request.
     * They aren't final: nothing may be done, said or kept because of them. [onUtterance] comes for the same words later.
     */
    var onSettled: (String?) -> Unit = {}

    /** Called when a reply ended early, whoever ended it, with the reply and how many of its characters were heard. */
    var onCutShort: (reply: String, heard: Int) -> Unit = { _, _ -> }

    /** The voice for the short words that fill a wait. */
    var voice: () -> String? = { null }

    /** Called with the words of an utterance that answers a waiting question ([talkForAnswer]); blank when none were heard. */
    var onAnswer: (String) -> Unit = {}

    /** Called when a press or an event interrupts the work in progress; the session cancels the task. */
    var onInterrupt: (CancelCause) -> Unit = {}

    /** Talk (rail or steering wheel): starts listening, ends the utterance, or barges in. False when refused. */
    fun talk(): Boolean {
        if (pressedForAnswer()) return true
        // No question waits, so what is said now is a request.
        answering = false
        val opens = state.value in setOf(MicState.OFF, MicState.ERROR, MicState.THINKING, MicState.SPEAKING)
        if (opens && !captureAllowed()) return false
        when (state.value) {
            MicState.MUTED_BY_POLICY -> return false
            MicState.OFF, MicState.ERROR -> startRequest()
            MicState.REQUESTING -> release(MicState.OFF)
            MicState.LISTENING -> release(MicState.OFF)
            MicState.HEARING_SPEECH -> audio.finishUtterance()
            MicState.THINKING -> {
                onInterrupt(CancelCause.TALK_BARGE_IN)
                startRequest()
            }

            MicState.SPEAKING -> {
                stopSpeaking()
                onInterrupt(CancelCause.TALK_BARGE_IN)
                startRequest()
            }
        }
        return true
    }

    /**
     * Talk while a question waits: listens for its answer, or ends that. The work that asked is not interrupted, and
     * the microphone opens at once, also while the question is still being said. False when refused.
     */
    fun talkForAnswer(): Boolean {
        if (pressedForAnswer()) return true
        when (state.value) {
            MicState.MUTED_BY_POLICY -> return false
            MicState.REQUESTING, MicState.LISTENING -> release(resting)
            MicState.HEARING_SPEECH -> audio.finishUtterance()
            MicState.OFF, MicState.ERROR, MicState.THINKING, MicState.SPEAKING -> {
                if (!captureAllowed()) return false
                stopSpeaking()
                answering = true
                startRequest()
            }
        }
        return true
    }

    /** The person reached for the button to answer, and the microphone was a moment faster: this must not close it again. */
    private fun pressedForAnswer(): Boolean {
        val meant = openedByQuestion && (state.value == MicState.REQUESTING || state.value == MicState.LISTENING) &&
                clock.nowMillis() - talkAtMs < SAME_MOMENT_MS
        if (meant) {
            openedByQuestion = false
            openings = 0
            patience?.cancel()
        }
        return meant
    }

    /**
     * Says a question of the work in progress aloud, and listens for its answer once it was heard. Afterwards the work is waiting,
     * as before. [again]: the answer wasn't understood. That opens the microphone once more, or people talking nearby would keep
     * the question going. [listens] is false for what only tells the person something: a press of Talk is their way to stop it.
     * The returned value belongs to this question alone. It is true only after playback of the entire question.
     */
    fun ask(text: String, voice: String?, again: Boolean = false, listens: Boolean = true): Deferred<Boolean>? {
        if (state.value != MicState.THINKING || !captureAllowed()) return null
        val playback = CompletableDeferred<Boolean>()
        questionPlayback = playback
        questionOpen = true
        if (!again) openings = 0
        listensUpTo = if (listens) MOST_FOR_A_QUESTION else 0
        move(MicState.SPEAKING)
        speaking = true
        asking = true
        asked = text
        heard = 0
        noteSpeaking("question", text)
        say(text, voice)
        return playback
    }

    /** Stop asking and listening. If the question is still [waiting], keep the work sounds quiet as well. */
    fun answered(waiting: Boolean = false) {
        questionOpen = waiting
        if (waiting) endCompany()
        if (asking && state.value == MicState.SPEAKING) {
            stopSpeaking()
            move(MicState.THINKING)
        } else if (answering) {
            if (state.value != MicState.THINKING) release(MicState.THINKING)
            answering = false
        }
        // Also after an answer by touch, once the question had been read out.
        if (state.value == MicState.THINKING) move(MicState.THINKING)
    }

    fun onAudio(event: AudioEvent) {
        note(event)
        when (event) {
            AudioEvent.PermissionGranted -> if (state.value == MicState.REQUESTING) {
                if (captureAllowed()) {
                    audio.openCapture()
                    captureOpen = true
                } else {
                    release(resting)
                }
            }

            AudioEvent.PermissionDenied -> if (state.value == MicState.REQUESTING) release(MicState.ERROR)
            AudioEvent.CaptureStarted -> when {
                // A capture that starts after it was released is closed again at once.
                !captureOpen -> audio.closeCapture()
                !captureAllowed() -> release(resting)
                state.value == MicState.REQUESTING -> {
                    metrics.record(Histogram.TALK_TO_MIC_MS, clock.nowMillis() - talkAtMs)
                    move(MicState.LISTENING)
                }
            }

            AudioEvent.SpeechStarted -> if (state.value == MicState.LISTENING) move(MicState.HEARING_SPEECH)
            is AudioEvent.Hearing -> if (capturing(state.value) && event.words.isNotBlank()) hears(event.words)
            // It can come before the recognizer says that it is ready.
            is AudioEvent.Quiet -> if (captureOpen) {
                quiet = event.now
                settle()
            }

            is AudioEvent.SpeechEnded -> if (capturing(state.value)) {
                closeCapture()
                // What becomes of the words is up to the request that they start now.
                if (!answering && event.transcript.isNotBlank()) settledNow.value = false
                if (answering) {
                    // Also without words, so that whoever answered hears that the question still waits.
                    move(MicState.THINKING)
                    onAnswer(event.transcript)
                } else if (event.transcript.isBlank()) {
                    move(resting)
                } else {
                    speechEndedAtMs = clock.nowMillis()
                    spokenRequest = true
                    questionOpen = false
                    move(MicState.THINKING)
                    onUtterance(listOf(event.transcript) + event.others)
                }
            }

            is AudioEvent.Heard -> if (reply != null || asked != null) heard = maxOf(heard, event.upTo)

            AudioEvent.PlaybackFinished -> if (state.value == MicState.SPEAKING) {
                val forWork = asking
                val listens = listensFor(reply ?: asked)
                speaking = false
                asking = false
                replyOver("the_sound_ended", finished = true)
                if (listens) {
                    openings++
                    answering = forWork
                    startRequest(byQuestion = true)
                } else move(if (forWork) MicState.THINKING else MicState.OFF)
            } else filling = false

            is AudioEvent.CaptureError -> release(MicState.ERROR)
            AudioEvent.PermissionLost -> {
                val wasCapturing = captureOpen
                release(MicState.ERROR)
                if (wasCapturing) onInterrupt(CancelCause.PERMISSION_LOST)
            }
        }
    }

    private fun hears(words: String) {
        val more = !SameWords.same(words, hearingNow.value.orEmpty())
        hearingNow.value = words
        if (!more) return
        unsettle()
        changedAtMs = clock.nowMillis()
        settle()
        endWithout(WORDLESS_MS)
    }

    /**
     * Ends the request unless something new is heard within [ms]. A recognizer ends at a pause by itself. This is for one that waits for
     * sound which has stopped, or takes noise for speech.
     */
    private fun endWithout(ms: Long) {
        wordless?.cancel()
        wordless = scope?.launch {
            delay(ms)
            audio.finishUtterance()
        }
    }

    /** Waits until the words have stood still for long enough, which is longer where nothing but the words tells that somebody is done. */
    private fun settle() {
        settling?.cancel()
        val words = hearingNow.value
        if (words == null || answering || settledNow.value || quiet == false) return
        settling = scope?.launch {
            delay((if (quiet == true) STILL_MS else STILL_UNHEARD_MS) - (clock.nowMillis() - changedAtMs))
            settledNow.value = true
            onSettled(words)
        }
    }

    private fun unsettle() {
        settling?.cancel()
        settling = null
        if (settledNow.value) {
            settledNow.value = false
            onSettled(null)
        }
    }

    private fun note(event: AudioEvent) {
        val journal = metrics.journal
        if (!journal.on) return
        val at = clock.nowMillis() - talkAtMs
        when (event) {
            is AudioEvent.Hearing -> if (capturing(state.value)) partials += mapOf("at_ms" to at, "words" to event.words)
            is AudioEvent.SpeechEnded -> if (capturing(state.value)) heardOver(event.transcript, event.others)
            is AudioEvent.Heard -> (reply ?: asked)?.let { said ->
                val upTo = event.upTo.coerceIn(heard, said.length)
                journal.note(Noted.SAID) { mapOf("heard" to upTo, "of" to said.length, "text" to said.substring(heard, upTo).trim()) }
            }

            is AudioEvent.CaptureError -> journal.note(Noted.MIC) { mapOf("state" to state.value, "way" to audio.way, "problem" to event.reason) }
            AudioEvent.PermissionDenied, AudioEvent.PermissionLost ->
                journal.note(Noted.MIC) { mapOf("state" to state.value, "way" to audio.way, "problem" to "no permission for the microphone") }

            else -> Unit
        }
    }

    /** One line for the whole utterance: what its words are about can show in the last one only. Null [words]: it was broken off. */
    private fun heardOver(words: String?, others: List<String> = emptyList()) {
        metrics.journal.note(Noted.HEARD) {
            mapOf(
                "way" to audio.way, "mode" to if (answering) "answer" else "request", "words" to words, "others" to others.ifEmpty { null },
                "broken_off" to (words == null).takeIf { it }, "partials" to partials.toList().ifEmpty { null }, "took_ms" to clock.nowMillis() - talkAtMs,
            )
        }
        partials.clear()
    }

    /** [how]: a reply, a question, a word that fills the wait, or only shown. */
    private fun noteSpeaking(how: String, text: String) = metrics.journal.note(Noted.SPEAKS) { mapOf("how" to how, "way" to audio.way, "text" to text) }

    /** A typed turn or the session started thinking about something. Capture is not touched. */
    fun thinking() {
        spokenRequest = false
        answering = false
        endCompany()
        if (state.value == MicState.SPEAKING) stopSpeaking()
        if (state.value == MicState.OFF || state.value == MicState.SPEAKING) move(MicState.THINKING)
    }

    /**
     * The reply is ready. Speaks it if the turn came from speech, otherwise goes back to off. [asks]: it asks the person something,
     * so the microphone opens for the answer once all of it was heard. What they say then is a new request.
     */
    fun reply(text: String, voice: String?, speak: Boolean, asks: Boolean = false) {
        if (state.value != MicState.THINKING) return
        questionOpen = false
        listensUpTo = if (asks) MOST_IN_A_ROW else 0
        if (speak && text.isNotBlank()) {
            move(MicState.SPEAKING)
            speaking = true
            reply = text
            heard = 0
            noteSpeaking("reply", text)
            say(text, voice)
        } else {
            if (text.isNotBlank()) noteSpeaking("only_shown", text)
            move(MicState.OFF)
        }
    }

    private fun say(text: String, voice: String?) {
        playing?.cancel()
        playing = scope?.launch {
            delay(SAID_MS + SAID_MS_PER_CHARACTER * text.length)
            val forWork = asking
            guarded { stopSpeaking() }
            move(if (forWork) MicState.THINKING else MicState.OFF)
        }
        try {
            audio.speak(text, voice)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            metrics.journal.failed("speech", e)
            val forWork = asking
            guarded { stopSpeaking() }
            move(if (forWork) MicState.THINKING else MicState.OFF)
        }
    }

    /** New input interrupts a reply that is playing. */
    fun interruptReply() {
        if (state.value == MicState.SPEAKING) {
            stopSpeaking()
            move(MicState.OFF)
        }
    }

    /** Stop and End: release everything. The state is off unless a policy mute applies. */
    fun stop() = release(if (state.value == MicState.MUTED_BY_POLICY) MicState.MUTED_BY_POLICY else MicState.OFF)

    /** The car link dropped: release everything. Nothing reopens by itself after a reconnect. */
    fun disconnect() = stop()

    /** The car link is back. Deliberately does nothing to the microphone. */
    fun reconnect() = Unit

    /**
     * The Talk surface went off screen (rotation, the app sent to the background, the car showing its own screen):
     * a pending request or an open capture is dropped, so the microphone is never open without its indicator in view.
     * A turn that is already being worked on, and its spoken reply, are left alone; nothing reopens by itself.
     */
    fun releaseCapture() {
        if (state.value == MicState.REQUESTING || capturing(state.value)) release(resting)
    }

    fun setPolicyMuted(muted: Boolean) {
        if (muted) {
            val wasActive = state.value != MicState.OFF && state.value != MicState.ERROR
            release(MicState.MUTED_BY_POLICY)
            if (wasActive) onInterrupt(CancelCause.STOP)
        } else if (state.value == MicState.MUTED_BY_POLICY) {
            move(MicState.OFF)
        }
    }

    private fun capturing(s: MicState) = s == MicState.LISTENING || s == MicState.HEARING_SPEECH

    /** [question] was heard to its end, and nothing speaks against listening for the answer now. */
    private fun listensFor(question: String?): Boolean = question != null && openings < listensUpTo &&
            heard >= question.trimEnd().length && captureAllowed()

    private fun move(to: MicState) {
        val was = mutable.value
        if (to != was) metrics.journal.note(Noted.MIC) {
            mapOf("state" to to, "was" to was, "way" to audio.way, "by_question" to openedByQuestion.takeIf { it && to == MicState.REQUESTING })
        }
        mutable.value = to
        patience?.cancel()
        patience = if (to == MicState.LISTENING && openedByQuestion) scope?.launch {
            delay(ANSWER_MS)
            release(resting)
        } else null
        if (to == MicState.LISTENING) endWithout(SILENT_START_MS)
        else if (to == MicState.HEARING_SPEECH && hearingNow.value == null) endWithout(UNTOLD_MS)
        if (!capturing(to)) {
            wordless?.cancel()
            unsettle()
            quiet = null
            hearingNow.value = null
        }
        if (to != MicState.THINKING) endCompany()
        else if (spokenRequest && !questionOpen && company == null) company = scope?.launch { fillTheWait() }
    }

    /**
     * Give every spoken request the same quiet cue. Operating an app can finish in a second or two.
     * Only speak when the person has actually been waiting.
     */
    private suspend fun fillTheWait() {
        delay(SILENT_MS)
        if (!audio.fillsWaits) return
        audio.startWaiting()
        delay(SOUND_MS)
        audio.stopWaiting()
        while (audio.fillsWaits) {
            filling = true
            noteSpeaking("filler", STILL_WORKING)
            audio.speak(STILL_WORKING, voice())
            delay(WORD_EVERY_MS)
        }
    }

    private fun endCompany() {
        val going = company ?: return
        company = null
        going.cancel()
        try {
            audio.stopWaiting()
        } finally {
            if (filling) {
                filling = false
                audio.stopSpeaking()
            }
        }
    }

    private fun startRequest(byQuestion: Boolean = false) {
        openedByQuestion = byQuestion
        captures++
        if (!byQuestion) openings = 0
        talkAtMs = clock.nowMillis()
        move(MicState.REQUESTING)
        audio.requestPermission()
    }

    /**
     * Runs to completion whatever the port does: each step is guarded (a failing step is counted as
     * [Counter.AUDIO_RELEASE_FAILURES] and the next one still runs), the machine's own flags are cleared before the port
     * is called, and the microphone-closed guarantee is checked at the end.
     */
    private fun release(to: MicState) {
        // A request still waiting for its permission answer is abandoned too, so the port drops that answer.
        val requested = state.value == MicState.REQUESTING
        if (partials.isNotEmpty()) heardOver(null)
        guarded { closeCapture(abandonRequest = requested) }
        guarded { stopSpeaking() }
        guarded { endCompany() }
        // An answer that couldn't be heard can still be given by touch, and the work goes on then.
        if (to != MicState.THINKING && to != MicState.ERROR) answering = false
        move(to)
        check(!captureOpen && !speaking) { "the microphone must be closed after a release" }
    }

    private inline fun guarded(step: () -> Unit) {
        try {
            step()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            metrics.count(Counter.AUDIO_RELEASE_FAILURES)
        }
    }

    private fun closeCapture(abandonRequest: Boolean = false) {
        if (captureOpen || abandonRequest) {
            captureOpen = false
            audio.closeCapture()
        }
    }

    private fun stopSpeaking() {
        asking = false
        if (speaking) {
            speaking = false
            try {
                audio.stopSpeaking()
            } finally {
                replyOver("stopped")
            }
        }
    }

    /** [why] is for the journal, where not all of it was heard. */
    private fun replyOver(why: String, finished: Boolean = false) {
        playing?.cancel()
        playing = null
        (reply ?: asked)?.let { if (heard < it.trimEnd().length) metrics.journal.note(Noted.CUT) { mapOf("how" to if (reply != null) "reply" else "question", "why" to why, "heard" to heard, "of" to it.length) } }
        val playback = questionPlayback
        questionPlayback = null
        val question = asked
        asked = null
        playback?.complete(finished && question != null && heard >= question.trimEnd().length && captureAllowed())
        val said = reply ?: return
        reply = null
        if (heard < said.trimEnd().length) onCutShort(said, heard)
    }

    companion object {
        const val SILENT_MS: Long = 1_500

        /** Words that stood still for this long, in silence, may be all. The recognizer's last word comes a little after the sound of it. */
        const val STILL_MS: Long = 300

        /** The same where the port can't tell silence. Recognizers hold a word back for up to 0.4 s in the middle of a sentence. */
        const val STILL_UNHEARD_MS: Long = 700
        const val SOUND_MS: Long = 9_000
        const val WORD_EVERY_MS: Long = 30_000

        /** After the last new word the request is over, whatever the recognizer waits for. Nobody looks for a word for so long. */
        const val WORDLESS_MS: Long = 8_000

        /** The same where nobody has begun to speak. Longer than a recognizer waits by itself, and than the car's own clock. */
        const val SILENT_START_MS: Long = 12_000

        /** The same where somebody speaks and the recognizer tells no words until it has all of them. */
        const val UNTOLD_MS: Long = 20_000

        /** Opened by a question, the microphone closes again when nobody has begun to speak by then. */
        const val ANSWER_MS: Long = 8_000

        /** What is said may take this long and no longer. Enough for a slow voice, and for a car that plays late. */
        const val SAID_MS: Long = 15_000
        const val SAID_MS_PER_CHARACTER: Long = 300

        /** A press this soon after that was meant to open it. */
        const val SAME_MOMENT_MS: Long = 1_500

        /** A question of the work in progress, and once more if its answer wasn't understood. */
        internal const val MOST_FOR_A_QUESTION = 2

        /** Replies that ask something, one after the other. After that the conversation waits for a press: it may be with the radio. */
        internal const val MOST_IN_A_ROW = 4
        internal const val STILL_WORKING = "Still working on it."
    }
}
