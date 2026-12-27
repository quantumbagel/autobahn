// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.audio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.SystemClock
import androidx.core.content.ContextCompat
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

internal fun androidLivePcm(
    context: Context,
    permission: () -> MicPermissionRequester?,
    car: CarAudioSeam?,
    sounds: TalkSounds,
): LivePcm =
    LivePcmSession(
        granted = AndroidMicPermission(context, permission)::granted,
        requester = permission,
        focus = AndroidAudioFocus(context),
        car = car,
        phoneCapture = { record(context) },
        phoneOutput = { PhoneOutput() },
        muted = { context.getSystemService(AudioManager::class.java)?.isMicrophoneMute != false },
        sounds = sounds,
    )

private const val PCM16 = AudioFormat.ENCODING_PCM_16BIT

/** What a microphone needs beyond being open. Every check throws when it does not hold. */
internal interface MicGuard {
    /** Before the first sample is recorded. */
    fun arm()

    /** Before every read: cheap. */
    fun verify()

    fun verifyRoute()

    /** Also when [arm] threw. */
    fun close()
}

/** [opened] runs once, before the first samples, when the microphone records and its [guard] holds. */
internal fun record(
    context: Context,
    source: Int = MediaRecorder.AudioSource.VOICE_RECOGNITION,
    guard: (AudioRecord) -> MicGuard? = { null },
    opened: () -> Unit = {},
): Flow<ByteArray> = flow {

    val rate = LIVE_MIC.sampleRate
    val mono = AudioFormat.CHANNEL_IN_MONO
    val minimum = AudioRecord.getMinBufferSize(rate, mono, PCM16)
    check(minimum > 0)
    val packet = ByteArray(rate / 50 * 2)
    currentCoroutineContext().ensureActive()
    if (ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) != PackageManager.PERMISSION_GRANTED
    ) {
        throw SecurityException()
    }
    val mic = AudioRecord(source, rate, mono, PCM16, maxOf(minimum, packet.size * 4))
    var guarded: MicGuard? = null
    try {
        check(mic.state == AudioRecord.STATE_INITIALIZED && mic.sampleRate == rate && mic.channelCount == 1)
        guarded = guard(mic)
        guarded?.arm()
        currentCoroutineContext().ensureActive()
        mic.startRecording()
        guarded?.verify()
        opened()
        var lastData = SystemClock.elapsedRealtime()
        var nextPrivacyCheck = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            check(mic.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            guarded?.verify()
            val now = SystemClock.elapsedRealtime()
            if (now >= nextPrivacyCheck) {
                check(mic.activeRecordingConfiguration?.isClientSilenced != true)
                guarded?.verifyRoute()
                nextPrivacyCheck = now + 200
            }
            // Android PCM16 is native (little-endian on Android ABIs). Non-blocking reads keep cancellation
            // independent of a driver delivering a full buffer. LiveFrames copies before the next read.
            val count = mic.read(packet, 0, packet.size, AudioRecord.READ_NON_BLOCKING)
            check(count in 0..packet.size && count % 2 == 0)
            if (count == 0) {
                check(now - lastData < 2_000)
                delay(4)
            } else {
                emit(if (count == packet.size) packet else packet.copyOf(count))
                lastData = SystemClock.elapsedRealtime()
            }
        }
    } finally {
        try {
            if (mic.recordingState == AudioRecord.RECORDSTATE_RECORDING) mic.stop()
        } finally {
            try {
                guarded?.close()
            } finally {
                mic.release()
            }
        }
    }
}

/** With [call], call audio out of that part of the phone, which its echo canceller can take out of the microphone. */
internal class PhoneOutput(private val call: AudioDeviceInfo? = null) : LiveOutput {
    private var track: AudioTrack? = null
    private lateinit var playout: LivePlayout

    override fun start() {
        val rate = LIVE_REPLY.sampleRate
        val mono = AudioFormat.CHANNEL_OUT_MONO
        val minimum = AudioTrack.getMinBufferSize(rate, mono, PCM16)
        check(minimum > 0)
        val audio = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(if (call == null) AudioAttributes.USAGE_ASSISTANT else AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setChannelMask(mono).setEncoding(PCM16).build())
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(maxOf(minimum, rate / 50 * 2 * 4))
            .build()
        track = audio
        check(audio.state == AudioTrack.STATE_INITIALIZED && audio.sampleRate == rate && audio.channelCount == 1)
        if (call != null) check(audio.setPreferredDevice(call))
        playout = LivePlayout(audio.bufferSizeInFrames, { audio.playbackHeadPosition }) { bytes, offset, size ->
            audio.write(bytes, offset, size, AudioTrack.WRITE_NON_BLOCKING)
        }
        audio.play()
        check(audio.playState == AudioTrack.PLAYSTATE_PLAYING)
    }

    override suspend fun write(bytes: ByteArray) {
        // Null until the platform has routed it.
        if (call != null) check(track?.routedDevice?.let { it.type in PHONE_SPEAKERS } != false)
        playout.write(bytes)
    }

    override suspend fun drain() = playout.drain()

    override fun release(drained: Boolean) {
        val audio = track ?: return
        try {
            // stop() can keep streaming the queue. On interruption discard it; on success only padding remains.
            try {
                audio.pause()
            } finally {
                audio.flush()
            }
        } finally {
            audio.release()
        }
    }
}
