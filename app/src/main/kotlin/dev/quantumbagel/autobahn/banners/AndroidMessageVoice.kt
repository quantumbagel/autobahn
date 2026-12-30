// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.banners

import android.content.Context
import android.os.Build
import dev.quantumbagel.autobahn.assistant.android.audio.AndroidAudioFocus
import dev.quantumbagel.autobahn.assistant.android.audio.AndroidMicPermission
import dev.quantumbagel.autobahn.assistant.android.audio.AndroidSpeechInput
import dev.quantumbagel.autobahn.assistant.android.audio.AndroidSpeechOutput
import dev.quantumbagel.autobahn.assistant.android.audio.AndroidSuppliedAudio
import dev.quantumbagel.autobahn.assistant.android.audio.FallbackSpeechInput
import dev.quantumbagel.autobahn.assistant.android.audio.FileSynthesizer
import dev.quantumbagel.autobahn.assistant.android.audio.MainPoster
import dev.quantumbagel.autobahn.assistant.android.audio.MicPermissionRequester
import dev.quantumbagel.autobahn.assistant.android.audio.OwnerThreadPcmRecognizer
import dev.quantumbagel.autobahn.assistant.android.audio.OwnerThreadSpeechInput
import dev.quantumbagel.autobahn.assistant.android.audio.PcmFormat
import dev.quantumbagel.autobahn.assistant.android.audio.PipedPcmRecognizer
import dev.quantumbagel.autobahn.assistant.android.audio.SpeechPreferences
import dev.quantumbagel.autobahn.assistant.android.audio.TalkSounds
import dev.quantumbagel.autobahn.assistant.android.audio.caughtUp
import dev.quantumbagel.autobahn.assistant.voice.MicState
import dev.quantumbagel.autobahn.car.CarProjection
import dev.quantumbagel.autobahn.car.audio.ReplyOutcome
import dev.quantumbagel.autobahn.link.message.AudioConfig
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeoutOrNull

// The platform side of messages by voice, over the assistant library's own speech classes. Implemented but unverified on
// a device; the logic it feeds (MessageVoice, MessageReader) is tested on the JVM.

/** [MessageVoice] on this phone. [car] is where to play while a car display runs. [alarm]: on the phone it is heard as an alarm is. */
internal fun androidMessageVoice(context: Context, sounds: () -> TalkSounds, car: () -> CarSpeaker?, alarm: Boolean = false): MessageVoice =
    MessageVoice({ openOfflineVoice(context, alarm) }, { AndroidAudioFocus(context, alarm) }, car, sounds)

/** The car's own audio channel, through the converting player the assistant's replies use. */
internal object ProjectionSpeaker : CarSpeaker {
    /** A car that stated no speaker leaves the sound to this device, which may well be playing over its Bluetooth. */
    val present: Boolean get() = CarProjection.state.value.audioFormats?.reply != null

    override fun canPlay(source: AudioConfig) = CarProjection.canPlayReply(source)

    override suspend fun play(pcm: Flow<ByteArray>, source: AudioConfig): ReplyOutcome =
        CarProjection.playReply(pcm, source)
}

/**
 * The microphone and recognizer Talk would use: the car's while a car display runs, this device's otherwise. A car whose
 * microphone cannot be used never turns into a recording by the phone.
 */
internal fun androidMessageEar(
    context: Context,
    scope: CoroutineScope,
    projecting: () -> Boolean,
    sounds: () -> TalkSounds,
    wanted: () -> SpeechPreferences,
    requester: () -> MicPermissionRequester?,
): MessageEar {
    val main = MainPoster()
    val here by lazy {
        OwnerThreadSpeechInput(
            FallbackSpeechInput(
                AndroidSpeechInput(context, onDevice = true, wanted), AndroidSpeechInput(context, onDevice = false, wanted),
                language = { wanted().language },
            ),
            main,
        )
    }
    val supplied by lazy {
        val platform =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) AndroidSuppliedAudio(context, wanted) else null
        OwnerThreadPcmRecognizer(PipedPcmRecognizer(platform, scope, main, language = { wanted().language }), main)
    }

    fun car(): Ear {
        val stated = CarProjection.state.value.audioFormats?.microphone ?: return Ear(null, HearingProblem.MICROPHONE)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return Ear(null, HearingProblem.NEEDS_ANDROID_13)
        val format = PcmFormat(stated.sampleRate, stated.channels, stated.bitsPerSample)
        return Ear(CarSpeechInput(supplied, { CarProjection.openMicrophone().map { it.pcm } }, format))
    }
    return MessageEar(
        { if (projecting()) car() else Ear(here) },
        AndroidMicPermission(context, requester), sounds, settled = main::caughtUp,
    ) { AndroidAudioFocus(context) }
}

internal fun talkActivity(mic: MicState): TalkActivity = when (mic) {
    MicState.REQUESTING, MicState.LISTENING, MicState.HEARING_SPEECH, MicState.SPEAKING -> TalkActivity.AUDIBLE
    MicState.THINKING -> TalkActivity.WORKING
    MicState.OFF, MicState.MUTED_BY_POLICY, MicState.ERROR -> TalkActivity.NONE
}

/** Fails closed: an engine that cannot be held to an installed offline voice reads nothing. */
private suspend fun openOfflineVoice(context: Context, alarm: Boolean): OfflineVoice? {
    val engine = try {
        AndroidSpeechOutput(context, MainPoster(), offlineOnly = true, alarm = alarm)
    } catch (_: RuntimeException) {
        return null
    }
    var name: String? = null
    try {
        name = withTimeoutOrNull(ENGINE_READY_MS) {
            while (!engine.available) delay(50)
            engine.offlineVoice(Locale.getDefault())
        }
    } catch (_: RuntimeException) {
        // The engine went away or answered nonsense: no voice.
    } finally {
        if (name == null) runCatching { engine.shutdown() }
    }
    // Its own directory: the assistant clears its reply files whenever it opens the car's audio.
    return name?.let {
        OfflineVoice(it, engine, FileSynthesizer(engine, { File(context.cacheDir, if (alarm) "alarm-speech" else "message-speech") }).also { files -> files.clearLeftovers() })
    }
}

private const val ENGINE_READY_MS = 5_000L
