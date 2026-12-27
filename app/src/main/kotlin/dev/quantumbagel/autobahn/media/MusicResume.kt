// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.media

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.view.KeyEvent
import dev.quantumbagel.autobahn.app.kept
import dev.quantumbagel.autobahn.assistant.android.ports.BrowserConnect
import dev.quantumbagel.autobahn.assistant.android.ports.MediaBrowserGateway
import dev.quantumbagel.autobahn.assistant.android.ports.MediaBrowserHandle
import dev.quantumbagel.autobahn.assistant.port.MediaAction
import dev.quantumbagel.autobahn.assistant.port.MediaControlResponse
import dev.quantumbagel.autobahn.assistant.port.PlaybackStatus
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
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
    private val refreshed: () -> Unit,
    private val label: (String) -> String?,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
) {
    private val one = Mutex()

    /** Null when a request is still running. */
    suspend fun resume(): ResumeResult? {
        if (!one.tryLock()) return null
        last.stage = ResumeStage.ASKING
        refreshed()
        var result: ResumeResult? = null
        try {
            return withContext(io) { ask() }.also { result = it }
        } finally {
            val silent = (result as? ResumeResult.Silent)?.canSee == true
            last.stage = if (silent) ResumeStage.FAILED else ResumeStage.READY
            one.unlock()
            refreshed()
        }
    }

    private suspend fun ask(): ResumeResult {
        val now = sessions.read()
        val canSee = now.consent == MediaConsent.GRANTED
        now.sessions.firstOrNull { it.playback == Playback.PLAYING }?.let { return ResumeResult.Playing(it.appLabel) }
        val wanted = last.packageName()
        val active = if (wanted == null) MediaTileModel.pick(now) else now.sessions.firstOrNull { it.packageName == wanted }
        if (active != null) {
            if (sessions.send(active.packageName, Transport.PLAY)) heard(active.packageName, null)?.let { return it }
        } else if (wanted != null) {
            throughLibrary(wanted, canSee)?.let { return it }
        }
        playKey()
        if (!canSee) return ResumeResult.Silent(null, canSee = false)
        return heard(null, null) ?: ResumeResult.Silent(wanted?.let(label), canSee = true)
    }

    /** Null: it did not take the request, or was not heard; there is one more way to try. */
    private suspend fun throughLibrary(packageName: String, canSee: Boolean): ResumeResult? {
        val connected = withTimeoutOrNull(CONNECT_MS) { browsers.connect(packageName) } as? BrowserConnect.Connected ?: return null
        val handle = connected.handle
        try {
            if (handle.control(MediaAction.PLAY, null, null) != MediaControlResponse.Sent) return null
            return heard(packageName, handle)
                // It took the request. A second one could start another player over it.
                ?: ResumeResult.Silent(label(packageName), canSee = false).takeIf { !canSee }
        } finally {
            // A player may stop with its last listener until it has set itself up.
            scope.launch {
                delay(HOLD_MS)
                handle.disconnect()
            }
        }
    }

    /** Watches for [packageName], or any player, to play. */
    private suspend fun heard(packageName: String?, handle: MediaBrowserHandle?): ResumeResult.Playing? {
        repeat((HEAR_MS / POLL_MS).toInt()) {
            delay(POLL_MS)
            sessions.read().sessions
                .firstOrNull { it.playback == Playback.PLAYING && (packageName == null || it.packageName == packageName) }
                ?.let { return ResumeResult.Playing(it.appLabel) }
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

    /** A play key, as a headset's button sends it: Android picks the player. */
    fun playKey() {
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            audio.dispatchMediaKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_MEDIA_PLAY))
        }
    }

    private companion object {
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

/**
 * Resumes the last player when a car starts to show Autobahn, if the person turned that on: once per connection, only
 * when nothing plays and nobody calls, and never from the phone's own speaker. Music reaches the car over its own
 * connection, usually Bluetooth, which can come up later than the picture; this waits a minute for it.
 */
class MusicOnConnect(
    private val enabled: suspend () -> Boolean,
    private val sound: PhoneSound,
    private val resume: suspend () -> ResumeResult?,
    private val tell: (ConnectMusic) -> Unit,
    private val now: () -> Long,
) {
    private var settled = false
    private var endedAt: Long? = null

    suspend fun follow(projecting: Flow<Boolean>) {
        projecting.distinctUntilChanged().collectLatest { on ->
            // A failure is not tried again on this connection: starting over would look like a new one.
            if (on) kept { connected() } else if (settled) endedAt = now()
        }
    }

    private suspend fun connected() {
        // A connection that slipped for a moment is the same trip: whoever paused the music meant it.
        val same = endedAt?.let { now() - it < SAME_TRIP_MS } == true
        if ((settled && same) || !enabled()) return
        settled = false
        val routed = withTimeoutOrNull(ROUTE_MS) {
            while (!sound.awayFromPhone()) delay(ROUTE_POLL_MS)
            true
        }
        settled = true
        if (routed == null) return tell(ConnectMusic.NO_SPEAKER)
        if (sound.busy()) return
        val result = resume()
        if (result is ResumeResult.Silent && result.canSee) tell(ConnectMusic.SILENT)
    }

    private companion object {
        const val SAME_TRIP_MS = 120_000L
        const val ROUTE_MS = 60_000L
        const val ROUTE_POLL_MS = 1_000L
    }
}
