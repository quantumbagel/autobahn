// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.media

import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class MusicSourcesTest {
    private fun session(pkg: String, playback: Playback, title: String? = "Title") =
        MediaSession(pkg, pkg.uppercase(), title, null, playback)

    private val radio = session("radio", Playback.PLAYING)
    private val books = session("books", Playback.PAUSED)
    private val music = session("music", Playback.PAUSED)

    private fun snapshot(vararg sessions: MediaSession, chosen: String? = null) =
        MediaSnapshot(MediaConsent.GRANTED, sessions.toList(), chosen)

    @Test
    fun aChosenPlayerIsShownUntilAnotherStartsOrItGoesAway() {
        val sources = MediaSources()
        val quiet = listOf("radio" to Playback.PLAYING, "books" to Playback.PAUSED)
        assertNull(sources.follow(quiet))
        sources.choose("books")
        assertEquals("books", sources.follow(quiet))
        // The radio only goes on playing, and the chosen one takes over.
        assertEquals("books", sources.follow(quiet))
        assertEquals("books", sources.follow(listOf("radio" to Playback.PAUSED, "books" to Playback.PLAYING)))
        assertEquals("books", sources.follow(listOf("radio" to Playback.PAUSED, "books" to Playback.PAUSED)))
        // Somebody presses play in the radio's own app: the tile follows what is heard.
        assertNull(sources.follow(quiet))

        sources.choose("books")
        assertEquals("books", sources.follow(quiet))
        assertNull(sources.follow(listOf("radio" to Playback.PLAYING)))
        assertNull("it does not come back by itself", sources.follow(quiet))
    }

    @Test
    fun theTileAndItsControlsFollowTheChoice() {
        val now = snapshot(radio, books, chosen = "books")
        assertEquals(MediaTileState.Playing(books, null), MediaTileModel.from(now, DrivingDecision.OffTrip))
        assertEquals(books, MediaTileModel.pick(now))
        assertEquals(radio, MediaTileModel.pick(snapshot(radio, books)))
        assertEquals("a choice that is gone", radio, MediaTileModel.pick(snapshot(radio, books, chosen = "music")))
    }

    @Test
    fun switchingGoesRoundEveryPlayerWhateverOrderAndroidGives() {
        val seen = ArrayList<String>()
        var chosen: String? = null
        repeat(4) { step ->
            // Android sorts by what was used last, so the order moves under the switch.
            val order = if (step % 2 == 0) listOf(radio, books, music) else listOf(radio, music, books)
            val next = MediaTileModel.nextSource(snapshot(*order.toTypedArray(), chosen = chosen))!!
            chosen = next.packageName
            seen += next.packageName
        }
        assertEquals(listOf("books", "music", "radio", "books"), seen)
        assertNull(MediaTileModel.nextSource(snapshot(radio)))
        assertNull("two sessions of one app", MediaTileModel.nextSource(snapshot(radio, radio.copy(playback = Playback.PAUSED))))
        assertNull("nothing to show or play", MediaTileModel.nextSource(snapshot(radio, session("idle", Playback.STOPPED, title = null))))
    }

    private class Store(var kept: String? = null) : LastPlayerStore {
        var writes = 0
        override fun read(): String? = kept
        override fun write(packageName: String) {
            kept = packageName
            writes++
        }
    }

    @Test
    fun theLastPlayerIsTheOneThatPlayedAndIsWrittenOnlyWhenItChanges() {
        val store = Store()
        val last = LastMusic(store)
        assertNull(last.look { it.uppercase() })
        last.note(listOf("books" to Playback.PAUSED))
        assertEquals("the best there is so far", "books", store.kept)
        repeat(3) { last.note(listOf("books" to Playback.PAUSED, "radio" to Playback.PLAYING)) }
        last.note(listOf("books" to Playback.PAUSED))
        last.note(emptyList())
        assertEquals(LastPlayer("radio", "RADIO"), last.look { it.uppercase() })
        assertEquals(2, store.writes)
        assertNull("uninstalled since", last.look { null })
        assertEquals("radio", LastMusic(Store("radio")).packageName())
        assertFalse(LastPlayer("radio", "RADIO").toString().contains("radio", ignoreCase = true))
    }

    @Test
    fun aFailedResumeIsForgottenOnceSomethingPlays() {
        val last = LastMusic(Store("radio"))
        last.stage = ResumeStage.FAILED
        assertEquals(ResumeStage.FAILED, last.look { it }!!.stage)
        last.note(listOf("radio" to Playback.PLAYING))
        assertEquals(ResumeStage.READY, last.look { it }!!.stage)
    }
}
