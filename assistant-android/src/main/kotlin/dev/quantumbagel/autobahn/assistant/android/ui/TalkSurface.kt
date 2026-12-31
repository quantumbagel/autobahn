// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.assistant.android.R
import dev.quantumbagel.autobahn.assistant.android.audio.AudioProblem
import dev.quantumbagel.autobahn.assistant.android.audio.RecognitionMode
import dev.quantumbagel.autobahn.assistant.port.NavigationShown
import dev.quantumbagel.autobahn.assistant.provider.FailureKind
import dev.quantumbagel.autobahn.assistant.provider.InputMode
import dev.quantumbagel.autobahn.assistant.session.TurnFailure
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import dev.quantumbagel.autobahn.assistant.tool.Card
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.voice.MicState

// The Talk surfaces: state in, intents out, no Activity. TalkSurface for the phone; CompactTalkSurface for the car.
// Both are what stands in a card the host lets out of its edge, as big as they are; neither paints a background of its own.

// ------------------------------------------------------------------------------------------- what the controls do

/** What a press on the microphone's button does now. Stop exists only while there is something to stop. */
enum class TalkButton {
    /** Nothing in progress: start listening. */
    TALK,

    /** The microphone is open or opening: stop listening (what was heard so far is sent, as with the rail's Talk). */
    STOP_LISTENING,

    /** Only a finished reply is being said: end that and nothing else, so a recording is kept. */
    STOP_SPEAKING,

    /** Thinking, operating an app or waiting for an answer: stop it, keep the conversation. */
    STOP,
}

/** The microphone delivers sound now, so nothing may be announced into it. */
private fun capturing(m: MicState) = m == MicState.LISTENING || m == MicState.HEARING_SPEECH

private fun listening(m: MicState) = m == MicState.REQUESTING || capturing(m)

/** The round button for [s]. Pure, so the rule is tested on the JVM. */
fun talkButton(s: TalkUiState): TalkButton = when {
    s.confirmation != null -> TalkButton.STOP
    listening(s.mic) -> TalkButton.STOP_LISTENING
    s.mic == MicState.SPEAKING && !s.busy && s.controlling == null -> TalkButton.STOP_SPEAKING
    s.busy || s.mic == MicState.THINKING || s.mic == MicState.SPEAKING || s.controlling != null -> TalkButton.STOP

    else -> TalkButton.TALK
}

/**
 * The intent of a press on the round button. Stop listening is Talk, as on the rail and the steering wheel: the
 * microphone machine closes a capture that heard nothing and finishes an utterance that has started.
 */
fun TalkButton.intent(): TalkIntent = when (this) {
    TalkButton.TALK, TalkButton.STOP_LISTENING -> TalkIntent.Talk
    TalkButton.STOP_SPEAKING -> TalkIntent.Silence
    TalkButton.STOP -> TalkIntent.Stop
}

/** A paused microphone can't be opened by a press; whatever runs can still be stopped. */
internal fun canPress(s: TalkUiState): Boolean = talkButton(s) != TalkButton.TALK || s.mic != MicState.MUTED_BY_POLICY

/**
 * "Start over" (End) is offered only when there is a conversation to forget and nothing is in progress, a recording
 * included: that is given up with its own button.
 */
fun canStartOver(s: TalkUiState): Boolean = s.availability == TalkAvailability.READY && s.entries.isNotEmpty() &&
        talkButton(s) == TalkButton.TALK && s.recordedSteps == null

/** A separate, deliberate Talk press, never a change to the meaning of Stop. */
internal fun canInterruptReply(s: TalkUiState): Boolean = s.availability == TalkAvailability.READY &&
        s.confirmation == null && s.controlling == null && s.mic == MicState.SPEAKING

/** The microphone beside Stop, or null: to answer a question by voice, or to speak over a reply. */
internal fun secondaryButton(s: TalkUiState): TalkButton? = when {
    s.availability != TalkAvailability.READY -> null
    // A waiting question can be answered by voice; Stop, in the middle, declines it.
    s.confirmation != null -> when {
        listening(s.mic) -> TalkButton.STOP_LISTENING
        s.mic == MicState.MUTED_BY_POLICY -> null
        else -> TalkButton.TALK
    }
    canInterruptReply(s) -> TalkButton.TALK
    else -> null
}

/** What a press on the open microphone does. Once something is said it finishes that instead of dropping it. */
internal fun stopListeningLabel(s: TalkUiState): Int =
    if (s.mic == MicState.HEARING_SPEECH) R.string.assistant_done_speaking else R.string.assistant_stop_listening

/** What Stop ends now, for a screen reader. */
internal fun stopLabel(s: TalkUiState): Int =
    if (s.confirmation != null) R.string.assistant_stop_declines else R.string.assistant_stop

/** How a waiting question can be answered besides the two buttons, or that it cannot. */
internal fun answerHint(s: TalkUiState): Int = when {
    s.mic == MicState.MUTED_BY_POLICY -> R.string.assistant_answer_touch
    s.confirmation?.draft == null -> if (listening(s.mic)) R.string.assistant_answer_say else R.string.assistant_answer_hint
    s.confirmation.draft.words.rewording -> R.string.assistant_draft_say
    listening(s.mic) -> R.string.assistant_answer_say_draft
    else -> R.string.assistant_draft_hint
}

/** The steps to show for a workflow being recorded, or null when there is nothing to show. */
internal fun recordingSteps(s: TalkUiState): Int? = s.recordedSteps.takeIf { s.availability == TalkAvailability.READY }

/**
 * A command replaces a request in progress, and that discards the recording, so neither is offered until it is done. An
 * app run between requests does not count: waiting for it would leave only Stop, which discards the recording too.
 */
internal fun canCancelRecording(s: TalkUiState): Boolean = recordingSteps(s) != null && s.confirmation == null &&
        !s.busy && s.mic != MicState.THINKING

/** Also not without a step, which would discard the recording, nor before an open question is answered. */
internal fun canFinishRecording(s: TalkUiState): Boolean =
    canCancelRecording(s) && s.recordedSteps != 0 && s.clarification == null

/**
 * The few words of the header for [s], or null when there is nothing to say (idle). An ended attempt is idle too: the
 * problem line says why it ended, and that is rarely the microphone.
 */
fun stateWord(s: TalkUiState): Int? = when {
    s.availability != TalkAvailability.READY -> null
    s.mic == MicState.REQUESTING -> R.string.assistant_mic_starting
    capturing(s.mic) -> if (s.settled) R.string.assistant_mic_got_it else R.string.assistant_mic_listening
    s.mic == MicState.SPEAKING -> R.string.assistant_mic_speaking
    s.confirmation != null -> R.string.assistant_talk_answer
    s.mic == MicState.MUTED_BY_POLICY -> R.string.assistant_mic_muted
    s.controlling != null -> R.string.assistant_mic_working
    s.mic == MicState.THINKING || s.busy -> R.string.assistant_mic_thinking
    else -> null
}

/** The one action that goes with a problem sentence, if there is one. */
enum class TalkAction {
    NONE, TRY_AGAIN, OPEN_SETTINGS,

    /** Android's own page for this app, where a refused microphone can be allowed. On the phone only. */
    ALLOW_MICROPHONE,
}

/** The action after a provider failure: try again where that can help, the settings where only they can. */
fun failureAction(kind: FailureKind): TalkAction = when (kind) {
    FailureKind.NETWORK, FailureKind.TIMEOUT, FailureKind.RATE_LIMITED, FailureKind.CANCELLED,
    FailureKind.SERVER_ERROR, FailureKind.PROVIDER_ERROR -> TalkAction.TRY_AGAIN

    FailureKind.AUTH, FailureKind.NOT_FOUND, FailureKind.HTTP_STATUS, FailureKind.MALFORMED_RESPONSE,
    FailureKind.NOT_CONFIGURED -> TalkAction.OPEN_SETTINGS

    FailureKind.TOO_LARGE, FailureKind.TRUNCATED, FailureKind.CONTENT_FILTERED, FailureKind.INTERNAL,
    FailureKind.SCRIPT_EXHAUSTED -> TalkAction.NONE
}

/** The service refused to go on (429) after the turn had already changed something: repeating it could change it twice. */
internal fun limitedAfterChange(f: TurnFailure?): Boolean =
    f != null && f.kind == FailureKind.RATE_LIMITED && f.changedBeforeFailure

/** [failureAction] for a whole failure: nothing is offered after [limitedAfterChange]. */
fun failureAction(failure: TurnFailure): TalkAction =
    if (limitedAfterChange(failure)) TalkAction.NONE else failureAction(failure.kind)

/**
 * What Try again does after a failed turn: a typed request is sent again, a spoken one is listened for again. Null when a
 * typed request already led to an action, which sending it again could repeat.
 */
internal fun retryIntent(s: TalkUiState): TalkIntent? {
    val at = s.entries.indexOfLast { it is ConversationEntry.You }
    val you = s.entries.getOrNull(at) as? ConversationEntry.You
    if (you == null || you.mode != InputMode.TYPED) return TalkIntent.Talk
    val acted = s.entries.drop(at + 1).any { it is ConversationEntry.Reply && it.report.isNotEmpty() }
    return if (acted) null else TalkIntent.Send(you.text)
}

/** The action after a microphone problem. */
fun problemAction(p: AudioProblem): TalkAction = when (p) {
    AudioProblem.RECOGNIZER_ERROR, AudioProblem.TIMED_OUT, AudioProblem.FOCUS_LOST, AudioProblem.FOCUS_DENIED,
    AudioProblem.CAR_MICROPHONE_REFUSED, AudioProblem.PERMISSION_NEEDS_PHONE -> TalkAction.TRY_AGAIN

    AudioProblem.PERMISSION_DENIED, AudioProblem.PERMISSION_REVOKED -> TalkAction.ALLOW_MICROPHONE
    AudioProblem.RECOGNIZER_UNAVAILABLE, AudioProblem.CAR_RECOGNITION_UNAVAILABLE -> TalkAction.NONE
}

/** The problem as [car] can solve it: Android asks for the microphone on the phone alone, and only the phone can be typed on. */
internal fun shownProblem(p: AudioProblem, car: Boolean): Pair<Int, TalkAction> = when {
    // Another try in the car changes nothing before it was allowed there.
    car && (p == AudioProblem.PERMISSION_NEEDS_PHONE || problemAction(p) == TalkAction.ALLOW_MICROPHONE) ->
        problemText(AudioProblem.PERMISSION_NEEDS_PHONE) to TalkAction.NONE
    !car && p == AudioProblem.RECOGNIZER_UNAVAILABLE -> R.string.assistant_recognition_unavailable to problemAction(p)
    else -> problemText(p) to problemAction(p)
}

/** The action after a notice. What is over with another try offers that; the rest can only be read. */
internal fun noticeAction(n: TalkNotice): TalkAction = if (n == TalkNotice.NOTHING_HEARD) TalkAction.TRY_AGAIN else TalkAction.NONE

/** The affirmative answer of a confirmation: its verb where the kind says exactly what happens, otherwise Yes. */
fun confirmVerb(kind: ConsequenceKind): Int = when (kind) {
    ConsequenceKind.START_PLAYBACK_UNASKED -> R.string.assistant_confirm_play
    ConsequenceKind.APPROVE_AUTOMATION -> R.string.assistant_confirm_approve
    ConsequenceKind.ALLOW_APP -> R.string.assistant_confirm_allow
    ConsequenceKind.DELETE_NAMED_SCREEN, ConsequenceKind.DELETE_AUTOMATION, ConsequenceKind.DELETE_CONTENT, ConsequenceKind.DELETE_EVENT ->
        R.string.assistant_confirm_delete

    ConsequenceKind.ADD_EVENT -> R.string.assistant_confirm_add
    ConsequenceKind.MOVE_EVENT -> R.string.assistant_confirm_move
    ConsequenceKind.CLOSE_CAR_DISPLAY -> R.string.assistant_confirm_close

    ConsequenceKind.REPLACE_NAMED_SCREEN, ConsequenceKind.REPLACE_PREFERENCE, ConsequenceKind.REPLACE_CONTENT, ConsequenceKind.REPLACE_PLACE ->
        R.string.assistant_confirm_replace

    ConsequenceKind.RESET_LAYOUT -> R.string.assistant_confirm_reset
    ConsequenceKind.SEND_MESSAGE -> R.string.assistant_confirm_send
    ConsequenceKind.PLACE_CALL -> R.string.assistant_confirm_call
    ConsequenceKind.SEARCH_FOR_READ_WORDS -> R.string.assistant_confirm_search
    ConsequenceKind.REMEMBER_PREFERENCE -> R.string.assistant_confirm_remember
    ConsequenceKind.FORGET_PREFERENCE, ConsequenceKind.FORGET_PLACE -> R.string.assistant_confirm_forget
    ConsequenceKind.SAVE_PLACE -> R.string.assistant_confirm_save
    ConsequenceKind.END_ROUTE -> R.string.assistant_confirm_end_route
    // A navigation request may be a route or only a map; money and in-app steps are said in the sentence.
    ConsequenceKind.START_NAVIGATION, ConsequenceKind.SPEND_MONEY, ConsequenceKind.CHANGE_ACCOUNT, ConsequenceKind.SUBMIT_IN_APP,
    ConsequenceKind.UNCLASSIFIED_APP_ACTION -> R.string.assistant_confirm_yes
}

/** [confirmVerb] for a whole question: a workflow is saved under a kind whose verb is another tool's. */
internal fun confirmVerb(c: ConfirmationUi): Int = when {
    c.tool == WORKFLOW && c.kind == ConsequenceKind.REMEMBER_PREFERENCE -> R.string.assistant_confirm_save
    else -> confirmVerb(c.kind)
}

/** What a yes means beyond the step the question names. */
internal fun confirmNote(c: ConfirmationUi): Int? = when {
    c.kind == ConsequenceKind.ALLOW_APP -> R.string.assistant_confirm_lasts
    c.kind == ConsequenceKind.REMEMBER_PREFERENCE && c.tool != WORKFLOW || c.kind == ConsequenceKind.REPLACE_PREFERENCE ->
        R.string.assistant_confirm_shared

    else -> null
}

/** What `:assistant` calls itself when a workflow command asks. */
private const val WORKFLOW = "workflow"

/**
 * The person-facing part of one line of a turn's code-built report (`tool: status - message`): the message, or null
 * when the line carries none.
 */
fun reportLine(line: String): String? {
    val i = line.indexOf(" - ")
    return if (i < 0) null else line.substring(i + 3).trim().ifEmpty { null }
}

/** What code saw each action do, without what is on the screen already. */
internal fun extraLines(e: ConversationEntry.Reply): List<String> =
    e.report.mapNotNull(::reportLine).distinct().filter { it !in e.text && it !in e.seen }

// ------------------------------------------------------------------------------------------------------- words

/** The sentence for a microphone problem. Pure, so the mapping is tested on the JVM. */
fun problemText(p: AudioProblem): Int = when (p) {
    AudioProblem.PERMISSION_DENIED -> R.string.assistant_problem_permission_denied
    AudioProblem.PERMISSION_REVOKED -> R.string.assistant_problem_permission_revoked
    AudioProblem.PERMISSION_NEEDS_PHONE -> R.string.assistant_problem_needs_phone
    AudioProblem.RECOGNIZER_UNAVAILABLE -> R.string.assistant_problem_recognizer_unavailable
    AudioProblem.RECOGNIZER_ERROR -> R.string.assistant_problem_recognizer_failed
    AudioProblem.TIMED_OUT -> R.string.assistant_notice_took_too_long
    AudioProblem.FOCUS_DENIED -> R.string.assistant_problem_focus_denied
    AudioProblem.FOCUS_LOST -> R.string.assistant_problem_focus_lost
    AudioProblem.CAR_RECOGNITION_UNAVAILABLE -> R.string.assistant_problem_car_recognition
    AudioProblem.CAR_MICROPHONE_REFUSED -> R.string.assistant_problem_car_microphone
}

@Composable
internal fun recognitionText(r: RecognitionMode): String = stringResource(
    when (r) {
        RecognitionMode.ON_DEVICE -> R.string.assistant_recognition_on_device
        RecognitionMode.RECOGNIZER_SERVICE -> R.string.assistant_recognition_service
        RecognitionMode.UNAVAILABLE -> R.string.assistant_recognition_unavailable
    },
)

/** The sentence for a provider failure, by kind: what failed, in plain words. Pure, so the mapping is tested on the JVM. */
fun failureText(kind: FailureKind): Int = when (kind) {
    FailureKind.AUTH -> R.string.assistant_failure_auth
    FailureKind.NOT_FOUND -> R.string.assistant_failure_not_found
    FailureKind.RATE_LIMITED -> R.string.assistant_failure_rate_limited
    FailureKind.SERVER_ERROR -> R.string.assistant_failure_server
    FailureKind.HTTP_STATUS -> R.string.assistant_failure_http_status
    FailureKind.NETWORK -> R.string.assistant_failure_network
    FailureKind.TIMEOUT -> R.string.assistant_failure_timeout
    FailureKind.MALFORMED_RESPONSE -> R.string.assistant_failure_malformed
    FailureKind.TOO_LARGE -> R.string.assistant_failure_too_large
    FailureKind.TRUNCATED -> R.string.assistant_failure_truncated
    FailureKind.CONTENT_FILTERED -> R.string.assistant_failure_content_filtered
    FailureKind.PROVIDER_ERROR -> R.string.assistant_failure_provider_error
    FailureKind.CANCELLED -> R.string.assistant_failure_cancelled
    FailureKind.NOT_CONFIGURED -> R.string.assistant_failure_not_configured
    FailureKind.INTERNAL, FailureKind.SCRIPT_EXHAUSTED -> R.string.assistant_failure_internal
}

/** [failureText] for a whole failure: after [limitedAfterChange] it says that the changes remain. */
fun failureText(failure: TurnFailure): Int =
    if (limitedAfterChange(failure)) R.string.assistant_failure_rate_limited_changed else failureText(failure.kind)

@Composable
private fun statusText(s: TurnStatus?, failure: TurnFailure? = null): String? = when (s) {
    null, TurnStatus.COMPLETED, TurnStatus.CLARIFICATION -> null
    TurnStatus.PARTIAL -> stringResource(R.string.assistant_status_partial)
    TurnStatus.NOT_DONE -> stringResource(R.string.assistant_status_not_done)
    TurnStatus.STOPPED -> stringResource(R.string.assistant_status_stopped)
    TurnStatus.ENDED -> stringResource(R.string.assistant_status_ended)
    TurnStatus.DISCONNECTED -> stringResource(R.string.assistant_status_disconnected)
    TurnStatus.INTERRUPTED -> stringResource(R.string.assistant_status_interrupted)
    TurnStatus.PROVIDER_FAILED ->
        stringResource(failure?.let { failureText(it) } ?: R.string.assistant_status_provider_failed)

    TurnStatus.TIMED_OUT -> stringResource(failure?.let { failureText(it.kind) } ?: R.string.assistant_status_timed_out)
    TurnStatus.BOUNDED -> stringResource(R.string.assistant_status_bounded)
}

private fun failed(s: TurnStatus?) = s == TurnStatus.PROVIDER_FAILED || s == TurnStatus.TIMED_OUT

/**
 * Whether the car says how [reply]'s turn ended under the reply. A failed turn's reason is the problem line's, but a
 * notice or a microphone problem takes that line: that changes remain is then said here.
 */
internal fun carSaysStatus(s: TalkUiState, reply: ConversationEntry.Reply): Boolean = !failed(reply.status) ||
        limitedAfterChange(reply.failure) && (s.failure == null || s.notice != null || s.micProblem != null)

/** The problem line says how [reply]'s turn failed, with its action, so the reply does not say it again. */
internal fun failureShown(s: TalkUiState, reply: ConversationEntry.Reply): Boolean =
    s.failure != null && s.notice == null && s.micProblem == null && failed(reply.status) &&
            s.entries.last { it is ConversationEntry.Reply } == reply

/** The words for where a navigation request ended up. Pure, so the mapping is tested on the JVM. */
fun navigationText(shown: NavigationShown): Int = when (shown) {
    NavigationShown.OPENED_ON_PHONE -> R.string.assistant_nav_opened_on_phone
    NavigationShown.SHOWN_IN_PANE -> R.string.assistant_nav_shown_in_pane
    NavigationShown.PLACE_ONLY -> R.string.assistant_nav_place_only
    NavigationShown.UNSPECIFIED -> R.string.assistant_nav_unspecified
}

// --------------------------------------------------------------------------------------------- the two surfaces

/** As wide as a window beside the ground, and as wide as anything is that is to be read. */
private val NARROW = 384.dp
private val WIDE = 640.dp

/**
 * How wide Talk may be at the side of a display: wider for what would be long and thin otherwise, and in large letters. What is in it decides
 * whether it is ([inSteps]).
 */
fun talkWidth(s: TalkUiState, fontScale: Float): Dp {
    val latest = latestExchange(s)
    val rows = (latest.card?.card?.shape as? Card.Rows)?.rows.orEmpty()
    val long = (s.confirmation?.draft?.words?.text?.length ?: 0) > 80 || (latest.reply?.text?.length ?: 0) > 120 || latest.card?.card?.shape is Card.Text ||
            rows.any { it.title.length > LONG_NAME } || s.clarification?.candidates.orEmpty().any { it.label.length > LONG_NAME }
    return if (long || labelLines(fontScale) > 1) WIDE else NARROW
}

private const val LONG_NAME = 30

/** As wide as what is in it, in steps, so that it doesn't follow every word that is heard. */
private fun Modifier.inSteps(): Modifier = layout { measurable, constraints ->
    val content = measurable.measure(constraints.copy(minWidth = 0))
    val step = 96.dp.roundToPx()
    val width = ((content.width + step - 1) / step * step).coerceIn(constraints.minWidth, maxOf(constraints.minWidth, constraints.maxWidth))
    layout(width, content.height) { content.placeRelative(0, 0) }
}

/**
 * The phone's page, as high as what it says: what can be said, or the last exchange, or a question with its answers right under it, and at the
 * foot one row ([TalkField]) that is the text field, the microphone and what the microphone does. [onOpenSettings] opens the assistant's settings;
 * null leaves the button out and the sentence says where to go. [onAllowMicrophone] opens Android's page for this app. [onSayings] opens the page
 * with everything that can be said. [carMicrophone]: the car's microphone is the one that listens.
 */
@Composable
fun TalkSurface(
    state: TalkUiState,
    onIntent: (TalkIntent) -> Unit,
    modifier: Modifier = Modifier,
    onOpenSettings: (() -> Unit)? = null,
    onAllowMicrophone: (() -> Unit)? = null,
    carMicrophone: Boolean = false,
    onSayings: (() -> Unit)? = null,
) {
    val ready = state.availability == TalkAvailability.READY
    // Never saved across closing Talk or losing the permission to type.
    val draft = remember(ready) { mutableStateOf("") }
    if (ready) LaunchedEffect(state.write) {
        state.write?.let {
            if (it.isNotEmpty()) draft.value = it
            onIntent(TalkIntent.Written)
        }
    }
    Column(modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!ready) {
            AssistantUnavailable(state.availability, onOpenSettings = onOpenSettings, setUp = state.setUp)
            return@Column
        }
        val body = Modifier.weight(1f, fill = false)
        if (state.confirmation != null) key(state.confirmation.id) {
            Question(state, state.confirmation, onIntent, car = false, body) { RecordingStatus(state, car = false) }
        } else {
            RecordingStatus(state, car = false)
            if (showsExamples(state)) Examples(state, onIntent, body, onSayings)
            else if (state.entries.isNotEmpty() || state.clarification != null || recordingSteps(state) != null) Conversation(state, onIntent, body)
            ControlRun(state, car = false)
            Problem(state, onIntent, onOpenSettings, onAllowMicrophone, car = false)
        }
        TalkField(state, onIntent, draft)
        VoiceNote(state, carMicrophone, car = false)
    }
}

/**
 * What the car shows beside the Talk key, as big as that is: the words while they are heard, a short answer in one line, a question with its answers
 * right under it, or as many rows as there is room for. The key does what a round button would, so there is none, and a touch beside the card or Back
 * closes it. No text field (the car display has no keyboard) and no history.
 */
@Composable
fun CompactTalkSurface(state: TalkUiState, onIntent: (TalkIntent) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.inSteps().padding(horizontal = 16.dp, vertical = 16.dp - RING_ROOM), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (state.availability != TalkAvailability.READY) {
            AssistantUnavailable(state.availability, Modifier.padding(vertical = RING_ROOM), car = true, setUp = state.setUp)
            return@Column
        }
        val body = Modifier.weight(1f, fill = false)
        val question = state.confirmation
        val says = carSays(state)
        if (showsExamples(state)) {
            Problem(state, onIntent, null, null, car = true)
            CarExamples(state, onIntent, body.padding(vertical = RING_ROOM))
        } else if (says) Column(
            body.verticalScroll(key(question?.id) { rememberScrollState() }).padding(vertical = RING_ROOM), verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (question != null) {
                key(question.id) { Question(state, question, onIntent, car = true) }
                RecordingStatus(state, car = true)
            } else CarExchange(state, onIntent)
        }
        // Under what scrolls, so that it is in sight.
        if (question != null || listening(state.mic) || state.mic == MicState.MUTED_BY_POLICY || !says && !showsExamples(state)) {
            // While a question waits it stays a button, so that the knob doesn't lose its place when the microphone closes, and can open it again.
            StateLine(state, car = true, onPress = { onIntent(TalkIntent.Talk) }.takeIf { listening(state.mic) || question != null && state.mic != MicState.MUTED_BY_POLICY })
        }
        if (question != null) {
            Box(Modifier.padding(vertical = RING_ROOM)) { AnswerButtons(state, question, onIntent, car = true) }
            VoiceNote(state, carMicrophone = false, car = true)
        }
    }
}

/** There is something to read or to answer, besides what the microphone hears. */
private fun carSays(s: TalkUiState): Boolean = s.confirmation != null || s.clarification != null || s.failure != null || s.micProblem != null || s.notice != null ||
        s.controlling != null || recordingSteps(s) != null || s.entries.isNotEmpty()

/** What went wrong, or what came back. What was said stands there only until then. */
@Composable
private fun CarExchange(state: TalkUiState, onIntent: (TalkIntent) -> Unit) {
    RecordingStatus(state, car = true)
    RecordingControls(state, onIntent, car = true)
    // A previous answer can fill the card. Keep what went wrong above it.
    Problem(state, onIntent, null, null, car = true)
    val latest = latestExchange(state)
    if (latest.reply == null && latest.card == null) latest.you?.let { Text(it.text, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface) }
    latest.reply?.let { r ->
        if (r.text.isNotBlank()) Reading(r.text, MaterialTheme.typography.titleLarge, car = true)
        if (carSaysStatus(state, r)) statusText(r.status, r.failure)?.let { Caption(it, car = true) }
        // Which part of it, where the reply may claim more.
        if (r.status == TurnStatus.PARTIAL || r.status == TurnStatus.NOT_DONE) extraLines(r).forEach { Caption(it, car = true) }
        // Nobody should wait for guidance that was never started.
        if (r.navigation == NavigationShown.PLACE_ONLY) Caption(stringResource(navigationText(NavigationShown.PLACE_ONLY)), car = true)
    }
    ControlRun(state, car = true)
    if (state.clarification != null) Choices(state.clarification, onIntent, car = true)
    else latest.card?.let { CardView(it, onIntent, car = true, next = talkButton(state) == TalkButton.TALK) }
}

private class Exchange(
    val you: ConversationEntry.You?,
    val reply: ConversationEntry.Reply?,
    val card: ShownCard?,
)

/** The last thing said and what came back after it. */
private fun latestExchange(s: TalkUiState): Exchange {
    val at = s.entries.indexOfLast { it is ConversationEntry.You }
    val after = if (at < 0) s.entries else s.entries.drop(at + 1)
    return Exchange(
        s.entries.getOrNull(at) as? ConversationEntry.You,
        after.lastOrNull { it is ConversationEntry.Reply } as? ConversationEntry.Reply,
        after.asReversed().firstNotNullOfOrNull { (it as? ConversationEntry.Shown)?.shown },
    )
}

// ------------------------------------------------------------------------------------------------- what the microphone does

/**
 * One line: the words so far while somebody speaks, how a waiting question can be answered, or a word for what goes on, with bars while the microphone
 * is open. The words are slanted for as long as they can still change. [onPress] closes or opens the microphone, for the knob.
 */
@Composable
private fun StateLine(state: TalkUiState, car: Boolean, modifier: Modifier = Modifier, onPress: (() -> Unit)? = null) {
    val c = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val live = listening(state.mic)
    val words = state.hearing
    val question = state.confirmation
    // Something else was pressed or typed meanwhile: why nothing came of it.
    val hint = when {
        question == null -> null
        state.notice == TalkNotice.CONFIRMATION_PENDING -> noticeText(TalkNotice.CONFIRMATION_PENDING)
        question.goes -> R.string.assistant_goes_hint
        else -> answerHint(state)
    }
    val text = if (words != null) stringResource(R.string.assistant_hearing, words) else stringResource(hint ?: stateWord(state) ?: R.string.assistant_talk_idle)
    val said = words?.let { stringResource(R.string.assistant_hearing_described, it) }
    val pressed = stringResource(if (live) stopListeningLabel(state) else R.string.assistant_answer_by_voice)
    Row(
        modifier
            // The ring goes clear of the letters.
            .then(
                if (onPress == null) Modifier else Modifier.outset(8.dp, 0.dp).clip(RoundedCornerShape(CONTROL_CORNER))
                    .clickable(role = Role.Button, onClickLabel = pressed, onClick = onPress).padding(horizontal = 8.dp),
            )
            // Never said into an open microphone.
            .semantics(mergeDescendants = true) { if (!capturing(state.mic)) liveRegion = LiveRegionMode.Polite }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (live) LevelBars(state.mic, c.primary, if (car) 24.dp else 18.dp)
        else if (state.mic == MicState.MUTED_BY_POLICY) Icon(painterResource(R.drawable.assistant_ic_mic_off), null, Modifier.size(24.dp), c.onSurfaceVariant)
        val quiet = hint != null && words == null
        Text(
            text, Modifier.semantics { if (said != null) contentDescription = said },
            style = (if (car && !quiet) type.titleLarge else if (car) type.bodyLarge else if (quiet) type.bodyMedium else type.bodyLarge)
                .copy(fontStyle = if (words != null && !state.settled) FontStyle.Italic else null),
            color = if (quiet || words != null && !state.settled) c.onSurfaceVariant else c.onSurface,
        )
    }
}

/**
 * Three bars while the microphone is open: low while it waits, tall once it hears speech. They stand still, because the
 * state has no level signal and moving bars would claim one.
 */
@Composable
private fun LevelBars(mic: MicState, color: Color, height: Dp) {
    val pattern = if (mic == MicState.HEARING_SPEECH) HEARING else WAITING
    Row(
        Modifier.height(height).clearAndSetSemantics {},
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        pattern.forEach { f ->
            Box(Modifier.width(4.dp).height(height * f).clip(CircleShape).background(color))
        }
    }
}

private val WAITING = floatArrayOf(0.3f, 0.45f, 0.3f)
private val HEARING = floatArrayOf(0.6f, 1f, 0.6f)

/**
 * The one row at the foot of the phone's page: a text field with the microphone in it, which turns into Send once something is typed. While the
 * microphone is open or a question waits, what [StateLine] says stands in the field. Start over is beside it, while there is something to forget.
 */
@Composable
private fun TalkField(state: TalkUiState, onIntent: (TalkIntent) -> Unit, draft: MutableState<String>) {
    var text by draft
    val c = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val asks = state.confirmation != null
    val typed = !asks && !listening(state.mic) && state.mic != MicState.MUTED_BY_POLICY
    val send = {
        if (text.isNotBlank()) {
            onIntent(TalkIntent.Send(text))
            text = ""
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        if (canStartOver(state) && text.isBlank()) IconButtonLabelled(
            R.drawable.assistant_ic_restart, stringResource(R.string.assistant_start_over), { onIntent(TalkIntent.End) }, Modifier.testTag(TAG_START_OVER),
            onClickLabel = stringResource(R.string.assistant_start_over_action),
        )
        Row(
            Modifier.weight(1f).heightIn(min = PHONE_TARGET).clip(RoundedCornerShape(CONTROL_CORNER)).background(c.surfaceVariant).padding(start = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!typed) StateLine(state, car = false, Modifier.weight(1f))
            else {
                val working = stateWord(state)
                BasicTextField(
                    text, { text = it }, Modifier.weight(1f).padding(vertical = 12.dp),
                    textStyle = type.bodyLarge.copy(color = c.onSurface), cursorBrush = SolidColor(c.primary), maxLines = 4,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send), keyboardActions = KeyboardActions(onSend = { send() }),
                ) { field ->
                    Box {
                        if (text.isEmpty()) Text(
                            stringResource(working ?: R.string.assistant_type_hint), Modifier.semantics { if (working != null) liveRegion = LiveRegionMode.Polite },
                            style = type.bodyLarge, color = c.onSurfaceVariant,
                        )
                        field()
                    }
                }
            }
            if (typed && text.isNotBlank()) IconButtonLabelled(R.drawable.assistant_ic_send, stringResource(R.string.assistant_send), send)
            else {
                secondaryButton(state)?.let { button ->
                    val label = when {
                        button == TalkButton.STOP_LISTENING -> stopListeningLabel(state)
                        asks -> R.string.assistant_answer_by_voice
                        else -> R.string.assistant_interrupt_reply
                    }
                    // The same glyph also opens a closed microphone.
                    IconButtonLabelled(R.drawable.assistant_ic_mic, stringResource(label), { onIntent(button.intent()) }, filled = button == TalkButton.STOP_LISTENING)
                }
                // No answers a question, so there is no Stop beside it.
                if (!asks) MainButton(state, onIntent)
            }
        }
    }
}

/** A microphone (Talk), the same filled with the accent while it listens, or a stop glyph while something works or speaks. Dim while the microphone is paused. */
@Composable
private fun MainButton(state: TalkUiState, onIntent: (TalkIntent) -> Unit) {
    val b = talkButton(state)
    val enabled = canPress(state)
    IconButtonLabelled(
        when {
            b == TalkButton.STOP || b == TalkButton.STOP_SPEAKING -> R.drawable.assistant_ic_stop
            enabled -> R.drawable.assistant_ic_mic
            else -> R.drawable.assistant_ic_mic_off
        },
        stringResource(
            when (b) {
                TalkButton.TALK -> R.string.assistant_talk
                TalkButton.STOP_LISTENING -> stopListeningLabel(state)
                TalkButton.STOP_SPEAKING -> R.string.assistant_stop_speaking
                TalkButton.STOP -> stopLabel(state)
            },
        ),
        { onIntent(b.intent()) }, Modifier.testTag(TAG_MAIN_BUTTON), enabled = enabled, filled = b == TalkButton.STOP_LISTENING,
    )
}

/**
 * Whose microphone it is and who hears it, until something was asked for the first time; the Voice page says it at any time. Only an open one is said to
 * be heard, and starting is not yet open. A paused one always says why.
 */
internal fun voiceNote(state: TalkUiState, carMicrophone: Boolean): Int? = when {
    state.mic == MicState.MUTED_BY_POLICY -> R.string.assistant_mic_waits
    !state.firstTime -> null
    capturing(state.mic) -> when (state.recognition) {
        RecognitionMode.RECOGNIZER_SERVICE ->
            if (carMicrophone) R.string.assistant_hears_car_service else R.string.assistant_hears_phone_service

        RecognitionMode.ON_DEVICE ->
            if (carMicrophone) R.string.assistant_hears_car_device else R.string.assistant_hears_phone_device

        RecognitionMode.UNAVAILABLE -> if (carMicrophone) R.string.assistant_hears_car else R.string.assistant_hears_phone
    }

    state.recognition == RecognitionMode.RECOGNIZER_SERVICE -> R.string.assistant_hears_service_later
    else -> null
}

@Composable
private fun VoiceNote(state: TalkUiState, carMicrophone: Boolean, car: Boolean) {
    if (!car) voiceNote(state, carMicrophone)?.let { Caption(stringResource(it), car = false) }
    // No retry while a decision is pending.
    if (state.confirmation != null && state.micProblem != null && state.mic == MicState.ERROR) Caption(stringResource(shownProblem(state.micProblem, car).first), car)
}

/** A phone on its side is lower than this, and a tablet isn't. */
private const val LOW_DP = 480

@Composable
internal fun lowPhone(): Boolean = LocalConfiguration.current.screenHeightDp < LOW_DP

// ---------------------------------------------------------------------------------------- recording a workflow

/**
 * That a workflow is being recorded, and how many steps it has. It has a mark and a place of its own: no microphone, no
 * red dot and nothing that moves, because no audio is recorded.
 */
@Composable
private fun RecordingStatus(state: TalkUiState, car: Boolean) {
    val steps = recordingSteps(state) ?: return
    val c = MaterialTheme.colorScheme
    // A screen reader would say a new count into the open microphone.
    val announce = !listening(state.mic)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(CONTROL_CORNER))
            .background(c.surfaceVariant)
            .semantics(mergeDescendants = true) { if (announce) liveRegion = LiveRegionMode.Polite }
            .testTag(TAG_RECORDING)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StepsMark(c.primary, if (car) 6.dp else 4.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                if (steps == 0) stringResource(R.string.assistant_recording_armed)
                else pluralStringResource(R.plurals.assistant_recording_steps, steps, steps),
                style = if (car) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
                color = c.onSurface,
            )
        }
    }
}

/** A list of three steps. */
@Composable
private fun StepsMark(color: Color, dot: Dp) {
    Column(Modifier.clearAndSetSemantics {}, verticalArrangement = Arrangement.spacedBy(dot)) {
        repeat(3) {
            Row(horizontalArrangement = Arrangement.spacedBy(dot), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(dot).clip(CircleShape).background(color))
                Box(Modifier.width(dot * 3).height(dot / 2).background(color))
            }
        }
    }
}

/** Finish and Discard as the commands a person can also type. Disabled, not gone, while a request runs: nothing moves. */
@Composable
private fun RecordingControls(state: TalkUiState, onIntent: (TalkIntent) -> Unit, car: Boolean) {
    if (recordingSteps(state) == null) return
    val height = if (car) 76 else 56
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            BigButton(
                stringResource(R.string.assistant_recording_cancel), null,
                { onIntent(TalkIntent.Send(CANCEL_RECORDING)) },
                Modifier.weight(1f).testTag(TAG_CANCEL_RECORDING), minHeight = height,
                description = stringResource(R.string.assistant_recording_cancel_description),
                enabled = canCancelRecording(state),
            )
            BigButton(
                stringResource(R.string.assistant_recording_finish), null,
                { onIntent(TalkIntent.Send(FINISH_RECORDING)) },
                Modifier.weight(1f).testTag(TAG_FINISH_RECORDING), minHeight = height,
                description = stringResource(R.string.assistant_recording_finish_description),
                enabled = canFinishRecording(state),
            )
        }
        Caption(stringResource(R.string.assistant_recording_note), car)
    }
}

const val TAG_RECORDING: String = "talk_recording"
const val TAG_FINISH_RECORDING: String = "talk_finish_recording"
const val TAG_CANCEL_RECORDING: String = "talk_cancel_recording"

/** Stable handles for tests: the microphone in the field, and Start over. */
const val TAG_MAIN_BUTTON: String = "talk_main_button"
const val TAG_START_OVER: String = "talk_start_over"

// ------------------------------------------------------------------------------------------------- words

@Composable
internal fun Caption(text: String, car: Boolean, center: Boolean = false) = Text(
    text,
    style = if (car) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodySmall,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    textAlign = if (center) TextAlign.Center else null,
    modifier = if (center) Modifier.fillMaxWidth() else Modifier,
)

/** A quiet text action (Try again, Open settings) at the end of a problem sentence. */
@Composable
internal fun TextAction(label: String, car: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .heightIn(min = if (car) CAR_TARGET else PHONE_TARGET)
            .clip(RoundedCornerShape(CONTROL_CORNER))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = if (car) MaterialTheme.typography.titleMedium else MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = labelLines(),
        )
    }
}

// ----------------------------------------------------------------------------------------- states and problems

/**
 * Shown in place of the conversation while the assistant is off or not set up: one short state and the privacy fact.
 * On the phone, [onOpenSettings] adds the way there; on the car ([car]) the sentence points to the phone.
 */
@Composable
fun AssistantUnavailable(
    availability: TalkAvailability,
    modifier: Modifier = Modifier,
    onOpenSettings: (() -> Unit)? = null,
    car: Boolean = false,
    /** There is a provider with its key, so it only has to be turned on. */
    setUp: Boolean = true,
) {
    if (availability == TalkAvailability.READY) return
    val off = availability == TalkAvailability.OFF && setUp
    val c = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth().padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val title = when {
            car -> if (off) R.string.assistant_off_car else R.string.assistant_needs_provider_car
            off -> R.string.assistant_off_title
            else -> R.string.assistant_needs_provider_title
        }
        Text(
            stringResource(title),
            style = if (car) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
            color = c.onSurface,
        )
        if (!car && !setUp) BodyText(stringResource(R.string.assistant_set_up_for))
        // The button goes there; only without it does the way need words.
        if (!car && onOpenSettings == null) BodyText(stringResource(R.string.assistant_set_up_in_settings))
        Caption(stringResource(R.string.assistant_mic_is_off), car)
        if (!car && onOpenSettings != null) {
            BigButton(stringResource(if (setUp) R.string.assistant_open_settings else R.string.assistant_set_it_up), null, onOpenSettings, Modifier.fillMaxWidth())
        }
    }
}

/** An assisted-control run in progress; the round button (Stop) ends it, and so does touching the app. */
@Composable
private fun ControlRun(state: TalkUiState, car: Boolean) {
    val app = state.controlling ?: return
    Text(
        stringResource(R.string.assistant_control_running, app),
        style = if (car) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurface,
    )
}

/** Only the displayed notice can be dismissed; the underlying problem belongs to the audio port. */
@Composable
private fun Problem(
    state: TalkUiState,
    onIntent: (TalkIntent) -> Unit,
    onOpenSettings: (() -> Unit)?,
    onAllowMicrophone: (() -> Unit)?,
    car: Boolean,
) {
    val problem = state.micProblem
    val notice = state.notice
    val failure = state.failure
    val (text, action) = when {
        notice != null -> stringResource(noticeText(notice)) to noticeAction(notice)
        problem != null -> shownProblem(problem, car).let { (words, next) -> stringResource(words) to next }
        failure != null -> stringResource(failureText(failure)) to failureAction(failure)
        else -> return
    }
    val retry = if (notice != null || problem != null) TalkIntent.Talk else retryIntent(state)
    val press: (() -> Unit)? = when (action) {
        TalkAction.NONE -> null
        TalkAction.TRY_AGAIN -> retry?.let { again -> { onIntent(again) } }
        TalkAction.OPEN_SETTINGS -> onOpenSettings
        TalkAction.ALLOW_MICROPHONE -> onAllowMicrophone
    }
    val label = when (action) {
        TalkAction.OPEN_SETTINGS -> R.string.assistant_open_settings
        TalkAction.ALLOW_MICROPHONE -> R.string.assistant_allow_microphone
        else -> R.string.assistant_try_again
    }
    // Settings are never on the car, so there the sentence says where they are.
    val elsewhere = car && action == TalkAction.OPEN_SETTINGS
    ProblemRow(
        if (elsewhere) "$text ${stringResource(R.string.assistant_on_your_phone)}" else text,
        press?.let { stringResource(label) to it }, car,
        onDismiss = if (notice != null && press == null) ({ onIntent(TalkIntent.DismissNotice) }) else null,
    )
}

/** The sentence for a notice. Pure, so the mapping is tested on the JVM. */
fun noticeText(n: TalkNotice): Int = when (n) {
    TalkNotice.ASSISTANT_OFF -> R.string.assistant_off_title
    TalkNotice.NEEDS_PROVIDER -> R.string.assistant_needs_provider_title
    TalkNotice.SELECTION_REFUSED -> R.string.assistant_notice_selection_refused
    TalkNotice.CONFIRMATION_PENDING -> R.string.assistant_notice_confirmation_pending
    TalkNotice.NOTHING_HEARD -> R.string.assistant_notice_nothing_heard
}

@Composable
private fun ProblemRow(
    text: String,
    action: Pair<String, () -> Unit>?,
    car: Boolean,
    onDismiss: (() -> Unit)?,
) {
    // Beside large letters it would leave a word or two to a line.
    val under = labelLines() > 1
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = false) { liveRegion = LiveRegionMode.Polite }, horizontalAlignment = Alignment.End) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            WarningMark(car)
            Spacer(Modifier.width(8.dp))
            Text(
                text,
                style = if (car) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            if (!under) action?.let { (label, press) -> TextAction(label, car, press) }
            if (onDismiss != null) {
                IconButtonLabelled(
                    R.drawable.assistant_ic_close,
                    stringResource(R.string.assistant_dismiss),
                    onDismiss,
                    size = if (car) CAR_TARGET else PHONE_TARGET,
                )
            }
        }
        if (under) action?.let { (label, press) -> TextAction(label, car, press) }
    }
}

@Composable
internal fun WarningMark(car: Boolean) = Icon(
    painterResource(R.drawable.assistant_ic_warning),
    contentDescription = null,
    tint = MaterialTheme.colorScheme.error,
    modifier = Modifier.size(if (car) 24.dp else 20.dp),
)

// ----------------------------------------------------------------------------------------------- conversation

/** The last exchange, so that the page is as high as that. What was before it is one press away. */
@Composable
private fun Conversation(state: TalkUiState, onIntent: (TalkIntent) -> Unit, modifier: Modifier) {
    val clarification = state.clarification
    val asked = state.entries.indexOfLast { it is ConversationEntry.You }.coerceAtLeast(0)
    var all by remember(state.entries.getOrNull(asked)?.id) { mutableStateOf(false) }
    val list = rememberLazyListState()
    val hidden = all && state.hiddenEarlier > 0
    LaunchedEffect(all) { if (all) list.scrollToItem(if (hidden) asked + 1 else asked) }
    // Earlier is as large as a finger needs, and reaches over the room around the words instead of taking a row of its own.
    LazyColumn(
        modifier.fillMaxWidth().outset(0.dp, 16.dp), state = list, contentPadding = PaddingValues(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (hidden) item(key = "earlier") { Caption(stringResource(R.string.assistant_earlier_hidden), car = false) }
        items(if (all) state.entries else state.entries.drop(asked), key = { it.id }) { e ->
            when (e) {
                is ConversationEntry.You -> Row(verticalAlignment = Alignment.CenterVertically) {
                    You(e.text, Modifier.weight(1f))
                    if (!all && asked > 0) Box(Modifier.outset(0.dp, 16.dp)) { TextAction(stringResource(R.string.assistant_earlier), car = false) { all = true } }
                }

                is ConversationEntry.Reply -> Reply(e, sayStatus = !failureShown(state, e))
                is ConversationEntry.Shown ->
                    CardView(e.shown, onIntent, car = false, next = talkButton(state) == TalkButton.TALK)
            }
        }
        if (recordingSteps(state) != null) item(key = "recording") { RecordingControls(state, onIntent, car = false) }
        if (clarification != null) item(key = "clarification") { Choices(clarification, onIntent, car = false) }
    }
}

/** What you said: muted, two lines at most. */
@Composable
private fun You(text: String, modifier: Modifier) = Text(
    text, modifier, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis,
)

@Composable
private fun Reply(e: ConversationEntry.Reply, sayStatus: Boolean) {
    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (e.text.isNotBlank()) Text(e.text, style = MaterialTheme.typography.bodyLarge, color = c.onSurface)
        if (sayStatus) statusText(e.status, e.failure)?.let { BodyText(it, muted = !failed(e.status), warning = failed(e.status)) }
        e.navigation?.let { BodyText(stringResource(navigationText(it)), muted = true) }
        extraLines(e).forEach { BodyText(it, muted = true) }
    }
}
