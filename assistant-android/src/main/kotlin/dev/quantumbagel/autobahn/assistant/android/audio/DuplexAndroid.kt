// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.audio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.os.SystemClock
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.Flow
import java.util.UUID

/** Where the phone's own echo canceller knows what is played. */
@Suppress("InlinedApi") // A type newer than this phone's Android is never reported.
internal val PHONE_SPEAKERS = setOf(
    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE, AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
)

/** What this phone says about listening while it speaks. That it cancels echo well is not among it. */
internal data class DuplexCapabilities(
    /** `MODIFY_AUDIO_SETTINGS`. Without it Android ignores the request for call audio and says nothing. */
    val audioSettings: Boolean,
    val microphone: Boolean,
    /** The implementations of the echo cancellers it has. */
    val cancellers: List<UUID>,
    /** [CallMode.free]. */
    val modeFree: Boolean,
    /** The types of the connected outputs. */
    val outputs: List<Int>,
) {
    /**
     * Only the phone's own speaker. With anything else connected (a headset, a car over Bluetooth) replies would go
     * there, where echo is another matter and was not looked at.
     */
    val supported: Boolean
        get() = audioSettings && microphone && cancellers.any { it != AOSP_CANCELLER } &&
            modeFree && AudioDeviceInfo.TYPE_BUILTIN_SPEAKER in outputs && phoneOnly(outputs)

    companion object {
        /**
         * AOSP's own software canceller (`sAecDescriptor` in `libeffects/preprocessing`), the one an emulator has. It is
         * not tuned to any phone's speaker and microphone, so it does not count.
         */
        val AOSP_CANCELLER: UUID = UUID.fromString("bb392ec0-8d4d-11e0-a896-0002a5d5c51b")

        private val INTERNAL = PHONE_SPEAKERS + AudioDeviceInfo.TYPE_TELEPHONY

        fun phoneOnly(outputs: List<Int>) = outputs.all { it in INTERNAL }
    }
}

/**
 * The phone's audio mode, one for all duplex sessions: what one of them holds, or gave back a moment ago, is no other app's
 * call for the next. The platform changes the mode with a delay, and Talk can start again before the last one let go.
 */
internal class CallMode(
    private val mode: () -> Int,
    /** Call audio on the speaker, or back to normal. */
    private val change: (Boolean) -> Unit,
    private val now: () -> Long,
) {
    @Volatile
    private var holders = 0

    @Volatile
    private var left: Long? = null

    /** No other app is in a call, as far as can be told. Takes no lock, so the session's thread never waits here. */
    fun free(): Boolean {
        // Read before whose it is: it can be given back in between.
        val current = mode()
        return current == AudioManager.MODE_NORMAL || (current == AudioManager.MODE_IN_COMMUNICATION && ours())
    }

    private fun ours() = holders > 0 || left?.let { now() - it < LINGER_MS } == true

    /** Never into another app's call. Leaves nothing changed when it throws. */
    @Synchronized
    fun enter() {
        check(free())
        if (holders++ > 0) return
        try {
            change(true)
        } catch (e: Exception) {
            leave()
            throw e
        }
    }

    /** Once for each [enter] that returned. The last one restores the mode. */
    @Synchronized
    fun leave() {
        if (holders > 1) {
            holders--
            return
        }
        try {
            change(false)
        } finally {
            left = now()
            holders = 0
        }
    }

    private companion object {
        const val LINGER_MS = 1_000L
    }
}

// setCommunicationDevice, which replaces the speakerphone setting, needs Android 12; this one still does it there.
@Suppress("DEPRECATION")
internal fun androidCallMode(context: Context): CallMode {
    val manager = context.getSystemService(AudioManager::class.java)
    return CallMode(
        mode = { manager.mode },
        change = { call ->
            if (call) {
                manager.mode = AudioManager.MODE_IN_COMMUNICATION
                manager.isSpeakerphoneOn = true
            } else {
                try {
                    manager.isSpeakerphoneOn = false
                } finally {
                    manager.mode = AudioManager.MODE_NORMAL
                }
            }
        },
        now = SystemClock::elapsedRealtime,
    )
}

/** Null for a car, before anything of the phone is asked, and where [capabilities] do not suffice or cannot be read. */
internal fun duplexOrNull(car: CarAudioSeam?, capabilities: () -> DuplexCapabilities, open: () -> LivePcm): LivePcm? {
    if (car != null) return null
    val supported = try {
        capabilities().supported
    } catch (_: RuntimeException) {
        false
    }
    return if (supported) open() else null
}

/** Capture and playback together on this phone. **Implemented but unverified**: no phone's echo was measured. */
internal fun androidDuplexPcm(
    context: Context,
    permission: () -> MicPermissionRequester?,
    car: CarAudioSeam?,
    sounds: TalkSounds,
    /** The same for every session. */
    mode: CallMode,
): LivePcm? {
    val manager = context.getSystemService(AudioManager::class.java) ?: return null
    return duplexOrNull(car, { capabilities(context, manager, mode) }) {
        DuplexPcmSession(
            granted = AndroidMicPermission(context, permission)::granted,
            requester = permission,
            focus = AndroidAudioFocus(context),
            route = PhoneRoute(context, manager, mode),
            muted = { manager.isMicrophoneMute },
            sounds = sounds,
        )
    }
}

private fun capabilities(context: Context, manager: AudioManager, mode: CallMode) = DuplexCapabilities(
    audioSettings = ContextCompat.checkSelfPermission(context, Manifest.permission.MODIFY_AUDIO_SETTINGS) ==
        PackageManager.PERMISSION_GRANTED,
    microphone = context.packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE),
    cancellers = if (!AcousticEchoCanceler.isAvailable()) emptyList() else
        AudioEffect.queryEffects().orEmpty().filter { it.type == AudioEffect.EFFECT_TYPE_AEC }.map { it.uuid },
    modeFree = mode.free(),
    outputs = manager.outputs(),
)

private fun AudioManager.outputs(): List<Int> = getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type }

/** The phone's speaker and microphone in communication mode, as for a call. */
private class PhoneRoute(
    private val context: Context,
    private val manager: AudioManager,
    private val mode: CallMode,
) : DuplexRoute {
    private var entered = false

    override fun enter() {
        mode.enter()
        entered = true
    }

    override fun leave() {
        if (!entered) return
        entered = false
        mode.leave()
    }

    override fun intact(): Boolean =
        manager.mode == AudioManager.MODE_IN_COMMUNICATION && DuplexCapabilities.phoneOnly(manager.outputs())

    override fun capture(echoFree: () -> Unit): Flow<ByteArray> =
        record(context, MediaRecorder.AudioSource.VOICE_COMMUNICATION, { EchoGuard(it, manager) }, echoFree)

    override fun output(): LiveOutput = PhoneOutput(
        manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).first { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER },
    )
}

/** Holds only while the phone's own canceller is on, under our control, for the phone's own microphone. */
private class EchoGuard(private val mic: AudioRecord, private val manager: AudioManager) : MicGuard {
    private var canceller: AcousticEchoCanceler? = null

    override fun arm() {
        val own = manager.getDevices(AudioManager.GET_DEVICES_INPUTS).first { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
        check(mic.setPreferredDevice(own))
        val echo = checkNotNull(AcousticEchoCanceler.create(mic.audioSessionId))
        canceller = echo
        check(echo.descriptor.uuid != DuplexCapabilities.AOSP_CANCELLER)
        check(echo.setEnabled(true) == AudioEffect.SUCCESS)
        verify()
    }

    override fun verify() = check(canceller?.let { it.hasControl() && it.enabled } == true)

    // Null until the platform has routed it.
    override fun verifyRoute() = check(mic.routedDevice?.let { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC } != false)

    override fun close() {
        canceller?.release()
        canceller = null
    }
}
