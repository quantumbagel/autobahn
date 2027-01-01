// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.hardware.display.DisplayManager
import android.os.Binder
import android.os.IBinder
import androidx.test.platform.app.InstrumentationRegistry
import dev.quantumbagel.autobahn.car.bench.BenchCounterScreen
import dev.quantumbagel.autobahn.car.bench.BenchCounterState
import dev.quantumbagel.autobahn.car.bench.CarBench
import dev.quantumbagel.autobahn.car.input.CarKeyListener
import dev.quantumbagel.autobahn.car.input.TalkEvent
import dev.quantumbagel.autobahn.car.output.CarOutputOptions
import dev.quantumbagel.autobahn.car.output.CarResources
import dev.quantumbagel.autobahn.car.output.CarScreen
import dev.quantumbagel.autobahn.car.output.EncodedUnit
import dev.quantumbagel.autobahn.car.output.VideoObserver
import dev.quantumbagel.autobahn.car.service.LoadSignals
import dev.quantumbagel.autobahn.car.service.Phase
import dev.quantumbagel.autobahn.car.service.SurfaceEvent
import dev.quantumbagel.autobahn.car.service.SurfacePhase
import dev.quantumbagel.autobahn.headunit.HeadUnitFaults
import dev.quantumbagel.autobahn.headunit.HeadUnitProfile
import dev.quantumbagel.autobahn.link.session.CarKey
import dev.quantumbagel.autobahn.link.session.VideoResult
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import dev.quantumbagel.autobahn.link.state.LinkState
import dev.quantumbagel.autobahn.link.transport.LinkTransport
import dev.quantumbagel.autobahn.link.transport.LinkTransportException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class HostTestService : Service() {
    inner class Local : Binder() {
        val service: HostTestService get() = this@HostTestService
    }

    override fun onBind(intent: Intent?): IBinder = Local()
}

/** Binds [HostTestService] and returns it (a real Service context) and the connection to unbind. */
fun bindHostService(): Pair<Service, () -> Unit> {
    val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    val latch = CountDownLatch(1)
    var service: Service? = null
    val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            service = (binder as HostTestService.Local).service
            latch.countDown()
        }

        override fun onServiceDisconnected(name: ComponentName?) = Unit
    }
    check(
        ctx.bindService(
            Intent(ctx, HostTestService::class.java),
            conn,
            Context.BIND_AUTO_CREATE
        )
    ) { "bindService refused" }
    check(latch.await(10, TimeUnit.SECONDS)) { "test service did not bind" }
    return service!! to { ctx.unbindService(conn) }
}

suspend fun eventually(timeoutMs: Long = 10_000, what: String = "condition", cond: () -> Boolean) {
    val end = System.currentTimeMillis() + timeoutMs
    while (!cond()) {
        if (System.currentTimeMillis() > end) throw AssertionError("timed out after $timeoutMs ms waiting for $what")
        delay(10)
    }
}

class RecordingKeys : CarKeyListener {
    val homes = AtomicInteger()
    val talks = CopyOnWriteArrayList<TalkEvent>()
    val unhandledBacks = AtomicInteger()
    val others = CopyOnWriteArrayList<CarKey>()
    override fun onHome() {
        homes.incrementAndGet()
    }

    override fun onTalk(event: TalkEvent) {
        talks += event
    }

    override fun onBackUnhandled() {
        unhandledBacks.incrementAndGet()
    }

    override fun onOtherKey(key: CarKey, keycode: Int, down: Boolean) {
        others += key
    }
}

/**
 * One test rig: a bound Service context, a [CarBench] (real CarSession + output + input + audio against an in-process
 * [dev.quantumbagel.autobahn.headunit.SimulatedHeadUnit] on an in-memory link) showing [BenchCounterScreen], and every
 * encoded unit that the session accepted. [profile] is the shape asked for; with `-e headUnit real` the simulator
 * behaves real-shaped ([HeadUnits.of]); `bench.profile` is the one in use.
 */
class Harness(
    profile: HeadUnitProfile = HeadUnitProfile.WIDE,
    faults: HeadUnitFaults = HeadUnitFaults(),
    options: CarOutputOptions = CarOutputOptions(),
    recordTouches: Boolean = false,
    wrap: (LinkTransport) -> LinkTransport = { it },
    /** Null: the phone's own heat and memory change nothing in a test. */
    loadSignals: LoadSignals? = null,
) : AutoCloseable {
    private val guarded = DeviceGuard.ensure()
    private val bound = bindHostService()
    val service: Service = bound.first
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val counter = BenchCounterState(recordTouches = recordTouches)
    val keys = RecordingKeys()

    /** Units the session accepted (Sent), in order, with copies of their bytes. */
    val sent = CopyOnWriteArrayList<EncodedUnit>()

    private val observer = VideoObserver { unit, result -> if (result == VideoResult.Sent) sent += unit }

    val bench = CarBench(
        service, scope, CarUi(content = { BenchCounterScreen(counter) }, keys = keys),
        HeadUnits.of(profile), faults, options.copy(videoObserver = observer), wrap = wrap,
        loadSignals = loadSignals,
    )
    val host get() = bench.host
    val sim get() = checkNotNull(bench.sim) { "no simulator yet" }

    /**
     * Every surface lifecycle event of the host, in order, and the picture resources (encoders, virtual displays and
     * presentations; the audio counters are released asynchronously by their collectors) in use when each RELEASED arrived.
     */
    val surfaceEvents = CopyOnWriteArrayList<SurfaceEvent>()
    val resourcesAtReleased = CopyOnWriteArrayList<Int>()

    init {
        // Unconfined: subscribed before anything can happen, and the resource count is read as the event is published.
        scope.launch(Dispatchers.Unconfined) {
            host.surfaceEvents.collect {
                surfaceEvents += it
                if (it.phase == SurfacePhase.RELEASED) {
                    val r = CarResources.snapshot()
                    resourcesAtReleased += r.encoders + r.virtualDisplays + r.presentations
                }
            }
        }
    }

    /** Plug in and wait until the first video frame was acknowledged and input is bound. */
    suspend fun connectAndStream(timeoutMs: Long = 20_000) {
        bench.connect()
        awaitStreaming(timeoutMs)
    }

    /** The host's own coroutines begin on other threads: returns once their number has stopped changing. */
    suspend fun awaitIdleHost() {
        var count = -1
        var since = 0L
        eventually(what = "the host's coroutines to settle") {
            val now = System.currentTimeMillis()
            val live = host.liveCoroutines
            if (live != count) {
                count = live
                since = now
            }
            now - since >= 500
        }
    }

    suspend fun awaitStreaming(timeoutMs: Long = 20_000) {
        eventually(timeoutMs, "first acknowledged frame") {
            val tl = host.currentTimeline
            host.state.value.phase == Phase.PROJECTING && tl.at(dev.quantumbagel.autobahn.link.timeline.Mark.FIRST_FRAME_ACKNOWLEDGED) != null &&
                    tl.at(dev.quantumbagel.autobahn.link.timeline.Mark.INPUT_BOUND) != null
        }
    }

    suspend fun awaitEnded(timeoutMs: Long = 15_000): DiagnosisCode {
        eventually(timeoutMs, "link ended") { host.state.value.link is LinkState.Ended && !host.hasParts }
        return (host.state.value.link as LinkState.Ended).diagnosis.code
    }

    /** Every resource back to zero and no car display left in the system. */
    suspend fun assertReleased(timeoutMs: Long = 5_000) {
        eventually(timeoutMs, "resources released (${CarResources.snapshot()})") { CarResources.snapshot().total == 0 }
        val dm = service.getSystemService(DisplayManager::class.java)
        assertEquals(0, dm.displays.count { it.name == CarScreen.DISPLAY_NAME })
    }

    /**
     * One session after another, each exactly: RELEASED alone (no picture was built), or STARTING, [SHOWING,] RELEASING,
     * RELEASED; RELEASED once per session, and only when every car resource was already back to zero. [sessions] is how
     * many sessions have ended so far.
     */
    suspend fun assertSurfaceOrdered(sessions: Int, timeoutMs: Long = 5_000) {
        eventually(timeoutMs, "$sessions RELEASED events (have ${surfaceEvents.toList()})") {
            surfaceEvents.count { it.phase == SurfacePhase.RELEASED } >= sessions
        }
        val events = surfaceEvents.toList()
        val byGeneration = events.groupBy { it.generation }.toSortedMap()
        assertEquals("one run of events per session: $events", sessions, byGeneration.size)
        for ((generation, list) in byGeneration) {
            val phases = list.map { it.phase }
            val allowed = listOf(
                listOf(SurfacePhase.RELEASED),
                listOf(SurfacePhase.STARTING, SurfacePhase.RELEASING, SurfacePhase.RELEASED),
                listOf(SurfacePhase.STARTING, SurfacePhase.SHOWING, SurfacePhase.RELEASING, SurfacePhase.RELEASED),
            )
            assertTrue("session $generation went $phases", phases in allowed)
        }
        // The runs do not interleave: a session's events are contiguous and in session order.
        assertEquals(events.map { it.generation }, events.map { it.generation }.sorted())
        assertEquals(
            "no session released while its encoder, display or presentation was still in use",
            List(sessions) { 0 },
            resourcesAtReleased.toList()
        )
        val st = host.state.value.surface
        assertTrue("the state ends released: $st", st.isReleased && st.generation == byGeneration.lastKey())
    }

    /** Frame pixel of a UI point given as fractions of the picture. */
    fun frameOf(fx: Float, fy: Float): Pair<Int, Int> {
        val pic = bench.profile.visible
        return (pic.x + (pic.width * fx).toInt()) to (pic.y + (pic.height * fy).toInt())
    }

    val counterCentre: Pair<Int, Int>
        get() = frameOf(
            (counter.left + counter.right) / 2,
            (counter.top + counter.bottom) / 2
        )

    override fun close() {
        runBlocking {
            runCatching { withTimeout(15_000) { bench.close() } }
        }
        scope.cancel()
        bound.second()
    }
}

/** The phone's end of a link whose writes can be made to block, as a stalled USB bulk write does; close unblocks them. */
class BlockingTransport(private val delegate: LinkTransport) : LinkTransport {
    @Volatile
    var blockWrites = false
    val blockedWrites = AtomicInteger()
    private val closed = CompletableDeferred<Unit>()

    override suspend fun read(): ByteArray = delegate.read()

    override suspend fun writeFrame(frame: ByteArray) {
        if (blockWrites) {
            blockedWrites.incrementAndGet()
            closed.await()
            throw LinkTransportException(LinkTransportException.Kind.CLOSED_LOCALLY, "closed while blocked")
        }
        delegate.writeFrame(frame)
    }

    override fun close() {
        closed.complete(Unit)
        delegate.close()
    }

    override val isClosed: Boolean get() = delegate.isClosed
}

fun Job.descendants(): Int = children.sumOf { 1 + it.descendants() }
