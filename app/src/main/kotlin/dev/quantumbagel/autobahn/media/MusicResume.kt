// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.media

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.view.KeyEvent
import dev.quantumbagel.autobahn.assistant.android.ports.BrowserConnect
import dev.quantumbagel.autobahn.assistant.android.ports.MediaBrowserGateway
import dev.quantumbagel.autobahn.assistant.android.ports.MediaBrowserHandle
import dev.quantumbagel.autobahn.assistant.port.MediaAction
import dev.quantumbagel.autobahn.assistant.port.MediaControlResponse
import dev.quantumbagel.autobahn.assistant.port.PlaybackRequest
import dev.quantumbagel.autobahn.assistant.port.PlaybackStatus
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** What came of asking a player to go on. */
sealed interface ResumeResult {
    /** Seen playing. */
    data class Playing(val app: String) : ResumeResult

    /** Asked, and not seen to play. [canSee] false: without media access Autobahn cannot tell whether it does. */
    data class Silent(val app: String?, val canSee: Boolean) : ResumeResult
}

/**
 * Makes the last player go on, running or not. An active session is told to play. One that is not running is started the
 * way Android's own player controls do it, through the app's media library ([browsers]). Where that is refused, a media
 * key ([playKey]) goes to Android, which hands it to the player it remembers itself. Nothing is said to play that was
 * not seen to.
 */
class MusicResume(
    private val sessions: MediaSessionsPort,
    private val last: LastMusic,
    private val browsers: MediaBrowserGateway,
    private val playKey: () -> Unit,
    private val label: (String) -> String?,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
) {
    private val one = Mutex()

    /** Another key or a change of car can invalidate a start even while Android connects the library. */
    suspend fun resume(current: () -> Boolean): ResumeResult? = one.withLock {
        if (!current()) null else withContext(io) { ask(current) }
    }

    private suspend fun ask(current: () -> Boolean): ResumeResult? {
        val now = sessions.read()
        if (!current() || now.consent != MediaConsent.GRANTED) return null
        now.sessions.firstOrNull { it.playback == Playback.PLAYING }?.let { return ResumeResult.Playing(it.appLabel) }
        val wanted = last.packageName()
        val active = now.current
        if (active != null) {
            val matches = wanted == null || active.packageName == wanted
            if (!matches || !active.canPlay || !sessions.send(active, Transport.PLAY, current)) {
                return ResumeResult.Silent(active.appLabel, canSee = true)
            }
            return heard(active.packageName, current, target = active) ?: ResumeResult.Silent(active.appLabel, canSee = true)
        }
        if (wanted != null) throughLibrary(wanted, current)?.let { return it }
        // Only fall back when no player took the request. Never wake a replacement that appeared meanwhile.
        val fresh = sessions.read()
        if (!current() || fresh.consent != MediaConsent.GRANTED || fresh.sessions.isNotEmpty()) return null
        playKey()
        return heard(null, current) ?: ResumeResult.Silent(wanted?.let(label), canSee = true)
    }

    private suspend fun throughLibrary(packageName: String, current: () -> Boolean): ResumeResult? {
        if (!current()) return null
        val connected = withTimeoutOrNull(CONNECT_MS) { browsers.connect(packageName) } as? BrowserConnect.Connected ?: return null
        val handle = connected.handle
        var sent = false
        try {
            val now = sessions.read()
            if (!current() || now.consent != MediaConsent.GRANTED || now.sessions.any { it.packageName != packageName }) {
                return ResumeResult.Silent(null, canSee = now.consent == MediaConsent.GRANTED)
            }
            now.sessions.firstOrNull { it.playback == Playback.PLAYING }?.let { return ResumeResult.Playing(it.appLabel) }
            if (handle.control(MediaAction.PLAY, null, null, PlaybackRequest(current)) != MediaControlResponse.Sent) return null
            sent = true
            return heard(packageName, current, handle) ?: ResumeResult.Silent(label(packageName), canSee = true)
        } finally {
            // A player may stop with its last listener until it has set itself up.
            if (!sent) handle.disconnect() else scope.launch {
                delay(HOLD_MS)
                handle.disconnect()
            }
        }
    }

    private suspend fun heard(
        packageName: String?, current: () -> Boolean, handle: MediaBrowserHandle? = null, target: MediaSession? = null,
    ): ResumeResult.Playing? {
        repeat((HEAR_MS / POLL_MS).toInt()) {
            delay(POLL_MS)
            if (!current()) return null
            val now = sessions.read()
            if (now.consent != MediaConsent.GRANTED) return null
            val playing = if (target == null) now.sessions.firstOrNull {
                it.playback == Playback.PLAYING && (packageName == null || it.packageName == packageName)
            } else now.find(target)?.takeIf { it.playback == Playback.PLAYING }
            if (playing != null) return ResumeResult.Playing(playing.appLabel)
            if (packageName != null && handle?.playback()?.status == PlaybackStatus.PLAYING) {
                return ResumeResult.Playing(label(packageName) ?: packageName)
            }
        }
        return null
    }

    private companion object {
        const val CONNECT_MS = 5_000L
        const val HEAR_MS = 6_000L
        const val POLL_MS = 500L
        const val HOLD_MS = 15_000L
    }
}

/** The phone's sound, as far as starting music needs to know. */
interface PhoneSound {
    /** Something plays, or there is a call. */
    fun busy(): Boolean

    /** Sound goes to a car, a headset or another speaker, not to the phone's own. */
    fun awayFromPhone(): Boolean
}

class AndroidPhoneSound(context: Context) : PhoneSound {
    private val audio = context.getSystemService(AudioManager::class.java)

    override fun busy(): Boolean = audio.isMusicActive || audio.mode != AudioManager.MODE_NORMAL

    override fun awayFromPhone(): Boolean = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in AWAY }

    /** Check Android's current media route. A connected headset or an idle paired car isn't enough. */
    fun routedToCar(address: String?): Boolean {
        if (address.isNullOrBlank() || address == "02:00:00:00:00:00" || address == "00:00:00:00:00:00") return false
        val music = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
        return runCatching {
            audio.getAudioDevicesForAttributes(music).any {
                it.type in BLUETOOTH && it.address.equals(address, ignoreCase = true)
            }
        }.getOrDefault(false)
    }

    /** A play key, as a headset's button sends it: Android picks the player. */
    fun playKey() {
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            audio.dispatchMediaKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_MEDIA_PLAY))
        }
    }

    private companion object {
        val BLUETOOTH = setOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER)

        /** Types newer than this device's Android are never reported, so comparing with their numbers is safe. */
        @Suppress("InlinedApi")
        val AWAY = setOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER,
            AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_LINE_ANALOG, AudioDeviceInfo.TYPE_LINE_DIGITAL,
            AudioDeviceInfo.TYPE_AUX_LINE, AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_HEARING_AID,
        )
    }
}

/** Why music did not start with the car. */
enum class ConnectMusic { NO_SPEAKER, SILENT }
