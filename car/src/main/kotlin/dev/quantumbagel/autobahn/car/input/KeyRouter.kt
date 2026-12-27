// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.input

import dev.quantumbagel.autobahn.link.message.KeyCode
import dev.quantumbagel.autobahn.link.session.CarEvent
import dev.quantumbagel.autobahn.link.session.CarKey

/**
 * The steering-wheel voice key. [Pressed] is the press to act on: it comes once per press, whether or not the car ever
 * sends the release. [Released] only reports a release the car did send (with the time held and whether it was long);
 * acting on it as well would open Talk twice.
 */
sealed interface TalkEvent {
    data object Pressed : TalkEvent
    data class Released(val heldMillis: Long, val longPress: Boolean) : TalkEvent
}

/** The steering wheel's playback keys. */
enum class MediaKey {
    PLAY, PAUSE, PLAY_PAUSE, NEXT, PREVIOUS;

    companion object {
        fun of(keycode: Int): MediaKey? = when (keycode) {
            KeyCode.MEDIA_PLAY -> PLAY
            KeyCode.MEDIA_PAUSE -> PAUSE
            KeyCode.MEDIA_PLAY_PAUSE -> PLAY_PAUSE
            KeyCode.MEDIA_NEXT -> NEXT
            KeyCode.MEDIA_PREVIOUS -> PREVIOUS
            else -> null
        }
    }
}

/** Keys the app handles. All callbacks run on the main thread. Back goes to the car screen's back dispatcher first. */
interface CarKeyListener {
    fun onHome() {}

    /** Act on [TalkEvent.Pressed]; [TalkEvent.Released] arrives only when the car sends a release. */
    fun onTalk(event: TalkEvent) {}

    /** No BackHandler in the car UI took the Back key. */
    fun onBackUnhandled() {}

    /** A playback key, once per press. */
    fun onMedia(key: MediaKey) {}

    /** The media source key, navigation and any other key that does not move the focus, both edges, as the car sent them. */
    fun onOtherKey(key: CarKey, keycode: Int, down: Boolean) {}
}

/** What a car key does. */
sealed interface KeyAction {
    data object Back : KeyAction
    data object Home : KeyAction
    data class Talk(val event: TalkEvent) : KeyAction
    data class Media(val key: MediaKey) : KeyAction

    /** The knob's centre, a tilt of it or Enter: for whatever has focus on the car screen ([FocusKeys]). */
    data class Focus(val keycode: Int, val down: Boolean) : KeyAction
    data class Other(val key: CarKey, val keycode: Int, val down: Boolean) : KeyAction
}

/**
 * Turns the car's key reports into actions that do not depend on the car sending releases. The earlier project's
 * evidence shows the 2023 Accord's steering-wheel voice key six times in one drive as a down with **no up** (and a
 * public report of another car shows the same, its only down flagged long), while its earlier drives sent both. So:
 *
 * - **Back, Home, Talk and the playback keys act on the press**, once per press; their release never acts (Talk's is reported as
 *   [TalkEvent.Released] when it comes). Home is never passed to Android (it would open the phone's launcher).
 * - A down of a key already down is the **same press** while it comes within [holdLimitMillis] of that key's previous
 *   down (cars that repeat a held key's down; a bouncing contact). Once the key has been quiet that long, a press whose
 *   release never came is over, and the next down is a new press: nothing stays latched.
 * - Talk is also **rate-limited**: a press less than [talkGapMillis] after the last Talk acted on is ignored (with its
 *   release), so a bouncing key cannot open Talk and close it again.
 * - The car's long-press flag decides nothing (the one car that sent it flagged a down that never ended). None of the
 *   keys above has a long-press meaning, so nothing waits for one; [TalkEvent.Released.longPress] is the car's flag or a
 *   hold of at least [longPressMillis].
 * - The knob's centre, its tilts and Enter go to the car screen as [KeyAction.Focus] with both edges; [FocusKeys] makes
 *   presses and holds of them.
 * - Other keys pass through with both edges, unchanged.
 *
 * [reset] forgets every key (a new session, the car taking its screen back). [now]: monotonic milliseconds. Not
 * thread-safe: call from one coroutine.
 */
class KeyRouter(
    private val now: () -> Long,
    private val longPressMillis: Long = 800,
    private val holdLimitMillis: Long = HOLD_LIMIT_MILLIS,
    private val talkGapMillis: Long = TALK_GAP_MILLIS,
) {
    private class Press(val downAt: Long, var lastDownAt: Long)

    private val held = HashMap<Int, Press>()
    private var talkActedAt: Long? = null

    fun route(key: CarEvent.Key): KeyAction? = when (key.key) {
        CarKey.BACK -> onPress(key, KeyAction.Back)
        CarKey.HOME -> onPress(key, KeyAction.Home)
        CarKey.VOICE -> if (key.down) {
            if (press(key)) KeyAction.Talk(TalkEvent.Pressed) else null
        } else {
            release(key)?.let { held ->
                KeyAction.Talk(TalkEvent.Released(held, key.longPress || held >= longPressMillis))
            }
        }

        else -> when (val media = MediaKey.of(key.keycode)) {
            null -> if (FocusKeys.handles(key.keycode)) KeyAction.Focus(key.keycode, key.down)
            else KeyAction.Other(key.key, key.keycode, key.down)
            else -> onPress(key, KeyAction.Media(media))
        }
    }

    /** Forgets every key down and the Talk rate limit. */
    fun reset() {
        held.clear()
        talkActedAt = null
    }

    private fun onPress(key: CarEvent.Key, action: KeyAction): KeyAction? {
        if (key.down) return action.takeIf { press(key) }
        release(key)
        return null
    }

    /** A down of [key]: true when it starts a new press to act on. */
    private fun press(key: CarEvent.Key): Boolean {
        val t = now()
        val k = key.keycode
        val p = held[k]
        if (p != null && t - p.lastDownAt < holdLimitMillis) {
            p.lastDownAt = t
            return false
        }
        if (key.key == CarKey.VOICE) {
            val last = talkActedAt
            if (last != null && t - last < talkGapMillis) {
                // A bounce: neither acted on nor held, so its release is dropped too.
                held.remove(k)
                return false
            }
            talkActedAt = t
        }
        held[k] = Press(t, t)
        return true
    }

    /** An up of [key]: how long its press was held, or null when no press of it is down. */
    private fun release(key: CarEvent.Key): Long? = held.remove(key.keycode)?.let { now() - it.downAt }

    companion object {
        /**
         * How long after a key's last down a press without a release is over. 1.5 s, longer than the 800 ms long
         * press, and the limit the earlier project settled on for the same car.
         */
        const val HOLD_LIMIT_MILLIS: Long = 1_500

        /** The shortest time between two Talk presses that are both acted on. */
        const val TALK_GAP_MILLIS: Long = 1_000
    }
}
