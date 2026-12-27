// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Parcel
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.windows.Harness.CLOCK
import dev.quantumbagel.autobahn.windows.Harness.observe
import dev.quantumbagel.autobahn.windows.pane.PaneState
import dev.quantumbagel.autobahn.windows.wire.Capability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Needs the companion started over adb before the run. */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class B_ConnectAndClockTest {
    private val name = "B_ConnectAndClock"

    @Test
    fun t1_connectSucceedsForThisApp() {
        Harness.awaitOn()
        val on = Harness.host.mode.value as ModeState.On
        observe(name, "mode", on)
        assertTrue(
            "essential capabilities: ${on.capabilities}",
            on.capabilities.containsAll(Capability.entries.filter { it.essential })
        )
        val pid = Harness.host.companionProcessId
        // Diagnostic: the text format of `ps` differs between builds. The handshake itself only accepts the shell uid.
        val ps = try {
            Harness.shell("ps -A -o UID,PID,PPID,NAME").lines()
                .firstOrNull { it.trim().split(Regex("\\s+")).getOrNull(1) == pid.toString() }
        } catch (e: Exception) {
            null
        }
        observe(name, "companionProcess (UID PID PPID NAME)", ps?.trim() ?: "unknown")
        val uid = ps?.trim()?.split(Regex("\\s+"))?.get(0)
        if (uid != null) assertTrue("companion runs as the shell user, got $uid", uid == "2000" || uid == "shell")
        val counts = Harness.counts()
        observe(name, "liveCounts", counts)
    }

    @Test
    fun t2_anotherUidIsRefusedAndCounted() {
        Harness.awaitOn()
        val binder = Harness.host.companionBinder()!!
        val before = Harness.counts().refusedCalls
        val latch = CountDownLatch(1)
        var service: IBinder? = null
        val connection = object : ServiceConnection {
            override fun onServiceConnected(n: ComponentName?, b: IBinder?) {
                service = b
                latch.countDown()
            }

            override fun onServiceDisconnected(n: ComponentName?) = Unit
        }
        val ctx = Harness.context
        assertTrue(ctx.bindService(Intent(ctx, ForeignCallerService::class.java), connection, Context.BIND_AUTO_CREATE))
        assertTrue(latch.await(10, TimeUnit.SECONDS))
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeStrongBinder(binder)
            service!!.transact(ForeignCallerService.CODE_TRY, data, reply, 0)
            val uid = reply.readInt()
            val outcomes = reply.createStringArrayList()
            observe(name, "foreignCallerUid", uid)
            observe(name, "foreignCallerOutcomes", outcomes)
            assertNotEquals(ctx.applicationInfo.uid, uid)
            assertTrue("$outcomes", outcomes!!.all { it.startsWith("SecurityException") })
        } finally {
            data.recycle()
            reply.recycle()
            ctx.unbindService(connection)
        }
        val after = Harness.counts().refusedCalls
        observe(name, "refusedCalls before/after", "$before/$after")
        assertEquals(before + 2, after)
    }

    @Test
    fun t3_clockInAPane() {
        Harness.awaitOn()
        val scenario = Harness.launch()
        try {
            val activity = Harness.activity(scenario)
            val w = Harness.dpToPx(480f)
            val h = Harness.dpToPx(400f)
            Harness.onMain { activity.specs += PaneSpec(1, 1, PaneTarget(CLOCK), Harness.rect(40, 0, w, h)) }
            val view = { activity.paneView(1) }
            Harness.awaitInteractive(view, "Clock pane", 20_000)
            val v = view()!!
            val top = Harness.onMain { v.topComponent }
            observe(name, "clockTopPackage", top?.let { ComponentName.unflattenFromString(it)?.packageName })
            observe(name, "clockDisplayId", Harness.onMain { v.displayId })
            observe(name, "clockFirstFrameVariance", Harness.fmt(v.firstFrameVariance))
            assertEquals(CLOCK, ComponentName.unflattenFromString(top!!)!!.packageName)
            val states =
                activity.events.filterIsInstance<dev.quantumbagel.autobahn.windows.pane.PaneEvent.StateChanged>()
                    .filter { it.paneId == 1 }.map { it.state::class.simpleName }
            observe(name, "clockStates", states)
            assertEquals(listOf("Requested", "Attached", "FrameSeen", "AppConfirmed", "Interactive"), states.take(5))

            val frame = Harness.copyPane(v)!!
            val variance = Harness.variance(frame)
            observe(name, "clockFrameLumaVariance", Harness.fmt(variance))
            assertTrue("Clock's frame must not be blank (variance $variance)", variance > 5.0)

            // A tap into the real Clock's content could toggle an owner's alarm: only with -e matrixTap true.
            if (!ThirdParty.tapsAllowed()) {
                observe(
                    name,
                    "clockTap",
                    "skipped (no tap is forwarded into a third-party app without -e matrixTap true)"
                )
                assertTrue(Harness.onMain { v.paneState } is PaneState.Interactive)
                return
            }
            // Wait for a still picture, then tap the bottom bar (DeskClock's tabs) and look for a different picture.
            var before = Harness.hash(Harness.copyPane(v)!!)
            val stillUntil = SystemClock.uptimeMillis() + 6000
            while (SystemClock.uptimeMillis() < stillUntil) {
                SystemClock.sleep(700)
                val again = Harness.hash(Harness.copyPane(v)!!)
                if (again == before) break
                before = again
            }
            val g = Harness.geometry(v)
            var changedAt: String? = null
            for ((fx, fy) in listOf(0.875f to 0.94f, 0.625f to 0.94f, 0.5f to 0.5f)) {
                Harness.tapDisplayPoint(v, g.displayWidth * fx, g.displayHeight * fy)
                val deadline = SystemClock.uptimeMillis() + 2500
                while (SystemClock.uptimeMillis() < deadline && changedAt == null) {
                    SystemClock.sleep(150)
                    if (Harness.hash(Harness.copyPane(v)!!) != before) changedAt = "($fx, $fy) of the display"
                }
                if (changedAt != null) break
            }
            observe(name, "clockTapChangedPictureAt", changedAt)
            assertNotNull("a tap in the Clock pane must change its picture", changedAt)
            SystemClock.sleep(800)
            val topAfterTap = Harness.onMain { v.topComponent }
            val stateAfterTap = Harness.onMain { v.paneState }
            observe(
                name,
                "afterTap",
                "top=${topAfterTap?.let { ComponentName.unflattenFromString(it)?.packageName }} pane=${stateAfterTap?.javaClass?.simpleName}"
            )
            if (ComponentName.unflattenFromString(topAfterTap ?: "x/y")?.packageName != CLOCK) {
                // The tap opened another app inside the pane: the pane must stop treating it as Clock...
                assertTrue(
                    "pane must leave Interactive when another app is on top",
                    stateAfterTap !is PaneState.Interactive
                )
                val left = activity.events.filterIsInstance<dev.quantumbagel.autobahn.windows.pane.PaneEvent.AppLeft>()
                    .filter { it.paneId == 1 }
                observe(name, "appLeftEvents", left)
                assertTrue(left.isNotEmpty())
                // ...and Back in the pane returns to Clock, which is confirmed again.
                v.back()
                Harness.awaitInteractive(view, "Clock again after Back")
                observe(
                    name,
                    "afterBack",
                    "top=${
                        Harness.onMain { v.topComponent }?.let { ComponentName.unflattenFromString(it)?.packageName }
                    } pane=${Harness.onMain { v.paneState }?.javaClass?.simpleName}"
                )
            }
            assertTrue(Harness.onMain { v.paneState } is PaneState.Interactive)
        } finally {
            Harness.onMain { Harness.activity(scenario).specs.clear() }
            SystemClock.sleep(500)
            scenario.close()
        }
    }
}
