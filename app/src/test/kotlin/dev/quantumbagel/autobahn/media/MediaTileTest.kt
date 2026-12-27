// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.media

import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.headless.HeadlessDashboard
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.Pane
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import dev.quantumbagel.autobahn.core.screen.Axis
import dev.quantumbagel.autobahn.core.tile.BuiltInTiles
import dev.quantumbagel.autobahn.core.tile.CounterState
import dev.quantumbagel.autobahn.core.tile.TapEffect
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import dev.quantumbagel.autobahn.core.tile.TileTap
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.policy.LinkEvent
import dev.quantumbagel.autobahn.vehicle.signals.GearPosition
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalSample
import dev.quantumbagel.autobahn.vehicle.signals.SignalSource
import dev.quantumbagel.autobahn.vehicle.signals.SignalStore
import dev.quantumbagel.autobahn.vehicle.signals.SignalUnit
import dev.quantumbagel.autobahn.vehicle.signals.SignalValue
import dev.quantumbagel.autobahn.vehicle.signals.Signals
import dev.quantumbagel.autobahn.vehicle.time.ManualClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaTileTest {
    private val clock = ManualClock(10_000)
    private val monitor = DrivingMonitor(SignalStore(SignalRegistry.standard(), clock), clock)
    private val car = SignalSource("head unit", trusted = true, simulated = false)

    private val music = MediaSession("com.example.music", "Music", "Song", "Band", Playback.PLAYING)
    private val podcast = MediaSession("com.example.cast", "Casts", "Episode", null, Playback.PAUSED, canNext = false)

    private class FakePort(var snapshot: MediaSnapshot) : MediaSessionsPort {
        val sent = mutableListOf<Pair<String, Transport>>()
        override fun read(): MediaSnapshot = snapshot
        override fun send(packageName: String, transport: Transport): Boolean {
            sent += packageName to transport
            return true
        }
    }

    private class FakeConsent : MediaConsentActions {
        val calls = mutableListOf<String>()
        override fun optIn() {
            calls += "opt-in"
        }

        override fun openAndroidSwitch() {
            calls += "android"
        }
    }

    private fun drive() {
        monitor.onLink(LinkEvent.LinkUp("s"))
        monitor.onSample(SignalSample(Signals.SPEED, SignalValue.Numeric(50.0, SignalUnit.KM_PER_H), car, 9_900))
        monitor.onSample(SignalSample(Signals.GEAR, SignalValue.Gear(GearPosition.DRIVE), car, 9_900))
    }

    private fun definition(port: FakePort, consent: FakeConsent = FakeConsent(), refreshed: () -> Unit = {}) =
        MediaTileDefinition({ port.snapshot }, port, consent, { monitor.recheck().decision }, refreshed)

    private fun tap(x: Double, y: Double, w: Double = 300.0, h: Double = 200.0) =
        TileTap(PaneId("m"), emptyMap(), x, y, w, h)

    @Test
    fun theStateSaysWhatIsMissingOrWhatIsPlaying() {
        val d = monitor.recheck().decision
        assertEquals(MediaTileState.Loading, MediaTileModel.from(null, d))
        assertEquals(
            MediaTileState.NeedsAccess(false, null),
            MediaTileModel.from(MediaSnapshot(MediaConsent.NOT_OPTED_IN), d)
        )
        assertEquals(
            MediaTileState.NeedsAccess(true, null),
            MediaTileModel.from(MediaSnapshot(MediaConsent.NEEDS_ANDROID_SWITCH), d),
        )
        assertEquals(MediaTileState.NothingPlaying, MediaTileModel.from(MediaSnapshot(MediaConsent.GRANTED), d))
        // The playing session wins over a more recent paused one; with none playing, the most recent.
        assertEquals(
            MediaTileState.Playing(music, null),
            MediaTileModel.from(MediaSnapshot(MediaConsent.GRANTED, listOf(podcast, music)), d),
        )
        assertEquals(podcast, MediaTileModel.pick(listOf(podcast, music.copy(playback = Playback.STOPPED))))
    }

    @Test
    fun whileDrivingTransportAndTheAccessStepBothWork() {
        drive()
        val d = monitor.recheck().decision
        assertTrue(d.restricted)
        assertEquals(
            MediaTileState.Playing(music, null),
            MediaTileModel.from(MediaSnapshot(MediaConsent.GRANTED, listOf(music)), d)
        )
        assertEquals(
            MediaTileState.NeedsAccess(false, null),
            MediaTileModel.from(MediaSnapshot(MediaConsent.NOT_OPTED_IN), d)
        )

        val port = FakePort(MediaSnapshot(MediaConsent.NOT_OPTED_IN))
        val consent = FakeConsent()
        assertEquals(TapEffect.Changed("media access"), definition(port, consent).onTap(tap(150.0, 100.0)))
        assertEquals(listOf("opt-in"), consent.calls)
        assertTrue(port.sent.isEmpty())

        port.snapshot = MediaSnapshot(MediaConsent.GRANTED, listOf(music))
        definition(port, consent).onTap(tap(150.0, 190.0))
        assertEquals(listOf("com.example.music" to Transport.PAUSE), port.sent)
    }

    @Test
    fun liftingTheDrivingGateDoesNotGrantMediaAccessOrActUntilTapped() {
        drive()
        val port = FakePort(MediaSnapshot(MediaConsent.NOT_OPTED_IN, listOf(music)))
        val consent = FakeConsent()
        val tile = definition(port, consent)
        val state = MediaTileModel.from(port.snapshot, monitor.recheck().decision)
        assertTrue(monitor.decision.value.restricted)
        assertEquals("access is still missing", MediaTileState.NeedsAccess(false, null), state)
        assertTrue(consent.calls.isEmpty())
        assertTrue(port.sent.isEmpty())
        // The tap on the play control starts the consent step; it does not reach the session behind it.
        assertEquals(TapEffect.Changed("media access"), tile.onTap(tap(150.0, 190.0)))
        assertEquals(listOf("opt-in"), consent.calls)
        assertTrue(port.sent.isEmpty())
    }

    @Test
    fun unknownDrivingStateLetsBothSetupStepsRunAndStaleSessionsAreSentNothing() {
        val consent = FakeConsent()
        val port = FakePort(MediaSnapshot(MediaConsent.GRANTED, listOf(music)))
        val tile = definition(port, consent)
        monitor.onLink(LinkEvent.LinkUp("s"))
        assertTrue(monitor.recheck().decision is DrivingDecision.Unknown)
        for (step in listOf(MediaConsent.NOT_OPTED_IN, MediaConsent.NEEDS_ANDROID_SWITCH)) {
            port.snapshot = MediaSnapshot(step, listOf(music))
            val state = MediaTileModel.from(port.snapshot, monitor.recheck().decision) as MediaTileState.NeedsAccess
            assertNull(state.blocked)
            assertEquals(TapEffect.Changed("media access"), tile.onTap(tap(150.0, 190.0)))
        }
        assertEquals("each step once, in order", listOf("opt-in", "android"), consent.calls)
        assertTrue(port.sent.isEmpty())
    }

    @Test
    fun theControlStripIsTheBottomOfThePaneInThirds() {
        // A full strip (car-size controls) where the window is tall enough, otherwise 45 % of its height.
        assertEquals(MediaTileModel.CONTROLS_DP, MediaTileModel.controlsHeight(480.0), 0.0)
        assertEquals(90.0, MediaTileModel.controlsHeight(200.0), 1e-9)
        assertEquals(54.0, MediaTileModel.controlsHeight(120.0), 1e-9)
        assertNull(MediaTileModel.controlAt(150.0, 109.0, 300.0, 200.0))
        assertEquals(MediaControl.PREVIOUS, MediaTileModel.controlAt(0.0, 110.0, 300.0, 200.0))
        assertEquals(MediaControl.PREVIOUS, MediaTileModel.controlAt(99.0, 199.0, 300.0, 200.0))
        assertEquals(MediaControl.PLAY_PAUSE, MediaTileModel.controlAt(150.0, 199.0, 300.0, 200.0))
        assertEquals(MediaControl.NEXT, MediaTileModel.controlAt(299.9, 199.9, 300.0, 200.0))
        // A tap without a size (a caller that did not say) hits nothing rather than guessing.
        assertNull(MediaTileModel.controlAt(10.0, 10.0, 0.0, 0.0))
    }

    @Test
    fun tapsSendWhatTheAppOffersAndConsentTapsOpenTheLibrarysFlow() {
        var refreshes = 0
        val port = FakePort(MediaSnapshot(MediaConsent.GRANTED, listOf(podcast)))
        val def = definition(port, refreshed = { refreshes++ })
        assertEquals(TapEffect.Changed("media play"), def.onTap(tap(150.0, 190.0)))
        assertEquals(TapEffect.None, def.onTap(tap(290.0, 190.0)))
        assertEquals(TapEffect.Changed("media previous"), def.onTap(tap(10.0, 190.0)))
        assertEquals(TapEffect.None, def.onTap(tap(150.0, 20.0)))
        assertEquals(listOf("com.example.cast" to Transport.PLAY, "com.example.cast" to Transport.PREVIOUS), port.sent)
        assertEquals(2, refreshes)

        val consent = FakeConsent()
        port.snapshot = MediaSnapshot(MediaConsent.NOT_OPTED_IN)
        definition(port, consent).onTap(tap(150.0, 20.0))
        port.snapshot = MediaSnapshot(MediaConsent.NEEDS_ANDROID_SWITCH)
        definition(port, consent).onTap(tap(150.0, 190.0))
        assertEquals(listOf("opt-in", "android"), consent.calls)

        port.snapshot = MediaSnapshot(MediaConsent.GRANTED)
        assertEquals(TapEffect.None, definition(port, consent).onTap(tap(150.0, 190.0)))
    }

    @Test
    fun aTapOnTheCarsPictureReachesTheSameHandlerThroughCoresHitTesting() {
        val port = FakePort(MediaSnapshot(MediaConsent.GRANTED, listOf(music)))
        val registry = TileRegistry.of(
            BuiltInTiles.definitions(CounterState()).map { if (it.id == BuiltInTiles.MEDIA) definition(port) else it },
        )
        val panes = listOf(Pane(PaneId("m"), PaneContent.Tile("media")), Pane(PaneId("c"), PaneContent.Tile("clock")))
        val doc = ScreenDocument(
            revision = 1,
            layout = ScreenLayout(panes, LayoutNode.Split(Axis.ROW, panes.map { LayoutNode.Leaf(it.id) })),
        )
        for (profile in listOf(DisplayProfiles.WIDE_CAR, DisplayProfiles.COMPACT)) {
            port.sent.clear()
            val dash = HeadlessDashboard({ doc }, registry, profile)
            val px = dash.layout().pane(PaneId("m"))!!.boundsPx
            dash.tap(px.right - 2, px.bottom - 2)
            dash.tap(px.left + 2, px.top + 2)
            assertEquals(profile.name, listOf("com.example.music" to Transport.NEXT), port.sent)
        }
    }
}
