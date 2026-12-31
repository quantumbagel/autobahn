// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ui

import dev.quantumbagel.autobahn.assistant.android.audio.ManagedAudioPort
import dev.quantumbagel.autobahn.assistant.day.Day
import dev.quantumbagel.autobahn.assistant.provider.InputMode
import dev.quantumbagel.autobahn.assistant.select.ReferenceResolver
import dev.quantumbagel.autobahn.assistant.select.SelectOutcome
import dev.quantumbagel.autobahn.assistant.session.AssistantSession
import dev.quantumbagel.autobahn.assistant.session.Subscription
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.tool.Card
import dev.quantumbagel.autobahn.assistant.tool.WhatToSay
import dev.quantumbagel.autobahn.assistant.tools.AppActionTool
import dev.quantumbagel.autobahn.assistant.tools.REMINDERS
import dev.quantumbagel.autobahn.assistant.tools.TIMERS
import dev.quantumbagel.autobahn.assistant.tools.remindersCard
import dev.quantumbagel.autobahn.assistant.tools.timersCard
import dev.quantumbagel.autobahn.assistant.voice.MicState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch

/**
 * The Talk surface's state holder for a live session: one [state] out, [TalkIntent]s in. It owns no assistant logic:
 * speech and typed text both go to [AssistantSession]; taps go to its tap API; confirmations go through
 * [confirmations]. Confine to the session's dispatcher, as the session itself.
 */
class TalkController(
    private val session: AssistantSession,
    private val confirmations: UiConfirmationPort,
    private val audio: ManagedAudioPort?,
    private val scope: CoroutineScope,
    initial: TalkUiState = TalkUiState(availability = TalkAvailability.READY),
    private val available: () -> TalkAvailability = { TalkAvailability.READY },
    private val day: Day? = null,
    private val firstTime: () -> Boolean = { false },
) {
    private val mutable = MutableStateFlow(initial)
    val state: StateFlow<TalkUiState> = mutable.asStateFlow()
    private val watchers = ArrayList<Job>()
    private val subscriptions = ArrayList<Subscription>()

    /** The microphone as last seen here, and the next entry's id then: a capture that ends without words adds none. */
    private var lastMic = MicState.OFF
    private var idAtListening = 0L

    /** The person, or something they did, ended this capture: that nothing was heard is no news. */
    private var released = false

    /** [state] with the microphone as it is at this moment, which [state] by itself hears of a little later. */
    internal fun settled(): TalkUiState =
        mutable.updateAndGet { it.copy(mic = session.mic?.state?.value ?: it.mic) }

    init {
        // Added listeners, so the session's single onTurn / onReplyText slots stay free for the app.
        // Streamed text is batched: one state update per [FLUSH_MS] at most, not a copy of the list per token.
        subscriptions += session.addReplyTextListener { delta ->
            pendingText += delta
            if (flush == null) flush = scope.launch {
                delay(FLUSH_MS)
                flushText()
            }
        }
        subscriptions += session.addTurnListener { outcome ->
            flushText()
            mutable.update { TalkReducer.turnFinished(it, outcome, session.selection.selected) }
            renewDay()
            refreshRun()
        }
        // An app-control run is shown while it lasts (the controlled app may be in front, hiding Autobahn).
        subscriptions += session.addToolListener { refreshRun() }
        // Every spoken turn (the microphone's or a submitted UserInput.Speech); typed turns are added in send().
        subscriptions += session.addTranscriptListener { text ->
            mutable.update { TalkReducer.youSaid(it, text, InputMode.SPEECH) }
        }
        watchers += scope.launch {
            session.recordedSteps.collect { steps -> mutable.update { it.copy(recordedSteps = steps) } }
        }
        // Timers and reminders also end by themselves, and are put off in their own window.
        day?.let { day -> watchers += scope.launch { day.book.state.collect { renewDay() } } }
        session.mic?.let { mic ->
            watchers += scope.launch { mic.hearing.collect { words -> mutable.update { it.copy(hearing = words) } } }
            watchers += scope.launch { mic.settled.collect { settled -> mutable.update { it.copy(settled = settled) } } }
            // The indicator is the microphone machine's own state. The problem is read from the port in use at each
            // change, so a problem of the car's route (which the phone's flow below never carries) is shown too.
            watchers += scope.launch {
                mic.state.collect { m ->
                    val silent = nothingHeard(m)
                    // The recognizer in use can change (an on-device one without the language falls back): restate it.
                    mutable.update {
                        it.copy(
                            mic = m,
                            micProblem = audio?.problem?.value ?: it.micProblem,
                            recognition = audio?.recognition ?: it.recognition,
                            notice = when {
                                silent -> TalkNotice.NOTHING_HEARD
                                m == MicState.REQUESTING || m == MicState.MUTED_BY_POLICY -> it.notice?.takeUnless { n -> n.passing }
                                else -> it.notice
                            },
                        )
                    }
                }
            }
        }
        audio?.let { a ->
            watchers += scope.launch {
                a.problem.collect { p ->
                    mutable.update {
                        it.copy(
                            micProblem = p,
                            recognition = a.recognition
                        )
                    }
                }
            }
        }
    }

    private fun renewDay() {
        val day = day ?: return
        val shown = mutable.value.entries.mapNotNull { (it as? ConversationEntry.Shown)?.shown?.card?.about }
        if (TIMERS in shown) mutable.update { TalkReducer.renewed(it, day.timersCard()) }
        if (REMINDERS in shown) mutable.update { s ->
            // The one the card is about keeps its place, so that nothing moves under a finger.
            val card = s.entries.mapNotNull { (it as? ConversationEntry.Shown)?.shown?.card }.last { it.about == REMINDERS }
            TalkReducer.renewed(s, day.remindersCard((card.shape as? Card.Rows)?.rows?.first()?.id))
        }
    }

    /** Whether the capture that [m] ends was left alone and still heard no words. */
    private fun nothingHeard(m: MicState): Boolean {
        val before = lastMic
        lastMic = m
        if (m == MicState.REQUESTING || m == MicState.LISTENING) {
            released = false
            idAtListening = mutable.value.nextId
        }
        val s = mutable.value
        // Nobody has to answer a question: nothing more is said about it then.
        return m == MicState.OFF && (before == MicState.LISTENING || before == MicState.HEARING_SPEECH) && !released &&
                session.mic?.openedByQuestion != true && !s.busy && s.confirmation == null && s.nextId == idAtListening
    }

    /**
     * The availability changed (provider configured or removed). Without a ready provider
     * the surface shows no microphone indicator, so nothing may be listening or working: that is a Stop.
     */
    fun refresh() {
        val availability = available()
        val micActive = session.mic?.state?.value.let { it != null && it !in IDLE }
        if (availability != TalkAvailability.READY && (session.busy || micActive)) {
            session.stop()
            mutable.update { TalkReducer.stopped(it) }
        }
        mutable.update {
            it.copy(
                availability = availability,
                recognition = audio?.recognition ?: it.recognition
            )
        }
    }

    fun confirmationChanged(c: dev.quantumbagel.autobahn.assistant.android.ui.ConfirmationUi?) =
        mutable.update { TalkReducer.confirmation(it, c) }

    fun onIntent(intent: TalkIntent) {
        val ready = available() == TalkAvailability.READY
        // A queued send, choice or result tap must not replace the action or change its target mid-question.
        // Talk is no replacement: while a question waits it listens for the answer.
        if (session.pendingConfirmations > 0 && (intent is TalkIntent.Send || intent is TalkIntent.Pick ||
                    intent is TalkIntent.TapResult || intent is TalkIntent.Press)
        ) {
            mutable.update { it.copy(notice = TalkNotice.CONFIRMATION_PENDING) }
            return
        }
        when (intent) {
            // Talk while something is being said finishes it, and that can still turn out to be nothing.
            TalkIntent.Talk -> released = session.mic?.state?.value != MicState.HEARING_SPEECH
            TalkIntent.Stop, TalkIntent.Close, TalkIntent.Rest, TalkIntent.End, is TalkIntent.Send, is TalkIntent.Pick,
            is TalkIntent.Press -> released = true
            else -> Unit
        }
        if ((intent == TalkIntent.Close || intent == TalkIntent.Rest) && session.leaveQuestion()) return
        when (intent) {
            TalkIntent.Talk, TalkIntent.Reword -> {
                confirmations.seen()
                suggest()
                when {
                    !ready -> needsSetup()
                    !(if (intent == TalkIntent.Talk) session.talk() else session.reword()) && session.pendingConfirmations > 0 ->
                        mutable.update { it.copy(notice = TalkNotice.CONFIRMATION_PENDING) }
                }
            }

            TalkIntent.Stop, TalkIntent.Close, TalkIntent.Rest -> {
                confirmations.decline()
                if (intent == TalkIntent.Rest) session.rest() else session.stop()
                mutable.update { TalkReducer.stopped(it) }
                refreshRun()
            }

            // A question being said is not a reply: No, Stop or an answer ends that.
            TalkIntent.Silence -> if (session.pendingConfirmations == 0) session.mic?.interruptReply()

            TalkIntent.End -> {
                flush?.cancel()
                flush = null
                pendingText.clear()
                confirmations.decline()
                session.end()
                mutable.update { TalkReducer.ended(it) }
                refreshRun()
                suggest()
            }

            is TalkIntent.Send -> send(intent.text, ready, aloud = intent.aloud)
            is TalkIntent.Write -> {
                mutable.update { it.copy(write = intent.text) }
                suggest()
            }

            TalkIntent.Written -> mutable.update { it.copy(write = null) }
            is TalkIntent.TapResult -> tap(intent.resultId, intent.itemId)
            is TalkIntent.Answer -> confirmations.answer(intent.confirmationId, intent.approved, intent.text)
            is TalkIntent.Hold -> confirmations.hold(intent.confirmationId)
            is TalkIntent.Edit -> confirmations.typed(intent.confirmationId, intent.text)
            is TalkIntent.Press -> if (!ready) needsSetup() else {
                mutable.update { TalkReducer.youSaid(it, intent.action.label, InputMode.TYPED) }
                session.startTurn(UserInput.Pressed(intent.action))
            }
            is TalkIntent.Pick -> {
                val found = session.selection.findItem(intent.candidate.ref)
                val asked = mutable.value.clarification
                if (found != null) tap(found.first.resultId, found.second.id)
                val place = if (asked?.onPhone != true) -1 else found?.let { (set, item) -> set.items.indexOf(item) }
                    ?: asked.candidates.indexOf(intent.candidate)
                send(intent.candidate.label, ready, if (place < 0) intent.candidate.label else ReferenceResolver.wordsFor(place))
            }

            TalkIntent.DismissNotice -> mutable.update { it.copy(notice = null) }
        }
    }

    /** The Talk surface went off screen. A question stays, and is there again when somebody looks. */
    fun hidden() {
        released = true
    }

    private val pendingText = ArrayList<String>()
    private var flush: Job? = null

    private fun flushText() {
        flush?.cancel()
        flush = null
        if (pendingText.isEmpty()) return
        val text = pendingText.joinToString("")
        pendingText.clear()
        mutable.update { TalkReducer.replyDelta(it, text) }
    }

    fun close() {
        flush?.cancel()
        watchers.forEach { it.cancel() }
        subscriptions.forEach { it.close() }
        subscriptions.clear()
    }

    internal companion object {
        val IDLE = setOf(MicState.OFF, MicState.ERROR, MicState.MUTED_BY_POLICY)

        /** Streamed reply text reaches the screen at most this often. */
        private const val FLUSH_MS = 50L
        private const val MOST_EXAMPLES = 4
    }

    private val appRun = session.registry["app_action"] as? AppActionTool

    /** The app the active run operates, by its name on the screen; null when none runs. */
    private fun refreshRun() {
        val binding = appRun?.activeBinding
        val name = binding?.let { b ->
            session.dashboard?.let { d -> d.editor.live.layout.content(b.pane)?.let(d::label) } ?: b.packageName
        }
        mutable.update { it.copy(controlling = name) }
    }

    private fun needsSetup() = mutable.update { it.copy(notice = TalkNotice.NEEDS_PROVIDER) }

    /** [said] is what the session gets, and with it the provider, where that isn't what the person sees of it. */
    private fun send(text: String, ready: Boolean, said: String = text, aloud: Boolean = false) {
        val t = text.trim()
        if (t.isEmpty()) return
        if (!ready) return needsSetup()
        // A second press before the first one's question is up would replace that turn, and the recording it took with it.
        val last = mutable.value.entries.lastOrNull() as? ConversationEntry.You
        if (t == FINISH_RECORDING && mutable.value.busy && last?.text == t) return
        mutable.update { TalkReducer.youSaid(it, t, InputMode.TYPED) }
        // Started like a voice turn: a Stop, End or Close that comes before it runs drops it.
        session.startTurn(UserInput.Typed(said.trim(), aloud))
    }

    /** What can be said now, while nothing was: it can be another thing each time Talk opens. */
    private fun suggest() {
        if (mutable.value.entries.isNotEmpty()) return
        scope.launch {
            val now = WhatToSay.now(session.registry.all, MOST_EXAMPLES)
            mutable.update { it.copy(examples = now, firstTime = firstTime()) }
        }
    }

    private fun tap(resultId: String, itemId: String) {
        when (session.tapResult(resultId, itemId)) {
            is SelectOutcome.Selected -> mutable.update {
                TalkReducer.select(it, session.selection.selected).copy(notice = null)
            }

            is SelectOutcome.Refused -> mutable.update { it.copy(notice = TalkNotice.SELECTION_REFUSED) }
        }
    }
}
