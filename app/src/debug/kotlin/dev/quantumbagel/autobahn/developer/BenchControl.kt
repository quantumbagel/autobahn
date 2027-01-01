// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.developer

import android.content.Context
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.car.CarProjection
import dev.quantumbagel.autobahn.car.bench.CarBench
import dev.quantumbagel.autobahn.car.service.ProjectionState
import dev.quantumbagel.autobahn.car.service.brokenAt
import dev.quantumbagel.autobahn.carlink.CarLinkPhase
import dev.quantumbagel.autobahn.carlink.CarLinkSnapshot
import dev.quantumbagel.autobahn.carlink.CarSource
import dev.quantumbagel.autobahn.headunit.HeadUnitFaults
import dev.quantumbagel.autobahn.headunit.HeadUnitProfile
import dev.quantumbagel.autobahn.link.state.LinkState
import dev.quantumbagel.autobahn.link.timeline.Mark
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** One timeline line: the mark, its time since the first mark, and since the previous one. */
data class MarkLine(val mark: Mark, val sinceStartMs: Long, val sincePreviousMs: Long)

/** A named interval between two marks, when both were reached. */
data class Interval(val from: Mark, val to: Mark, val millis: Long)

/** The session's timeline marks and the intervals the brief measures. Pure. */
object TimelineReport {
    val INTERVALS: List<Pair<Mark, Mark>> = listOf(
        Mark.ATTACH to Mark.VERSION_REQUEST,
        Mark.VERSION_REQUEST to Mark.FIRST_FRAME_SENT,
        Mark.VERSION_REQUEST to Mark.FIRST_FRAME_ACKNOWLEDGED,
        Mark.FIRST_FRAME_ACKNOWLEDGED to Mark.FIRST_WORKING_TAP,
        Mark.ATTACH to Mark.FIRST_WORKING_TAP,
    )

    fun lines(marks: List<Pair<Mark, Long>>): List<MarkLine> {
        val start = marks.firstOrNull()?.second ?: return emptyList()
        var previous = start
        return marks.map { (m, t) -> MarkLine(m, t - start, t - previous).also { previous = t } }
    }

    fun intervals(marks: List<Pair<Mark, Long>>): List<Interval> {
        val at = marks.toMap()
        return INTERVALS.mapNotNull { (a, b) ->
            val ta = at[a] ?: return@mapNotNull null
            val tb = at[b] ?: return@mapNotNull null
            Interval(a, b, tb - ta)
        }
    }
}

/**
 * How the bench and a USB car share the app's one car source. Pure.
 *
 * - The bench never publishes on `CarProjection`'s public flows ([PUBLISH_ON_PUBLIC_FLOWS]): those are the USB car's,
 *   so the bench's simulated readings can never reach the USB source as a real car's, nor a real car's the bench's.
 * - A USB car that comes up while the bench is the source wins at once: the bench stops and the app follows the USB
 *   car, so a real car never shows our picture while the driving monitor follows the bench's simulated Park.
 */
object BenchSources {
    const val PUBLISH_ON_PUBLIC_FLOWS: Boolean = false

    fun yieldToUsb(usbLink: LinkState, usingBench: Boolean): Boolean = usingBench && usbLink.isLive
}

/**
 * `:car`'s in-process bench with the **real dashboard** as the car content: the simulated head unit on an in-memory
 * link drives the real session, encoder, presentation and input, and its sensors and link events reach `:vehicle`
 * through the same bridge as a USB car, on the bench host's own flows ([BenchSources]). While it runs, the app reads
 * the car link from the bench; once the bench's car surface is released, or a USB car comes up, back from the USB
 * service. A simulated receiver: not evidence of car compatibility.
 */
class BenchControl(
    private val context: Context,
    private val container: AppContainer,
    private val drive: SimulatedDrive
) {
    private var bench: CarBench? = null

    // A new connection from Developer tools supersedes the desk. Its old heartbeat must not stop the new session.
    internal var desk: DeskSession? = null
        private set
    private val current = MutableStateFlow<StateFlow<ProjectionState>>(MutableStateFlow(ProjectionState()))

    /** The host's session number when [connect] was last called: only a later session's end hands back to USB. */
    @Volatile
    private var connectedAfter = 0

    /** The bench, once first used (the instrumented suite drives its simulated head unit). */
    val active: CarBench? get() = bench

    /** The bench host's state flow (an idle one until the bench is first used). */
    val states: StateFlow<StateFlow<ProjectionState>> get() = current

    private fun bench(): CarBench =
        bench ?: CarBench(
            context.applicationContext, container.scope, container.carUi,
            publish = BenchSources.PUBLISH_ON_PUBLIC_FLOWS,
        ).also { b ->
            bench = b
            current.value = b.host.state
            container.scope.launch {
                CarProjection.state.collect { usbState ->
                    val usingBench = container.carSources.value.state === b.host.state
                    if (BenchSources.yieldToUsb(usbState.link, usingBench)) {
                        container.carSources.value = usb
                        b.stop()
                    }
                }
            }
            container.scope.launch {
                b.host.state.collect { st ->
                    val usingBench = container.carSources.value.state === b.host.state
                    // Only the end of a session started by the latest connect: a new attempt opening (link Opening,
                    // the previous session's surface released) also reads as NONE, and must not hand back to USB.
                    val ended = st.link is LinkState.Ended && st.generation > connectedAfter
                    // One that broke stays, so that the Car page tells of it as it would of a real car, until something else connects.
                    if (usingBench && ended && st.brokenAt == null && CarLinkSnapshot.of(st).phase == CarLinkPhase.NONE) {
                        container.carSources.value = usb
                    }
                }
            }
        }

    private val usb: CarSource = container.carSources.value

    /** False (and nothing starts) while a USB car session is live: one car at a time. */
    fun connect(profile: HeadUnitProfile, faults: HeadUnitFaults = HeadUnitFaults()): Boolean {
        if (CarProjection.state.value.link.isLive) return false
        desk = null
        drive.stop()
        val b = bench()
        val h = b.host
        connectedAfter = h.state.value.generation
        container.carSources.value = CarSource(
            BENCH_LABEL, h.state, h.timedSensors, h.lastHeardAtMs, simulated = true,
            lastCarDataAtMs = h.lastCarDataAtMs, sensorChannel = h.sensorChannelEvents, sensorStatus = h.sensorStatus,
        )
        b.profile = profile
        b.faults = faults
        b.connect()
        return true
    }

    /** The next simulated car has another certificate. */
    internal fun newHeadUnit() = bench().newHeadUnit()

    internal fun startDesk(session: DeskSession): Boolean {
        if (desk != null || bench?.host?.state?.value?.link?.isLive == true) return false
        if (!connect(session.profile)) return false
        desk = session
        return true
    }

    fun stop() {
        desk = null
        bench?.stop()
    }

    fun unplug() {
        desk = null
        bench?.unplug()
    }

    companion object {
        const val BENCH_LABEL: String = "bench"
    }
}
