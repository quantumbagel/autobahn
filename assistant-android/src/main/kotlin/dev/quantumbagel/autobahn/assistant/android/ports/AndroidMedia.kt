// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ports

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.support.v4.media.MediaBrowserCompat
import android.support.v4.media.MediaDescriptionCompat
import android.support.v4.media.session.MediaControllerCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.view.KeyEvent

import androidx.media.MediaBrowserServiceCompat
import dev.quantumbagel.autobahn.assistant.port.MediaAction
import dev.quantumbagel.autobahn.assistant.port.MediaControlResponse
import dev.quantumbagel.autobahn.assistant.port.PlaybackState
import dev.quantumbagel.autobahn.assistant.port.PlaybackStatus
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

// Android side of the media adapters. Implemented but unverified on a device: whether a given app's media library
// accepts Autobahn, implements search, or honours a command is up to that app (docs/COMPATIBILITY.md, E3).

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

        override fun control(action: MediaAction, item: BrowsedItem?, itemId: String?): MediaControlResponse {
            val c =
                controller ?: return MediaControlResponse.Unsupported("its media library offers no session to control")
            val t = c.transportControls
            return runCatching {
                when (action) {
                    MediaAction.PLAY -> if (itemId != null) t.playFromMediaId(itemId, null)
                        else if (!press(KeyEvent.KEYCODE_MEDIA_PLAY, c::dispatchMediaButtonEvent)) t.play()
                    MediaAction.PAUSE -> if (!press(KeyEvent.KEYCODE_MEDIA_PAUSE, c::dispatchMediaButtonEvent)) t.pause()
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
            item.isBrowsable, item.isPlayable, folder, d,
        )
    }
}

private object MediaSessionCompatFlags {
    /** `MediaSessionCompat.FLAG_HANDLES_QUEUE_COMMANDS`. */
    const val HANDLES_QUEUE = 4L
}

/**
 * This listener only lists media sessions and never reads a notification, for someone who wants nothing else. Declared
 * disabled until [MediaAccess.setOptIn].
 */
class MediaAccessListenerService : NotificationListenerService()

/**
 * The consent for media sessions: Autobahn's own opt-in, then Android's notification access. Android asks for that access
 * once per listener, but one is enough to list sessions: with another listener of this app allowed already (the host's,
 * for notifications on the dashboard) nobody is asked again.
 */
class MediaAccess(private val context: Context) : ActiveSessions {
    private val component = ComponentName(context, MediaAccessListenerService::class.java)

    /** The listener of this app that Android lets look, its own first; null when there is none. */
    fun listener(): ComponentName? = try {
        val manager = context.getSystemService(NotificationManager::class.java)
        // The query leaves out components that are off.
        val others = context.packageManager
            .queryIntentServices(Intent(NotificationListenerService.SERVICE_INTERFACE).setPackage(context.packageName), 0)
            .map { ComponentName(it.serviceInfo.packageName, it.serviceInfo.name) }
        (listOf(component) + (others - component)).firstOrNull { manager?.isNotificationListenerAccessGranted(it) == true }
    } catch (_: SecurityException) {
        null
    }

    /** Android's part is done, whether or not Autobahn's own switch is on. */
    fun allowedInAndroid(): Boolean = listener() != null

    fun componentEnabled(): Boolean =
        context.packageManager.getComponentEnabledSetting(component) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED

    /** Turns the listener component on or off. Off also makes Android drop the access. */
    fun setOptIn(on: Boolean) {
        context.packageManager.setComponentEnabledSetting(
            component,
            if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP,
        )
    }

    override fun accessGranted(): Boolean = componentEnabled() && allowedInAndroid()

    private fun controller(packageName: String): MediaController? = controllers(packageName).firstOrNull()

    private fun controllers(packageName: String): List<MediaController> {
        val listener = (if (componentEnabled()) listener() else null) ?: return emptyList()
        val manager = context.getSystemService(MediaSessionManager::class.java) ?: return emptyList()
        return try {
            manager.getActiveSessions(listener).filter { it.packageName == packageName }
        } catch (e: SecurityException) {
            emptyList()
        }
    }

    override fun playsFromSearch(packageName: String): Boolean {
        val actions = controller(packageName)?.playbackState?.actions ?: return false
        return actions and PlaybackStateCompat.ACTION_PLAY_FROM_SEARCH != 0L
    }

    override fun playFromSearch(packageName: String, query: String): MediaControlResponse? {
        val c = controller(packageName) ?: return null
        return runCatching {
            c.transportControls.playFromSearch(query, null)
            MediaControlResponse.Sent
        }.getOrElse { MediaControlResponse.Failed(it.javaClass.simpleName) }
    }

    override fun playback(packageName: String): PlaybackState? {
        val c = controller(packageName) ?: return null
        return c.metadata?.description.let { PlaybackStates.shown(c.playbackState?.state, it?.mediaId, it?.title, it?.subtitle) }
    }

    override fun control(packageName: String, action: MediaAction, itemId: String?): MediaControlResponse? {
        val all = controllers(packageName)
        val c = all.firstOrNull() ?: return null
        val t = c.transportControls
        return runCatching {
            when (action) {
                MediaAction.PLAY -> if (itemId != null) t.playFromMediaId(itemId, null)
                    else if (!press(KeyEvent.KEYCODE_MEDIA_PLAY, c::dispatchMediaButtonEvent)) t.play()
                // An app can have several sessions for one player, and the first of them may take the key and do nothing (Moonfin 3.2).
                MediaAction.PAUSE -> for (one in all) if (!press(KeyEvent.KEYCODE_MEDIA_PAUSE, one::dispatchMediaButtonEvent) || all.size > 1) one.transportControls.pause()
                MediaAction.NEXT -> t.skipToNext()
                MediaAction.PREVIOUS -> t.skipToPrevious()
                MediaAction.QUEUE -> return MediaControlResponse.Unsupported("queueing needs its media library to accept Autobahn")
            }
            MediaControlResponse.Sent
        }.getOrElse { MediaControlResponse.Failed(it.javaClass.simpleName) }
    }
}
