// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows

import android.content.ComponentName
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.windows.Harness.CLOCK
import dev.quantumbagel.autobahn.windows.Harness.PROBE
import dev.quantumbagel.autobahn.windows.Harness.PROBE_EMBEDDABLE
import dev.quantumbagel.autobahn.windows.Harness.PROBE_PLAIN
import dev.quantumbagel.autobahn.windows.Harness.observe
import dev.quantumbagel.autobahn.windows.pane.PaneState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters

/** Clock and the probe side by side, each 480 x 400 dp, as composed panes. */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class D_TwoPaneTest {
    private val name = "D_TwoPane"

    private fun center(activity: PaneTestActivity, paneId: Int, variant: String): Pair<Float, Float> {
        val s = Harness.probeState(variant)
        return s.getInt("tapCenterX").toFloat() to s.getInt("tapCenterY").toFloat()
    }

    @Test
    fun t1_sideBySide_isolation_resize_swap_close() {
        Harness.awaitOn()
        val scenario = Harness.launch()
        val activity = Harness.activity(scenario)
        try {
            val w = Harness.dpToPx(480f)
            val h = Harness.dpToPx(400f)
            val left = Harness.rect(40, 0, w, h)
            val right = Harness.rect(40 + w + 40, 0, w, h)
            Harness.onMain {
                activity.specs += PaneSpec(CLOCK_PANE, 1, PaneTarget(CLOCK), left)
                activity.specs += PaneSpec(PROBE_PANE, 1, PaneTarget(PROBE, PROBE_PLAIN), right)
            }
            val clock = { activity.paneView(CLOCK_PANE) }
            val probe = { activity.paneView(PROBE_PANE) }
            Harness.awaitInteractive(clock, "Clock", 20_000)
            Harness.awaitInteractive(probe, "probe", 20_000)
            val clockDisplay = Harness.onMain { clock()!!.displayId }
            val probeDisplay = Harness.onMain { probe()!!.displayId }
            observe(name, "displays clock/probe", "$clockDisplay/$probeDisplay")
            Harness.await("probe published on its display") {
                Harness.probeState("plain").getInt("displayId") == probeDisplay
            }

            val sent = Harness.taps(probe()!!, PROBE_PANE)
            // Touching the probe's pane does not touch Clock, and the other way round.
            val clockTopBefore = Harness.onMain { clock()!!.topComponent }
            val (px, py) = center(activity, PROBE_PANE, "plain")
            val c0 = Harness.probeState("plain").getInt("count")
            Harness.tapDisplayPoint(probe()!!, px, py)
            Harness.awaitOr("probe +1", detail = { Harness.lost(probe()!!, PROBE_PANE, sent, activity.notices, "plain") }) {
                Harness.probeState("plain").getInt("count") == c0 + 1
            }
            assertEquals(clockTopBefore, Harness.onMain { clock()!!.topComponent })
            // A tap into the real Clock could toggle an owner's alarm: only with -e matrixTap true.
            if (ThirdParty.tapsAllowed()) {
                val g = Harness.geometry(clock()!!)
                Harness.tapDisplayPoint(clock()!!, g.displayWidth * 0.5f, g.displayHeight * 0.3f)
                SystemClock.sleep(1200)
            } else {
                observe(name, "clockTap", "skipped (needs -e matrixTap true)")
            }
            val c1 = Harness.probeState("plain").getInt("count")
            observe(name, "probeCount after probe tap and Clock tap", "$c0 -> ${c0 + 1} -> $c1")
            assertEquals("a tap in Clock's pane must not reach the probe", c0 + 1, c1)
            assertTrue(Harness.onMain { clock()!!.paneState } is PaneState.Interactive)

            // The probe's counter survives a resize (PlainActivity is recreated by a size change; its state is restored).
            val shorter = Harness.dpToPx(360f)
            Harness.onMain {
                activity.specs[1] = activity.specs[1].copy(rect = Harness.rect(right.left, 0, w, shorter))
            }
            Harness.await("probe resized") { Harness.probeState("plain").getInt("boundsHeightPx") == shorter }
            val afterResize = Harness.probeState("plain")
            observe(
                name,
                "probeAfterResize",
                "count=${afterResize.getInt("count")} restored=${afterResize.getBoolean("restored")} lifecycle=${
                    afterResize.getString("x.lifecycle")
                } heightDp=${afterResize.getFloat("boundsHeightDp")}"
            )
            assertEquals("counter survives the resize", c1, afterResize.getInt("count"))

            // Swap the rectangles: same panes, same displays, new places.
            Harness.onMain {
                val a = activity.specs[0]
                val b = activity.specs[1]
                activity.specs[0] = a.copy(rect = Harness.rect(right.left, 0, w, h))
                activity.specs[1] = b.copy(rect = Harness.rect(left.left, 0, w, h))
            }
            Harness.await("probe at its new size") { Harness.probeState("plain").getInt("boundsHeightPx") == h }
            Harness.awaitInteractive(probe, "probe after swap")
            val loc = Harness.onMain { IntArray(2).also { probe()!!.getLocationOnScreen(it) } }
            observe(name, "probePaneAfterSwap", "screen x=${loc[0]} display=${Harness.onMain { probe()!!.displayId }}")
            assertEquals(left.left, loc[0])
            assertEquals("same display after the swap", probeDisplay, Harness.onMain { probe()!!.displayId })
            assertEquals(clockDisplay, Harness.onMain { clock()!!.displayId })
            val (sx, sy) = center(activity, PROBE_PANE, "plain")
            val c2 = Harness.probeState("plain").getInt("count")
            Harness.tapDisplayPoint(probe()!!, sx, sy)
            Harness.awaitOr("probe +1 after swap", detail = { Harness.lost(probe()!!, PROBE_PANE, sent, activity.notices, "plain") }) {
                Harness.probeState("plain").getInt("count") == c2 + 1
            }

            // Close Clock's pane; the probe keeps running and answering.
            Harness.onMain { activity.specs.removeAt(0) }
            Harness.await("one display left") { Harness.counts().displays == 1 }
            val c3 = Harness.probeState("plain").getInt("count")
            Harness.tapDisplayPoint(probe()!!, sx, sy)
            Harness.awaitOr("probe +1 after Clock closed", detail = { Harness.lost(probe()!!, PROBE_PANE, sent, activity.notices, "plain") }) {
                Harness.probeState("plain").getInt("count") == c3 + 1
            }
            assertTrue(Harness.onMain { probe()!!.paneState } is PaneState.Interactive)
            observe(name, "afterCloseClock", Harness.counts())
        } finally {
            Harness.onMain { activity.specs.clear() }
            Harness.await("all closed", 5000) { Harness.counts().displays == 0 }
            scenario.close()
        }
    }

    @Test
    fun t2_moveTaskBetweenPanes() {
        Harness.awaitOn()
        val scenario = Harness.launch()
        val activity = Harness.activity(scenario)
        try {
            val w = Harness.dpToPx(480f)
            val h = Harness.dpToPx(400f)
            Harness.onMain {
                activity.specs += PaneSpec(MOVE_FROM, 1, PaneTarget(PROBE, PROBE_EMBEDDABLE), Harness.rect(40, 0, w, h))
                activity.specs += PaneSpec(MOVE_TO, 1, PaneTarget(CLOCK), Harness.rect(40 + w + 40, 0, w, h))
            }
            val from = { activity.paneView(MOVE_FROM) }
            val to = { activity.paneView(MOVE_TO) }
            Harness.awaitInteractive(from, "probe")
            Harness.awaitInteractive(to, "Clock")
            val toDisplay = Harness.onMain { to()!!.displayId }
            Harness.onMain { activity.controller(MOVE_FROM).moveTaskTo(activity.controller(MOVE_TO)) }
            Harness.await("probe on top of the other pane") {
                Harness.onMain { to()!!.topComponent }
                    ?.let { ComponentName.unflattenFromString(it)?.packageName } == PROBE
            }
            Harness.awaitInteractive(to, "the probe in its new pane")
            // The probe publishes its state when something changes for it; a move between two displays of the same
            // size changes nothing it is told about, so ask it to look again.
            Harness.await("probe reports the new display") {
                Harness.probe("refresh")
                Harness.probeState().getInt("displayId") == toDisplay
            }
            observe(
                name,
                "afterMove",
                "toTop=${Harness.onMain { to()!!.topComponent }} fromTop=${Harness.onMain { from()!!.topComponent }} fromState=${Harness.onMain { from()!!.paneState }} probeDisplay=${
                    Harness.probeState().getInt("displayId")
                }"
            )

            val (x, y) = center(activity, MOVE_TO, "embeddable")
            val sent = Harness.taps(to()!!, MOVE_TO)
            val c = Harness.probeState().getInt("count")
            Harness.tapDisplayPoint(to()!!, x, y)
            Harness.awaitOr("probe +1 in its new pane", detail = { Harness.lost(to()!!, MOVE_TO, sent, activity.notices) }) {
                Harness.probeState().getInt("count") == c + 1
            }
        } finally {
            Harness.onMain { activity.specs.clear() }
            Harness.await("all closed", 5000) { Harness.counts().displays == 0 }
            scenario.close()
        }
    }

    private companion object {
        const val CLOCK_PANE = 3
        const val PROBE_PANE = 4
        const val MOVE_FROM = 5
        const val MOVE_TO = 6
    }
}
