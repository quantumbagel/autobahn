// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.media

import androidx.compose.ui.input.key.Key
import dev.quantumbagel.autobahn.core.geometry.RectDp
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.tile.TapEffect
import dev.quantumbagel.autobahn.core.tile.TileTap
import dev.quantumbagel.autobahn.tiles.scrubStep
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicControlsTest {
    private val all = MusicOffers(back = true, ahead = true, seek = true, source = true)

    private fun windows(check: (Double, Double, MusicOffers, String) -> Unit) {
        val offers = listOf(
            all, MusicOffers(), all.copy(source = false), all.copy(seek = false), MusicOffers(source = true),
            MusicOffers(seek = true), MusicOffers(ahead = true),
        )
        for (w in 240..1200 step 8) for (h in 140..900 step 8) for (o in offers) {
            check(w.toDouble(), h.toDouble(), o, "$w x $h $o")
        }
    }

    private fun corners(r: RectDp) = listOf(
        r.x + EPS to r.y + EPS, r.right - EPS to r.y + EPS, r.x + EPS to r.bottom - EPS, r.right - EPS to r.bottom - EPS,
        r.x + r.width / 2 to r.y + r.height / 2,
    )

    private fun MusicControls.extras(): List<Pair<MusicTap, TouchCell>> =
        listOfNotNull(back?.let { MusicTap.Back to it }, ahead?.let { MusicTap.Ahead to it }, source?.let { MusicTap.Source to it })

    @Test
    fun aTapOnWhatIsDrawnDoesWhatItSays() = windows { w, h, offers, at ->
        val c = musicControls(w, h, offers)
        for ((tap, cell) in c.extras()) {
            for ((x, y) in corners(cell.target) + corners(cell.button)) assertEquals("$at $tap", tap, c.hit(x, y))
        }
        // The three buttons everyone knows keep every point they are drawn at.
        for (cell in c.transport.cells) {
            for ((x, y) in corners(cell.button)) assertEquals("$at ${cell.control}", MusicTap.Control(cell.control), c.hit(x, y))
        }
        c.seek?.let { bar ->
            assertEquals(at, MusicTap.Seek(0.0), c.hit(bar.x, bar.y + 1))
            assertEquals(at, 0.5, (c.hit(bar.x + bar.width / 2, bar.bottom - 1) as MusicTap.Seek).fraction, 1e-6)
            assertEquals(at, 1.0, (c.hit(bar.right - EPS, bar.y + 1) as MusicTap.Seek).fraction, 1e-6)
        }
        assertEquals(at, MusicTap.Open, c.hit(c.info.x + c.info.width / 2, c.info.y + 1))
    }

    @Test
    fun everythingIsLargeEnoughAndClearOfTheGrips() = windows { w, h, offers, at ->
        val c = musicControls(w, h, offers)
        for ((tap, cell) in c.extras()) {
            val (target, button) = cell
            assertTrue("$at $tap $target", minOf(target.width, target.height) >= MIN_CONTROL_DP - EPS)
            assertTrue("$at $tap", button.x >= GRIP_INSET_DP - EPS && button.right <= w - GRIP_INSET_DP + EPS)
            assertTrue("$at $tap", button.x >= target.x - EPS && button.right <= target.right + EPS)
            assertTrue("$at $tap", button.y >= target.y - EPS && button.bottom <= target.bottom + EPS)
        }
        c.seek?.let { assertTrue("$at $it", it.height >= 76.0 && it.x >= GRIP_INSET_DP && it.right <= w - GRIP_INSET_DP + EPS) }
        val drawn = c.extras().map { it.second.button } + c.transport.cells.map { it.button } + listOfNotNull(c.seek)
        for (i in drawn.indices) for (j in i + 1 until drawn.size) {
            val (a, b) = drawn[i] to drawn[j]
            assertTrue("$at $a and $b", a.right <= b.x + EPS || b.right <= a.x + EPS || a.bottom <= b.y + EPS || b.bottom <= a.y + EPS)
        }
        // The cover and the credits keep their room, and nothing is drawn over them.
        if (c.transport.style == TransportStyle.STRIP) assertTrue("$at ${c.info}", c.info.height >= 96)
        for (r in drawn) assertTrue("$at $r", r.y >= c.info.bottom - EPS || r.x >= c.info.right - EPS)
    }

    @Test
    fun theMiddleOfAWindowNeverMovesInTheTrack() = windows { w, h, offers, at ->
        when (val hit = musicControls(w, h, offers).hit(w / 2, h / 2)) {
            null, MusicTap.Open, MusicTap.Source, MusicTap.Control(MediaControl.PLAY_PAUSE) -> Unit
            else -> throw AssertionError("$at $hit")
        }
    }

    @Test
    fun onlyWhatThePlayerOffersIsThereAndSmallWindowsKeepTheThreeButtons() {
        for ((w, h) in listOf(390.0 to 420.0, 760.0 to 440.0)) {
            val c = musicControls(w, h, all)
            assertNotNull("$w", c.back)
            assertNotNull("$w", c.ahead)
            assertNotNull("$w", c.source)
            assertNotNull("$w", c.seek)
            val none = musicControls(w, h, MusicOffers())
            assertNull(none.back)
            assertNull(none.ahead)
            assertNull(none.source)
            assertNull(none.seek)
            assertEquals(none.transport.top, none.info.bottom, 0.0)
        }
        // A wide window has the jumps beside the other buttons, a narrow one above them.
        assertEquals(musicControls(760.0, 440.0, all).transport.top, musicControls(760.0, 440.0, all).back!!.target.y, 0.0)
        assertTrue(musicControls(390.0, 420.0, all).run { ahead!!.target.bottom <= transport.top })
        for ((w, h) in listOf(240.0 to 140.0, 520.0 to 150.0)) assertTrue(musicControls(w, h, all).extras().isEmpty())
        assertNull(musicControls(0.0, 0.0, all).hit(0.0, 0.0))
    }

    @Test
    fun aHeldBarMovesWithTheKnobThePadAndTheArrowsAndLetsOtherKeysThrough() {
        assertEquals("one turn", 1, scrubStep(Key.Tab, shift = false))
        assertEquals("and back", -1, scrubStep(Key.Tab, shift = true))
        assertEquals(listOf(1, 1, -1, -1), listOf(Key.DirectionRight, Key.DirectionUp, Key.DirectionLeft, Key.DirectionDown).map { scrubStep(it, false) })
        for (key in listOf(Key.Enter, Key.DirectionCenter, Key.Spacebar, Key.A)) assertNull(scrubStep(key, false))
    }

    // ---- the tile's handler

    private class Port(var snapshot: MediaSnapshot) : MediaSessionsPort {
        val calls = ArrayList<String>()
        override fun read() = snapshot
        override fun send(packageName: String, transport: Transport): Boolean = calls.add("$packageName ${transport.name}")
        override fun seek(packageName: String, to: Seek): Boolean = calls.add("$packageName $to")
    }

    private val music = MediaSession(
        "music", "Music", "Song", "Band", Playback.PLAYING, progress = MediaProgress(60_000, 200_000), canSeek = true,
    )
    private val cast = MediaSession("cast", "Casts", "Episode", null, Playback.PAUSED, canRewind = true, canFastForward = true)
    private val consent = object : MediaConsentActions {
        override fun optIn() = error("not asked for")
        override fun openAndroidSwitch() = error("not asked for")
    }

    private fun tile(port: Port) = MediaTileDefinition(
        { port.snapshot }, port, consent, { DrivingDecision.OffTrip },
        open = { pkg, label -> port.calls.add("open $pkg $label") },
        choose = { port.calls += "choose $it" },
        resume = { port.calls += "resume ${it.packageName}" },
    )

    private fun MediaTileDefinition.tap(x: Double, y: Double, w: Double, h: Double) = onTap(TileTap(PaneId("m"), emptyMap(), x, y, w, h))

    private fun MediaTileDefinition.tap(r: RectDp, w: Double, h: Double) = tap(r.x + r.width / 2, r.y + r.height / 2, w, h)

    @Test
    fun theHandlerJumpsSeeksSwitchesAndOpensForThePlayerItShows() {
        val port = Port(MediaSnapshot(MediaConsent.GRANTED, listOf(music, cast)))
        val tile = tile(port)
        val (w, h) = 390.0 to 420.0
        val c = musicControls(w, h, all)
        assertEquals(TapEffect.Changed("media jump"), tile.tap(c.back!!.button, w, h))
        tile.tap(c.ahead!!.button, w, h)
        val bar = c.seek!!
        assertEquals(TapEffect.Changed("media seek"), tile.tap(bar.x + bar.width / 4, bar.y + 10, w, h))
        assertEquals(TapEffect.Changed("media source"), tile.tap(c.source!!.button, w, h))
        assertEquals(TapEffect.Changed("media player"), tile.tap(20.0, 40.0, w, h))
        assertEquals(
            listOf("music By(ms=-15000)", "music By(ms=30000)", "music To(ms=50000)", "choose cast", "open music Music"),
            port.calls,
        )

        // The other player jumps by its own steps and says no position, so it has no bar to touch.
        port.calls.clear()
        port.snapshot = port.snapshot.copy(chosen = "cast")
        val now = musicControls(w, h, all.copy(seek = false))
        tile.tap(now.ahead!!.button, w, h)
        tile.tap(now.source!!.button, w, h)
        assertEquals(listOf("cast By(ms=30000)", "choose music"), port.calls)
    }

    @Test
    fun withNothingActiveATapResumesTheLastPlayerOrOpensOneThatDidNotStart() {
        val last = LastPlayer("cast", "Casts")
        val port = Port(MediaSnapshot(MediaConsent.GRANTED, last = last))
        val tile = tile(port)
        assertEquals(MediaTileState.Resumable(last), MediaTileModel.from(port.snapshot, DrivingDecision.OffTrip))
        assertEquals(TapEffect.Changed("media resume"), tile.tap(150.0, 70.0, 300.0, 200.0))
        port.snapshot = port.snapshot.copy(last = last.copy(stage = ResumeStage.ASKING))
        assertEquals(TapEffect.None, tile.tap(150.0, 70.0, 300.0, 200.0))
        port.snapshot = port.snapshot.copy(last = last.copy(stage = ResumeStage.FAILED))
        assertEquals(TapEffect.Changed("media player"), tile.tap(150.0, 70.0, 300.0, 200.0))
        assertEquals(listOf("resume cast", "open cast Casts"), port.calls)
        assertEquals("MediaSnapshot(consent=GRANTED, sessions=[])", port.snapshot.toString())
    }

    @Test
    fun aJumpUsesThePositionWhereItCanAndThePlayersOwnStepsElsewhere() {
        val at = MediaProgress(10_000, 200_000)
        fun move(to: Seek, progress: MediaProgress? = at, seek: Boolean = true, rewind: Boolean = false, forward: Boolean = false) =
            seekMove(to, progress, seek, rewind, forward)
        assertEquals(SeekMove.Position(40_000), move(Seek.By(30_000)))
        assertEquals("not before the start", SeekMove.Position(0), move(Seek.By(-15_000)))
        assertEquals("not past the end", SeekMove.Position(200_000), move(Seek.By(30_000), MediaProgress(190_000, 200_000)))
        assertEquals(SeekMove.Position(200_000), move(Seek.To(999_999)))
        assertEquals(SeekMove.Rewind, move(Seek.By(-15_000), progress = null, rewind = true))
        assertEquals(SeekMove.FastForward, move(Seek.By(30_000), seek = false, forward = true))
        assertNull(move(Seek.By(30_000), seek = false, rewind = true))
        assertNull("a touch on the bar needs a position", move(Seek.To(5), progress = null, rewind = true, forward = true))
    }

    private companion object {
        const val EPS = 1e-6
    }
}
