// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import dev.quantumbagel.autobahn.car.service.Phase
import dev.quantumbagel.autobahn.car.service.ProjectionState
import dev.quantumbagel.autobahn.car.wireless.WirelessStage
import dev.quantumbagel.autobahn.car.wireless.WirelessStatus
import dev.quantumbagel.autobahn.link.state.LinkState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The line between phone and car must not say "connected" before the car shows our picture, whichever way it goes there. */
class CarLinkLookTest {
    private val live = LinkState.Streaming(videoFocused = true)

    @Test
    fun theLineIsWholeOnlyWhileTheCarShowsOurPicture() {
        val ways = listOf(null) + WirelessStage.entries.map { WirelessStatus(it) }
        for (phase in Phase.entries) for (way in ways) {
            val done = linkLook(ProjectionState(phase, live), way, certificate = true).done
            val shown = phase == Phase.PROJECTING && (way == null || way.stage == WirelessStage.IDLE || way.stage == WirelessStage.SESSION)
            assertEquals("$phase over ${way?.stage}", shown, done >= 1f)
        }
    }

    @Test
    fun itOnlyGoesForwardWhileAConnectionIsMade() {
        val wireless = (WirelessStage.entries - WirelessStage.IDLE).map { linkLook(ProjectionState(Phase.CONNECTING, live), WirelessStatus(it), true).done }
        assertTrue("$wireless", wireless.zipWithNext().all { (a, b) -> a <= b })
        assertEquals(0f, linkLook(ProjectionState(Phase.ENDED), null, true).done)
    }
}
