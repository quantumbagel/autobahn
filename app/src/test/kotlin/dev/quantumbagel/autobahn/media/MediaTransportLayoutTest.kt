// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.media

import dev.quantumbagel.autobahn.core.geometry.RectDp
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.tile.TapEffect
import dev.quantumbagel.autobahn.core.tile.TileTap
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaTransportLayoutTest {
    /** Every size from the media tile's least one up, in steps that also land on the breakpoints. */
    private fun windows(check: (Double, Double, String) -> Unit) {
        for (w in 240..1200 step 4) for (h in 140..900 step 4) check(w.toDouble(), h.toDouble(), "$w x $h")
        for (w in listOf(467.99, 468.0)) for (h in listOf(140.0, 199.99, 200.0)) check(w, h, "$w x $h")
    }

    private fun corners(r: RectDp) = listOf(
        r.x + EPS to r.y + EPS, r.right - EPS to r.y + EPS, r.x + EPS to r.bottom - EPS, r.right - EPS to r.bottom - EPS,
        r.x + r.width / 2 to r.y + r.height / 2,
    )

    @Test
    fun aTapAnywhereOnATargetReachesItsOwnControlAndTheButtonIsInsideIt() = windows { w, h, at ->
        val cells = transportLayout(w, h).cells
        assertEquals(at, MediaControl.entries, cells.map { it.control })
        for ((control, target, button) in cells) {
            for ((x, y) in corners(target) + corners(button)) {
                assertEquals("$at $control", control, MediaTileModel.controlAt(x, y, w, h))
            }
            assertTrue("$at $control inside", button.x >= target.x - EPS && button.right <= target.right + EPS)
            assertTrue("$at $control inside", button.y >= target.y - EPS && button.bottom <= target.bottom + EPS)
        }
    }

    @Test
    fun targetsAndButtonsAreAdequateAndButtonsClearOfEveryGrip() = windows { w, h, at ->
        for ((control, target, button) in transportLayout(w, h).cells) {
            assertTrue("$at $control target $target", minOf(target.width, target.height) >= MIN_CONTROL_DP - EPS)
            assertTrue("$at $control button $button", button.width >= MIN_CONTROL_DP - EPS)
            assertTrue("$at $control left", button.x >= GRIP_INSET_DP - EPS)
            assertTrue("$at $control right", button.right <= w - GRIP_INSET_DP + EPS)
            assertTrue("$at $control top", button.y >= GRIP_INSET_DP - EPS)
            assertTrue("$at $control bottom", button.bottom <= h - GRIP_INSET_DP + EPS)
        }
    }

    @Test
    fun theMiddleOfAWindowNeverSkipsATrack() = windows { w, h, at ->
        val hit = MediaTileModel.controlAt(w / 2, h / 2, w, h)
        assertTrue("$at $hit", hit == null || hit == MediaControl.PLAY_PAUSE)
    }

    @Test
    fun shortWindowsPutTheControlsInOneRowAndOnlyThereTapsBesideThemDoNothing() {
        assertEquals(TransportStyle.INLINE, transportLayout(520.0, 150.0).style)
        assertEquals(TransportStyle.BELOW, transportLayout(300.0, 150.0).style)
        assertEquals(TransportStyle.STRIP, transportLayout(300.0, 200.0).style)

        val inline = transportLayout(520.0, 150.0)
        assertNull(MediaTileModel.controlAt(inline.left - 1, 75.0, 520.0, 150.0))
        assertNull(MediaTileModel.controlAt(519.0, 75.0, 520.0, 150.0))
        assertNull(MediaTileModel.controlAt(60.0, 149.0, 520.0, 150.0))
        // The strip still answers in its whole height and out to its corners.
        assertEquals(MediaControl.PREVIOUS, MediaTileModel.controlAt(0.0, 199.9, 300.0, 200.0))
        assertEquals(MediaControl.NEXT, MediaTileModel.controlAt(300.0, 200.0, 300.0, 200.0))
    }

    @Test
    fun theDrawnButtonsOfAShortWindowSendTheirCommandsThroughTheTilesHandler() {
        val session = MediaSession("app", "App", "Song", null, Playback.PLAYING, canNext = false)
        val sent = mutableListOf<Transport>()
        val port = object : MediaSessionsPort {
            override fun read() = MediaSnapshot(MediaConsent.GRANTED, listOf(session))
            override fun send(packageName: String, transport: Transport): Boolean = sent.add(transport)
        }
        val consent = object : MediaConsentActions {
            override fun optIn() = error("not asked for")
            override fun openAndroidSwitch() = error("not asked for")
        }
        val tile = MediaTileDefinition({ port.read() }, port, consent, { DrivingDecision.OffTrip })
        for ((w, h) in listOf(240.0 to 140.0, 520.0 to 150.0)) {
            sent.clear()
            val effects = transportLayout(w, h).cells.map { (_, _, b) ->
                tile.onTap(TileTap(PaneId("m"), emptyMap(), b.x + b.width / 2, b.y + b.height / 2, w, h))
            }
            assertEquals(listOf(Transport.PREVIOUS, Transport.PAUSE), sent)
            assertEquals("a control the app does not offer", TapEffect.None, effects.last())
        }
    }

    private companion object {
        const val EPS = 1e-6
    }
}
