// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ui

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.assistant.android.R
import dev.quantumbagel.autobahn.assistant.android.audio.AudioProblem
import dev.quantumbagel.autobahn.assistant.android.audio.RecognitionMode
import dev.quantumbagel.autobahn.assistant.port.NavigationShown
import dev.quantumbagel.autobahn.assistant.port.PlaybackChange
import dev.quantumbagel.autobahn.assistant.provider.FailureKind
import dev.quantumbagel.autobahn.assistant.provider.InputMode
import dev.quantumbagel.autobahn.assistant.session.TurnFailure
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.voice.MicState
import java.net.URI
import java.text.DateFormat
import java.util.Date

// The Talk surfaces: state in, intents out, no Activity. TalkSurface for the phone; CompactTalkSurface for the car.
// Both are the content of a panel the host places beside its rail; neither paints a background of its own.

// ------------------------------------------------------------------------------------------- what the controls do

/** What the one round button does now. Stop exists only while there is something to stop. */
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
    s.confirmation != null || s.agentWorking -> TalkButton.STOP
    listening(s.mic) -> TalkButton.STOP_LISTENING
    // A streaming voice service has no way to end only its reply.
    s.mic == MicState.SPEAKING && !s.busy && s.controlling == null && !s.geminiLive -> TalkButton.STOP_SPEAKING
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
internal fun canInterruptReply(s: TalkUiState): Boolean = when {
    s.availability != TalkAvailability.READY || s.confirmation != null || s.controlling != null -> false
    s.geminiLive && s.agentWorking -> !listening(s.mic) && s.mic != MicState.MUTED_BY_POLICY
    else -> s.mic == MicState.SPEAKING
}

/** Finishing an utterance is Talk, not Stop. Keep Stop in place throughout a delegated task. */
internal fun secondaryButton(s: TalkUiState): TalkButton? = when {
    s.availability != TalkAvailability.READY -> null
    // A waiting question can be answered by voice, except in duplex; Stop, in the middle, declines it.
    s.confirmation != null -> when {
        listening(s.mic) -> TalkButton.STOP_LISTENING
        s.duplex || s.mic == MicState.MUTED_BY_POLICY -> null
        else -> TalkButton.TALK
    }
    s.geminiLive && listening(s.mic) -> if (s.agentWorking) TalkButton.STOP_LISTENING else TalkButton.STOP
    canInterruptReply(s) -> TalkButton.TALK
    else -> null
}

/**
 * What a press on the open microphone does. Once something is said it finishes that instead of dropping it. In duplex it
 * ends a reply first, and the microphone stays open: [MicState] does not tell the two apart.
 */
internal fun stopListeningLabel(s: TalkUiState): Int = when {
    s.duplex -> R.string.assistant_duplex_stop_listening
    s.mic == MicState.HEARING_SPEECH -> R.string.assistant_done_speaking
    else -> R.string.assistant_stop_listening
}

/** What Stop ends now, for a screen reader. */
internal fun stopLabel(s: TalkUiState): Int = when {
    s.confirmation != null -> R.string.assistant_stop_declines
    !s.duplex && !s.agentWorking && s.mic == MicState.HEARING_SPEECH -> R.string.assistant_cancel_request
    else -> R.string.assistant_stop
}

/** How a waiting question can be answered besides the two buttons, or that it cannot. */
internal fun answerHint(s: TalkUiState): Int = when {
    s.duplex -> R.string.assistant_duplex_answer_hint
    s.mic == MicState.MUTED_BY_POLICY -> R.string.assistant_answer_touch
    else -> R.string.assistant_answer_hint
}

/** The steps to show for a workflow being recorded, or null when there is nothing to show. */
internal fun recordingSteps(s: TalkUiState): Int? = s.recordedSteps.takeIf { s.availability == TalkAvailability.READY }

/**
 * A command replaces a request in progress, and that discards the recording, so neither is offered until it is done. An
 * app run between requests does not count: waiting for it would leave only Stop, which discards the recording too.
 */
internal fun canCancelRecording(s: TalkUiState): Boolean = recordingSteps(s) != null && s.confirmation == null &&
        !s.busy && !s.agentWorking && s.mic != MicState.THINKING

/** Also not without a step, which would discard the recording, nor before an open question is answered. */
internal fun canFinishRecording(s: TalkUiState): Boolean =
    canCancelRecording(s) && s.recordedSteps != 0 && s.clarification == null

/**
 * The few words of the header for [s], the same in every voice mode, or null when there is nothing to say (idle). An
 * ended attempt is idle too: the problem line says why it ended, and that is rarely the microphone.
 */
fun stateWord(s: TalkUiState): Int? = when {
    s.availability != TalkAvailability.READY -> null
    s.mic == MicState.REQUESTING -> R.string.assistant_mic_starting
    capturing(s.mic) -> R.string.assistant_mic_listening
    s.mic == MicState.SPEAKING -> R.string.assistant_mic_speaking
    s.confirmation != null -> R.string.assistant_talk_answer
    s.mic == MicState.MUTED_BY_POLICY -> R.string.assistant_mic_muted
    s.geminiLive && s.mic == MicState.THINKING -> R.string.assistant_mic_thinking
    s.agentWorking || s.controlling != null -> R.string.assistant_mic_working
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
    AudioProblem.RECOGNIZER_ERROR, AudioProblem.FOCUS_LOST, AudioProblem.FOCUS_DENIED,
    AudioProblem.CAR_MICROPHONE_REFUSED, AudioProblem.PERMISSION_NEEDS_PHONE -> TalkAction.TRY_AGAIN

    AudioProblem.PERMISSION_DENIED, AudioProblem.PERMISSION_REVOKED -> TalkAction.ALLOW_MICROPHONE
    AudioProblem.RECOGNIZER_UNAVAILABLE, AudioProblem.CAR_RECOGNITION_UNAVAILABLE -> TalkAction.NONE
}

/** The problem as [car] can solve it: Android asks for the microphone on the phone alone, and only the phone can be typed on. */
internal fun shownProblem(p: AudioProblem, car: Boolean): Pair<Int, TalkAction> = when {
    car && problemAction(p) == TalkAction.ALLOW_MICROPHONE -> shownProblem(AudioProblem.PERMISSION_NEEDS_PHONE, car)
    !car && p == AudioProblem.RECOGNIZER_UNAVAILABLE -> R.string.assistant_recognition_unavailable to problemAction(p)
    else -> problemText(p) to problemAction(p)
}

/** The action after a notice. What is over with another try offers that; the rest can only be read. */
internal fun noticeAction(n: TalkNotice): TalkAction = when (n) {
    TalkNotice.LIVE_SETUP -> TalkAction.OPEN_SETTINGS
    TalkNotice.LIVE_CONNECTION, TalkNotice.LIVE_RESUMED, TalkNotice.LIVE_AUDIO, TalkNotice.LIVE_NO_SPEECH,
    TalkNotice.LIVE_TIMED_OUT -> TalkAction.TRY_AGAIN

    else -> TalkAction.NONE
}

/** The notice as this display can use it. [carMicrophone]: duplex Talk has no route through the car, however often it is tried. */
internal fun shownNotice(s: TalkUiState, n: TalkNotice, car: Boolean, carMicrophone: Boolean): Pair<Int, TalkAction> = when {
    s.duplex && carMicrophone && n == TalkNotice.LIVE_AUDIO -> R.string.assistant_duplex_no_car to TalkAction.OPEN_SETTINGS
    car && n == TalkNotice.LIVE_SETUP -> R.string.assistant_notice_live_setup_car to noticeAction(n)
    else -> (if (s.duplex) duplexNoticeText(n) else noticeText(n)) to noticeAction(n)
}

/** The affirmative answer of a confirmation: its verb where the kind says exactly what happens, otherwise Yes. */
fun confirmVerb(kind: ConsequenceKind): Int = when (kind) {
    ConsequenceKind.START_PLAYBACK_UNASKED -> R.string.assistant_confirm_play
    ConsequenceKind.APPROVE_AUTOMATION -> R.string.assistant_confirm_approve
    ConsequenceKind.ALLOW_APP -> R.string.assistant_confirm_allow
    ConsequenceKind.DELETE_NAMED_SCREEN, ConsequenceKind.DELETE_AUTOMATION, ConsequenceKind.DELETE_CONTENT ->
        R.string.assistant_confirm_delete

    ConsequenceKind.REPLACE_NAMED_SCREEN, ConsequenceKind.REPLACE_PREFERENCE, ConsequenceKind.REPLACE_CONTENT ->
        R.string.assistant_confirm_replace

    ConsequenceKind.RESET_LAYOUT -> R.string.assistant_confirm_reset
    ConsequenceKind.SEND_MESSAGE -> R.string.assistant_confirm_send
    ConsequenceKind.PLACE_CALL -> R.string.assistant_confirm_call
    ConsequenceKind.REMEMBER_PREFERENCE -> R.string.assistant_confirm_remember
    ConsequenceKind.FORGET_PREFERENCE -> R.string.assistant_confirm_forget
    // A navigation request may be a route or only a map; money and in-app steps are said in the sentence.
    ConsequenceKind.START_NAVIGATION, ConsequenceKind.SPEND_MONEY, ConsequenceKind.SUBMIT_IN_APP,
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

/** What code saw each action do, without what the reply already says. */
internal fun extraLines(e: ConversationEntry.Reply): List<String> =
    e.report.mapNotNull(::reportLine).distinct().filter { it !in e.text }

// ------------------------------------------------------------------------------------------------------- words

/** The bar without anything to report: how to begin, until there is something to go on with. */
internal fun idleTitle(s: TalkUiState): Int =
    if (s.mic == MicState.OFF && s.entries.isEmpty() && s.notice == null && s.micProblem == null && s.failure == null) {
        R.string.assistant_talk_idle
    } else R.string.assistant_mic_off

/** The sentence for a microphone problem. Pure, so the mapping is tested on the JVM. */
fun problemText(p: AudioProblem): Int = when (p) {
    AudioProblem.PERMISSION_DENIED -> R.string.assistant_problem_permission_denied
    AudioProblem.PERMISSION_REVOKED -> R.string.assistant_problem_permission_revoked
    AudioProblem.PERMISSION_NEEDS_PHONE -> R.string.assistant_problem_needs_phone
    AudioProblem.RECOGNIZER_UNAVAILABLE -> R.string.assistant_problem_recognizer_unavailable
    AudioProblem.RECOGNIZER_ERROR -> R.string.assistant_problem_recognizer_failed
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
 * notice or a microphone problem takes that line and Live clears it: that changes remain is then said here.
 */
internal fun carSaysStatus(s: TalkUiState, reply: ConversationEntry.Reply): Boolean = !failed(reply.status) ||
        limitedAfterChange(reply.failure) && (s.failure == null || s.notice != null || s.micProblem != null)

/** The problem line says how [reply]'s turn failed, with its action, so the reply does not say it again. */
internal fun failureShown(s: TalkUiState, reply: ConversationEntry.Reply): Boolean =
    s.failure != null && s.notice == null && s.micProblem == null && failed(reply.status) &&
            s.entries.last { it is ConversationEntry.Reply } == reply

@Composable
private fun kindTitle(k: ResultKind): String = stringResource(
    when (k) {
        ResultKind.PLACES -> R.string.assistant_results_places
        ResultKind.WEB -> R.string.assistant_results_web
        ResultKind.MEDIA -> R.string.assistant_results_media
        ResultKind.APPS -> R.string.assistant_results_apps
        ResultKind.OTHER -> R.string.assistant_results_other
    },
)

/** The words for where a navigation request ended up. Pure, so the mapping is tested on the JVM. */
fun navigationText(shown: NavigationShown): Int = when (shown) {
    NavigationShown.OPENED_ON_PHONE -> R.string.assistant_nav_opened_on_phone
    NavigationShown.SHOWN_IN_PANE -> R.string.assistant_nav_shown_in_pane
    NavigationShown.PLACE_ONLY -> R.string.assistant_nav_place_only
    NavigationShown.UNSPECIFIED -> R.string.assistant_nav_unspecified
}

/** The words for a media search's playback observation; unknown is "could not check", never "unchanged". */
fun playbackText(change: PlaybackChange): Int = when (change) {
    PlaybackChange.UNCHANGED -> R.string.assistant_playback_unchanged
    PlaybackChange.CHANGED -> R.string.assistant_playback_changed
    PlaybackChange.UNVERIFIED -> R.string.assistant_playback_unverified
}

private fun host(url: String): String = runCatching { URI(url).host }.getOrNull() ?: url

// --------------------------------------------------------------------------------------------- the two surfaces

/** A pending decision must be visible even when the conversation was minimized. */
fun talkDetailsVisible(state: TalkUiState, expanded: Boolean): Boolean =
    state.availability == TalkAvailability.READY && (expanded || state.confirmation != null)

/** Do not keep the previous answer on screen while listening to a new request. */
internal fun barReply(state: TalkUiState): ConversationEntry.Reply? =
    if (listening(state.mic) || state.controlling != null || state.failure != null || state.micProblem != null ||
        state.notice != null || (state.geminiLive && state.mic == MicState.THINKING)
    ) null else latestExchange(state).reply

@Composable
private fun TalkBar(
    state: TalkUiState,
    onIntent: (TalkIntent) -> Unit,
    modifier: Modifier,
    car: Boolean,
    carMicrophone: Boolean,
    onClose: (() -> Unit)?,
    onExpand: () -> Unit,
    onOpenSettings: (() -> Unit)? = null,
    onAllowMicrophone: (() -> Unit)? = null,
) {
    val target = if (car) CAR_TARGET else PHONE_TARGET
    val ready = state.availability == TalkAvailability.READY
    Column(modifier.fillMaxWidth().padding(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (ready) {
                MainButton(state, onIntent, car, Modifier)
                val word = stateWord(state)?.let { stringResource(it) }
                val off = stringResource(R.string.assistant_mic_off)
                Row(
                    Modifier.weight(1f).heightIn(min = target)
                        .clickable(
                            role = Role.Button,
                            onClickLabel = stringResource(R.string.assistant_expand_talk),
                            onClick = onExpand
                        )
                        .semantics { if (word == null) stateDescription = off }
                        .padding(start = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        val reply = barReply(state)
                        val status = reply?.let { statusText(it.status, it.failure) }
                        val title = word ?: status ?: reply?.text?.takeIf { it.isNotBlank() }
                            ?: stringResource(idleTitle(state))
                        Text(
                            title,
                            style = if (car) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            // Never said into an open microphone: "Starting" and the opening sound come before it.
                            modifier = Modifier.semantics {
                                if (word != null && !capturing(state.mic)) liveRegion = LiveRegionMode.Polite
                            },
                        )
                        when {
                            state.controlling != null -> ControlRun(state, car)
                            word != null && status != null -> Caption(status, car)
                            word != null && !reply?.text.isNullOrBlank() -> Text(
                                reply.text, style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = labelLines(), overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Icon(
                        painterResource(R.drawable.assistant_ic_chevron), null,
                        Modifier.rotate(-90f), tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                AssistantUnavailable(
                    state.availability, Modifier.weight(1f).padding(start = 8.dp, top = 8.dp), onOpenSettings, car,
                    geminiLive = state.geminiLive,
                )
            }
            SecondaryButton(state, onIntent, car)
            CloseButton(onClose, target)
        }
        if (ready) {
            Problem(state, onIntent, onOpenSettings, onAllowMicrophone, car, carMicrophone)
            RecordingStatus(state, car, onOpen = onExpand)
            VoiceNotes(state, car, carMicrophone, minimized = true)
        }
    }
}

/**
 * The phone's Talk panel, top to bottom: the state and Close; the conversation (it scrolls, the newest at the end),
 * with result lists and clarification choices; one problem sentence; a waiting confirmation; typed input;
 * the round button with Start over; and one line about who hears the microphone ([carMicrophone]: it is the car's).
 *
 * [onClose] closes Talk and keeps the conversation (the host's close); null hides Close. [onOpenSettings] opens the
 * assistant's settings; null leaves the button out and the sentence says where to go. [onAllowMicrophone] opens Android's
 * page for this app.
 */
@Composable
fun TalkSurface(
    state: TalkUiState,
    onIntent: (TalkIntent) -> Unit,
    modifier: Modifier = Modifier,
    onClose: (() -> Unit)? = null,
    onOpenSettings: (() -> Unit)? = null,
    onAllowMicrophone: (() -> Unit)? = null,
    carMicrophone: Boolean = false,
    details: Boolean = true,
    onToggleDetails: (() -> Unit)? = null,
) {
    val ready = state.availability == TalkAvailability.READY
    // Keep a draft through minimize, but never save it across closing Talk or losing permission to type.
    val draft = remember(ready) { mutableStateOf("") }
    if (!details && state.confirmation == null && onToggleDetails != null) {
        TalkBar(
            state, onIntent, modifier, false, carMicrophone, onClose, onToggleDetails, onOpenSettings, onAllowMicrophone,
        )
        return
    }
    Column(
        modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 16.dp),
        // Beside the rail the panel is full height: the controls stay at the bottom, the conversation at the top.
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Header(state, onClose, car = false, onCollapse = onToggleDetails)
            if (!ready) {
                AssistantUnavailable(
                    state.availability,
                    Modifier.padding(end = 8.dp),
                    onOpenSettings,
                    geminiLive = state.geminiLive
                )
                return@Column
            }
            Column(
                Modifier.padding(end = 8.dp).weight(1f, fill = false),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (state.confirmation != null) {
                    Column(
                        Modifier.verticalScroll(
                            androidx.compose.runtime.key(state.confirmation.id) { rememberScrollState() }
                        ),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Confirmation(state, state.confirmation, onIntent, car = false)
                        RecordingStatus(state, car = false)
                    }
                } else {
                    RecordingStatus(state, car = false)
                    Conversation(state, onIntent, Modifier.weight(1f, fill = false))
                    ControlRun(state, car = false)
                    Problem(state, onIntent, onOpenSettings, onAllowMicrophone, car = false, carMicrophone)
                    TypedInput(state, onIntent, draft)
                }
            }
        }
        if (ready) {
            Footer(state, onIntent, car = false, carMicrophone)
        }
    }
}

/**
 * The car's Talk panel. The state and Close; one problem sentence; what you last said and the whole reply to it; a
 * confirmation, or clarification choices, or the results, all of them (it scrolls); the round button with Start over; and
 * who hears the microphone. No text field (the car display has no keyboard), no history, no service or setup details.
 */
@Composable
fun CompactTalkSurface(
    state: TalkUiState,
    onIntent: (TalkIntent) -> Unit,
    modifier: Modifier = Modifier,
    onClose: (() -> Unit)? = null,
    carMicrophone: Boolean = false,
    details: Boolean = true,
    onToggleDetails: (() -> Unit)? = null,
) {
    if (!details && state.confirmation == null && onToggleDetails != null) {
        TalkBar(state, onIntent, modifier, true, carMicrophone, onClose, onToggleDetails)
        return
    }
    val ready = state.availability == TalkAvailability.READY
    Column(
        modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Header(state, onClose, car = true, onCollapse = onToggleDetails)
            if (!ready) {
                AssistantUnavailable(
                    state.availability,
                    Modifier.padding(end = 8.dp),
                    car = true,
                    geminiLive = state.geminiLive
                )
                return@Column
            }
            // Above what scrolls, except under a question, which needs the room.
            if (state.confirmation == null) RecordingStatus(state, car = true, Modifier.padding(end = 8.dp))
            // Never a text field here: the car's display has no keyboard Autobahn can handle, so typing stays on the
            // phone even at Park.
            Column(
                Modifier.weight(1f, fill = false).verticalScroll(
                    androidx.compose.runtime.key(state.confirmation?.id) { rememberScrollState() }
                ).padding(end = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) content@{
                if (state.confirmation != null) {
                    Confirmation(state, state.confirmation, onIntent, car = true)
                    RecordingStatus(state, car = true)
                    return@content
                }
                RecordingControls(state, onIntent, car = true)
                // A previous exchange can fill the car panel. Keep what went wrong above it.
                Problem(state, onIntent, null, null, car = true, carMicrophone)
                val latest = latestExchange(state)
                val clarification = state.clarification
                val results = latest.results?.takeIf { clarification == null }
                latest.you?.let { You(it.text, car = true) }
                latest.reply?.let { r ->
                    if (r.text.isNotBlank()) {
                        Text(
                            r.text,
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    if (carSaysStatus(state, r)) statusText(r.status, r.failure)?.let { Caption(it, car = true) }
                    // Which part of it, where the reply may claim more.
                    if (r.status == TurnStatus.PARTIAL || r.status == TurnStatus.NOT_DONE) {
                        extraLines(r).forEach { Caption(it, car = true) }
                    }
                    // Nobody should wait for guidance that was never started.
                    if (r.navigation == NavigationShown.PLACE_ONLY) {
                        Caption(stringResource(navigationText(NavigationShown.PLACE_ONLY)), car = true)
                    }
                }
                ControlRun(state, car = true)
                when {
                    clarification != null -> Choices(clarification, onIntent, car = true)
                    results != null -> Results(results, onIntent, car = true, next = talkButton(state) == TalkButton.TALK)
                }
            }
        }
        if (ready) Footer(state, onIntent, car = true, carMicrophone)
    }
}

private class Exchange(
    val you: ConversationEntry.You?,
    val reply: ConversationEntry.Reply?,
    val results: ResultGroup?,
)

/** What the car shows: the last thing said and what came back after it. */
private fun latestExchange(s: TalkUiState): Exchange {
    val at = s.entries.indexOfLast { it is ConversationEntry.You }
    val after = if (at < 0) s.entries else s.entries.drop(at + 1)
    return Exchange(
        s.entries.getOrNull(at) as? ConversationEntry.You,
        after.lastOrNull { it is ConversationEntry.Reply } as? ConversationEntry.Reply,
        (after.lastOrNull { it is ConversationEntry.Results } as? ConversationEntry.Results)?.group,
    )
}

// ------------------------------------------------------------------------------------------------- the header

/**
 * The state in a word with a small microphone, and Close. While the microphone is open the word and the glyph are in
 * the accent with three bars. Idle shows no word; the glyph then says "Microphone off" to a screen reader.
 */
@Composable
private fun Header(state: TalkUiState, onClose: (() -> Unit)?, car: Boolean, onCollapse: (() -> Unit)?) {
    val c = MaterialTheme.colorScheme
    val target = if (car) CAR_TARGET else PHONE_TARGET
    val word = stateWord(state)?.let { stringResource(it) }
    val live = state.availability == TalkAvailability.READY && listening(state.mic)
    val idle = stringResource(R.string.assistant_mic_off)
    val tint = if (live) c.primary else c.onSurfaceVariant
    Row(Modifier.fillMaxWidth().heightIn(min = target), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier
                .weight(1f)
                .semantics(mergeDescendants = true) {
                    // Never said into an open microphone: "Starting" and the opening sound come before it.
                    if (!capturing(state.mic)) liveRegion = LiveRegionMode.Polite
                    if (word == null) contentDescription = idle
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val off = state.availability != TalkAvailability.READY || state.mic == MicState.ERROR ||
                    state.mic == MicState.MUTED_BY_POLICY
            Icon(
                painterResource(if (off) R.drawable.assistant_ic_mic_off else R.drawable.assistant_ic_mic),
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(if (car) 32.dp else 24.dp),
            )
            if (word != null) {
                Spacer(Modifier.width(8.dp))
                Text(
                    word,
                    style = if (car) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
                    color = if (live) c.primary else c.onSurface,
                    maxLines = labelLines(),
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (live && state.mic != MicState.REQUESTING) {
                Spacer(Modifier.width(12.dp))
                LevelBars(state.mic, c.primary, if (car) 24.dp else 18.dp)
            }
        }
        if (onCollapse != null) {
            IconButtonLabelled(
                R.drawable.assistant_ic_chevron, stringResource(R.string.assistant_collapse_talk),
                onCollapse, modifier = Modifier.rotate(90f), size = target,
            )
        }
        CloseButton(onClose, target)
    }
}

@Composable
private fun CloseButton(onClose: (() -> Unit)?, target: Dp) {
    if (onClose == null) return
    IconButtonLabelled(
        R.drawable.assistant_ic_close,
        stringResource(R.string.assistant_close),
        onClose,
        size = target,
        onClickLabel = stringResource(R.string.assistant_close_action),
        modifier = Modifier.testTag(TAG_CLOSE),
    )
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

// ---------------------------------------------------------------------------------------- recording a workflow

/**
 * That a workflow is being recorded, and how many steps it has. It has a mark and a place of its own: no microphone, no
 * red dot and nothing that moves, because no audio is recorded. In the bar a press on it ([onOpen]) leads to Finish and
 * Discard.
 */
@Composable
private fun RecordingStatus(state: TalkUiState, car: Boolean, modifier: Modifier = Modifier, onOpen: (() -> Unit)? = null) {
    val steps = recordingSteps(state) ?: return
    val c = MaterialTheme.colorScheme
    // A screen reader would say a new count into the open microphone.
    val announce = !listening(state.mic)
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(CONTROL_CORNER))
            .background(c.surfaceVariant)
            .then(
                if (onOpen == null) Modifier else Modifier
                    .heightIn(min = if (car) CAR_TARGET else PHONE_TARGET)
                    .clickable(
                        role = Role.Button, onClickLabel = stringResource(R.string.assistant_expand_talk), onClick = onOpen,
                    ),
            )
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
            if (onOpen != null) Caption(stringResource(R.string.assistant_recording_expand), car)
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

/** Stable handles for tests: the round button, Close and Start over. */
const val TAG_MAIN_BUTTON: String = "talk_main_button"
const val TAG_CLOSE: String = "talk_close"
const val TAG_START_OVER: String = "talk_start_over"

// ------------------------------------------------------------------------------------------------- the controls

@Composable
private fun Footer(state: TalkUiState, onIntent: (TalkIntent) -> Unit, car: Boolean, carMicrophone: Boolean) {
    Column(
        Modifier.fillMaxWidth().padding(top = 12.dp, end = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.fillMaxWidth()) {
            if (canStartOver(state)) StartOver(onIntent, car, Modifier.align(Alignment.CenterStart))
            MainButton(state, onIntent, car, Modifier.align(Alignment.Center))
            Box(Modifier.align(Alignment.CenterEnd)) { SecondaryButton(state, onIntent, car) }
        }
        VoiceNotes(state, car, carMicrophone, minimized = false)
    }
}

/**
 * The one line about the microphone: whose it is and who hears it. Only an open one is said to be heard, and starting is
 * not yet open. Closed, whoever outside this phone would hear it is named before the press; the bar has no room for that
 * unless a press has just been made, or a cloud service would be the one.
 */
internal fun voiceNote(state: TalkUiState, carMicrophone: Boolean, minimized: Boolean): Int? = when {
    state.mic == MicState.MUTED_BY_POLICY -> R.string.assistant_mic_waits
    state.geminiLive && capturing(state.mic) -> when {
        state.duplex -> R.string.assistant_duplex_streaming
        carMicrophone -> R.string.assistant_live_streaming_car
        else -> R.string.assistant_live_streaming
    }

    state.geminiLive ->
        if (state.duplex) R.string.assistant_duplex_voice_short else R.string.assistant_live_voice_short

    capturing(state.mic) -> when (state.recognition) {
        RecognitionMode.RECOGNIZER_SERVICE ->
            if (carMicrophone) R.string.assistant_hears_car_service else R.string.assistant_hears_phone_service

        RecognitionMode.ON_DEVICE ->
            if (carMicrophone) R.string.assistant_hears_car_device else R.string.assistant_hears_phone_device

        RecognitionMode.UNAVAILABLE -> if (carMicrophone) R.string.assistant_hears_car else R.string.assistant_hears_phone
    }

    state.recognition == RecognitionMode.RECOGNIZER_SERVICE && (!minimized || listening(state.mic)) ->
        R.string.assistant_hears_service_later

    else -> null
}

/** What else goes where, one press away from [voiceNote]. Not while something runs, listens or asks. */
internal fun voiceDetail(state: TalkUiState): Int? = when {
    state.confirmation != null || state.agentWorking || listening(state.mic) || state.mic == MicState.MUTED_BY_POLICY -> null
    state.geminiLive -> if (state.duplex) R.string.assistant_duplex_voice_detail else R.string.assistant_live_voice_detail
    state.recognition == RecognitionMode.RECOGNIZER_SERVICE -> R.string.assistant_recognition_service
    else -> null
}

@Composable
private fun VoiceNotes(state: TalkUiState, car: Boolean, carMicrophone: Boolean, minimized: Boolean) {
    val line = voiceNote(state, carMicrophone, minimized)?.let { stringResource(it) }
    val detail = if (car || minimized) null else voiceDetail(state)?.let { stringResource(it) }
    if (line != null && detail != null) VoiceDetails(line, detail)
    else line?.let { Caption(it, car, center = !minimized) }
    if (state.confirmation != null && state.micProblem != null && (state.geminiLive || state.mic == MicState.ERROR)) {
        // No retry action while a decision is pending.
        Caption(stringResource(shownProblem(state.micProblem, car).first), car, center = !minimized)
    }
    if (state.agentWorking && state.confirmation == null) {
        // The header gives the mic priority over the task during a voice turn.
        val note = when {
            state.mic != MicState.OFF && state.mic != MicState.ERROR -> R.string.assistant_live_agent_working
            canInterruptReply(state) -> R.string.assistant_live_interject
            else -> return
        }
        Caption(stringResource(note), car, center = !minimized)
    }
}

/** [line] with the rest of it in place: opening settings for that would close Talk. */
@Composable
private fun VoiceDetails(line: String, detail: String) {
    var open by remember { mutableStateOf(false) }
    val label = stringResource(if (open) R.string.assistant_voice_details_hide else R.string.assistant_voice_details)
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(
            Modifier
                .heightIn(min = PHONE_TARGET)
                .clip(RoundedCornerShape(CONTROL_CORNER))
                .clickable(role = Role.Button) { open = !open }
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f, fill = false)) { Caption(line, car = false) }
            Spacer(Modifier.width(8.dp))
            Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface)
        }
        if (open) Caption(detail, car = false, center = true)
    }
}

@Composable
private fun SecondaryButton(state: TalkUiState, onIntent: (TalkIntent) -> Unit, car: Boolean) {
    val button = secondaryButton(state) ?: return
    val label = when (button) {
        TalkButton.TALK -> when {
            state.confirmation != null -> R.string.assistant_answer_by_voice
            state.agentWorking -> R.string.assistant_talk
            else -> R.string.assistant_interrupt_reply
        }
        TalkButton.STOP_LISTENING -> stopListeningLabel(state)
        TalkButton.STOP_SPEAKING -> R.string.assistant_stop_speaking
        TalkButton.STOP -> stopLabel(state)
    }
    IconButtonLabelled(
        if (button == TalkButton.STOP) R.drawable.assistant_ic_stop else R.drawable.assistant_ic_mic,
        stringResource(label), { onIntent(button.intent()) }, size = if (car) CAR_TARGET else PHONE_TARGET,
        // The same glyph also opens a closed microphone.
        filled = button == TalkButton.STOP_LISTENING,
    )
}

/**
 * The round button: a microphone (Talk), the same filled with the accent while listening, a stop glyph while something
 * works or speaks. Dim while the microphone is paused.
 */
@Composable
private fun MainButton(state: TalkUiState, onIntent: (TalkIntent) -> Unit, car: Boolean, modifier: Modifier) {
    val c = MaterialTheme.colorScheme
    val b = talkButton(state)
    val description = stringResource(
        when (b) {
            TalkButton.TALK -> R.string.assistant_talk
            TalkButton.STOP_LISTENING -> stopListeningLabel(state)
            TalkButton.STOP_SPEAKING -> R.string.assistant_stop_speaking
            TalkButton.STOP -> stopLabel(state)
        },
    )
    val filled = b == TalkButton.STOP_LISTENING
    val enabled = canPress(state)
    Box(
        modifier
            .size(if (car) CAR_TARGET else 64.dp)
            .clip(CircleShape)
            .background(if (filled) c.primary else c.surfaceVariant)
            .clickable(enabled = enabled, role = Role.Button) { onIntent(b.intent()) }
            .semantics { contentDescription = description }
            .testTag(TAG_MAIN_BUTTON),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painterResource(
                when {
                    b == TalkButton.STOP || b == TalkButton.STOP_SPEAKING -> R.drawable.assistant_ic_stop
                    enabled -> R.drawable.assistant_ic_mic
                    else -> R.drawable.assistant_ic_mic_off
                },
            ),
            contentDescription = null,
            tint = if (filled) c.onPrimary else if (enabled) c.onSurface else c.onSurfaceVariant,
            modifier = Modifier.size(if (car) 36.dp else 28.dp),
        )
    }
}

/** End, said plainly: it forgets this conversation (Close keeps it). */
@Composable
private fun StartOver(onIntent: (TalkIntent) -> Unit, car: Boolean, modifier: Modifier) {
    Box(
        modifier
            .heightIn(min = if (car) CAR_TARGET else PHONE_TARGET)
            .clip(RoundedCornerShape(CONTROL_CORNER))
            .clickable(role = Role.Button, onClickLabel = stringResource(R.string.assistant_start_over_action)) {
                onIntent(TalkIntent.End)
            }
            .testTag(TAG_START_OVER)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            stringResource(R.string.assistant_start_over),
            style = if (car) MaterialTheme.typography.titleMedium else MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = labelLines(),
        )
    }
}

@Composable
private fun Caption(text: String, car: Boolean, center: Boolean = false) = Text(
    text,
    style = if (car) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodySmall,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    textAlign = if (center) TextAlign.Center else null,
    modifier = if (center) Modifier.fillMaxWidth() else Modifier,
)

/** A quiet text action (Try again, Open settings) at the end of a problem sentence. */
@Composable
private fun TextAction(label: String, car: Boolean, onClick: () -> Unit) {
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
    geminiLive: Boolean = false,
) {
    if (availability == TalkAvailability.READY) return
    val off = availability == TalkAvailability.OFF
    val c = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth().padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val title = when {
            !off && geminiLive ->
                if (car) R.string.assistant_notice_live_setup_car else R.string.assistant_notice_live_setup

            car -> if (off) R.string.assistant_off_car else R.string.assistant_needs_provider_car
            off -> R.string.assistant_off_title
            else -> R.string.assistant_needs_provider_title
        }
        Text(
            stringResource(title),
            style = if (car) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
            color = c.onSurface,
        )
        // The button goes there; only without it does the way need words.
        if (!car && onOpenSettings == null && (off || !geminiLive)) BodyText(stringResource(R.string.assistant_set_up_in_settings))
        Caption(stringResource(R.string.assistant_mic_is_off), car)
        if (!car && onOpenSettings != null) {
            BigButton(stringResource(R.string.assistant_open_settings), null, onOpenSettings, Modifier.fillMaxWidth())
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

/**
 * A Live notice must not mask a microphone or permission problem. Only the displayed notice can be dismissed;
 * the underlying problem belongs to the audio port.
 */
@Composable
private fun Problem(
    state: TalkUiState,
    onIntent: (TalkIntent) -> Unit,
    onOpenSettings: (() -> Unit)?,
    onAllowMicrophone: (() -> Unit)?,
    car: Boolean,
    carMicrophone: Boolean,
) {
    val problem = state.micProblem
    val notice = state.notice.takeUnless { state.geminiLive && problem != null }
    val failure = state.failure
    val (text, action) = when {
        notice != null -> shownNotice(state, notice, car, carMicrophone).let { (words, next) -> stringResource(words) to next }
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
    val elsewhere = car && action == TalkAction.OPEN_SETTINGS && notice != TalkNotice.LIVE_SETUP
    // It ends by itself, and is no fault to look at meanwhile.
    val passes = notice == TalkNotice.LIVE_RECONNECTING
    ProblemRow(
        if (elsewhere) "$text ${stringResource(R.string.assistant_on_your_phone)}" else text,
        press?.let { stringResource(label) to it }, car, warning = !passes,
        onDismiss = if (notice != null && press == null && !passes) ({ onIntent(TalkIntent.DismissNotice) }) else null,
    )
}

/** The sentence for a notice. Pure, so the mapping is tested on the JVM. */
fun noticeText(n: TalkNotice): Int = when (n) {
    TalkNotice.ASSISTANT_OFF -> R.string.assistant_off_title
    TalkNotice.NEEDS_PROVIDER -> R.string.assistant_needs_provider_title
    TalkNotice.SELECTION_REFUSED -> R.string.assistant_notice_selection_refused
    TalkNotice.CONFIRMATION_PENDING -> R.string.assistant_notice_confirmation_pending
    TalkNotice.LIVE_SETUP -> R.string.assistant_notice_live_setup
    TalkNotice.LIVE_CONNECTION -> R.string.assistant_notice_live_connection
    TalkNotice.LIVE_UNREACHABLE -> R.string.assistant_notice_live_unreachable
    TalkNotice.LIVE_RECONNECTING -> R.string.assistant_notice_live_reconnecting
    TalkNotice.LIVE_RESUMED -> R.string.assistant_notice_live_resumed
    TalkNotice.LIVE_AUDIO -> R.string.assistant_notice_live_audio
    TalkNotice.LIVE_NO_SPEECH -> R.string.assistant_notice_live_no_speech
    TalkNotice.LIVE_TIMED_OUT -> R.string.assistant_notice_live_timed_out
    TalkNotice.WORKFLOW_NOT_SENT -> R.string.assistant_workflow_not_sent
}

/** [noticeText] in duplex, whose service need not be Gemini and which never listens another way instead. */
internal fun duplexNoticeText(n: TalkNotice): Int = when (n) {
    TalkNotice.LIVE_RECONNECTING -> R.string.assistant_duplex_reconnecting
    TalkNotice.LIVE_UNREACHABLE -> R.string.assistant_notice_live_connection
    else -> noticeText(n)
}

@Composable
private fun ProblemRow(
    text: String,
    action: Pair<String, () -> Unit>?,
    car: Boolean,
    warning: Boolean,
    onDismiss: (() -> Unit)?,
) {
    val c = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().semantics(mergeDescendants = false) { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (warning) {
            WarningMark(car)
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text,
            style = if (car) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium,
            color = c.onSurface,
            modifier = Modifier.weight(1f),
        )
        action?.let { (label, press) -> TextAction(label, car, press) }
        if (onDismiss != null) {
            IconButtonLabelled(
                R.drawable.assistant_ic_close,
                stringResource(R.string.assistant_dismiss),
                onDismiss,
                size = if (car) CAR_TARGET else PHONE_TARGET,
            )
        }
    }
}

@Composable
private fun WarningMark(car: Boolean) = Icon(
    painterResource(R.drawable.assistant_ic_warning),
    contentDescription = null,
    tint = MaterialTheme.colorScheme.error,
    modifier = Modifier.size(if (car) 24.dp else 20.dp),
)

// ----------------------------------------------------------------------------------------------- conversation

@Composable
private fun Conversation(state: TalkUiState, onIntent: (TalkIntent) -> Unit, modifier: Modifier) {
    val list = rememberLazyListState()
    val clarification = state.clarification
    val recording = recordingSteps(state) != null
    val count = state.entries.size + (if (state.hiddenEarlier > 0) 1 else 0) + (if (recording) 1 else 0) +
            (if (clarification != null) 1 else 0)
    // A Live transcript can land before a streaming reply, changing neither the last id nor the capped size.
    LaunchedEffect(state.nextId, clarification, recording) {
        if (count > 0) list.animateScrollToItem(count - 1)
    }
    LazyColumn(modifier.fillMaxWidth(), state = list, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (state.hiddenEarlier > 0) {
            item(key = "earlier") { Caption(stringResource(R.string.assistant_earlier_hidden), car = false) }
        }
        items(state.entries, key = { it.id }) { e ->
            when (e) {
                is ConversationEntry.You -> You(e.text, car = false)
                is ConversationEntry.Reply -> Reply(e, sayStatus = !failureShown(state, e))
                is ConversationEntry.Results ->
                    Results(e.group, onIntent, car = false, next = talkButton(state) == TalkButton.TALK)
            }
        }
        if (recording) item(key = "recording") { RecordingControls(state, onIntent, car = false) }
        if (clarification != null) item(key = "clarification") { Choices(clarification, onIntent, car = false) }
    }
}

/** What you said: muted, two lines at most. */
@Composable
private fun You(text: String, car: Boolean) = Text(
    text,
    style = if (car) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    maxLines = 2,
    overflow = TextOverflow.Ellipsis,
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

/** [next]: the person can go on now, so a chosen row says how. A press on one only chooses it. */
@Composable
private fun Results(g: ResultGroup, onIntent: (TalkIntent) -> Unit, car: Boolean, next: Boolean) {
    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!car) {
            val time = remember(g.retrievedAtMs) {
                DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(g.retrievedAtMs))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    kindTitle(g.kind), style = MaterialTheme.typography.titleSmall, color = c.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    stringResource(R.string.assistant_retrieved, time),
                    style = MaterialTheme.typography.labelMedium,
                    color = c.onSurfaceVariant
                )
            }
            g.playback?.let { BodyText(stringResource(playbackText(it)), muted = it == PlaybackChange.UNCHANGED) }
        }
        g.service?.let { Caption(it, car) }
        if (!g.verified) {
            BodyText(
                g.unverifiedReason?.takeIf { !car }?.let { stringResource(R.string.assistant_unverified, it) }
                    ?: stringResource(R.string.assistant_unverified_plain),
                warning = true,
            )
        }
        g.rows.forEach { r -> ResultRowView(g, r, onIntent, car) }
        if (next && g.rows.any { it.selected }) {
            Caption(stringResource(if (car) R.string.assistant_row_chosen_car else R.string.assistant_row_chosen), car)
        }
    }
}

/** A plain row: the whole row is the target; the chosen one shows a check. Title and one line on the car. */
@Composable
private fun ResultRowView(g: ResultGroup, r: ResultRow, onIntent: (TalkIntent) -> Unit, car: Boolean) {
    ChoiceRow(
        title = r.title,
        detail = r.detail,
        extra = r.sourceUrl?.takeIf { !car }?.let { stringResource(R.string.assistant_source, host(it)) },
        selected = r.selected,
        car = car,
        clickLabel = stringResource(R.string.assistant_select_item),
    ) { onIntent(TalkIntent.TapResult(g.resultId, r.itemId)) }
}

@Composable
private fun ChoiceRow(
    title: String,
    detail: String?,
    extra: String?,
    selected: Boolean,
    car: Boolean,
    clickLabel: String,
    onClick: () -> Unit,
) {
    val c = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = if (car) CAR_TARGET else PHONE_TARGET)
            .clip(RoundedCornerShape(CONTROL_CORNER))
            .background(c.surfaceVariant)
            .clickable(role = Role.Button, onClickLabel = clickLabel, onClick = onClick)
            .semantics { this.selected = selected }
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = if (car) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
                color = c.onSurface,
                maxLines = if (car) labelLines() else 2,
                overflow = TextOverflow.Ellipsis,
            )
            detail?.let {
                Text(
                    it,
                    style = if (car) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium,
                    color = c.onSurfaceVariant,
                    maxLines = if (car) labelLines() else 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            extra?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.labelMedium,
                    color = c.onSurfaceVariant,
                    maxLines = labelLines()
                )
            }
        }
        if (selected) {
            Spacer(Modifier.width(12.dp))
            Icon(
                painterResource(R.drawable.assistant_ic_check),
                contentDescription = null,
                tint = c.primary,
                modifier = Modifier.size(24.dp),
            )
        }
    }
}

/** A clarification's candidates as rows. The question is the reply just above (the turn's reply is the question). */
@Composable
private fun Choices(c: ClarificationUi, onIntent: (TalkIntent) -> Unit, car: Boolean) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        c.candidates.forEach { cand ->
            ChoiceRow(
                title = cand.label, detail = null, extra = null, selected = false, car = car,
                clickLabel = stringResource(R.string.assistant_select_item),
            ) { onIntent(TalkIntent.Pick(cand)) }
        }
    }
}

/**
 * The visible side of `ConfirmationPort`: exactly what will happen, then No and the affirmative answer side by side.
 * Only a press on the affirmative or, except in duplex, a spoken yes runs it; Stop, Close and Talk going off screen
 * answer No. That a step can cost money is said first: the question itself only names the control.
 */
@Composable
private fun Confirmation(state: TalkUiState, c: ConfirmationUi, onIntent: (TalkIntent) -> Unit, car: Boolean) {
    val height = if (car) 76 else 56
    Column(
        Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (c.kind == ConsequenceKind.SPEND_MONEY) Row(verticalAlignment = Alignment.CenterVertically) {
            WarningMark(car)
            Spacer(Modifier.width(8.dp))
            val cost = stringResource(R.string.assistant_confirm_cost)
            if (car) QuestionLine(cost) else Text(
                cost, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface,
            )
        }
        // Never cut short: this is the whole of what a yes allows.
        if (car) Column(Modifier.fillMaxWidth()) { c.whatWillHappen.lines().forEach { QuestionLine(it) } }
        else Text(
            c.whatWillHappen,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        confirmNote(c)?.let { Caption(stringResource(it), car) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            BigButton(
                stringResource(R.string.assistant_confirm_no), null,
                { onIntent(TalkIntent.Answer(c.id, approved = false)) },
                Modifier.weight(1f), minHeight = height,
            )
            BigButton(
                stringResource(confirmVerb(c)), null,
                { onIntent(TalkIntent.Answer(c.id, approved = true)) },
                Modifier.weight(1f), primary = true, minHeight = height,
            )
        }
        // Something else was pressed or typed meanwhile: why nothing came of it.
        val pending = state.notice == TalkNotice.CONFIRMATION_PENDING
        Caption(stringResource(if (pending) noticeText(TalkNotice.CONFIRMATION_PENDING) else answerHint(state)), car)
    }
}

/**
 * One line of a question on the car display. The knob scrolls only to what can take the focus: without a stop at every
 * line it would go from the top of a long workflow straight to the buttons, past steps nobody saw.
 */
@Composable
private fun QuestionLine(text: String) {
    val source = remember { MutableInteractionSource() }
    Text(
        text,
        style = MaterialTheme.typography.titleLarge,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = if (text.isBlank()) Modifier else Modifier
            .fillMaxWidth()
            .indication(source, LocalIndication.current)
            .focusable(interactionSource = source)
            .padding(horizontal = 8.dp, vertical = 4.dp),
    )
}

@Composable
private fun TypedInput(state: TalkUiState, onIntent: (TalkIntent) -> Unit, draft: MutableState<String>) {
    var text by draft
    val send = {
        if (text.isNotBlank()) {
            onIntent(TalkIntent.Send(text))
            text = ""
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            modifier = Modifier.weight(1f),
            placeholder = { Text(stringResource(R.string.assistant_type_hint)) },
            singleLine = false,
            maxLines = 4,
            textStyle = MaterialTheme.typography.bodyLarge,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { send() }),
        )
        Spacer(Modifier.width(4.dp))
        IconButtonLabelled(
            R.drawable.assistant_ic_send,
            stringResource(R.string.assistant_send),
            send,
            enabled = text.isNotBlank(),
        )
    }
}
