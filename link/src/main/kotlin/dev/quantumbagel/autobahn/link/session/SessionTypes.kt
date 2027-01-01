// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.session

import dev.quantumbagel.autobahn.link.geometry.MarginSplit
import dev.quantumbagel.autobahn.link.geometry.PicturePlacement
import dev.quantumbagel.autobahn.link.geometry.Rect
import dev.quantumbagel.autobahn.link.geometry.Size
import dev.quantumbagel.autobahn.link.geometry.TouchConvention
import dev.quantumbagel.autobahn.link.message.AudioConfig
import dev.quantumbagel.autobahn.link.message.KeyCode
import dev.quantumbagel.autobahn.link.message.ServiceDiscoveryResponse
import dev.quantumbagel.autobahn.link.secure.PeerCertificatePolicy
import dev.quantumbagel.autobahn.link.state.Diagnosis
import dev.quantumbagel.autobahn.link.wire.FrameLimits

/** Every wait in a session, in milliseconds of the injected clock. */
data class SessionTimeouts(
    val versionRequest: Long = 10_000,
    /** Each of handshake, auth complete, discovery answer and channel opens. */
    val negotiationStep: Long = 10_000,
    /**
     * From the display channel's open until its config arrives and video is started. Video focus is then waited for
     * without a deadline (`CarSession.awaitingVideoFocus`): a car may show its own screen for as long as it likes.
     */
    val displayReady: Long = 10_000,
    /**
     * Oldest unacknowledged picture older than this: the car may have lost its place, so the session asks for a fresh
     * keyframe and goes on with one picture at a time until something is acknowledged. Repeated while that goes on.
     */
    val videoAck: Long = 5_000,
    /** Pictures unacknowledged for this long, keyframes included, end the session. */
    val videoAckLost: Long = 20_000,
    /**
     * Silence after which the phone pings (while streaming). Its default keeps the owner's 10 s; an app that wants to
     * show the link as alive within a second sets [LIVENESS_KEEPALIVE_MILLIS] (see [withLivenessKeepalive]), because
     * on an idle link the head unit's answer to this ping may be the only message that arrives.
     */
    val keepaliveSilence: Long = 10_000,
    /**
     * After a ping, silence on every channel after which the head unit is given up (only if it answered a ping before).
     * Anything it sends meanwhile counts as life: a lost ping answer alone never ends a session.
     */
    val keepaliveAnswer: Long = 10_000,
    /** Without a certificate: how long to wait for the car's first TLS message, only to record what it offers. */
    val offer: Long = 3_000,
    /** Wait for the goodbye answer on stop. */
    val goodbye: Long = 2_000,
    /** Streaming this long without bound input, or without a touch in a car with a touchscreen, raises the hint. */
    val inputHint: Long = 20_000,
    /**
     * Wait for the head unit to answer the sensor channel's open request, and then each sensor start request, before
     * that sensor is reported unavailable ([SensorUnavailableReason.CHANNEL_UNANSWERED],
     * [SensorUnavailableReason.START_UNANSWERED]) and the next one is asked for.
     */
    val sensorStart: Long = 3_000,
) {
    companion object {
        /**
         * Ping after this much silence when the link's liveness is watched: a message from a head unit that answers
         * pings then arrives at least every 0.5 s plus the round trip, twice as often as the one second asked for. A
         * ping is a few bytes, at most two a second, and only while nothing else is heard.
         */
        const val LIVENESS_KEEPALIVE_MILLIS: Long = 500

        /** The defaults, with the keepalive short enough that [CarSession.messagesReceived] moves at least once a second. */
        fun withLivenessKeepalive(silenceMillis: Long = LIVENESS_KEEPALIVE_MILLIS): SessionTimeouts =
            SessionTimeouts(keepaliveSilence = silenceMillis)
    }
}

/**
 * What one car needs so that its picture and its touch line up. Each part that is set replaces [SessionConfig]'s own
 * value for that car.
 */
data class PictureCorrection(
    val touchConvention: TouchConvention? = null,
    val marginSplit: MarginSplit? = null,
    /** Taken when the car accepts it, else the choice is made as without it. */
    val preferredFrame: Size? = null,
) {
    val isEmpty: Boolean get() = this == PictureCorrection()
}

/** A version of the car protocol, as it stands in the first two messages. */
data class ProtocolVersion(val major: Int, val minor: Int) {
    override fun toString(): String = "$major.$minor"
}

/**
 * What the phone asks for and how it behaves. Defaults: echo the head unit's version when its major is one head units
 * are known to send, answer a later one with the newest we know, bind keys of those offered, open display, input, media audio and microphone channels, sensors
 * optional.
 */
data class SessionConfig(
    val deviceName: String = "Autobahn",
    val labelText: String = "Autobahn",
    /**
     * Majors of the head unit's version request that are echoed back with status 0 (and the session goes on). The
     * bench head unit sent 1.7 and the earlier project's car 4.1 in every recorded session, where an echo of 4.1 was
     * followed by a completed handshake; the majors between are accepted as well.
     */
    val acceptedMajorVersions: IntRange = 1..4,
    /**
     * Majors after those, which get [newestVersion] as the answer, with status 0: the car then decides whether it goes on with
     * that. What is in neither range (0, the text-like values a stale read produces) is no version. It is refused with
     * 0xFFFF and ends as L04.
     */
    val laterMajorVersions: IntRange = 5..99,
    /** The newest version this side is known to work with: what the earlier project's car asked for. */
    val newestVersion: ProtocolVersion = ProtocolVersion(4, 1),
    val wantedKeys: List<Int> = KeyCode.BOUND_BY_DEFAULT,
    val wantAudio: Boolean = true,
    val wantMicrophone: Boolean = true,
    val wantSensors: Boolean = true,
    /** Preferred sizes, in order. Empty = first usable geometry. Prefer the faster rate at identical geometry. */
    val preferredFrames: List<Size> = emptyList(),
    val touchConvention: TouchConvention = TouchConvention.SHOWN_AREA,
    val marginSplit: MarginSplit = MarginSplit.FLOOR_FIRST,
    /**
     * The correction stored for the car that sent this service list, asked once per session, on the session's coroutine,
     * before the video format is chosen. Null or a failure: none.
     */
    val correctionFor: (ServiceDiscoveryResponse) -> PictureCorrection? = { null },
    val peerPolicy: PeerCertificatePolicy = PeerCertificatePolicy.ACCEPT_ANY,
    val timeouts: SessionTimeouts = SessionTimeouts(),
    val limits: FrameLimits = FrameLimits.DEFAULT,
    val queues: QueueLimits = QueueLimits(),
)

/**
 * Caps on what the head unit can make the session hold, on top of the per-message [FrameLimits]. Before the head unit
 * has authenticated, it is an untrusted peer: anything it sends past these caps ends the session with
 * [dev.quantumbagel.autobahn.link.state.DiagnosisCode.PROTOCOL_ERROR] instead of being kept.
 */
data class QueueLimits(
    /**
     * Whole messages read but not yet handled. When full, the reader stops reading (the transport then holds the
     * peer back), so a fast peer cannot grow this side's memory however much it sends.
     */
    val inboxMessages: Int = 64,
    /**
     * Messages accepted before the head unit's auth-complete. A real handshake is about half a dozen (version,
     * three or four TLS records, auth complete, perhaps a ping); more than this ends the session.
     */
    val messagesBeforeAuth: Int = 64,
    /** Plaintext bytes accepted before auth-complete; a handshake with a long certificate chain is under 32 KiB. */
    val bytesBeforeAuth: Int = 256 * 1024,
    /**
     * Events emitted but not yet taken by the [CarSession.events] collector. Past this, further events (touches,
     * sensors, microphone audio and the like) are dropped and counted in [IgnoredCounts.eventsDropped] rather than
     * queued; [CarEvent.Ended] is always delivered.
     */
    val pendingEvents: Int = 1024,
) {
    init {
        require(inboxMessages >= 1 && messagesBeforeAuth >= 1 && bytesBeforeAuth >= 1 && pendingEvents >= 1) {
            "queue limits must be positive"
        }
    }
}

/** The video format chosen with the head unit, and where Autobahn's UI goes in it. */
data class VideoFormat(
    val configIndex: Int,
    val frame: Size,
    val framesPerSecond: Int,
    val widthMargin: Int,
    val heightMargin: Int,
    val densityDpi: Int,
    val placement: PicturePlacement,
    val touchscreen: Size?,
) {
    /** Size the UI must be drawn at (Fill policy). */
    val uiSize: Size get() = placement.uiSize
    val picture: Rect get() = placement.picture
}

/** Only consider configurations accepted by the receiver. A higher rate must not change the touch mapping. */
internal fun selectVideoFormat(candidates: List<VideoFormat>, preferred: List<Size>): VideoFormat? {
    val first = preferred.firstNotNullOfOrNull { want -> candidates.firstOrNull { it.frame == want } }
        ?: candidates.firstOrNull() ?: return null
    return candidates.asSequence().filter {
        it.frame == first.frame && it.widthMargin == first.widthMargin &&
                it.heightMargin == first.heightMargin && it.densityDpi == first.densityDpi
    }.maxByOrNull { it.framesPerSecond }
}

data class TouchPoint(
    val pointerId: Int,
    val uiX: Int,
    val uiY: Int,
    val outside: Boolean
)

/** Typed car keys; anything else arrives as [OTHER] with its code. */
enum class CarKey {
    BACK, HOME, VOICE, MEDIA, NAVIGATION, OTHER;

    companion object {
        fun of(code: Int): CarKey = when (code) {
            KeyCode.BACK -> BACK
            KeyCode.HOME -> HOME
            KeyCode.SEARCH -> VOICE
            KeyCode.MEDIA -> MEDIA
            KeyCode.NAVIGATION -> NAVIGATION
            else -> OTHER
        }
    }
}

/** What the session tells the app. Events of one session arrive in order on one collector. */
sealed interface CarEvent {
    data class ServicesDiscovered(val services: ServiceDiscoveryResponse) : CarEvent

    /** Video may now be sent in [format]; start with codec config and a keyframe. */
    data class VideoReady(val format: VideoFormat) : CarEvent

    data object VideoFocusGained : CarEvent
    data object VideoFocusLost : CarEvent

    /** The next frame must be a keyframe (after focus came back); delta frames are dropped until one arrives. */
    data object KeyframeRequested : CarEvent

    /** [action] is a `TouchAction` value; [actionIndex] names the pointer for pointer down/up. */
    data class Touch(val action: Int, val actionIndex: Int, val pointers: List<TouchPoint>, val timestamp: Long) :
        CarEvent

    data class Key(val key: CarKey, val keycode: Int, val down: Boolean, val longPress: Boolean, val timestamp: Long) :
        CarEvent

    /** The knob turned [steps] to the right (clockwise), or to the left when negative. */
    data class Turn(val steps: Int, val timestamp: Long) : CarEvent

    data class InputBound(val keys: List<Int>) : CarEvent

    /**
     * One sensor batch. [receivedAtMs] is when the session's reader had the whole message, on the session's
     * [dev.quantumbagel.autobahn.link.MonotonicClock] (see [ReceiptListener] for which clock that is on Android); -1
     * only for events made outside a session.
     */
    data class Sensors(
        val batch: dev.quantumbagel.autobahn.link.message.SensorBatch,
        val receivedAtMs: Long = -1,
    ) : CarEvent

    /** What the head unit did with one sensor type the phone asks for; see [SensorChannelEvent]. */
    data class SensorChannel(val event: SensorChannelEvent) : CarEvent

    data class MicrophoneAudio(val timestampMicros: Long, val pcm: ByteArray, val format: AudioConfig?) : CarEvent {
        override fun equals(other: Any?): Boolean =
            other is MicrophoneAudio && timestampMicros == other.timestampMicros && pcm.contentEquals(other.pcm) && format == other.format

        override fun hashCode(): Int = pcm.contentHashCode() * 31 + timestampMicros.hashCode()
    }

    /**
     * The microphone closed without the app asking. The app's own `closeMicrophone` is not reported: whoever listens next
     * would take it as theirs.
     */
    data class MicrophoneClosed(val reason: String) : CarEvent

    data class AudioFocus(val state: Int, val gained: Boolean) : CarEvent

    data class NavigationFocus(val projected: Boolean) : CarEvent

    data class PeerShutdown(val reason: Int) : CarEvent

    data class Hint(val hint: Diagnosis) : CarEvent

    data class Ended(val diagnosis: Diagnosis) : CarEvent
}

/**
 * The fate of one sensor type the phone asks for (those in `SensorType.REQUEST_ORDER`), once per session per change.
 * It is what tells "this car provides no gear" ([Unavailable]) from "gear is quiet" ([Started], then no batch carrying
 * gear: unchanged). Batches themselves arrive as [CarEvent.Sensors].
 */
sealed interface SensorChannelEvent {
    /** A `SensorType` value. */
    val sensorType: Int

    /**
     * When this was decided, on the session's clock: the receipt time of the head unit's message that decided it (the
     * service list, the channel answer or close, the start answer, the error report), or the instant the deadline
     * passed for the `*_UNANSWERED` reasons. -1 only for events made outside a session.
     */
    val atMs: Long

    /** The head unit accepted the start request: from now on it reports changes of this sensor. */
    data class Started(override val sensorType: Int, override val atMs: Long = -1) : SensorChannelEvent

    /** This sensor will not report in this session (or no longer does), and why. */
    data class Unavailable(
        override val sensorType: Int,
        val reason: SensorUnavailableReason,
        /** The head unit's status for [SensorUnavailableReason.START_REJECTED], its error type for ERROR_REPORTED. */
        val status: Int? = null,
        override val atMs: Long = -1,
    ) : SensorChannelEvent
}

enum class SensorUnavailableReason {
    /** The head unit's service list has no sensor service, or the service does not list this type. */
    NOT_OFFERED,

    /** The head unit refused to open the sensor channel. */
    CHANNEL_REFUSED,

    /** The head unit did not answer the sensor channel's open request within [SessionTimeouts.sensorStart]. */
    CHANNEL_UNANSWERED,

    /** The head unit closed the sensor channel during the session (every requested sensor stops). */
    CHANNEL_CLOSED,

    /** The head unit answered the start request with a non-zero status. */
    START_REJECTED,

    /**
     * No answer to the start request within [SessionTimeouts.sensorStart]. The answer carries no sensor type, so one
     * that arrives later is taken as the answer for the sensor asked for next.
     */
    START_UNANSWERED,

    /** The head unit reported an error for this sensor. */
    ERROR_REPORTED,
}

sealed interface VideoResult {
    data object Sent : VideoResult

    data class Dropped(val reason: DropReason) : VideoResult

    data object SessionEnded : VideoResult

    enum class DropReason { NOT_READY, NO_FOCUS, AWAITING_KEYFRAME }
}

sealed interface MicrophoneResult {
    /**
     * [sessionId] is the stream number the head unit named in its answer (null when it named none); the session
     * acknowledges the car's microphone audio under it (0 when null), by itself.
     */
    data class Opened(val format: AudioConfig?, val sessionId: Int? = null) : MicrophoneResult
    data class Refused(val status: Int) : MicrophoneResult
    data object Unavailable : MicrophoneResult
    data object SessionEnded : MicrophoneResult
}

sealed interface AudioResult {
    data object Sent : AudioResult
    data object NotStarted : AudioResult
    data object SessionEnded : AudioResult
}

/** Counters for messages that were deliberately ignored. */
data class IgnoredCounts(
    /** On a channel that was never opened, refused or closed. */
    val closedChannel: Int = 0,
    /** Acknowledgements for more messages than were outstanding (the session number is not checked). */
    val staleAck: Int = 0,
    /** Answers nobody asked for or that came twice (auth, discovery, binding, microphone, goodbye). */
    val duplicate: Int = 0,
    /** Ids this side does not handle. */
    val unhandled: Int = 0,
    /** Well-framed messages whose body did not parse. */
    val malformed: Int = 0,
    /** Events not queued because the collector was [QueueLimits.pendingEvents] behind. */
    val eventsDropped: Int = 0,
) {
    val total: Int get() = closedChannel + staleAck + duplicate + unhandled + malformed + eventsDropped
}

/**
 * Receipt times, from the session's reader (link liveness) and engine (car data), each with the message's own receipt
 * time, not the time a consumer gets to it. Must not block or suspend.
 *
 * **Clock.** Times are milliseconds of the session's `MonotonicClock`. `:link` itself defaults to `System.nanoTime`;
 * `:car` on Android injects `SystemClock.elapsedRealtime()` (CLOCK_BOOTTIME, keeps counting in deep sleep). Within one
 * session the times never go backwards (one reader stamps them in order).
 */
interface ReceiptListener {
    /** The session has received [count] messages; the latest was whole at [receivedAtMs]. */
    fun onMessageReceivedAt(count: Long, receivedAtMs: Long) {}

    /** The head unit's [count]th car-data message (sensor batch or sensor error) was received at [receivedAtMs]. */
    fun onCarDataAt(count: Long, receivedAtMs: Long) {}
}
