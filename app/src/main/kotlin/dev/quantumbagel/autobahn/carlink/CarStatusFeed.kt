// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.carlink

import dev.quantumbagel.autobahn.banners.IncomingCall
import dev.quantumbagel.autobahn.banners.OngoingCall
import dev.quantumbagel.autobahn.link.message.CallNow
import dev.quantumbagel.autobahn.link.message.CallStage
import dev.quantumbagel.autobahn.link.message.CarStatus
import dev.quantumbagel.autobahn.link.message.PlayState
import dev.quantumbagel.autobahn.link.message.PlayingNow
import dev.quantumbagel.autobahn.link.message.RouteNow
import dev.quantumbagel.autobahn.link.wire.Blob
import dev.quantumbagel.autobahn.link.wire.toBlob
import dev.quantumbagel.autobahn.media.MediaArtwork
import dev.quantumbagel.autobahn.media.MediaSession
import dev.quantumbagel.autobahn.media.MediaSnapshot
import dev.quantumbagel.autobahn.media.Playback
import dev.quantumbagel.autobahn.places.Maneuvers
import dev.quantumbagel.autobahn.places.NextTurn
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.transformLatest

/**
 * What the car's own displays show of the phone: the song, the next turn and the call, as the edge of Autobahn's picture
 * has them. [open]: the car may be used now. Until then it is told nothing.
 */
internal class CarStatusFeed(
    private val media: Flow<MediaSnapshot?>,
    private val turn: Flow<NextTurn?>,
    private val guiding: Flow<String?>,
    private val rings: Flow<IncomingCall?>,
    private val talks: Flow<OngoingCall?>,
    private val open: Flow<Boolean>,
    private val clockwise: Flow<Boolean> = flowOf(false),
    private val elapsed: () -> Long,
) {
    private var cover: Pair<MediaArtwork, Blob?>? = null

    fun status(): Flow<CarStatus> {
        val route = combine(turn, guiding, clockwise) { turn, app, clockwise ->
            turn?.let { Maneuvers.route(it, clockwise) } ?: app?.let { RouteNow(null) }
        }
        val calls = combine(rings, talks) { rings, talks ->
            listOfNotNull(talks?.let { CallNow(CallStage.IN_CALL, it.who) }, rings?.let { CallNow(CallStage.INCOMING, it.caller) })
        }
        return combine(playing(), route, calls, open) { playing, route, calls, open ->
            if (open) CarStatus(playing, route, calls) else CarStatus()
        }.distinctUntilChanged()
    }

    /** Once a second while something plays, for the time in the song. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun playing(): Flow<PlayingNow?> = media.transformLatest { snapshot ->
        val session = snapshot?.current
        do {
            emit(session?.let(::playing))
            delay(1_000)
        } while (session?.playback == Playback.PLAYING && session.played != null)
    }.distinctUntilChanged()

    private fun playing(s: MediaSession) = PlayingNow(
        state = when (s.playback) {
            Playback.PLAYING -> PlayState.PLAYING
            Playback.PAUSED -> PlayState.PAUSED
            else -> PlayState.STOPPED
        },
        app = s.appLabel, title = s.title, artist = s.artist, album = s.album, cover = s.artwork?.let(::jpeg),
        lengthSeconds = s.lengthMs?.let { (it / 1_000).toInt() },
        atSeconds = s.played?.at(elapsed(), s.playback == Playback.PLAYING, s.lengthMs)?.let { (it / 1_000).toInt() },
    )

    private fun jpeg(art: MediaArtwork): Blob? {
        cover?.takeIf { it.first == art }?.let { return it.second }
        return art.jpeg()?.toBlob().also { cover = art to it }
    }
}
