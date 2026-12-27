// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.service

import dev.quantumbagel.autobahn.car.output.OutputParts
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Where the car picture of one session is, in order. For a session whose output was built the phases occur in exactly
 * this order, each once: [STARTING], optionally [SHOWING], [RELEASING], [RELEASED]. A session that ended before it ever
 * built a picture (no video, a failed negotiation) has just [RELEASED].
 */
enum class SurfacePhase {
    /** No session of this host has put anything on the car yet. */
    NONE,

    /** The video is ready and the encoder, the private display and the presentation are being started. */
    STARTING,

    /** The presentation is shown and the encoder runs: the car is showing our picture. */
    SHOWING,

    /** Teardown has begun (stop, detach, failure or the service going away); resources are being released. */
    RELEASING,

    /**
     * Terminal for the session: the session **has ended and** its presentation, virtual display and encoder are released
     * (or never existed). Emitted exactly once per session, after teardown completes, whatever ended it.
     */
    RELEASED,
}

/**
 * The newest [phase] and the session ([generation], the same number as `ProjectionState.generation` while it runs) it
 * belongs to. [sequence] counts every transition of the host, so a collector can tell "the same phase again" from "a new
 * session reached it". [NONE] and [RELEASED] both mean nothing of ours is on the car.
 */
data class SurfaceStatus(
    val generation: Int = 0,
    val phase: SurfacePhase = SurfacePhase.NONE,
    val sequence: Long = 0,
) {
    /** Something of ours may still be on the car (or is being torn down): the driving policy must not relax yet. */
    val isUp: Boolean
        get() = phase == SurfacePhase.STARTING || phase == SurfacePhase.SHOWING || phase == SurfacePhase.RELEASING

    /** The session [generation] ended and released everything. */
    val isReleased: Boolean get() = phase == SurfacePhase.RELEASED
}

/** One transition, delivered in order. */
data class SurfaceEvent(val generation: Int, val phase: SurfacePhase)

/**
 * Tracks the phases of each session's car picture and publishes them in order. Pure Kotlin: the host calls it as things
 * happen and tests call it with fake components. Thread-safe; events are published under the same lock that decides them,
 * so what a collector sees is the order they happened in.
 *
 * [RELEASED] for a session is published only once **both** the session has ended ([sessionEnded]) **and** its teardown has
 * completed ([tornDown]), or when it ended without ever [starting]. Whichever comes last publishes it, and nothing after that
 * does: later or repeated calls for the same session are ignored, so it is exactly once.
 */
class SurfaceLifecycle(private val alsoPublishTo: ((SurfaceEvent) -> Unit)? = null) {
    private val _status = MutableStateFlow(SurfaceStatus())

    /** The newest status; the reliable signal (a collector that is slow still ends on the right value). */
    val status: StateFlow<SurfaceStatus> = _status.asStateFlow()

    private val _events = MutableSharedFlow<SurfaceEvent>(replay = 0, extraBufferCapacity = 64)

    /** Every transition in order, hot and without replay. Collect it from before the session starts. */
    val events: SharedFlow<SurfaceEvent> = _events.asSharedFlow()

    private class Entry {
        var started = false
        var phase = SurfacePhase.NONE
        var ended = false
        var tornDown = false
    }

    private val entries = HashMap<Int, Entry>()
    private val released = HashSet<Int>()

    /** The session's video is ready and its output is being built. */
    @Synchronized
    fun starting(generation: Int) {
        if (generation in released) return
        val e = entries.getOrPut(generation) { Entry() }
        if (e.started) return
        e.started = true
        move(generation, e, SurfacePhase.STARTING)
    }

    /** The presentation is shown and the encoder runs. Ignored once teardown has begun. */
    @Synchronized
    fun showing(generation: Int) {
        val e = entries[generation] ?: return
        if (e.phase == SurfacePhase.STARTING) move(generation, e, SurfacePhase.SHOWING)
    }

    /** Teardown of the session's output begins. */
    @Synchronized
    fun releasing(generation: Int) {
        val e = entries[generation] ?: return
        if (e.started && e.phase != SurfacePhase.RELEASING) move(generation, e, SurfacePhase.RELEASING)
    }

    /** Teardown of the session's output finished (every step ran, failed ones included). */
    @Synchronized
    fun tornDown(generation: Int) {
        val e = entries[generation] ?: return
        if (e.started && e.phase != SurfacePhase.RELEASING) move(generation, e, SurfacePhase.RELEASING)
        e.tornDown = true
        publishReleasedIfDone(generation, e)
    }

    /** The session itself is over (a diagnosis was reached, or the host is being closed). */
    @Synchronized
    fun sessionEnded(generation: Int) {
        if (generation in released || generation <= 0) return
        val e = entries.getOrPut(generation) { Entry() }
        e.ended = true
        publishReleasedIfDone(generation, e)
    }

    private fun publishReleasedIfDone(generation: Int, e: Entry) {
        if (!e.ended || (e.started && !e.tornDown)) return
        entries.remove(generation)
        released += generation
        publish(SurfaceEvent(generation, SurfacePhase.RELEASED))
    }

    private fun move(generation: Int, e: Entry, to: SurfacePhase) {
        e.phase = to
        publish(SurfaceEvent(generation, to))
    }

    private fun publish(event: SurfaceEvent) {
        _status.update { SurfaceStatus(event.generation, event.phase, it.sequence + 1) }
        _events.tryEmit(event)
        alsoPublishTo?.invoke(event)
    }
}


/** Registers the output's release steps in the order [Teardown] runs them in, whatever the registration order. */
fun Teardown.addOutput(parts: OutputParts) {
    add(TeardownStep.STARTUP) { parts.cancelStartup() }
    add(TeardownStep.VIDEO_PUMP) { parts.stopPump() }
    add(TeardownStep.PRESENTATION) { parts.dismissPresentation() }
    add(TeardownStep.VIRTUAL_DISPLAY) { parts.releaseDisplay() }
    add(TeardownStep.ENCODER) { parts.releaseEncoder() }
}

/**
 * One session's car picture as the host manages it: the [teardown] its parts register their release steps in, and the
 * [SurfaceLifecycle] calls around them. [release] is idempotent.
 */
class SessionSurface(
    val generation: Int,
    private val lifecycle: SurfaceLifecycle,
    val teardown: Teardown = Teardown()
) {
    /** The output is about to be built. */
    fun begin() = lifecycle.starting(generation)

    /** The output finished starting: the car shows our picture. */
    fun shown() = lifecycle.showing(generation)

    /** Runs every release step in order; non-cancellable. When it returns the session's [SurfacePhase.RELEASING] is over. */
    suspend fun release(): TeardownReport {
        lifecycle.releasing(generation)
        val report = teardown.run()
        lifecycle.tornDown(generation)
        return report
    }
}
