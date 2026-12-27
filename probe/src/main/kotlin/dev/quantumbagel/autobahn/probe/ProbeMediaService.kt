// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.probe

import android.os.Bundle
import android.os.SystemClock
import android.support.v4.media.MediaBrowserCompat.MediaItem
import android.support.v4.media.MediaDescriptionCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.util.Log
import androidx.media.MediaBrowserServiceCompat
import java.util.Locale

/**
 * The control case for media browsing: a [MediaBrowserServiceCompat] with a tiny synthetic catalog.
 *
 * `onSearch` filters the catalog and returns it. It never touches the session's playback state, so a client can
 * search without anything starting to play. It accepts any caller (and records who asked), which is the
 * "cooperating" end of the spectrum; real media apps often allowlist callers instead.
 *
 * The compat class is used because the platform `MediaBrowserService` has no search entry point at all.
 */
class ProbeMediaService : MediaBrowserServiceCompat() {
    private lateinit var session: MediaSessionCompat
    private var searchCount = 0
    private var lastQuery = ""
    private var lastCaller = "none"

    private data class Track(val id: String, val title: String, val artist: String, val album: String)

    private val tracks = listOf(
        Track("track:sweep", "Sine Sweep", "Test Signals", "Synthetic Album"),
        Track("track:square", "Square Dance", "Test Signals", "Synthetic Album"),
        Track("track:triangle", "Triangle Waltz", "Test Signals", "Synthetic Album"),
        Track("track:pink", "Pink Rain", "Noise Floor", "Static Collection"),
        Track("track:white", "White Static", "Noise Floor", "Static Collection"),
    )

    override fun onCreate() {
        super.onCreate()
        session = MediaSessionCompat(this, "autobahn-probe").apply {
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlayFromMediaId(mediaId: String?, extras: Bundle?) =
                    setState(PlaybackStateCompat.STATE_PLAYING)

                override fun onPause() = setState(PlaybackStateCompat.STATE_PAUSED)
                override fun onStop() = setState(PlaybackStateCompat.STATE_STOPPED)
            })
            isActive = true
        }
        setState(PlaybackStateCompat.STATE_STOPPED)
        sessionToken = session.sessionToken
    }

    override fun onDestroy() {
        session.release()
        super.onDestroy()
    }

    override fun onGetRoot(clientPackageName: String, clientUid: Int, rootHints: Bundle?): BrowserRoot {
        lastCaller = "$clientPackageName/$clientUid"
        Log.i(PROBE_TAG, "media onGetRoot caller=$lastCaller")
        publish()
        return BrowserRoot(ROOT_ID, null)
    }

    override fun onLoadChildren(parentId: String, result: Result<MutableList<MediaItem>>) {
        val items = when (parentId) {
            ROOT_ID -> tracks.map { it.album }.distinct().map { album ->
                MediaItem(
                    describe("album:$album", album, "${tracks.count { it.album == album }} tracks"),
                    MediaItem.FLAG_BROWSABLE
                )
            }

            else -> tracks.filter { "album:${it.album}" == parentId }.map { playable(it) }
        }
        result.sendResult(items.toMutableList())
    }

    override fun onSearch(query: String, extras: Bundle?, result: Result<MutableList<MediaItem>>) {
        searchCount++
        lastQuery = query
        val terms = query.lowercase(Locale.ROOT).split(' ').filter { it.isNotBlank() }
        val hits = tracks.filter { track ->
            val haystack = "${track.title} ${track.artist} ${track.album}".lowercase(Locale.ROOT)
            terms.isNotEmpty() && terms.all { it in haystack }
        }
        Log.i(PROBE_TAG, "media onSearch query='$query' hits=${hits.size}; playback state untouched")
        publish()
        result.sendResult(hits.map { playable(it) }.toMutableList())
    }

    private fun playable(track: Track) =
        MediaItem(describe(track.id, track.title, track.artist), MediaItem.FLAG_PLAYABLE)

    private fun describe(id: String, title: String, subtitle: String): MediaDescriptionCompat =
        MediaDescriptionCompat.Builder().setMediaId(id).setTitle(title).setSubtitle(subtitle).build()

    private fun setState(state: Int) {
        session.setPlaybackState(
            PlaybackStateCompat.Builder()
                .setState(state, 0L, 1f, SystemClock.elapsedRealtime())
                .setActions(
                    PlaybackStateCompat.ACTION_PLAY or PlaybackStateCompat.ACTION_PAUSE or
                            PlaybackStateCompat.ACTION_STOP or PlaybackStateCompat.ACTION_PLAY_FROM_MEDIA_ID,
                )
                .build(),
        )
        publish()
    }

    private fun publish() {
        ProbeStateStore.publish(
            "media",
            Bundle().apply {
                putString("variant", "media")
                putInt("searchCount", searchCount)
                putString("lastQuery", lastQuery)
                putString("lastCaller", lastCaller)
                putInt("playbackState", session.controller.playbackState?.state ?: -1)
            },
        )
    }

    private companion object {
        const val ROOT_ID = "root"
    }
}
