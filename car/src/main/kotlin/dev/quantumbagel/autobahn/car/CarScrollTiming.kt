// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car

import dev.quantumbagel.autobahn.car.input.PointerAction
import dev.quantumbagel.autobahn.link.session.VideoResult

/**
 * Process-local diagnostics for a short scroll on the projected UI. Off by default; no logging or persistence.
 * [start] also resets. Read [snapshotText] on demand, during capture or after [stop]. No session restart needed.
 * Receipt is the host's decoded Touch event, **not** wire receipt. A picture may already be in flight and need
 * not contain the change. Neither the encoder nor a successful offer tells us when the car displayed anything.
 */
object CarScrollTiming {
    @Volatile
    internal var active: ScrollCapture? = null
        private set
    private var frozen = "Car scroll timing: off"

    // A touch/offer keeps its original capture across suspensions. Late callbacks cannot enter a new run.
    @Synchronized
    fun start() {
        active = ScrollCapture()
    }

    @Synchronized
    fun stop() {
        val run = active ?: return
        active = null
        frozen = run.text("stopped")
    }

    @Synchronized
    fun snapshotText(): String = active?.text("running") ?: frozen
}

internal fun interface ScrollClock {
    fun nowNs(): Long
}

/** Main, host collector and codec pump share only numbers. Never hold the monitor across dispatch, delay or I/O. */
internal class ScrollCapture(clock: ScrollClock = ScrollClock(System::nanoTime)) : ScrollClock by clock {
    private val started = nowNs()
    private val mainQueue = Distribution("receipt->main")
    private val toDispatch = Distribution("receipt->dispatch start")
    private val dispatch = Distribution("UI dispatch")
    private val toPicture = Distribution("receipt->next encoded picture")
    private val afterDispatch = Distribution("dispatch return->next encoded picture")
    private val ptsGap = Distribution("picture PTS gap", gaps = true)
    private val pictureGap = Distribution("encoded picture gap", gaps = true)
    private val age = Distribution("drawn->encoded picture (PTS to now)")
    private val confirm = Distribution("slowest confirmation, each second")
    private val beforeOffer = Distribution("encoded->offer (includes pacing/config resend)")
    private val pacing = Distribution("pacer sleep (when requested)")
    private val offer = Distribution("sink.offer (includes possible ACK wait + write)")
    private val sentGap = Distribution("Sent return gap", gaps = true)

    private var reports = 0L
    private var ignored = 0L
    private var outside = 0L
    private var noScreen = 0L
    private var empty = 0L
    private var moves = 0L
    private var consumed = 0L
    private var cancels = 0L
    private var pending = 0
    private val receipts = LongArray(128)
    private val returns = LongArray(receipts.size)
    private var overflow = 0L
    private var unmatched = 0L

    private var pictures = 0L
    private var lastPicture = 0L
    private var lastPtsUs = 0L
    private var lastSent = 0L
    private var havePicture = false
    private var haveSent = false
    private var sent = 0L
    private var noFocus = 0L
    private var notReady = 0L
    private var awaitingKey = 0L
    private var ended = 0L
    private var ackSamples = 0L
    private var ackIntervals = 0L
    private var lastAck = -1L
    private var ackDelta = 0L

    @Synchronized
    fun received(showing: Boolean): Long {
        reports++
        if (!showing) ignored++
        return nowNs()
    }

    @Synchronized
    fun onMain(receivedNs: Long) {
        mainQueue.add(nowNs() - receivedNs)
    }

    @Synchronized
    fun sequenced(droppedOutside: Boolean, events: Int, hasScreen: Boolean) {
        if (droppedOutside) outside++
        if (events == 0) empty++
        if (!hasScreen) noScreen += events
    }

    @Synchronized
    fun dispatched(receivedNs: Long, startNs: Long, action: Int, handled: Boolean) {
        if (action == PointerAction.CANCEL) {
            cancels++
            return // Synthetic; never pair a focus/teardown cancel or double-count a replacement DOWN.
        }
        val end = nowNs()
        toDispatch.add(startNs - receivedNs)
        dispatch.add(end - startNs)
        if (action == PointerAction.MOVE) moves++
        if (handled) consumed++
        if (pending == receipts.size) {
            overflow++ // Only discard a timing sample, never an input.
            return
        }
        receipts[pending] = receivedNs
        returns[pending++] = end
    }

    /** Focus loss or teardown: don't match a touch to a resumed/replacement stream or count the pause as a gap. */
    @Synchronized
    fun boundary() {
        unmatched += pending
        pending = 0
        havePicture = false
        haveSent = false
        lastAck = -1L
    }

    /**
     * After buffer release, before any pacing or offer. Encoders usually keep the time a picture was drawn, on the phone's own
     * clock. One that counts from somewhere else gives an [age] nobody would believe, which is left out.
     */
    @Synchronized
    fun picture(ptsUs: Long) {
        val now = nowNs()
        if (havePicture) {
            pictureGap.add(now - lastPicture)
            if (ptsUs > lastPtsUs) ptsGap.add((ptsUs - lastPtsUs) * 1_000)
        }
        (now - ptsUs * 1_000).let { if (it in 0..MOST_AGE) age.add(it) }
        pictures++
        havePicture = true
        lastPicture = now
        lastPtsUs = ptsUs
        for (i in 0 until pending) {
            toPicture.add(now - receipts[i])
            afterDispatch.add(now - returns[i])
        }
        pending = 0
    }

    @Synchronized
    fun slept(startNs: Long) {
        pacing.add(nowNs() - startNs)
    }

    @Synchronized
    fun offered(startNs: Long, result: VideoResult) {
        val end = nowNs()
        if (havePicture) beforeOffer.add(startNs - lastPicture)
        offer.add(end - startNs)
        when (result) {
            VideoResult.Sent -> {
                sent++
                if (haveSent) sentGap.add(end - lastSent)
                lastSent = end
                haveSent = havePicture
            }
            is VideoResult.Dropped -> when (result.reason) {
                VideoResult.DropReason.NO_FOCUS -> noFocus++
                VideoResult.DropReason.NOT_READY -> notReady++
                VideoResult.DropReason.AWAITING_KEYFRAME -> awaitingKey++
            }
            VideoResult.SessionEnded -> ended++
        }
    }

    @Synchronized
    fun sampleAck(total: Long) {
        if (lastAck >= 0 && total >= lastAck) {
            ackDelta += total - lastAck
            ackIntervals++
        }
        lastAck = total
        ackSamples++
    }

    /** The longest the car took to confirm a picture in the last second, or null if none was under way. */
    @Synchronized
    fun confirmed(worstMs: Long?) {
        if (worstMs != null) confirm.add(worstMs * MS)
    }

    fun text(state: String): String = buildString {
        val metrics = synchronized(this@ScrollCapture) {
            appendLine("Car scroll timing: $state ${(nowNs() - started) / MS} ms; host Touch receipt, not wire or touch-to-glass")
            appendLine("reports=$reports ignored(no output/focus)=$ignored outsideDown=$outside noEvent=$empty noScreenEvents=$noScreen")
            appendLine("dispatches=${dispatch.count} moves=$moves consumed=$consumed cancels(excluded)=$cancels")
            appendLine("Next pump picture after dispatch return; may be in flight/unrelated.")
            appendLine("pending=$pending unmatched=$unmatched overflow=$overflow")
            appendLine("pictures=$pictures sent=$sent dropped: noFocus=$noFocus notReady=$notReady awaitingKeyframe=$awaitingKey ended=$ended")
            val delta = if (ackIntervals == 0L) "n/a" else ackDelta.toString()
            appendLine("Video ACK units: sampledDelta=$delta samples=$ackSamples (~250 ms; may include configs; not RTT/display)")
            listOf(
                mainQueue, toDispatch, dispatch, toPicture, afterDispatch, ptsGap, pictureGap, age, beforeOffer, pacing, offer, sentGap,
                confirm,
            ).map { it.snapshot() }
        }
        appendLine("ms (percentiles rounded up); picture gaps include idle, not necessarily drops")
        for (metric in metrics) metric.describe(this)
    }
}

private const val MS = 1_000_000L
private const val MOST_AGE = 2_000 * MS

/** Fixed 1 ms buckets and an overflow bin; retain exact totals and worst case even on a long stall. */
private data class Distribution(
    val name: String,
    val gaps: Boolean = false,
    private val bins: LongArray = LongArray(502),
    var count: Long = 0,
    private var sum: Long = 0,
    private var max: Long = 0,
) {
    fun snapshot() = copy(bins = bins.copyOf())

    fun add(ns: Long) {
        if (ns < 0) return
        count++
        sum += ns
        max = maxOf(max, ns)
        val bucket = if (ns > 500 * MS) bins.lastIndex else ((ns + MS - 1) / MS).toInt()
        bins[bucket]++
    }

    private fun percentile(p: Int): String {
        var remaining = (count * p + 99) / 100
        for (i in 0 until bins.lastIndex) {
            remaining -= bins[i]
            if (remaining <= 0) return "=$i"
        }
        return ">500"
    }

    fun describe(out: StringBuilder) = with(out) {
        append("$name: n=$count")
        if (count > 0) {
            append(" avg=${sum / count / 1_000 / 1000.0} p50${percentile(50)} p95${percentile(95)}")
            append(" p99${percentile(99)} max=${max / 1_000 / 1000.0}")
            if (gaps) for (ms in intArrayOf(25, 50, 100)) append(" >$ms=${(ms + 1..bins.lastIndex).sumOf { bins[it] }}")
        }
        appendLine()
    }
}
