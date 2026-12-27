// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.talk

import dev.quantumbagel.autobahn.assistant.android.ports.EmbeddedPanes
import dev.quantumbagel.autobahn.assistant.android.ports.HostedWindow
import dev.quantumbagel.autobahn.core.importer.InstalledApps
import dev.quantumbagel.autobahn.core.edit.CapabilityVerdict
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.home.AppCapabilityCheck
import dev.quantumbagel.autobahn.home.FakeMessages
import dev.quantumbagel.autobahn.windows.LostReason
import dev.quantumbagel.autobahn.windows.ModeState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppWindowsHostingTest {
    @Test
    fun eachWindowHostModeMapsToTheAssistantsHostingValue() {
        assertEquals(EmbeddedPanes.Available, AppWindowsHosting.of(ModeState.On("1.0", emptySet())))
        assertEquals(EmbeddedPanes.Off, AppWindowsHosting.of(ModeState.Off))
        assertEquals(EmbeddedPanes.Off, AppWindowsHosting.of(ModeState.Connecting))
        assertEquals(EmbeddedPanes.Off, AppWindowsHosting.of(ModeState.Lost(LostReason.CompanionStopped("ended"))))
        assertEquals(
            EmbeddedPanes.Off,
            AppWindowsHosting.of(ModeState.Lost(LostReason.CompanionOutdated("0.9", "old install")))
        )
        assertEquals(EmbeddedPanes.Off, AppWindowsHosting.of(ModeState.Lost(LostReason.HandshakeFailed("bad hello"))))
        assertEquals(
            EmbeddedPanes.Unsupported("needs Android 12"),
            AppWindowsHosting.of(ModeState.Unsupported("needs Android 12"))
        )
    }

    @Test
    fun aWindowsAppIsFoundAndSentBackOnlyWhileTheModeIsOn() {
        var mode: ModeState = ModeState.On("1.0", emptySet())
        val app = HostedWindow(number = 4, generation = 2, displayId = 17)
        val backs = ArrayList<HostedWindow>()
        val hosting = AppWindowsHosting({ if (it == PaneId("p1")) app else null }, { backs += it }) { mode }
        assertEquals(app, hosting.window(PaneId("p1")))
        assertEquals(null, hosting.window(PaneId("p2")))
        assertTrue(hosting.back(app))
        mode = ModeState.Lost(LostReason.CompanionStopped("ended"))
        assertEquals(null, hosting.window(PaneId("p1")))
        assertFalse(hosting.back(app))
        assertEquals(listOf(app), backs)
    }

    @Test
    fun theModeIsReadLiveAndTheEditPipelineAgreesWithTheAssistant() {
        var mode: ModeState = ModeState.Off
        val hosting = AppWindowsHosting { mode }
        val check = AppCapabilityCheck(InstalledApps { it == "com.example.clock" }, FakeMessages, hosting::on)
        val pane = PaneContent.App("com.example.clock", HostingMode.EMBEDDED, "Clock")
        assertFalse(hosting.systemSplit())

        assertEquals(EmbeddedPanes.Off, hosting.embedded())
        assertEquals(CapabilityVerdict.Unsupported("Clock needs App windows"), check.check(pane))

        mode = ModeState.On("1.0", emptySet())
        assertEquals(EmbeddedPanes.Available, hosting.embedded())
        assertTrue(hosting.on())
        assertEquals(CapabilityVerdict.Supported, check.check(pane))

        mode = ModeState.Lost(LostReason.CompanionStopped("ended"))
        assertEquals(EmbeddedPanes.Off, hosting.embedded())
        assertEquals(CapabilityVerdict.Unsupported("Clock needs App windows"), check.check(pane))
    }
}
