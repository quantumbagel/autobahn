// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car

import dev.quantumbagel.autobahn.car.input.PointerAction
import dev.quantumbagel.autobahn.link.session.VideoResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CarScrollTimingTest {
    private var ms = 0L
    private val run = ScrollCapture { ms * 1_000_000 }

    private fun expect(vararg parts: String) {
        val text = run.text("running")
        for (part in parts) assertTrue("Missing $part in:\n$text", part in text)
    }

    @Test
    fun onlyPicturesAfterDispatchReturnMatchAndSeveralMovesCanShareOnePicture() {
        val receipt = run.received(true)
        ms = 3
        run.onMain(receipt)
        ms = 5
        val start = run.nowNs()
        ms = 6
        run.picture(9_000_000)
        ms = 7
        run.dispatched(receipt, start, PointerAction.MOVE, true)
        expect("receipt->main: n=1 avg=3.0", "receipt->dispatch start: n=1 avg=5.0", "UI dispatch: n=1 avg=2.0",
            "receipt->next encoded picture: n=0", "pending=1")

        ms = 10
        val second = run.received(true)
        run.onMain(second)
        ms = 12
        run.dispatched(second, second, PointerAction.MOVE, false)
        ms = 20
        run.picture(9_033_333)
        ms = 80
        run.picture(9_050_000)
        expect(
            "dispatches=2 moves=2 consumed=1", "pending=0",
            "receipt->next encoded picture: n=2 avg=15.0 p50=10 p95=20",
            "dispatch return->next encoded picture: n=2 avg=10.5 p50=8 p95=13",
            "picture PTS gap: n=2 avg=25.0", "encoded picture gap: n=2 avg=37.0", ">25=1 >50=1 >100=0",
        )
    }

    @Test
    fun pacingOfferAndSentGapsAreSeparateAndDropsDoNotCountAsSent() {
        run.picture(1_000)
        ms = 4
        run.slept(0)
        val offer = run.nowNs()
        ms = 13
        run.offered(offer, VideoResult.Sent)
        expect("encoded->offer (includes pacing/config resend): n=1 avg=4.0", "pacer sleep (when requested): n=1 avg=4.0",
            "sink.offer (includes possible ACK wait + write): n=1 avg=9.0")
        for (reason in VideoResult.DropReason.entries) {
            ms += 10
            run.picture(1_000)
            run.offered(run.nowNs(), VideoResult.Dropped(reason))
        }
        ms = 614
        run.picture(500)
        run.offered(run.nowNs(), VideoResult.Sent)
        expect(
            "pictures=5 sent=2 dropped: noFocus=1 notReady=1 awaitingKeyframe=1",
            "Sent return gap: n=1 avg=601.0 p50>500 p95>500 p99>500 max=601.0 >25=1 >50=1 >100=1",
            "picture PTS gap: n=0",
        )
    }

    @Test
    fun boundaryDiscardsPendingTouchesAndResetsCadenceAndAckBaseline() {
        run.sampleAck(500)
        expect("sampledDelta=n/a")
        run.sampleAck(505)
        run.picture(1_000)
        run.offered(0, VideoResult.Sent)
        run.received(false)
        run.sequenced(true, 0, false)
        run.sequenced(false, 1, false)
        run.dispatched(0, 0, PointerAction.DOWN, true)
        run.boundary()
        run.dispatched(0, 0, PointerAction.CANCEL, true)
        ms = 5_000
        run.sampleAck(800)
        run.sampleAck(802)
        run.picture(9_000_000)
        run.offered(run.nowNs(), VideoResult.Sent)
        expect(
            "ignored(no output/focus)=1 outsideDown=1 noEvent=1 noScreenEvents=1",
            "dispatches=1 moves=0 consumed=1 cancels(excluded)=1", "pending=0 unmatched=1",
            "sampledDelta=7 samples=4", "receipt->next encoded picture: n=0", "picture PTS gap: n=0",
            "encoded picture gap: n=0", "Sent return gap: n=0",
        )
    }

    @Test
    fun boundedBacklogAccountsForLostSamplesWithoutDroppingTheDispatchCount() {
        repeat(130) { run.dispatched(0, 0, PointerAction.MOVE, true) }
        expect("dispatches=130", "pending=128 unmatched=0 overflow=2")
        run.picture(0)
        run.dispatched(0, 0, PointerAction.UP, true)
        run.picture(1)
        expect("pending=0", "receipt->next encoded picture: n=129")
    }

    @Test
    fun restartIsFreshAndStopFreezesEvenWithLateCallbacks() {
        try {
            CarScrollTiming.start()
            val old = checkNotNull(CarScrollTiming.active)
            old.received(true)
            CarScrollTiming.start()
            old.picture(0)
            val current = checkNotNull(CarScrollTiming.active)
            val live = CarScrollTiming.snapshotText()
            assertTrue("running" in live && "reports=0" in live && "pictures=0" in live)
            current.picture(0)
            CarScrollTiming.stop()
            assertNull(CarScrollTiming.active)
            val frozen = CarScrollTiming.snapshotText()
            assertTrue("stopped" in frozen && "pictures=1" in frozen && "not wire or touch-to-glass" in frozen)
            current.picture(10)
            CarScrollTiming.stop()
            assertEquals(frozen, CarScrollTiming.snapshotText())
        } finally {
            CarScrollTiming.stop()
        }
    }
}
