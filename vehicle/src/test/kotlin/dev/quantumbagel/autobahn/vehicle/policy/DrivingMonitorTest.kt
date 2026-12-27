// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.policy

import dev.quantumbagel.autobahn.vehicle.Rig
import dev.quantumbagel.autobahn.vehicle.signals.GearPosition
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DrivingMonitorTest {
    private val rig = Rig().also {
        it.connect()
        it.gear(GearPosition.PARK)
    }

    @Test
    fun recheckEvaluatesRightNowFromTheLiveStore() {
        assertFalse(rig.monitor.recheck(Capability.TEXT_ENTRY).decision.restricted)
        rig.speed(5.0)
        val moving = rig.monitor.recheck(Capability.TEXT_ENTRY)
        assertEquals(DrivingDecision.Driving(DrivingReason.SPEED_ABOVE_ZERO), moving.decision)
        assertTrue(moving.decision.restricted)
    }

    @Test
    fun recheckNoticesStalenessWithoutAnyEvent() {
        rig.advance(2_001)
        val stale = rig.monitor.recheck(Capability.ARBITRARY_APP_INTERACTION)
        assertEquals(DrivingDecision.Unknown(UnknownCause.NO_FRESH_DATA), stale.decision)
        assertTrue(stale.decision.restricted)
    }

    @Test
    fun aViewIsOneConsistentMomentAndViewDoesNotNotify() {
        var calls = 0
        rig.monitor.subscribe { _, _ -> calls++ }.use {
            rig.advance(5_000)
            val view = rig.monitor.view()
            assertEquals(5_000L, view.atMs)
            assertEquals(5_000L, view.signals.atMs)
            assertEquals(0, calls)
            rig.monitor.recheck()
            assertEquals(1, calls)
        }
    }

    @Test
    fun subscribersHearAboutEachChangeOnce() {
        val seen = ArrayList<Pair<DrivingDecision, DrivingDecision>>()
        rig.monitor.subscribe { from, to -> seen += from to to }.use {
            rig.speed(5.0)
            rig.speed(6.0)
            rig.speed(7.0)
        }
        assertEquals(1, seen.size)
        assertEquals(DrivingDecision.VerifiedPark(ParkBasis.TRUSTED_GEAR_PARK), seen[0].first)
        assertEquals(DrivingDecision.Driving(DrivingReason.SPEED_ABOVE_ZERO), seen[0].second)
    }

    @Test
    fun onBecameRestrictedFiresWhenTheCarStartsMovingAndNotAgainWhileItKeepsMoving() {
        val moving = ArrayList<DrivingDecision>()
        val subscription = rig.monitor.onBecameRestricted { moving += it }
        rig.speed(5.0)
        rig.speed(50.0)
        rig.advance(10_000)
        rig.monitor.refresh()
        assertEquals(listOf<DrivingDecision>(DrivingDecision.Driving(DrivingReason.SPEED_ABOVE_ZERO)), moving)

        subscription.close()
        rig.gear(GearPosition.PARK)
        rig.speed(0.0)
        rig.speed(9.0)
        assertEquals("a closed subscription hears nothing", 1, moving.size)
    }

    @Test
    fun theDecisionFlowFollowsTheMonitor() {
        assertEquals(DrivingDecision.VerifiedPark(ParkBasis.TRUSTED_GEAR_PARK), rig.monitor.decision.value)
        rig.speed(1.0)
        assertEquals(DrivingDecision.Driving(DrivingReason.SPEED_ABOVE_ZERO), rig.monitor.decision.value)
    }

    @Test
    fun guardedWorkRunsToCompletionWhileThePolicyKeepsPermittingIt() = runTest {
        val result = rig.monitor.guarded(Capability.DETAILED_LAYOUT_EDITING) { 42 }
        assertEquals(Guarded.Completed(42), result)
    }

    @Test
    fun guardedWorkStartsWhileTheCarIsMoving() = runTest {
        rig.speed(10.0)
        assertEquals(DrivingDecision.Driving(DrivingReason.SPEED_ABOVE_ZERO), rig.monitor.decision.value)
        assertEquals(Guarded.Completed(42), rig.monitor.guarded(Capability.TEXT_ENTRY) { 42 })
    }

    @Test
    fun guardedWorkIsNotCancelledWhenTheCarStartsMoving() = runTest {
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<String>()
        val result = async {
            rig.monitor.guarded(Capability.ARBITRARY_APP_INTERACTION) {
                started.complete(Unit)
                finish.await()
            }
        }
        started.await()
        rig.speed(12.0)
        assertEquals(DrivingDecision.Driving(DrivingReason.SPEED_ABOVE_ZERO), rig.monitor.decision.value)
        finish.complete("done")
        assertEquals(Guarded.Completed("done"), result.await())
    }

    @Test
    fun guardedWorkIsNotCancelledWhenTheLinkDrops() = runTest {
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<String>()
        val result = async {
            rig.monitor.guarded(Capability.TEXT_ENTRY) {
                started.complete(Unit)
                finish.await()
            }
        }
        started.await()
        rig.link(LinkEvent.LinkDown("s1"))
        assertEquals(DrivingDecision.Unknown(UnknownCause.LINK_LOST), rig.monitor.decision.value)
        finish.complete("done")
        assertEquals(Guarded.Completed("done"), result.await())
    }

    @Test
    fun glanceableWorkIsNeverCancelled() = runTest {
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<String>()
        val result = async {
            rig.monitor.guarded(Capability.MEDIA_TRANSPORT) {
                started.complete(Unit)
                finish.await()
            }
        }
        started.await()
        rig.speed(100.0)
        finish.complete("done")
        assertEquals(Guarded.Completed("done"), result.await())
    }
}
