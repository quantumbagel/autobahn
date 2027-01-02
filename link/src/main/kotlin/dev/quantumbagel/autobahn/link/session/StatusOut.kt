// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.session

import dev.quantumbagel.autobahn.link.message.CONTROL_CHANNEL
import dev.quantumbagel.autobahn.link.message.CallNow
import dev.quantumbagel.autobahn.link.message.CarStatus
import dev.quantumbagel.autobahn.link.message.ControlId
import dev.quantumbagel.autobahn.link.message.GuidancePosition
import dev.quantumbagel.autobahn.link.message.GuidanceState
import dev.quantumbagel.autobahn.link.message.GuidanceStatus
import dev.quantumbagel.autobahn.link.message.LinkMessage
import dev.quantumbagel.autobahn.link.message.NavFocus
import dev.quantumbagel.autobahn.link.message.NavigationId
import dev.quantumbagel.autobahn.link.message.OldTurn
import dev.quantumbagel.autobahn.link.message.OldTurnDistance
import dev.quantumbagel.autobahn.link.message.PhoneStatus
import dev.quantumbagel.autobahn.link.message.PlayState
import dev.quantumbagel.autobahn.link.message.PlaybackMetadata
import dev.quantumbagel.autobahn.link.message.PlaybackStatus
import dev.quantumbagel.autobahn.link.message.RouteNow

/**
 * Keeps the car's own displays up to date with [wanted]: each channel gets what changed since it was last told, and turns
 * no more often than the car asked for. Only the session's engine uses it.
 */
internal class StatusOut(private val send: suspend (LinkMessage, Int) -> Unit) {
    var wanted = CarStatus()

    /** The car's protocol is 1.6 or later. A car gets the new messages for turns or the old ones, never both. */
    var modern = true

    private var playback = -1
    private var navigation = -1
    private var phone = -1

    private var toldStatus: PlaybackStatus? = null
    private var toldSong: PlaybackMetadata? = null
    private var toldRoute: RouteNow? = null
    private var toldCalls = emptyList<CallNow>()
    private var turnsEvery = 0L
    private var turnsFrom = 0L

    /** The car put its display for turns away, or guides by itself. */
    private var turnsUnwanted = false

    fun playbackOpened(channel: Int) {
        playback = channel
        toldStatus = null
        toldSong = null
    }

    fun navigationOpened(channel: Int, everyMillis: Int) {
        navigation = channel
        toldRoute = null
        turnsUnwanted = false
        turnsEvery = everyMillis.coerceIn(0, 10_000).toLong()
    }

    fun phoneOpened(channel: Int) {
        phone = channel
        toldCalls = emptyList()
    }

    fun closed(channel: Int) {
        if (channel == playback) playback = -1
        if (channel == navigation) navigation = -1
        if (channel == phone) phone = -1
    }

    fun onNavigation(id: Int) {
        if (id == NavigationId.START) {
            turnsUnwanted = false
            toldRoute = null
        }
        if (id == NavigationId.STOP) turnsUnwanted = true
    }

    /** False: the person lets the car guide. Two voices and two arrows would be worse than none. */
    fun onNavigationFocus(ours: Boolean) {
        turnsUnwanted = !ours
    }

    /** When [tell] has to be called again, because a turn had to wait. */
    fun dueAt(): Long? = turnsFrom.takeIf { navigation >= 0 && !turnsUnwanted && wanted.route != toldRoute }

    suspend fun tell(now: Long) {
        if (playback >= 0) tellPlaying()
        if (navigation >= 0 && !turnsUnwanted && wanted.route != toldRoute && now >= turnsFrom) {
            tellRoute()
            turnsFrom = now + turnsEvery
        }
        if (phone >= 0 && wanted.calls != toldCalls) {
            send(PhoneStatus(wanted.calls), phone)
            toldCalls = wanted.calls
        }
    }

    private suspend fun tellPlaying() {
        val p = wanted.playing
        // The song first, so that no display shows the new state over the last one.
        val song = p?.let { PlaybackMetadata(it.title, it.artist, it.album, it.cover, it.lengthSeconds) }
        if (song != null && song != toldSong) {
            send(song, playback)
            toldSong = song
        }
        val status = PlaybackStatus((p?.state ?: PlayState.STOPPED).code, p?.app, p?.atSeconds)
        if (status != toldStatus && (p != null || toldStatus != null)) {
            send(status, playback)
            toldStatus = status
        }
    }

    private suspend fun tellRoute() {
        val told = toldRoute
        val route = wanted.route
        if (route != null && told == null) send(NavFocus(ControlId.NAV_FOCUS_REQUEST, NavFocus.PROJECTED), CONTROL_CHANNEL)
        if ((route != null) != (told != null)) send(GuidanceStatus(route != null), navigation)
        toldRoute = route
        if (route == null) return
        val step = route.step ?: return
        val turned = step.copy(distance = null) != told?.step?.copy(distance = null)
        if (modern) {
            if (turned) send(GuidanceState(step), navigation)
            send(GuidancePosition(step.distance, route.arrival), navigation)
        } else {
            if (turned) send(OldTurn(step), navigation)
            step.distance?.let { send(OldTurnDistance(it), navigation) }
        }
    }
}
