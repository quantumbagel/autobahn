// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.input

import dev.quantumbagel.autobahn.link.message.KeyCode
import dev.quantumbagel.autobahn.link.session.CarEvent
import dev.quantumbagel.autobahn.link.session.CarKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class KeyRouterTest {
    private var now = 0L
    private val router = KeyRouter({ now })

    private fun key(code: Int, down: Boolean, long: Boolean = false) =
        router.route(CarEvent.Key(CarKey.of(code), code, down, long, 0))

    private fun at(t: Long, code: Int, down: Boolean, long: Boolean = false): KeyAction? {
        now = t
        return key(code, down, long)
    }

    private val talked = KeyAction.Talk(TalkEvent.Pressed)

    @Test
    fun backAndHomeActOnThePressAndTheirReleaseDoesNothing() {
        assertEquals(KeyAction.Back, at(0, KeyCode.BACK, true))
        assertNull(at(100, KeyCode.BACK, false))
        assertEquals(KeyAction.Home, at(500, KeyCode.HOME, true))
        assertNull(at(600, KeyCode.HOME, false))
    }

    @Test
    fun backAndHomeSentAsPressesWithoutReleaseActOncePerPress() {
        assertEquals(KeyAction.Back, at(0, KeyCode.BACK, true))
        assertNull("a repeated down of the key still held is the same press", at(200, KeyCode.BACK, true))
        assertEquals("quiet for longer than the hold limit: a new press", KeyAction.Back, at(2_000, KeyCode.BACK, true))
        assertEquals(KeyAction.Home, at(2_100, KeyCode.HOME, true))
        assertEquals(KeyAction.Home, at(4_000, KeyCode.HOME, true))
    }

    @Test
    fun talkActsOnThePressAndAReleaseThatArrivesOnlyReports() {
        assertEquals(talked, at(0, KeyCode.SEARCH, true))
        assertNull("auto-repeat of the held key", at(300, KeyCode.SEARCH, true))
        assertEquals(KeyAction.Talk(TalkEvent.Released(400, false)), at(400, KeyCode.SEARCH, false))
        assertEquals(talked, at(2_000, KeyCode.SEARCH, true))
        assertEquals(KeyAction.Talk(TalkEvent.Released(900, true)), at(2_900, KeyCode.SEARCH, false))
        assertEquals(talked, at(5_000, KeyCode.SEARCH, true))
        assertEquals(KeyAction.Talk(TalkEvent.Released(0, true)), at(5_000, KeyCode.SEARCH, false, long = true))
        assertNull("a release with no press before it", at(5_100, KeyCode.SEARCH, false))
    }

    @Test
    fun aTalkPressWithoutReleaseDoesNotLatchTheNextPress() {
        // The 2023 Accord in the earlier project's evidence: SEARCH down, never up, six times in one drive.
        assertEquals(talked, at(0, KeyCode.SEARCH, true))
        assertEquals(talked, at(3_000, KeyCode.SEARCH, true))
        assertEquals(talked, at(9_000, KeyCode.SEARCH, true, long = true))
    }

    @Test
    fun aBouncingTalkKeyCannotOpenAndCloseTalk() {
        // Downs every 200 ms for 3 s and no up: one press.
        val actions = (0L..3_000L step 200).map { at(it, KeyCode.SEARCH, true) }
        assertEquals(listOf(talked), actions.filterNotNull())
        // A press, its release and a bounce 200 ms later with its own release: still one press.
        assertEquals(talked, at(10_000, KeyCode.SEARCH, true))
        assertEquals(KeyAction.Talk(TalkEvent.Released(80, false)), at(10_080, KeyCode.SEARCH, false))
        assertNull(at(10_280, KeyCode.SEARCH, true))
        assertNull(at(10_330, KeyCode.SEARCH, false))
        assertEquals("a second press a second later is acted on", talked, at(11_100, KeyCode.SEARCH, true))
    }

    @Test
    fun resetForgetsAHeldKey() {
        assertEquals(talked, at(0, KeyCode.SEARCH, true))
        router.reset()
        assertEquals("a new session's first press is acted on at once", talked, at(100, KeyCode.SEARCH, true))
        assertEquals(KeyAction.Talk(TalkEvent.Released(100, false)), at(200, KeyCode.SEARCH, false))
    }

    @Test
    fun otherKeysPassThroughWithBothEdges() {
        assertEquals(KeyAction.Other(CarKey.MEDIA, KeyCode.MEDIA, true), key(KeyCode.MEDIA, true))
        assertEquals(KeyAction.Other(CarKey.OTHER, KeyCode.CALL, false), key(KeyCode.CALL, false))
    }

    @Test
    fun theKnobsTiltsAndPressGoToTheCarScreenWithBothEdges() {
        val codes = listOf(
            KeyCode.DPAD_UP, KeyCode.DPAD_DOWN, KeyCode.DPAD_LEFT, KeyCode.DPAD_RIGHT, KeyCode.DPAD_CENTER, KeyCode.ENTER,
        )
        for (code in codes) for (down in listOf(true, false)) assertEquals(KeyAction.Focus(code, down), key(code, down))
    }

    @Test
    fun playbackKeysActOncePerPressEachOnItsOwn() {
        val all = mapOf(
            KeyCode.MEDIA_PLAY to MediaKey.PLAY, KeyCode.MEDIA_PAUSE to MediaKey.PAUSE,
            KeyCode.MEDIA_PLAY_PAUSE to MediaKey.PLAY_PAUSE, KeyCode.MEDIA_NEXT to MediaKey.NEXT,
            KeyCode.MEDIA_PREVIOUS to MediaKey.PREVIOUS,
        )
        for ((code, media) in all) {
            assertEquals(KeyAction.Media(media), at(0, code, true))
            assertNull("held: the car repeats the down", at(400, code, true))
            assertNull("the release does nothing", at(500, code, false))
            assertEquals("skipping twice quickly", KeyAction.Media(media), at(700, code, true))
            assertNull(at(750, code, false))
        }
        assertEquals("one key held does not block another", KeyAction.Media(MediaKey.NEXT), at(9_000, KeyCode.MEDIA_NEXT, true))
        assertEquals(KeyAction.Media(MediaKey.PREVIOUS), at(9_100, KeyCode.MEDIA_PREVIOUS, true))
        assertEquals("no release ever came", KeyAction.Media(MediaKey.NEXT), at(11_000, KeyCode.MEDIA_NEXT, true))
    }
}
