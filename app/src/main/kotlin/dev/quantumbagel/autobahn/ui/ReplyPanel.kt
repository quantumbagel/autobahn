// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.maxLength
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.assistant.android.ui.Reading
import dev.quantumbagel.autobahn.banners.BannerSlot
import dev.quantumbagel.autobahn.banners.HearingProblem
import dev.quantumbagel.autobahn.banners.HomeBanner
import dev.quantumbagel.autobahn.banners.MessageReply
import dev.quantumbagel.autobahn.banners.MessageReply.Step
import dev.quantumbagel.autobahn.banners.SpokenMessages
import dev.quantumbagel.autobahn.talk.TalkMicrophone
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor

/**
 * Answering a message: say it, pick a short answer or, on the phone, type it. On the car display Reply starts to listen.
 * Whatever was chosen is shown first; only Send passes it on, and it is last: a second tap on Done, which was where the row
 * above it is now, must not send. [handed] runs once the posting app has it.
 */
@Composable
internal fun ReplyPanel(item: HomeBanner, messages: SpokenMessages, reply: MessageReply, handed: () -> Unit) {
    // Not rememberSaveable: what was written stays in memory and leaves it with the panel.
    val draft = remember(reply) { TextFieldState() }
    var tried by remember(reply) { mutableStateOf<String?>(null) }
    DisposableEffect(reply) {
        onDispose {
            reply.cancel()
            draft.wipe()
        }
    }
    val onCar = LocalDashSurface.current == DashSurface.CAR
    LaunchedEffect(reply) { if (onCar) reply.openOnCar() }
    val step by reply.step.collectAsState()
    val microphone by messages.ear.microphone.collectAsState()
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Dash.space2)) {
        when (val now = step) {
            is Step.Choose -> {
                val trouble = now.problem?.let(::hearingProblem) ?: when {
                    now.silence -> R.string.message_nothing_heard
                    now.interrupted -> R.string.reply_interrupted
                    else -> null
                }
                if (trouble != null) Said(stringResource(trouble))
                if (!onCar) TypedReply(draft) { reply.choose(it) }
                val again = trouble != null && onCar
                val say = stringResource(if (again) R.string.message_again else R.string.message_say)
                when {
                    now.problem?.lasting == true -> Unit
                    onCar -> PrimaryButton(say, reply::dictate, Modifier.fillMaxWidth(), icon = R.drawable.ic_mic)
                    else -> SecondaryButton(say, reply::dictate, Modifier.fillMaxWidth(), icon = R.drawable.ic_mic)
                }
                ShortAnswers(item, reply)
            }

            is Step.Listening -> {
                Said(stringResource(if (now.speaking) R.string.message_go_on else R.string.message_listening))
                microphone?.let {
                    val which = if (it == TalkMicrophone.CAR) R.string.talk_mic_car else R.string.talk_mic_phone
                    Body(stringResource(which), muted = true)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(Dash.space2)) {
                    SecondaryButton(stringResource(R.string.action_cancel), reply::cancel, Modifier.weight(1f))
                    PrimaryButton(
                        stringResource(R.string.message_done), reply::finish, Modifier.weight(1f), enabled = now.speaking,
                    )
                }
                ShortAnswers(item, reply)
            }

            is Step.Review -> {
                Body(stringResource(R.string.message_check), muted = true)
                Reading(now.text, MaterialTheme.typography.titleLarge, onCar, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                now.unread?.let { Body(stringResource(spokenProblem(it)), muted = true) }
                Row(horizontalArrangement = Arrangement.spacedBy(Dash.space2)) {
                    SecondaryButton(stringResource(if (onCar) R.string.message_again else R.string.home_banner_edit), {
                        if (onCar) reply.dictate() else {
                            draft.setTextAndPlaceCursorAtEnd(now.text)
                            reply.again()
                        }
                    }, Modifier.weight(1f), icon = if (onCar) R.drawable.ic_mic else null)
                    HearOrStop(now.reading, { if (now.reading) reply.cancel() else reply.readBack() }, Modifier.weight(1f))
                }
                PrimaryButton(stringResource(R.string.home_banner_send), {
                    tried = now.text
                    if (reply.send()) handed()
                }, Modifier.fillMaxWidth())
            }

            // The app may have it all the same, so it is not offered again; the words are there to use on the phone.
            Step.NotSent -> {
                Said(stringResource(R.string.home_banner_send_failed))
                tried?.let { Reading(it, MaterialTheme.typography.bodyLarge, onCar) }
            }
        }
    }
}

/** What is going on or would be sent, large enough for a glance and said by a screen reader when it changes. */
@Composable
private fun Said(text: String) = Text(
    text, Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
    style = MaterialTheme.typography.titleLarge, color = LocalPalette.current.onSurface.toColor(),
)

@Composable
private fun ShortAnswers(item: HomeBanner, reply: MessageReply) {
    val own = stringArrayResource(R.array.message_short_answers)
    for (answer in item.choices.ifEmpty { own.asList() }) {
        SecondaryButton(answer, { reply.choose(answer) }, Modifier.fillMaxWidth())
    }
}

@Composable
private fun TypedReply(draft: TextFieldState, review: (String) -> Unit) {
    // The secure input path keeps the draft out of the keyboard's memory, without masking what the sender must check.
    OutlinedSecureTextField(
        state = draft,
        label = { Text(stringResource(R.string.home_banner_reply)) },
        textObfuscationMode = TextObfuscationMode.Visible,
        inputTransformation = InputTransformation.maxLength(BannerSlot.MAX_REPLY),
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Password, autoCorrectEnabled = false, imeAction = ImeAction.Done,
        ),
        modifier = Modifier.fillMaxWidth(),
    )
    PrimaryButton(
        stringResource(R.string.home_banner_review), { review(draft.text.toString()) },
        Modifier.fillMaxWidth(), enabled = draft.text.isNotBlank(),
    )
}

/** Trying again would fail the same way. */
internal val HearingProblem.lasting: Boolean
    get() = this == HearingProblem.NO_RECOGNIZER

@StringRes
internal fun hearingProblem(problem: HearingProblem): Int = when (problem) {
    HearingProblem.PERMISSION -> R.string.message_mic_denied
    HearingProblem.PERMISSION_ON_PHONE -> R.string.message_mic_on_phone
    HearingProblem.NO_RECOGNIZER -> R.string.message_no_recognizer
    HearingProblem.MICROPHONE -> R.string.message_mic_failed
    HearingProblem.SOUND_BUSY -> R.string.message_sound_busy
    HearingProblem.NETWORK -> R.string.message_no_network
    HearingProblem.TOOK_TOO_LONG -> dev.quantumbagel.autobahn.assistant.android.R.string.assistant_notice_took_too_long
    HearingProblem.FAILED -> R.string.message_hear_failed
}
