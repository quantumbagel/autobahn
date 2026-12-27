// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.developer

import dev.quantumbagel.autobahn.link.state.LinkState
import dev.quantumbagel.autobahn.link.state.SessionStage
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Debug builds: the bench and a USB car must never share flows or both feed the driving monitor. */
class BenchSourcesTest {
    @Test
    fun theBenchKeepsItsReadingsOffTheUsbCarsPublicFlows() {
        assertFalse(BenchSources.PUBLISH_ON_PUBLIC_FLOWS)
    }

    @Test
    fun aUsbCarComingUpWhileTheBenchIsTheSourceTakesOver() {
        assertTrue(BenchSources.yieldToUsb(LinkState.Streaming(videoFocused = true), usingBench = true))
        assertTrue(BenchSources.yieldToUsb(LinkState.Connecting(SessionStage.HANDSHAKE), usingBench = true))
        assertFalse("no USB car", BenchSources.yieldToUsb(LinkState.Idle, usingBench = true))
        assertFalse("already following USB", BenchSources.yieldToUsb(LinkState.Streaming(true), usingBench = false))
    }
}
