// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.render

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import dev.quantumbagel.autobahn.core.compat.CompatProfiles
import dev.quantumbagel.autobahn.core.edit.DividerSpans
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.geometry.RectDp
import dev.quantumbagel.autobahn.core.headless.HeadlessDashboard
import dev.quantumbagel.autobahn.core.screen.DefaultScreens
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.tile.BuiltInTiles
import dev.quantumbagel.autobahn.core.tile.CounterState
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import dev.quantumbagel.autobahn.home.HomeFixture
import dev.quantumbagel.autobahn.home.ShellIntent
import dev.quantumbagel.autobahn.home.SurfaceIntent
import dev.quantumbagel.autobahn.media.MediaConsent
import dev.quantumbagel.autobahn.media.MediaConsentActions
import dev.quantumbagel.autobahn.media.MediaSession
import dev.quantumbagel.autobahn.media.MediaSessionsPort
import dev.quantumbagel.autobahn.media.MediaSnapshot
import dev.quantumbagel.autobahn.media.MediaTileDefinition
import dev.quantumbagel.autobahn.media.Playback
import dev.quantumbagel.autobahn.media.Transport
import dev.quantumbagel.autobahn.media.transportLayout
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.ThemeResolver
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The keyboard's and accessibility services' way to the windows, and that the grips leave a tile its own buttons. */
class SurfaceInputTest {
    private val compat = CompatProfiles.builtIn()
    private val mapper = RenderModelMapper(LayoutSolver(compat))
    private val spans = DividerSpans(TileRegistry.builtIn(), compat)
    private val tiles = DefaultScreens.builtIn()
    private val panes = tiles.layout.panes.map { it.id }

    private fun withMusicIn(pane: PaneId) =
        tiles.copy(layout = tiles.layout.withContent(pane, PaneContent.Tile(BuiltInTiles.MEDIA)))

    /** Each of Music's buttons, pressed as [tileControl] does it, through the hit-testing every tap goes through. */
    @Test
    fun pressingAMusicButtonWithoutAFingerSendsItsOwnCommandInEveryWindow() {
        val sent = mutableListOf<Transport>()
        val session = MediaSession("com.example.music", "Music", "Song", "Band", Playback.PLAYING)
        val port = object : MediaSessionsPort {
            override fun read() = MediaSnapshot(MediaConsent.GRANTED, listOf(session))
            override fun send(packageName: String, transport: Transport): Boolean = sent.add(transport)
        }
        val consent = object : MediaConsentActions {
            override fun optIn() = error("playing, so there is nothing to allow")
            override fun openAndroidSwitch() = error("playing, so there is nothing to allow")
        }
        val media = MediaTileDefinition({ port.read() }, port, consent, { DrivingDecision.OffTrip })
        val registry = TileRegistry.of(
            BuiltInTiles.definitions(CounterState()).map { if (it.id == BuiltInTiles.MEDIA) media else it },
        )
        for (profile in DisplayProfiles.ALL) for (pane in panes) {
            val doc = withMusicIn(pane)
            val bounds = mapper.build(doc, profile).pane(pane)!!.bounds
            val dashboard = HeadlessDashboard({ doc }, registry, profile, compat)
            sent.clear()
            for (cell in transportLayout(bounds.width, bounds.height).cells) {
                val (x, y) = cell.target.tapPoint()
                dashboard.tap(((bounds.x + x) * profile.density).toInt(), ((bounds.y + y) * profile.density).toInt())
            }
            assertEquals("${profile.name} $pane", listOf(Transport.PREVIOUS, Transport.PAUSE, Transport.NEXT), sent)
        }
    }

    @Test
    fun aGripOnTheDashboardNeverCoversAMusicButton() {
        fun RectDp.overlaps(o: RectDp) =
            x < o.right - 0.01 && o.x < right - 0.01 && y < o.bottom - 0.01 && o.y < bottom - 0.01
        // The last is a car preset letterboxed on a phone.
        for (target in listOf(Dash.TARGET, Dash.CAR_TARGET)) for (unit in listOf(1f, 1.4f, 2.9f)) {
            val size = gripDp(target, unit, editing = false)
            for (profile in DisplayProfiles.ALL) for (pane in panes) {
                val doc = withMusicIn(pane)
                val model = mapper.build(doc, profile)
                val at = model.pane(pane)!!.bounds
                val buttons = transportLayout(at.width, at.height).cells
                    .map { it.button.copy(x = at.x + it.button.x, y = at.y + it.button.y) }
                for (divider in model.dividers) {
                    val grip = divider.grip(spans.of(doc, profile, divider.ref)!!, size, size)
                    val info = "${profile.name} $pane ${divider.ref}, target $target x $unit"
                    assertTrue(info, buttons.none { it.overlaps(grip) })
                }
            }
        }
        assertEquals("to the finger, while editing", 56 * 2.9, gripDp(Dash.TARGET, 2.9f, editing = true), 1e-4)
    }

    @Test
    fun aPressIsOneKeyDownHoweverLongTheKeyIsHeld() {
        for (key in listOf(Key.Enter, Key.NumPadEnter, Key.DirectionCenter, Key.Spacebar)) {
            assertEquals(true, pressOf(key, KeyEventType.KeyDown, repeat = 0))
            for (repeat in 1..3) assertEquals("a repeat is not a second press", false, pressOf(key, KeyEventType.KeyDown, repeat))
            assertEquals(false, pressOf(key, KeyEventType.KeyUp, repeat = 0))
        }
        for (key in listOf(Key.Tab, Key.DirectionLeft, Key.Escape, Key.A)) {
            assertNull("left to others", pressOf(key, KeyEventType.KeyDown, repeat = 0))
        }
    }

    @Test
    fun theKeyboardReachesTheWindowsOnlyWhenNothingWithAScrimOrTheEditorIsOverThem() {
        val state = DashboardState(tiles, ThemeResolver.resolve(tiles.theme, hostDark = true))
        assertTrue(state.reachable(panelOver = false))
        assertTrue("Talk leaves the dashboard in use", state.copy(rail = RailStatus(talkOpen = true)).reachable(false))
        assertFalse(state.reachable(panelOver = true))
        assertFalse(state.copy(editing = true).reachable(false))
        assertFalse("a sheet", state.copy(rail = RailStatus(homeOpen = true)).reachable(false))
    }

    @Test
    fun aTapOnATileReachesItWheneverNobodyIsEditing() = runTest {
        val f = HomeFixture(this)
        f.controller.start()
        val counter = panes[1]
        val tap = SurfaceIntent.PaneTapped(counter, 20.0, 20.0)
        f.send(tap)
        runCurrent()
        assertEquals(1, f.counters.count(counter))
        f.send(ShellIntent.EnterEdit, ShellIntent.ExitEdit, tap)
        runCurrent()
        assertEquals(2, f.counters.count(counter))
        assertNull(f.state.sheet)
    }
}
