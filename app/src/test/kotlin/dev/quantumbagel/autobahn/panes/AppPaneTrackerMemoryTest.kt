// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.panes

import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.screen.DefaultScreens
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.windows.pane.PaneEvent
import dev.quantumbagel.autobahn.windows.pane.PaneFailure
import dev.quantumbagel.autobahn.windows.pane.PaneState as HostState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Audit U3: what the tracker remembers about failed attempts stays bounded by the panes on screen. */
class AppPaneTrackerMemoryTest {
    private val music = PaneContent.App("com.example.music", HostingMode.EMBEDDED, "Music")

    @Test
    fun failuresOfAttemptsThatWereRetriedAreForgotten() {
        val tracker = AppPaneTracker(Clock { 0L })
        val base = DefaultScreens.builtIn()
        val pane = base.layout.panes.first().id
        tracker.follow(base.copy(layout = base.layout.copy(panes = base.layout.panes.map {
            if (it.id == pane) it.copy(content = music) else it
        })))
        repeat(50) { i ->
            val slot = tracker.slots.getValue(pane)
            tracker.onEvent(PaneEvent.StateChanged(slot.number, slot.generation, HostState.Failed("gone", PaneFailure.NO_FRAME)))
            assertEquals(PaneFailure.NO_FRAME, tracker.slots.getValue(pane).failure)
            tracker.retry("r$i", pane)
        }
        assertTrue("remembered ${tracker.rememberedFailures} failures", tracker.rememberedFailures <= 1)
    }
}
