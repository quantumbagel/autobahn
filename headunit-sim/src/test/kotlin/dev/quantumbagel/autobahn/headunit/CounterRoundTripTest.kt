// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.headunit

import dev.quantumbagel.autobahn.core.geometry.HitTarget
import dev.quantumbagel.autobahn.core.headless.TapResult
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.RailItem
import dev.quantumbagel.autobahn.link.geometry.Size
import dev.quantumbagel.autobahn.link.geometry.TouchConvention
import dev.quantumbagel.autobahn.link.session.SessionConfig
import dev.quantumbagel.autobahn.link.session.VideoResult
import dev.quantumbagel.autobahn.link.timeline.Mark
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * The project's first end-to-end proof, on the simulator only: a tap made by the simulated head unit, at frame
 * coordinates computed from the solved layout, travels the real wire protocol (TLS included) into `CarSession`, is
 * mapped back to UI pixels, hits `HeadlessDashboard`, increments exactly that counter, and the next frame the head unit
 * receives carries the new count.
 */
@RunWith(Parameterized::class)
class CounterRoundTripTest(private val flavor: SimFlavor) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun flavors(): List<Array<Any>> = SimFlavor.parameters()
    }

    private class Probe(val label: String, val u: Int, val v: Int)

    private fun roundTrip(
        profile: HeadUnitProfile,
        config: SessionConfig = SessionConfig(touchConvention = profile.touchConvention)
    ) = runTest {
        val rig = Rig(this, profile, config = config)
        val phone = DashboardPhone(rig.session, rig.timeline)
        rig.start(react = phone::onEvent)
        val ready = withTimeout(30_000) { rig.awaitStreaming() }
        assertEquals(profile.frame, ready.format.frame)
        assertEquals(
            Size(profile.frame.width - profile.widthMargin, profile.frame.height - profile.heightMargin),
            ready.format.uiSize
        )

        // The first picture: config then keyframe, state readable by the receiver.
        val first = withTimeout(10_000) { rig.sim.awaitRecord { r -> r.videoFrames.isNotEmpty() && r.acksSent >= profile.videoAcksFor(1, 1) } }
        assertEquals(FrameKind.CONFIG, first.frames[0].kind)
        assertEquals(listOf(7, 8), first.frames[0].nalTypes)
        assertEquals(FrameKind.KEYFRAME, first.frames[1].kind)
        assertEquals("a=0,b=0,rev=1", first.lastUserData)
        assertTrue(first.firstFrameAfterVersionRequestMillis!! >= 0)

        val dash = phone.dashboard!!
        val layout = dash.layout()
        val placement = ready.format.placement
        val ui = ready.format.uiSize
        val a = layout.pane(PaneId("a"))!!.boundsPx
        val home = layout.rail.items.first { it.item == RailItem.Home }.boundsPx
        val divider = layout.dividers.first().boundsPx
        val probes = listOf(
            Probe("pane a centre", (a.left + a.right) / 2, (a.top + a.bottom) / 2),
            Probe("pane a top-left", a.left, a.top),
            Probe("pane a top-right", a.right - 1, a.top),
            Probe("pane a bottom-left", a.left, a.bottom - 1),
            Probe("pane a bottom-right", a.right - 1, a.bottom - 1),
            Probe("picture top-left", 0, 0),
            Probe("picture top-right", ui.width - 1, 0),
            Probe("picture bottom-left", 0, ui.height - 1),
            Probe("picture bottom-right", ui.width - 1, ui.height - 1),
            Probe("rail Home", (home.left + home.right) / 2, (home.top + home.bottom) / 2),
            Probe("divider", divider.left, (divider.top + divider.bottom) / 2),
        )
        val expected = mutableMapOf("a" to 0L, "b" to 0L)
        var expectedHome = 0
        for (p in probes) {
            // What the solved layout says is there, independently of the phone harness.
            val hit = layout.hitTest(p.u, p.v)
            val counter =
                (hit as? HitTarget.Pane)?.takeIf { (it.content as? PaneContent.Tile)?.tileId == "counter" }?.id?.value
            if (counter != null) expected[counter] = expected.getValue(counter) + 1
            if (hit == HitTarget.Rail(RailItem.Home)) expectedHome++

            val before = rig.sim.record().frames.size
            val (fx, fy) = placement.uiToFrame(p.u, p.v)
            rig.sim.tapFrame(fx, fy)
            if (counter != null) {
                val next = withTimeout(5_000) { rig.sim.awaitRecord { it.frames.size > before } }.frames[before]
                assertEquals(p.label, FrameKind.DELTA, next.kind)
                assertEquals(
                    p.label,
                    "a=${expected["a"]},b=${expected["b"]}",
                    next.userData.single().substringBefore(",rev")
                )
            } else {
                testScheduler.advanceTimeBy(200) // let the phone handle the tap
                assertEquals(p.label + " sent no new frame", before, rig.sim.record().frames.size)
            }
            assertEquals(p.label, expected["a"], phone.counters.count(PaneId("a")))
            assertEquals(p.label, expected["b"], phone.counters.count(PaneId("b")))
            assertEquals(p.label, expectedHome, phone.homeRequests)
        }
        assertTrue("pane a's centre and four corners each counted", phone.counters.count(PaneId("a")) >= 5)
        assertEquals("no probe was on pane b", 0L, phone.counters.count(PaneId("b")))
        assertTrue(phone.taps.any { it is TapResult.Divider })
        assertTrue(phone.taps.any { it is TapResult.Rail })

        // Beyond the touchscreen's range: flagged outside, ignored.
        val before = phone.taps.size
        profile.touchscreen!!.let { rig.sim.tapTouch(it.width, it.height) }
        testScheduler.advanceTimeBy(200)
        assertEquals(before, phone.taps.size)

        assertTrue(phone.videoResults.all { it == VideoResult.Sent })
        assertTrue(rig.timeline.at(Mark.FIRST_WORKING_TAP)!! >= rig.timeline.at(Mark.DISPLAY_READY)!!)
        rig.session.stop()
    }

    @Test
    fun wide1744x720In1920x1080() = roundTrip(flavor.of(HeadUnitProfile.WIDE))

    @Test
    fun compact800x480() = roundTrip(flavor.of(HeadUnitProfile.COMPACT))

    @Test
    fun aTapInTheMarginOutsideThePictureDoesNothing() = runTest {
        // A head unit whose touchscreen spans the whole frame, margins included.
        val profile = flavor.of(HeadUnitProfile.WIDE).copy(
            name = "wide-full-frame-touch",
            touchscreen = Size(1920, 1080),
            touchConvention = TouchConvention.FULL_FRAME
        )
        val rig = Rig(this, profile, config = SessionConfig(touchConvention = TouchConvention.FULL_FRAME))
        val phone = DashboardPhone(rig.session, rig.timeline)
        rig.start(react = phone::onEvent)
        val ready = withTimeout(30_000) { rig.awaitStreaming() }
        rig.sim.awaitRecord { it.videoFrames.isNotEmpty() }
        val picture = ready.format.picture
        for ((fx, fy) in listOf(
            10 to 10,
            picture.x - 1 to picture.y + 100,
            picture.right + 5 to 500,
            900 to picture.bottom + 3,
            900 to picture.y - 1
        )) {
            rig.sim.tapFrame(fx, fy)
            testScheduler.advanceTimeBy(200)
        }
        assertEquals(0, phone.taps.size)
        assertEquals(0L, phone.counters.count(PaneId("a")))
        // The same head unit still hits pane a through its picture.
        val a = phone.dashboard!!.layout().pane(PaneId("a"))!!.boundsPx
        val (fx, fy) = ready.format.placement.uiToFrame(a.left, a.top)
        rig.sim.tapFrame(fx, fy)
        withTimeout(5_000) { rig.sim.awaitRecord { it.lastUserData?.startsWith("a=1") == true } }
        assertEquals(1L, phone.counters.count(PaneId("a")))
        rig.session.stop()
    }
}
