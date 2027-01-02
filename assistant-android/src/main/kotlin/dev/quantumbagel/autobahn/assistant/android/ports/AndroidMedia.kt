// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ports

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.session.MediaController
import android.media.session.MediaSession.Token
import android.media.session.MediaSessionManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.support.v4.media.MediaBrowserCompat
import android.support.v4.media.MediaDescriptionCompat
import android.support.v4.media.session.MediaControllerCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.view.KeyEvent

import androidx.media.MediaBrowserServiceCompat
import dev.quantumbagel.autobahn.assistant.port.MediaAction
import dev.quantumbagel.autobahn.assistant.port.MediaControlResponse
import dev.quantumbagel.autobahn.assistant.port.PlaybackRequest
import dev.quantumbagel.autobahn.assistant.port.PlaybackState
import dev.quantumbagel.autobahn.assistant.port.PlaybackStatus
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

// Android side of the media adapters. Whether a given app's media library
// accepts Autobahn, implements search, or honours a command is up to that app (docs/COMPATIBILITY.md, "Playing and searching music").

/** `PlaybackStateCompat.STATE_*` (same values as the platform's) to what the tools report. */
object PlaybackStates {
    fun of(state: Int?): PlaybackStatus = when (state) {
        null -> PlaybackStatus.UNKNOWN
        PlaybackStateCompat.STATE_PLAYING, PlaybackStateCompat.STATE_BUFFERING, PlaybackStateCompat.STATE_CONNECTING,
        PlaybackStateCompat.STATE_FAST_FORWARDING, PlaybackStateCompat.STATE_REWINDING,
        PlaybackStateCompat.STATE_SKIPPING_TO_NEXT, PlaybackStateCompat.STATE_SKIPPING_TO_PREVIOUS,
        PlaybackStateCompat.STATE_SKIPPING_TO_QUEUE_ITEM -> PlaybackStatus.PLAYING

        PlaybackStateCompat.STATE_PAUSED -> PlaybackStatus.PAUSED
        PlaybackStateCompat.STATE_STOPPED -> PlaybackStatus.STOPPED
        PlaybackStateCompat.STATE_NONE -> PlaybackStatus.NONE
        else -> PlaybackStatus.UNKNOWN
    }

    /** With what the app calls the thing that plays: its id is often another one than in the app's library. */
    fun shown(state: Int?, id: String?, title: CharSequence?, artist: CharSequence?): PlaybackState =
        PlaybackState(of(state), id, title?.toString()?.takeIf { it.isNotBlank() }, artist?.toString()?.takeIf { it.isNotBlank() })
}

/**
 * One key on one session, never the global player nor a play/pause toggle. Some Media3 players accept `transportControls`
 * without changing state, but handle explicit keys. False when the session took none.
 */
private fun press(code: Int, dispatch: (KeyEvent) -> Boolean): Boolean {
    if (!dispatch(KeyEvent(KeyEvent.ACTION_DOWN, code))) return false
    dispatch(KeyEvent(KeyEvent.ACTION_UP, code))
    return true
}

/** Connects with `MediaBrowserCompat` on the main looper. */
class AndroidMediaBrowserGateway(private val context: Context) : MediaBrowserGateway {
    private val main = Handler(Looper.getMainLooper())

    override suspend fun connect(packageName: String): BrowserConnect {
        val service = context.packageManager
            .queryIntentServices(Intent(MediaBrowserServiceCompat.SERVICE_INTERFACE).setPackage(packageName), 0)
            .firstOrNull()?.serviceInfo ?: return BrowserConnect.NoService
        return suspendCancellableCoroutine { cont ->
            var browser: MediaBrowserCompat? = null
            val callback = object : MediaBrowserCompat.ConnectionCallback() {
                override fun onConnected() {
                    val b = browser ?: return
                    val controller = runCatching { MediaControllerCompat(context, b.sessionToken) }.getOrNull()
                    if (cont.isActive) cont.resume(BrowserConnect.Connected(Handle(b, controller))) else b.disconnect()
                }

                override fun onConnectionFailed() {
                    if (cont.isActive) cont.resume(BrowserConnect.Refused)
                }
            }
            main.post {
                val b = MediaBrowserCompat(context, ComponentName(service.packageName, service.name), callback, null)
                browser = b
                if (cont.isActive) b.connect()
            }
            cont.invokeOnCancellation { main.post { browser?.disconnect() } }
        }
    }

    private inner class Handle(
        private val browser: MediaBrowserCompat,
        private val controller: MediaControllerCompat?,
    ) : MediaBrowserHandle {
        override val connected: Boolean get() = browser.isConnected

        override suspend fun search(query: String): BrowserSearch = suspendCancellableCoroutine { cont ->
            main.post {
                browser.search(query, null, object : MediaBrowserCompat.SearchCallback() {
                    override fun onSearchResult(
                        query: String,
                        extras: Bundle?,
                        items: MutableList<MediaBrowserCompat.MediaItem>
                    ) {
                        if (cont.isActive) cont.resume(BrowserSearch.Items(items.map(::browsed)))
                    }

                    override fun onError(query: String, extras: Bundle?) {
                        if (cont.isActive) cont.resume(BrowserSearch.NoResults)
                    }
                })
            }
        }

        override fun playback(): PlaybackState? {
            val c = controller ?: return null
            return c.metadata?.description.let { PlaybackStates.shown(c.playbackState?.state, it?.mediaId, it?.title, it?.subtitle) }
        }

        override fun control(action: MediaAction, item: BrowsedItem?, itemId: String?, request: PlaybackRequest): MediaControlResponse {
            val c =
                controller ?: return MediaControlResponse.Unsupported("its media library offers no session to control")
            val t = c.transportControls
            return runCatching {
                if (!connected || !request.bind(c.sessionToken.token)) return MediaControlResponse.Failed("the player changed")
                when (action) {
                    MediaAction.PLAY -> if (itemId != null) t.playFromMediaId(itemId, null)
                        else if (!press(KeyEvent.KEYCODE_MEDIA_PLAY, c::dispatchMediaButtonEvent) && request.current()) t.play()
                    MediaAction.PAUSE -> if (!press(KeyEvent.KEYCODE_MEDIA_PAUSE, c::dispatchMediaButtonEvent) && request.current()) t.pause()
                    MediaAction.NEXT -> t.skipToNext()
                    MediaAction.PREVIOUS -> t.skipToPrevious()
                    MediaAction.QUEUE -> {
                        val d = item?.platform as? MediaDescriptionCompat
                        if (d == null || c.flags and MediaSessionCompatFlags.HANDLES_QUEUE == 0L) {
                            return MediaControlResponse.Unsupported("it does not accept queue commands from Autobahn")
                        }
                        c.addQueueItem(d)
                    }
                }
                MediaControlResponse.Sent
            }.getOrElse { MediaControlResponse.Failed(it.javaClass.simpleName) }
        }

        override fun disconnect() {
            main.post { browser.disconnect() }
        }
    }

    private fun browsed(item: MediaBrowserCompat.MediaItem): BrowsedItem {
        val d = item.description
        val folder = d.extras?.takeIf { it.containsKey(MediaDescriptionCompat.EXTRA_BT_FOLDER_TYPE) }
            ?.getLong(MediaDescriptionCompat.EXTRA_BT_FOLDER_TYPE)
        return BrowsedItem(
            d.mediaId, d.title?.toString(), d.subtitle?.toString(),
            item.isPlayable, folder, d,
        )
    }
}

private object MediaSessionCompatFlags {
    /** `MediaSessionCompat.FLAG_HANDLES_QUEUE_COMMANDS`. */
    const val HANDLES_QUEUE = 4L
}

/**
 * This listener only lists media sessions and never reads a notification, for someone who wants nothing else. Declared
 * disabled until [MediaAccess.offer].
 */
class MediaAccessListenerService : NotificationListenerService()

/** The same choice for the dashboard and voice, using one sample of Android's priority order. */
inline fun <T> List<T>.chosenPlayer(selected: Any?, token: (T) -> Any, playing: (T) -> Boolean): T? =
    firstOrNull { token(it) == selected } ?: firstOrNull(playing) ?: firstOrNull()

/** Playback keys and named assistant requests can interrupt the same delayed start. */
object PlaybackRequests {
    private val latest = AtomicLong()

    fun begin(): () -> Boolean {
        val id = latest.incrementAndGet()
        return { latest.get() == id }
    }

    fun interrupt() {
        latest.incrementAndGet()
    }
}

/**
 * Media sessions, for which Android's notification access is the consent. Android asks for that access
 * once per listener, but one is enough to list sessions: with another listener of this app allowed already (the host's,
 * for notifications on the dashboard) nobody is asked again.
 */
class MediaAccess(private val context: Context) : ActiveSessions {
    private val component = ComponentName(context, MediaAccessListenerService::class.java)

    /** The listener of this app that Android lets look, its own first; null when there is none. */
    fun listener(): ComponentName? = try {
        val manager = context.getSystemService(NotificationManager::class.java)
        // The query leaves out components that are off.
        val enabled = context.packageManager
            .queryIntentServices(Intent(NotificationListenerService.SERVICE_INTERFACE).setPackage(context.packageName), 0)
            .map { ComponentName(it.serviceInfo.packageName, it.serviceInfo.name) }
        enabled.sortedBy { it != component }.firstOrNull { manager?.isNotificationListenerAccessGranted(it) == true }
    } catch (_: SecurityException) {
        null
    }

    /** Whether switching off dashboard notifications would still leave Music available. */
    fun musicOnlyGranted(): Boolean = listener() == component

    /** For the phone's settings page. Reviewing a grant never enables a listener. */
    fun reviewMusicAccess(): Boolean {
        val detail = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
            .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, component.flattenToString())
        fun open(intent: Intent) = runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
        return open(detail) || open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
    }

    /** Has Android list this listener among those that can be allowed. Nothing runs before the person allows it there. */
    fun offer() = context.packageManager.setComponentEnabledSetting(
        component, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP,
    )

    override fun accessGranted(): Boolean = listener() != null

    /** Null when Android no longer grants access. Different controllers can point to the same session. */
    fun active(): List<MediaController>? {
        val choice = selected.get()
        val listener = listener()
        val manager = context.getSystemService(MediaSessionManager::class.java)
        val all = try {
            listener?.let { manager?.getActiveSessions(it).orEmpty().distinctBy { c -> c.sessionToken } }
        } catch (_: SecurityException) {
            null
        }
        if (choice != null && all.orEmpty().none { it.sessionToken == choice }) selected.compareAndSet(choice, null)
        return all
    }

    val selection: Token? get() = selected.get()

    fun select(token: Token) {
        PlaybackRequests.interrupt()
        selected.set(token)
    }

    private fun controllers(packageName: String) = active().orEmpty().filter { it.packageName == packageName }

    private fun controller(packageName: String): MediaController? =
        controllers(packageName).chosenPlayer(selection, { it.sessionToken }) {
            PlaybackStates.of(it.playbackState?.state) == PlaybackStatus.PLAYING
        }

    override fun playsFromSearch(packageName: String): Boolean {
        val actions = controller(packageName)?.playbackState?.actions ?: return false
        return actions and PlaybackStateCompat.ACTION_PLAY_FROM_SEARCH != 0L
    }

    override fun playFromSearch(packageName: String, query: String, request: PlaybackRequest): MediaControlResponse? {
        val c = controller(packageName) ?: return null
        return runCatching {
            val controls = c.transportControls
            if (!request.bind(c.sessionToken)) return MediaControlResponse.Failed("the player changed")
            controls.playFromSearch(query, null)
            MediaControlResponse.Sent
        }.getOrElse { MediaControlResponse.Failed(it.javaClass.simpleName) }
    }

    override fun playback(packageName: String): PlaybackState? {
        val c = controller(packageName) ?: return null
        return c.metadata?.description.let { PlaybackStates.shown(c.playbackState?.state, it?.mediaId, it?.title, it?.subtitle) }
    }

    override fun control(packageName: String, action: MediaAction, itemId: String?, request: PlaybackRequest): MediaControlResponse? {
        val c = controller(packageName) ?: return null
        if (!request.bind(c.sessionToken)) return MediaControlResponse.Failed("the player changed")
        return send(c, action, itemId, current = request.current)
    }

    /** A command for a particular edge, steering wheel or voice selection never falls through to another player. */
    fun controlSession(packageName: String, token: Token, action: MediaAction, current: () -> Boolean): MediaControlResponse? {
        val all = controllers(packageName)
        val c = all.firstOrNull { it.sessionToken == token } ?: return null
        return send(c, action, null, several = all.size > 1, current = current)
    }

    /** Closing or suspending an app applies to all its players, including apps with duplicate sessions (Moonfin 3.2). */
    fun pauseAll(packageName: String) {
        val all = controllers(packageName)
        for (c in all) runCatching {
            if (!press(KeyEvent.KEYCODE_MEDIA_PAUSE, c::dispatchMediaButtonEvent) || all.size > 1) c.transportControls.pause()
        }
    }

    private fun send(
        c: MediaController, action: MediaAction, itemId: String?, several: Boolean = false, current: () -> Boolean,
    ): MediaControlResponse {
        return runCatching {
            if (itemId == null && !supports(c.playbackState?.actions ?: 0, action)) {
                return MediaControlResponse.Unsupported("the player doesn't offer that control")
            }
            val t = c.transportControls
            if (!current()) return MediaControlResponse.Failed("the request ended")
            when (action) {
                MediaAction.PLAY -> if (itemId != null) t.playFromMediaId(itemId, null)
                    else if (!press(KeyEvent.KEYCODE_MEDIA_PLAY, c::dispatchMediaButtonEvent) && current()) t.play()
                // Some apps with several controllers accept a key and ignore it. Retry on this same session only.
                MediaAction.PAUSE -> if ((!press(KeyEvent.KEYCODE_MEDIA_PAUSE, c::dispatchMediaButtonEvent) || several) && current()) t.pause()
                MediaAction.NEXT -> t.skipToNext()
                MediaAction.PREVIOUS -> t.skipToPrevious()
                MediaAction.QUEUE -> return MediaControlResponse.Unsupported("queueing needs its media library to accept Autobahn")
            }
            MediaControlResponse.Sent
        }.getOrElse { MediaControlResponse.Failed(it.javaClass.simpleName) }
    }

    companion object {
        // The dashboard and the assistant have separate adapters in this process. Nothing is written to disk.
        private val selected = AtomicReference<Token?>()

        fun supports(actions: Long, action: MediaAction): Boolean {
            val required = when (action) {
                MediaAction.PLAY -> PlaybackStateCompat.ACTION_PLAY or PlaybackStateCompat.ACTION_PLAY_PAUSE
                MediaAction.PAUSE -> PlaybackStateCompat.ACTION_PAUSE or PlaybackStateCompat.ACTION_PLAY_PAUSE
                MediaAction.NEXT -> PlaybackStateCompat.ACTION_SKIP_TO_NEXT
                MediaAction.PREVIOUS -> PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS
                MediaAction.QUEUE -> return false
            }
            return actions and required != 0L
        }
    }
}
