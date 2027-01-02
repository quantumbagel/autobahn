// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ports

import dev.quantumbagel.autobahn.assistant.port.MediaAction
import dev.quantumbagel.autobahn.assistant.port.MediaCatalogPort
import dev.quantumbagel.autobahn.assistant.port.MediaControlResponse
import dev.quantumbagel.autobahn.assistant.port.MediaItem
import dev.quantumbagel.autobahn.assistant.port.MediaKind
import dev.quantumbagel.autobahn.assistant.port.MediaSearchResponse
import dev.quantumbagel.autobahn.assistant.port.PlaybackRequest
import dev.quantumbagel.autobahn.assistant.port.PlaybackState
import dev.quantumbagel.autobahn.assistant.port.PlaybackStatus
import dev.quantumbagel.autobahn.core.Clock
import kotlinx.coroutines.withTimeoutOrNull

/** One item a media browser service returned. [platform] is the opaque platform description, for queueing. */
class BrowsedItem(
    val mediaId: String?,
    val title: String?,
    val subtitle: String?,
    val playable: Boolean,
    /** `MediaDescriptionCompat.EXTRA_BT_FOLDER_TYPE`, when the service set it. */
    val folderType: Long? = null,
    val platform: Any? = null,
)

sealed interface BrowserSearch {
    data class Items(val items: List<BrowsedItem>) : BrowserSearch

    /** The service answered with an error or no result list (the default when it does not implement search). */
    data object NoResults : BrowserSearch
}

/** An open connection to one app's media browser service and the controller for its session. */
interface MediaBrowserHandle {
    val connected: Boolean

    /** `MediaBrowserCompat.search`: asks the service for results. Never plays or prepares anything. */
    suspend fun search(query: String): BrowserSearch

    /** The session's playback as its controller reports it, or null when there is no controller. */
    fun playback(): PlaybackState?

    fun control(action: MediaAction, item: BrowsedItem?, itemId: String?, request: PlaybackRequest): MediaControlResponse

    fun disconnect()
}

sealed interface BrowserConnect {
    class Connected(val handle: MediaBrowserHandle) : BrowserConnect

    /** The service refused Autobahn (`onGetRoot` returned null) or the connection failed. */
    data object Refused : BrowserConnect

    data object NoService : BrowserConnect
}

interface MediaBrowserGateway {
    suspend fun connect(packageName: String): BrowserConnect
}

/** Other apps' active media sessions; usable only with notification access, which the person grants. */
interface ActiveSessions {
    fun accessGranted(): Boolean

    fun playback(packageName: String): PlaybackState?

    fun control(packageName: String, action: MediaAction, itemId: String?, request: PlaybackRequest): MediaControlResponse?

    /** The app is active and its session says it plays what it is asked for by name. */
    fun playsFromSearch(packageName: String): Boolean

    /** Asks the app to play what it finds for [query]. Null with no active session. */
    fun playFromSearch(packageName: String, query: String, request: PlaybackRequest): MediaControlResponse?
}

object MediaKinds {
    // MediaDescriptionCompat.BT_FOLDER_TYPE_*: they describe what a folder holds, which is the best hint available.
    private const val BT_FOLDER_TYPE_ALBUMS = 2L
    private const val BT_FOLDER_TYPE_ARTISTS = 3L
    private const val BT_FOLDER_TYPE_PLAYLISTS = 5L

    /** Only what the service said; anything else is [MediaKind.OTHER] rather than a guess. */
    fun of(item: BrowsedItem): MediaKind = when (item.folderType) {
        BT_FOLDER_TYPE_ALBUMS -> MediaKind.ALBUM
        BT_FOLDER_TYPE_ARTISTS -> MediaKind.ARTIST
        BT_FOLDER_TYPE_PLAYLISTS -> MediaKind.PLAYLIST
        else -> MediaKind.OTHER
    }

    fun toItem(item: BrowsedItem): MediaItem? {
        val id = item.mediaId?.takeIf { it.isNotBlank() } ?: return null
        val title = item.title?.takeIf { it.isNotBlank() } ?: return null
        return MediaItem(id, title, item.subtitle?.takeIf { it.isNotBlank() }, of(item), item.playable)
    }
}

/**
 * [MediaCatalogPort] over `androidx.media`'s `MediaBrowserCompat` ([gateway]) and, when the person granted
 * notification access, `MediaSessionManager` ([sessions]).
 *
 * - [search] connects to the app's browser service and calls `search` only: no `play*`, no `prepare*`. A refusal (many
 *   services accept only allow-listed callers such as Android Auto), a missing service, a timeout or a service that
 *   returns no result list are each an `Unsupported` result that says which.
 * - Where that gives nothing, but the app is active and says it plays by name (`playFromSearch`), [search] returns one item
 *   that stands for the words themselves and says so. Playing it asks the app, which picks something without telling what.
 *   For [askedBlindMs] afterwards [playback] is therefore `UNKNOWN` until the app names something else than it did before: what is
 *   seen then may still be the old track, and the request is reported as not verified.
 * - [playback] reads the app's session through notification access when granted, otherwise through the controller of
 *   an open browser connection, otherwise it is `UNKNOWN`. It never infers a state.
 * - [control] sends play, pause and skip to the app's active session where notification access shows one, as the person's own
 *   playback keys do. An item, the queue, and an app without such a session need the browser connection's controller. With
 *   neither it is unsupported.
 *
 * Connections stay open (at most [maxConnections], oldest closed first) so the playback state can be observed before
 * the next search; [close] ends them all. Call on the session's thread.
 */
class AndroidMediaCatalog(
    private val gateway: MediaBrowserGateway,
    private val sessions: ActiveSessions?,
    private val clock: Clock,
    private val connectTimeoutMs: Long = 5_000,
    private val searchTimeoutMs: Long = 8_000,
    private val maxConnections: Int = 3,
    private val askedBlindMs: Long = 5_000,
) : MediaCatalogPort, MediaAcceptance {
    private val open = LinkedHashMap<String, MediaBrowserHandle>()
    private val observed = HashMap<String, Boolean>()
    private val lastItems = HashMap<String, Map<String, BrowsedItem>>()

    /** When an app was asked to play by name, and what it showed until then. */
    private val askedAt = HashMap<String, Pair<Long, PlaybackState?>>()

    override fun accepted(packageName: String): Boolean? = observed[packageName]

    override suspend fun search(packageName: String, query: String, limit: Int): MediaSearchResponse {
        val handle = when (val c = connection(packageName)) {
            is Connection.Open -> c.handle
            is Connection.Failed -> return byName(packageName, query) ?: MediaSearchResponse.Unsupported(c.reason)
        }
        val result = withTimeoutOrNull(searchTimeoutMs) { handle.search(query) }
            ?: return byName(packageName, query)
                ?: MediaSearchResponse.Unsupported("its media library did not answer the search within ${searchTimeoutMs / 1000} s")
        return when (result) {
            BrowserSearch.NoResults -> byName(packageName, query) ?: MediaSearchResponse.Unsupported(
                "its media library accepted Autobahn but returned no search results list (it may not implement search)",
            )

            is BrowserSearch.Items -> {
                val usable = result.items.filter { MediaKinds.toItem(it) != null }.take(limit)
                lastItems[packageName] = usable.associateBy { it.mediaId!! }
                MediaSearchResponse.Results(usable.mapNotNull(MediaKinds::toItem), clock.nowMillis())
            }
        }
    }

    /** The words as the one item there is to play, for an active app that takes them, or null. */
    private fun byName(packageName: String, query: String): MediaSearchResponse? {
        val words = query.trim().ifEmpty { return null }
        if (sessions?.accessGranted() != true || !sessions.playsFromSearch(packageName)) return null
        return MediaSearchResponse.ByName(MediaItem(BY_NAME + words, words, null, MediaKind.OTHER), clock.nowMillis())
    }

    private fun askByName(packageName: String, action: MediaAction, words: String, request: PlaybackRequest): MediaControlResponse {
        if (action != MediaAction.PLAY) return MediaControlResponse.Unsupported("without its library it can only play this")
        val s = sessions?.takeIf { it.accessGranted() }
            ?: return MediaControlResponse.Unsupported("asking it to play by name needs notification access, which is off")
        val before = clock.nowMillis() to s.playback(packageName)
        val result = s.playFromSearch(packageName, words, request)
            ?: return MediaControlResponse.Unsupported("it has no active media session right now")
        if (result == MediaControlResponse.Sent) askedAt[packageName] = before
        return result
    }

    override fun playback(packageName: String): PlaybackState {
        val now = sessions?.takeIf { it.accessGranted() }?.playback(packageName)
        askedAt[packageName]?.let { (at, before) ->
            val old = now?.title == null || now.title == before?.title && now.artist == before?.artist
            if (old && clock.nowMillis() - at in 0 until askedBlindMs) return PlaybackState(PlaybackStatus.UNKNOWN)
            askedAt.remove(packageName)
        }
        now?.let { return it }
        open[packageName]?.takeIf { it.connected }?.playback()?.let { return it }
        return PlaybackState(PlaybackStatus.UNKNOWN)
    }

    override fun begin(action: MediaAction) =
        if (action == MediaAction.QUEUE) PlaybackRequest() else PlaybackRequest(PlaybackRequests.begin())

    override suspend fun control(
        packageName: String, action: MediaAction, itemId: String?, request: PlaybackRequest,
    ): MediaControlResponse {
        if (!request.current()) return MediaControlResponse.Failed("another playback request took its place")
        if (itemId?.startsWith(BY_NAME) == true) return askByName(packageName, action, itemId.removePrefix(BY_NAME), request)
        askedAt.remove(packageName)
        val s = sessions?.takeIf { it.accessGranted() }
        if (itemId == null && action != MediaAction.QUEUE) s?.control(packageName, action, null, request)?.let { return it }
        // Undo can use the original, still-connected library. Never wake a replacement to find out.
        if (request.bound && open[packageName]?.connected != true) return MediaControlResponse.Failed("that player is gone")
        val c = connection(packageName)
        if (!request.current()) return MediaControlResponse.Failed("another playback request took its place")
        if (c is Connection.Open) {
            return c.handle.control(action, itemId?.let { lastItems[packageName]?.get(it) }, itemId, request)
        }
        if (s != null) {
            return s.control(packageName, action, itemId, request)
                ?: MediaControlResponse.Unsupported("it has no active media session right now")
        }
        return MediaControlResponse.Unsupported(
            "${(c as Connection.Failed).reason}; controlling its playback otherwise needs notification access, which is off",
        )
    }

    /** Closes every browser connection. */
    fun close() {
        open.values.forEach { runCatching { it.disconnect() } }
        open.clear()
    }

    private companion object {
        /** Marks the id of an item that is only the words to ask for. */
        const val BY_NAME = "autobahn:by-name:"
    }

    private sealed interface Connection {
        class Open(val handle: MediaBrowserHandle) : Connection

        class Failed(val reason: String) : Connection
    }

    private suspend fun connection(packageName: String): Connection {
        open[packageName]?.let { h ->
            if (h.connected) return Connection.Open(h)
            open.remove(packageName)
        }
        val result = withTimeoutOrNull(connectTimeoutMs) { gateway.connect(packageName) }
            ?: return Connection.Failed("its media library didn't answer in time")
        return when (result) {
            BrowserConnect.NoService -> Connection.Failed("it doesn't share a media library")
            BrowserConnect.Refused -> {
                observed[packageName] = false
                Connection.Failed(
                    "its media library refused Autobahn as a browsing client (many apps accept only allow-listed callers such as Android Auto)",
                )
            }

            is BrowserConnect.Connected -> {
                observed[packageName] = true
                open[packageName] = result.handle
                while (open.size > maxConnections) {
                    val oldest = open.keys.first()
                    open.remove(oldest)?.disconnect()
                }
                Connection.Open(result.handle)
            }
        }
    }
}
