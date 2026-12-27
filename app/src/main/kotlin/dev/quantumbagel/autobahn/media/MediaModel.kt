// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.media

import dev.quantumbagel.autobahn.core.screen.DpSize
import dev.quantumbagel.autobahn.core.tile.BuiltInTiles
import dev.quantumbagel.autobahn.core.tile.TapEffect
import dev.quantumbagel.autobahn.core.tile.TileDefinition
import dev.quantumbagel.autobahn.core.tile.TileTap
import dev.quantumbagel.autobahn.vehicle.policy.Capability
import dev.quantumbagel.autobahn.vehicle.policy.CapabilityPolicy
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import dev.quantumbagel.autobahn.vehicle.policy.userMessage

/**
 * Where notification access stands. Autobahn uses it only to list media sessions (`:assistant-android`'s
 * `MediaAccess`): [NOT_OPTED_IN] Autobahn's own switch is off, [NEEDS_ANDROID_SWITCH] it is on but
 * Android's switch is not, [GRANTED] both.
 */
enum class MediaConsent { NOT_OPTED_IN, NEEDS_ANDROID_SWITCH, GRANTED }

enum class Playback { PLAYING, PAUSED, STOPPED, OTHER }

/** One active media session as the tile needs it. Titles are what the app published; null when it published none. */
data class MediaSession(
    val packageName: String,
    val appLabel: String,
    val title: String?,
    val artist: String?,
    val playback: Playback,
    val canPlayPause: Boolean = true,
    val canNext: Boolean = true,
    val canPrevious: Boolean = true,
    val artwork: MediaArtwork? = null,
    /** Null when the app does not publish both a position and a length. */
    val progress: MediaProgress? = null,
    /** It takes a position in the track. */
    val canSeek: Boolean = false,
    /** It has steps of its own, back and ahead, of a length only it knows. */
    val canRewind: Boolean = false,
    val canFastForward: Boolean = false,
) {
    // Snapshots and tile states can be stringified too. Keep listening history out of diagnostics.
    override fun toString(): String = "MediaSession(playback=$playback)"
}

/**
 * One look at media: the consent and, only when granted, the active sessions (most recently active first).
 *
 * @property chosen the app the person switched to, while that holds ([MediaSources]).
 * @property last the app that played last, to resume when no session is left.
 */
data class MediaSnapshot(
    val consent: MediaConsent,
    val sessions: List<MediaSession> = emptyList(),
    val chosen: String? = null,
    val last: LastPlayer? = null,
) {
    override fun toString(): String = "MediaSnapshot(consent=$consent, sessions=$sessions)"
}

enum class Transport { PLAY, PAUSE, NEXT, PREVIOUS }

/** What the media tile shows. */
sealed interface MediaTileState {
    /** Nothing read yet: the tile draws only its title, in the place it keeps. */
    data object Loading : MediaTileState

    /**
     * Notification access is needed. [androidSwitch] false: Autobahn's own opt-in is off; true: only Android's switch
     * is. [blocked] is `:vehicle`'s sentence when opening Android's settings must wait for Park, else null.
     */
    data class NeedsAccess(val androidSwitch: Boolean, val blocked: String?) : MediaTileState

    data object NothingPlaying : MediaTileState

    /** No player is active; [player] played last. */
    data class Resumable(val player: LastPlayer) : MediaTileState

    /** [blocked] is `:vehicle`'s sentence when the transport controls are not allowed now, else null. */
    data class Playing(val session: MediaSession, val blocked: String?) : MediaTileState
}

/** The tile's three controls, in the order they are drawn. */
enum class MediaControl { PREVIOUS, PLAY_PAUSE, NEXT }

/**
 * The media tile's state mapping and control geometry, shared by the renderer (which draws the controls there) and
 * the `:core` tap handler (which hit-tests them), so a tap on the phone or the car lands on what is drawn.
 */
object MediaTileModel {
    /** Transport controls are allowed whenever `:vehicle`'s capability map says so (not Park-only). */
    val TRANSPORT: Capability = Capability.MEDIA_TRANSPORT

    /** Opening Android's notification-access screen is using another app: subject to driving restrictions. */
    val SETTINGS: Capability = Capability.ARBITRARY_APP_INTERACTION

    fun from(snapshot: MediaSnapshot?, decision: DrivingDecision, restrictions: Boolean = true): MediaTileState {
        snapshot ?: return MediaTileState.Loading
        fun blocked(cap: Capability) =
            if (!restrictions || CapabilityPolicy.permits(decision, cap)) null else decision.userMessage(cap)
        return when (snapshot.consent) {
            MediaConsent.NOT_OPTED_IN -> MediaTileState.NeedsAccess(androidSwitch = false, blocked(SETTINGS))
            MediaConsent.NEEDS_ANDROID_SWITCH -> MediaTileState.NeedsAccess(androidSwitch = true, blocked(SETTINGS))
            MediaConsent.GRANTED -> pick(snapshot)?.let { MediaTileState.Playing(it, blocked(TRANSPORT)) }
                ?: snapshot.last?.let(MediaTileState::Resumable) ?: MediaTileState.NothingPlaying
        }
    }

    /** The session the tile follows: the chosen app's while there is one, else as [pick] by sessions. */
    fun pick(snapshot: MediaSnapshot): MediaSession? =
        snapshot.sessions.firstOrNull { it.packageName == snapshot.chosen } ?: pick(snapshot.sessions)

    /**
     * The player a switch goes to next, or null with no other one. The round is by package name, because Android's own
     * order changes with every use.
     */
    fun nextSource(snapshot: MediaSnapshot): MediaSession? {
        val shown = pick(snapshot) ?: return null
        val others = snapshot.sessions.distinctBy { it.packageName }.filter {
            it.packageName != shown.packageName &&
                    (it.title != null || it.playback == Playback.PLAYING || it.playback == Playback.PAUSED)
        }.sortedBy { it.packageName }
        return others.firstOrNull { it.packageName > shown.packageName } ?: others.firstOrNull()
    }

    /** What the tile offers for [session] beyond the three buttons, with [next] to switch to. */
    internal fun offers(session: MediaSession, next: MediaSession?): MusicOffers {
        val seek = session.canSeek && session.progress != null
        return MusicOffers(
            back = seek || session.canRewind,
            ahead = seek || session.canFastForward,
            seek = seek,
            source = next != null,
        )
    }

    /** The session the tile follows: the first one playing, else the most recently active one. */
    fun pick(sessions: List<MediaSession>): MediaSession? =
        sessions.getOrNull(preferredIndex(sessions, MediaSession::playback))

    internal fun <T> preferredIndex(items: List<T>, playback: (T) -> Playback): Int =
        items.indexOfFirst { playback(it) == Playback.PLAYING }.coerceAtLeast(0)

    /** The control strip's height at the bottom of a pane tall enough for one (see [transportLayout]). */
    fun controlsHeight(heightDp: Double): Double = minOf(CONTROLS_DP, heightDp * 0.45)

    /** The control under ([xDp], [yDp]) of a pane [widthDp] × [heightDp], or null beside the controls. */
    fun controlAt(xDp: Double, yDp: Double, widthDp: Double, heightDp: Double): MediaControl? {
        if (widthDp <= 0 || heightDp <= 0) return null
        // Rounding to display pixels can put a tap on the pane's edge a hair outside it.
        val x = xDp.coerceIn(0.0, Math.nextDown(widthDp))
        val y = yDp.coerceIn(0.0, Math.nextDown(heightDp))
        return transportLayout(widthDp, heightDp).cells.firstOrNull { (_, t) ->
            x >= t.x && x < t.x + t.width && y >= t.y && y < t.y + t.height
        }?.control
    }

    /** What a press of [control] sends for [session], or null when the app does not offer it. */
    fun transportFor(control: MediaControl, session: MediaSession): Transport? = when (control) {
        MediaControl.PREVIOUS -> Transport.PREVIOUS.takeIf { session.canPrevious }
        MediaControl.NEXT -> Transport.NEXT.takeIf { session.canNext }
        MediaControl.PLAY_PAUSE -> when {
            !session.canPlayPause -> null
            session.playback == Playback.PLAYING -> Transport.PAUSE
            else -> Transport.PLAY
        }
    }

    /** The transport strip: 76 dp controls with room above and below. */
    const val CONTROLS_DP: Double = 96.0
}

/** Android's side of media, behind an interface so the tile's behaviour is tested on the JVM. */
interface MediaSessionsPort {
    fun read(): MediaSnapshot

    /** True when the session's app was sent the command. */
    fun send(packageName: String, transport: Transport): Boolean

    /** Moves in the track. True when the session's app was sent a way to do that. */
    fun seek(packageName: String, to: Seek): Boolean = false
}

/** The notification-access steps, through `:assistant-android`'s own consent flow. */
interface MediaConsentActions {
    /** Turns Autobahn's opt-in on and opens Android's notification-access screen for Autobahn. */
    fun optIn()

    /** Opens Android's notification-access screen for Autobahn. */
    fun openAndroidSwitch()
}

/**
 * `:core`'s media tile with taps: the whole tile opens notification access when needed and permitted, and with no
 * active player resumes the last one. While a player is active its controls are those of [musicControls]. Every check is
 * made again at the tap, from [decision].
 *
 * @property open opens a player's window (package name, label) on the display the tap came from.
 * @property choose shows another player on the tile; it starts and stops nothing.
 */
class MediaTileDefinition(
    private val snapshot: () -> MediaSnapshot?,
    private val port: MediaSessionsPort,
    private val consent: MediaConsentActions,
    private val decision: () -> DrivingDecision,
    private val refreshed: () -> Unit = {},
    private val restrictions: () -> Boolean = { true },
    private val open: (String, String) -> Boolean = { _, _ -> false },
    private val choose: (String) -> Unit = {},
    private val resume: (LastPlayer) -> Unit = {},
) : TileDefinition {
    override val id: String get() = BuiltInTiles.MEDIA
    override val title: String get() = "Media"
    override val minSize: DpSize get() = DpSize(240.0, 140.0)
    override val distracting: Boolean get() = false
    override val defaultConfig: Map<String, String> get() = emptyMap()

    override fun onTap(tap: TileTap): TapEffect {
        val now = snapshot()
        return when (val state = MediaTileModel.from(now, decision(), restrictions())) {
            MediaTileState.Loading, MediaTileState.NothingPlaying -> TapEffect.None
            is MediaTileState.NeedsAccess -> {
                if (state.blocked != null) return TapEffect.None
                if (state.androidSwitch) consent.openAndroidSwitch() else consent.optIn()
                TapEffect.Changed("media access")
            }

            is MediaTileState.Playing -> {
                if (state.blocked != null || tap.widthDp <= 0 || tap.heightDp <= 0) return TapEffect.None
                val next = now?.let(MediaTileModel::nextSource)
                val controls = musicControls(tap.widthDp, tap.heightDp, MediaTileModel.offers(state.session, next))
                // Rounding to display pixels can put a tap on the pane's edge a hair outside it.
                val x = tap.xDp.coerceIn(0.0, Math.nextDown(tap.widthDp))
                val y = tap.yDp.coerceIn(0.0, Math.nextDown(tap.heightDp))
                val done = act(controls.hit(x, y) ?: return TapEffect.None, state.session, next) ?: return TapEffect.None
                refreshed()
                TapEffect.Changed("media $done")
            }

            is MediaTileState.Resumable -> when (state.player.stage) {
                ResumeStage.ASKING -> TapEffect.None
                ResumeStage.READY -> {
                    resume(state.player)
                    TapEffect.Changed("media resume")
                }

                ResumeStage.FAILED -> if (open(state.player.packageName, state.player.appLabel)) {
                    TapEffect.Changed("media player")
                } else TapEffect.None
            }
        }
    }

    /** What [hit] did in a word, or null when the app does not offer it or did not take it. */
    private fun act(hit: MusicTap, session: MediaSession, next: MediaSession?): String? = when (hit) {
        is MusicTap.Control -> MediaTileModel.transportFor(hit.control, session)
            ?.takeIf { port.send(session.packageName, it) }?.name?.lowercase()

        MusicTap.Back -> "jump".takeIf { port.seek(session.packageName, Seek.By(-BACK_MS)) }
        MusicTap.Ahead -> "jump".takeIf { port.seek(session.packageName, Seek.By(AHEAD_MS)) }
        is MusicTap.Seek -> session.progress
            ?.takeIf { port.seek(session.packageName, Seek.To((hit.fraction * it.durationMs).toLong())) }?.let { "seek" }

        MusicTap.Source -> next?.let {
            choose(it.packageName)
            "source"
        }

        MusicTap.Open -> "player".takeIf { open(session.packageName, session.appLabel) }
    }
}
