// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.headunit

import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.headless.HeadlessDashboard
import dev.quantumbagel.autobahn.core.headless.TapResult
import dev.quantumbagel.autobahn.core.screen.Axis
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.Pane
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.RailConfig
import dev.quantumbagel.autobahn.core.screen.RailItem
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import dev.quantumbagel.autobahn.core.tile.CounterState
import dev.quantumbagel.autobahn.core.tile.TapEffect
import dev.quantumbagel.autobahn.core.tile.TestTiles
import dev.quantumbagel.autobahn.link.MonotonicClock
import dev.quantumbagel.autobahn.link.message.TouchAction
import dev.quantumbagel.autobahn.link.secure.IdentityImporter
import dev.quantumbagel.autobahn.link.secure.IdentityResult
import dev.quantumbagel.autobahn.link.secure.ProjectionIdentity
import dev.quantumbagel.autobahn.link.session.CarEvent
import dev.quantumbagel.autobahn.link.session.CarKey
import dev.quantumbagel.autobahn.link.session.CarSession
import dev.quantumbagel.autobahn.link.session.SessionConfig
import dev.quantumbagel.autobahn.link.session.VideoFormat
import dev.quantumbagel.autobahn.link.session.VideoResult
import dev.quantumbagel.autobahn.link.testing.TestingOnly
import dev.quantumbagel.autobahn.link.testing.ThrowawayIdentity
import dev.quantumbagel.autobahn.link.timeline.LinkTimeline
import dev.quantumbagel.autobahn.link.timeline.Mark
import dev.quantumbagel.autobahn.link.transport.LinkTransport
import dev.quantumbagel.autobahn.link.transport.LinkTransportException
import dev.quantumbagel.autobahn.link.transport.MemoryLink
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope

/** Throwaway identities generated once per test run, in memory only. */
@OptIn(TestingOnly::class)
object TestIds {
    val phone: ProjectionIdentity by lazy { fresh("Autobahn throwaway phone (tests)") }
    val headUnit: ProjectionIdentity by lazy { SimIdentity.create() }

    fun fresh(name: String): ProjectionIdentity {
        val g = ThrowawayIdentity.generate(commonName = name)
        return ((IdentityImporter().fromPem(g.certificatePem(), g.privateKeyPem())) as IdentityResult.Ok).identity
    }
}

/** The phone's end of a link whose writes can be made to wait, as over a cable the car does not read from. */
class StallingLink(private val inner: LinkTransport) : LinkTransport by inner {
    private var stall: CompletableDeferred<Unit>? = null

    fun stall() {
        stall = CompletableDeferred()
    }

    fun resume() {
        stall?.complete(Unit)
        stall = null
    }

    override suspend fun writeFrame(frame: ByteArray) {
        stall?.await()
        inner.writeFrame(frame)
    }

    /** Ends a waiting write, as closing the descriptor does. */
    override fun close() {
        inner.close()
        stall?.completeExceptionally(LinkTransportException(LinkTransportException.Kind.CLOSED_LOCALLY, "closed"))
    }
}

/** Collects a session's events and lets a test wait for one. Optionally reacts to each (the phone's app logic). */
class EventLog(session: CarSession, scope: CoroutineScope, private val react: suspend (CarEvent) -> Unit = {}) {
    val all = MutableStateFlow<List<CarEvent>>(emptyList())
    val job: Job = scope.launch {
        session.events.collect { e ->
            all.update { it + e }
            react(e)
        }
    }

    suspend fun await(predicate: (CarEvent) -> Boolean): CarEvent {
        all.first { list -> list.any(predicate) }
        return all.value.first(predicate)
    }

    inline fun <reified T : CarEvent> ofType(): List<T> = all.value.filterIsInstance<T>()
}

/** A phone and a simulated head unit joined by an in-memory link, on the test's virtual clock. */
class Rig(
    val scope: TestScope,
    val profile: HeadUnitProfile = HeadUnitProfile.WIDE,
    faults: HeadUnitFaults = HeadUnitFaults(),
    config: SessionConfig = SessionConfig(touchConvention = profile.touchConvention),
    identity: ProjectionIdentity? = TestIds.phone,
    val link: MemoryLink = MemoryLink.pair(),
    generation: Int = 1,
    /** The phone's end, for a test that wants it to misbehave. */
    phone: LinkTransport = link.phone,
) {
    val clock = MonotonicClock { scope.testScheduler.currentTime }
    val timeline = LinkTimeline(clock)
    val sim = SimulatedHeadUnit(link.headUnit, profile, faults, clock, TestIds.headUnit)
    val session = CarSession(phone, identity, config, clock, timeline, generation)
    lateinit var simJob: Job
    lateinit var sessionJob: Job
    lateinit var log: EventLog

    /** Starts both sides in [where] (the test's background scope by default). */
    fun start(where: CoroutineScope = scope.backgroundScope, react: suspend (CarEvent) -> Unit = {}): Rig {
        log = EventLog(session, where, react)
        simJob = sim.start(where)
        sessionJob = session.start(where)
        return this
    }

    suspend fun awaitStreaming() = log.await { it is CarEvent.VideoReady } as CarEvent.VideoReady
}

/**
 * Stands in for MediaCodec: turns the dashboard's state into access units with correct Annex-B NAL framing. The state
 * travels as text in an SEI user-data-unregistered message, so the simulator can read back what the frame shows.
 */
object SyntheticEncoder {
    private val START = byteArrayOf(0, 0, 0, 1)
    private val UUID = "autobahn-synth-1".toByteArray(Charsets.US_ASCII)

    fun config(): ByteArray = START + byteArrayOf(0x67, 0x42, 0x00, 0x1f, 0x11) + START + byteArrayOf(
        0x68,
        0xce.toByte(),
        0x3c,
        0x80.toByte()
    )

    fun frame(state: String, keyframe: Boolean): ByteArray {
        val text = state.toByteArray(Charsets.UTF_8)
        require(UUID.size + text.size < 255) { "state text too long for a one-byte SEI size" }
        val sei = byteArrayOf(0x06, 0x05, (UUID.size + text.size).toByte()) + UUID + text + byteArrayOf(0x80.toByte())
        val slice = byteArrayOf(if (keyframe) 0x65 else 0x41, 0x88.toByte(), 0x84.toByte()) + ByteArray(32) { 0x55 }
        return START + sei + START + slice
    }
}

/** Autobahn's counter screen: two counters and a clock side by side (pane ids a, b, c), default rail. */
fun counterScreen(): ScreenDocument {
    val panes = listOf(
        Pane(PaneId("a"), PaneContent.Tile("counter")),
        Pane(PaneId("b"), PaneContent.Tile("counter")),
        Pane(PaneId("c"), PaneContent.Tile("clock")),
    )
    return ScreenDocument(
        revision = 1,
        layout = ScreenLayout(panes, LayoutNode.Split(Axis.ROW, panes.map { LayoutNode.Leaf(it.id) })),
        rail = RailConfig()
    )
}

/**
 * The phone-side harness for the end-to-end proof: a [CarSession] wired to the core [HeadlessDashboard] with counter
 * tiles. On video start it sizes the dashboard from the negotiated format, encodes the state and offers it; touches
 * from the car go through the session's own mapping into `HeadlessDashboard.tap`, and any change is re-encoded.
 */
class DashboardPhone(private val session: CarSession, private val timeline: LinkTimeline) {
    val counters = CounterState()
    private val registry = TestTiles.registry(counters)
    private val document = counterScreen()
    var dashboard: HeadlessDashboard? = null
        private set
    var format: VideoFormat? = null
        private set
    val taps = ArrayList<TapResult>()
    val keys = ArrayList<CarKey>()
    var homeRequests = 0
        private set
    val videoResults = ArrayList<VideoResult>()
    private var revision = 0
    private var downAt: Pair<Int, Int>? = null
    private var pointersDown = 0

    fun state(): String = "a=${counters.count(PaneId("a"))},b=${counters.count(PaneId("b"))},rev=$revision"

    suspend fun onEvent(e: CarEvent) {
        when (e) {
            is CarEvent.VideoReady -> {
                format = e.format
                dashboard = HeadlessDashboard(
                    { document },
                    registry,
                    DisplayProfile("car", e.format.uiSize.width, e.format.uiSize.height, e.format.densityDpi)
                )
                timeline.mark(Mark.ENCODER_READY)
            }

            CarEvent.KeyframeRequested -> render(keyframe = true)

            is CarEvent.Touch -> onTouch(e)

            is CarEvent.Key -> if (!e.down) {
                keys += e.key
                if (e.key == CarKey.HOME) homeRequests++
            }

            else -> Unit
        }
    }

    private suspend fun onTouch(e: CarEvent.Touch) {
        when (e.action) {
            TouchAction.DOWN -> {
                pointersDown = 1
                val p = e.pointers.first()
                downAt = if (p.outside) null else p.uiX to p.uiY
            }

            TouchAction.POINTER_DOWN -> {
                pointersDown++
                downAt = null // a multi-finger gesture is not a tap
            }

            TouchAction.POINTER_UP -> pointersDown--
            TouchAction.UP -> {
                val at = downAt
                downAt = null
                pointersDown = 0
                val p = e.pointers.first()
                if (at == null || p.outside) return
                val result = dashboard?.tap(at.first, at.second) ?: return
                taps += result
                when {
                    result is TapResult.Tile && result.effect is TapEffect.Changed -> {
                        timeline.mark(Mark.FIRST_WORKING_TAP)
                        render(keyframe = false)
                    }

                    result is TapResult.Rail && result.item == RailItem.Home -> homeRequests++
                    else -> Unit
                }
            }
        }
    }

    private suspend fun render(keyframe: Boolean) {
        revision++
        if (keyframe) videoResults += session.offerVideo(
            SyntheticEncoder.config(),
            isConfig = true,
            isKeyframe = false,
            timestampMicros = 0
        )
        videoResults += session.offerVideo(
            SyntheticEncoder.frame(state(), keyframe),
            isConfig = false,
            isKeyframe = keyframe,
            timestampMicros = revision * 33_333L
        )
    }
}

/**
 * The two ways the simulator behaves. A suite that does not depend on one runs against both (JUnit's `Parameterized`
 * with [parameters]), so every change is also checked against the head unit shaped like a real one.
 */
enum class SimFlavor {
    BENCH_LIKE, REAL_SHAPED;

    /** [p]'s shape with this behaviour ([HeadUnitProfile.realShaped] for [REAL_SHAPED]). */
    fun of(p: HeadUnitProfile): HeadUnitProfile = if (this == BENCH_LIKE) p else p.realShaped()

    /** The wide shape with this behaviour. */
    val profile: HeadUnitProfile get() = of(HeadUnitProfile.WIDE)

    companion object {
        @JvmStatic
        fun parameters(): List<Array<Any>> = entries.map { arrayOf<Any>(it) }
    }
}

/** How many video acknowledgements this head unit sends for [configs] codec configurations and [pictures] pictures. */
fun HeadUnitProfile.videoAcksFor(configs: Int, pictures: Int): Int = pictures + if (behavior.ackCodecConfig) configs else 0
