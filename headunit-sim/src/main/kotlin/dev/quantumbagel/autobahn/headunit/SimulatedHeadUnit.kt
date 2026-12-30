// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.headunit

import dev.quantumbagel.autobahn.link.MonotonicClock
import dev.quantumbagel.autobahn.link.message.AudioFocusNotification
import dev.quantumbagel.autobahn.link.message.AudioFocusRequest
import dev.quantumbagel.autobahn.link.message.AuthComplete
import dev.quantumbagel.autobahn.link.message.ByeByeRequest
import dev.quantumbagel.autobahn.link.message.CONTROL_CHANNEL
import dev.quantumbagel.autobahn.link.message.ChannelOpenRequest
import dev.quantumbagel.autobahn.link.message.ChannelOpenResponse
import dev.quantumbagel.autobahn.link.message.CodecConfig
import dev.quantumbagel.autobahn.link.message.ControlId
import dev.quantumbagel.autobahn.link.message.EmptyMessage
import dev.quantumbagel.autobahn.link.message.EncapsulatedSsl
import dev.quantumbagel.autobahn.link.message.InputId
import dev.quantumbagel.autobahn.link.message.InputReport
import dev.quantumbagel.autobahn.link.message.KeyBindingRequest
import dev.quantumbagel.autobahn.link.message.KeyBindingResponse
import dev.quantumbagel.autobahn.link.message.KeyCode
import dev.quantumbagel.autobahn.link.message.KeyEvent
import dev.quantumbagel.autobahn.link.message.LinkMessage
import dev.quantumbagel.autobahn.link.message.MediaAck
import dev.quantumbagel.autobahn.link.message.MediaConfig
import dev.quantumbagel.autobahn.link.message.MediaData
import dev.quantumbagel.autobahn.link.message.MediaId
import dev.quantumbagel.autobahn.link.message.MediaSetup
import dev.quantumbagel.autobahn.link.message.MediaStart
import dev.quantumbagel.autobahn.link.message.MicrophoneRequest
import dev.quantumbagel.autobahn.link.message.MicrophoneResponse
import dev.quantumbagel.autobahn.link.message.NavFocus
import dev.quantumbagel.autobahn.link.message.PingRequest
import dev.quantumbagel.autobahn.link.message.PingResponse
import dev.quantumbagel.autobahn.link.message.Pointer
import dev.quantumbagel.autobahn.link.message.RelativeEvent
import dev.quantumbagel.autobahn.link.message.SensorBatch
import dev.quantumbagel.autobahn.link.message.SensorError
import dev.quantumbagel.autobahn.link.message.SensorId
import dev.quantumbagel.autobahn.link.message.SensorStartRequest
import dev.quantumbagel.autobahn.link.message.SensorStartResponse
import dev.quantumbagel.autobahn.link.message.ServiceDiscoveryRequest
import dev.quantumbagel.autobahn.link.message.TouchAction
import dev.quantumbagel.autobahn.link.message.TouchEvent
import dev.quantumbagel.autobahn.link.message.VersionRequest
import dev.quantumbagel.autobahn.link.message.VersionResponse
import dev.quantumbagel.autobahn.link.message.VideoFocusNotification
import dev.quantumbagel.autobahn.link.message.VoiceSessionNotification
import dev.quantumbagel.autobahn.link.secure.IdentityImporter
import dev.quantumbagel.autobahn.link.secure.IdentityResult
import dev.quantumbagel.autobahn.link.secure.PeerCertificatePolicy
import dev.quantumbagel.autobahn.link.secure.ProjectionIdentity
import dev.quantumbagel.autobahn.link.secure.SecureChannel
import dev.quantumbagel.autobahn.link.secure.SecureChannelException
import dev.quantumbagel.autobahn.link.secure.SecureChannels
import dev.quantumbagel.autobahn.link.session.MessageIo
import dev.quantumbagel.autobahn.link.testing.TestingOnly
import dev.quantumbagel.autobahn.link.testing.ThrowawayIdentity
import dev.quantumbagel.autobahn.link.transport.LinkTransport
import dev.quantumbagel.autobahn.link.transport.LinkTransportException
import dev.quantumbagel.autobahn.link.wire.Fragmenter
import dev.quantumbagel.autobahn.link.wire.RawMessage
import dev.quantumbagel.autobahn.link.wire.toBlob
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.security.cert.CertificateException

/** Startup stages at which the simulator can go silent. */
enum class SimStage { VERSION, HANDSHAKE, AUTH, DISCOVERY, CHANNELS, DISPLAY, STREAMING }

/** How the simulator refuses the phone's identity. */
enum class IdentityRejection {
    /** The TLS client refuses the phone's certificate and sends a fatal alert. */
    TLS_ALERT,

    /** The handshake completes but auth complete carries status -3. */
    AUTH_STATUS,
}

/** Messages a confused or slow head unit might send late. */
enum class LateMessage { STALE_ACK, UNOPENED_CHANNEL, DUPLICATE_AUTH, DUPLICATE_KEY_BINDING }

/** Faults fixed for a whole connection. Runtime faults are methods on [SimulatedHeadUnit]. */
data class HeadUnitFaults(
    val rejectIdentity: IdentityRejection? = null,
    val silentFrom: SimStage? = null,
    val grantFocus: Boolean = true,
    val acknowledge: Boolean = true,
    val answerKeyBinding: Boolean = true,
    val answerPings: Boolean = true,
    /** Answer the sensor channel's open request with a refusal (status -1). */
    val refuseSensorChannel: Boolean = false,
    /** False: never answer the sensor channel's open request. */
    val answerSensorChannel: Boolean = true,
    /** Sensor types whose start request is answered with status -1. */
    val rejectSensors: Set<Int> = emptySet(),
    /** Sensor types whose start request is never answered. */
    val unansweredSensors: Set<Int> = emptySet(),
    /** Protobuf bytes appended to the service list (protobuf merges them: extra or odd top-level fields). */
    val serviceListAppend: ByteArray = ByteArray(0),
    /** Sent instead of the profile's service list, as it is. */
    val serviceListReplace: ByteArray? = null,
    /** False: never answer the display's setup with a config (the phone then has no format to start). */
    val answerDisplaySetup: Boolean = true,
    /** Send an unknown control message (id 0x0018) in the clear before the version request. */
    val unknownBeforeVersion: Boolean = false,
)

enum class FrameKind { CONFIG, KEYFRAME, DELTA, OTHER }

/** One video message as the simulator saw it. [userData] holds SEI user-data payloads as text. */
data class VideoFrameRecord(
    val index: Int,
    val kind: FrameKind,
    val bytes: Int,
    val timestampMicros: Long?,
    val nalTypes: List<Int>,
    val userData: List<String>,
    val receivedAtMillis: Long,
)

data class LogEntry(
    val atMillis: Long,
    val outgoing: Boolean,
    val channel: Int,
    val id: Int,
    val name: String,
    val length: Int
) {
    override fun toString(): String = "${if (outgoing) "->" else "<-"} ch$channel ${name}(${length} B) @$atMillis"
}

/** What one simulated connection observed, as an immutable snapshot. */
data class HeadUnitRecord(
    val stage: SimStage?,
    val messages: List<LogEntry>,
    val frames: List<VideoFrameRecord>,
    val acksSent: Int,
    val audioMessages: Int,
    val audioBytes: Long,
    val audioStarted: Boolean,
    val versionRequestAt: Long?,
    val firstFrameAt: Long?,
    val phoneVersionStatus: Int?,
    val deviceName: String?,
    val boundKeys: List<Int>?,
    val microphoneRequests: List<Boolean>,
    val microphoneOpen: Boolean,
    val microphoneAcks: Int,
    val sensorRequests: List<Int>,
    val phoneSaidGoodbye: Boolean,
    val goodbyeAnswered: Boolean,
    val voiceSessions: List<Int>,
    val handshakeDone: Boolean,
    val ended: String?,
    /** The version the phone answered with, as "major.minor" (null before its answer). */
    val phoneVersion: String? = null,
    /** Microphone acknowledgements that carried the session number this head unit named (0 when it named none). */
    val microphoneAcksMatching: Int = 0,
    /** Which of the offered video formats the phone started (its place in the list). */
    val startedFormat: Int? = null,
    /** The types of audio focus the phone asked for, in order (`AudioFocusRequest`). */
    val audioFocusRequests: List<Int> = emptyList(),
) {
    /** Time from this head unit's version request to the first non-config video frame (the bench's "first frame"). */
    val firstFrameAfterVersionRequestMillis: Long? get() = if (versionRequestAt != null && firstFrameAt != null) firstFrameAt - versionRequestAt else null
    val videoFrames: List<VideoFrameRecord> get() = frames.filter { it.kind != FrameKind.CONFIG }
    val lastUserData: String? get() = frames.lastOrNull { it.userData.isNotEmpty() }?.userData?.last()
}

/** Creates the simulator's own throwaway TLS identity. Never used for the phone in production. */
@OptIn(TestingOnly::class)
object SimIdentity {
    fun create(name: String = "Autobahn simulated head unit (not a car)"): ProjectionIdentity {
        val g = ThrowawayIdentity.generate(commonName = name)
        val r = IdentityImporter().fromPem(g.certificatePem(), g.privateKeyPem())
        return (r as? IdentityResult.Ok)?.identity ?: error("throwaway identity did not import: $r")
    }
}

/**
 * A deterministic simulated head unit (the receiver side) speaking the real wire protocol over any [LinkTransport].
 * It sends the version request, runs the TLS client, answers discovery from its [profile], opens channels, grants
 * video focus, acknowledges video, answers key binding, microphone, sensor, focus and ping requests — and lets tests
 * script input and inject faults. Messages are handled one at a time in arrival order, so given the same inputs and
 * clock it does the same thing; TLS ciphertext is random, nothing else is.
 *
 * Nothing here has been compared with a real head unit. A pass against it says the phone side follows the documented
 * protocol as this simulator implements it, not that any car will accept it.
 */
class SimulatedHeadUnit(
    private val transport: LinkTransport,
    val profile: HeadUnitProfile = HeadUnitProfile.WIDE,
    private val faults: HeadUnitFaults = HeadUnitFaults(),
    private val clock: MonotonicClock = MonotonicClock.SYSTEM,
    private val identity: ProjectionIdentity = SimIdentity.create(),
) {
    private val io = MessageIo(transport)
    private val lock = Any()
    private val changes = MutableStateFlow(0L)
    private val done = CompletableDeferred<HeadUnitRecord>()

    // Everything below is guarded by [lock].
    private var stage: SimStage? = null
    private val log = ArrayList<LogEntry>()
    private val frames = ArrayList<VideoFrameRecord>()
    private var acksSent = 0
    private var audioMessages = 0
    private var audioBytes = 0L
    private var audioStarted = false

    /** Hears each piece of sound as it arrives, in the format of the sound channel. */
    @Volatile
    var onSound: ((ByteArray) -> Unit)? = null
    private val focusRequests = ArrayList<Int>()
    private var versionRequestAt: Long? = null
    private var firstFrameAt: Long? = null
    private var phoneVersionStatus: Int? = null
    private var phoneVersion: String? = null
    private var deviceName: String? = null
    private var boundKeys: List<Int>? = null
    private var startedFormat: Int? = null
    private val micRequests = ArrayList<Boolean>()
    private var micOpen = false
    private var micAcks = 0
    private var micAcksMatching = 0
    private val sensorRequests = ArrayList<Int>()
    private var phoneSaidGoodbye = false
    private var goodbyeAnswered = false
    private val voiceSessions = ArrayList<Int>()
    private var handshakeDone = false
    private var ended: String? = null

    @Volatile
    private var silent = false

    @Volatile
    private var acknowledging = faults.acknowledge

    @Volatile
    private var answeringPings = faults.answerPings

    @Volatile
    private var videoSessionId = 0

    @Volatile
    private var focusGranted = false

    private var secure: SecureChannel? = null
    private val startedAt = clock.nowMillis()

    /** Where the simulator's own delayed actions (a late focus grant) run; children of [run], so they end with it. */
    private var timers: CoroutineScope? = null

    /** Arrival times for the desk's two-second pacing readout, without copying the entire session on each poll. */
    fun recentPictureMillis(): List<Long> = synchronized(lock) {
        val since = clock.nowMillis() - 2_000
        frames.asReversed().asSequence().take(256).takeWhile { it.receivedAtMillis > since }
            .filter { it.kind == FrameKind.KEYFRAME || it.kind == FrameKind.DELTA }
            .map { it.receivedAtMillis }.toList().asReversed()
    }

    fun record(): HeadUnitRecord = synchronized(lock) {
        HeadUnitRecord(
            stage,
            log.toList(),
            frames.toList(),
            acksSent,
            audioMessages,
            audioBytes,
            audioStarted,
            versionRequestAt,
            firstFrameAt,
            phoneVersionStatus,
            deviceName,
            boundKeys,
            micRequests.toList(),
            micOpen,
            micAcks,
            sensorRequests.toList(),
            phoneSaidGoodbye,
            goodbyeAnswered,
            voiceSessions.toList(),
            handshakeDone,
            ended,
            phoneVersion,
            micAcksMatching,
            startedFormat,
            focusRequests.toList(),
        )
    }

    /** Completes with the final record when the connection ends. */
    val finished: Deferred<HeadUnitRecord> get() = done

    /** Suspends until [predicate] holds for the record (checked after every change). */
    suspend fun awaitRecord(predicate: (HeadUnitRecord) -> Boolean): HeadUnitRecord {
        while (true) {
            val seen = changes.value
            val r = record()
            if (predicate(r)) return r
            if (done.isCompleted) return record().also { check(predicate(it)) { "connection ended before the condition held: ${it.ended}" } }
            changes.first { it != seen }
        }
    }

    private fun changed(block: () -> Unit) {
        synchronized(lock) { block() }
        changes.value = changes.value + 1
    }

    fun start(scope: CoroutineScope): Job = scope.launch(CoroutineName("headunit-sim-${profile.name}")) { run() }

    suspend fun run(): HeadUnitRecord {
        try {
            if (faults.silentFrom == SimStage.VERSION) silent = true
            changed { stage = SimStage.VERSION }
            if (!silent) {
                if (faults.unknownBeforeVersion) sendMessage(CONTROL_CHANNEL, 0x0018, byteArrayOf(0x08, 0x01))
                changed { versionRequestAt = clock.nowMillis() }
                send(VersionRequest(profile.protocolMajor, profile.protocolMinor), CONTROL_CHANNEL, encrypt = false)
            }
            coroutineScope {
                timers = this
                while (true) handle(io.receive())
            }
        } catch (e: CancellationException) {
            end("cancelled")
            io.close()
            throw e
        } catch (e: LinkTransportException) {
            end(e.kind.name)
        } catch (e: Exception) {
            end("${e.javaClass.simpleName}: ${e.message}")
        }
        io.close()
        return done.await()
    }

    private fun end(reason: String) {
        changed { if (ended == null) ended = reason }
        done.complete(record())
    }

    // ----------------------------------------------------------------------------------------------------- handling

    private fun enter(s: SimStage) {
        changed { stage = s }
        if (faults.silentFrom == s) silent = true
    }

    private fun logIn(m: RawMessage) =
        changed { log += LogEntry(clock.nowMillis(), false, m.channel, m.id, nameOf(m.channel, m.id), m.body.size) }

    private suspend fun send(
        message: LinkMessage,
        channel: Int,
        control: Boolean = false,
        encrypt: Boolean = secure?.isEstablished == true
    ) {
        val raw = message.on(channel, control)
        io.send(raw, encrypt)
        changed { log += LogEntry(clock.nowMillis(), true, channel, raw.id, nameOf(channel, raw.id), raw.body.size) }
    }

    private suspend fun sendRaw(raw: RawMessage, encrypt: Boolean = secure?.isEstablished == true) {
        io.send(raw, encrypt)
        changed { log += LogEntry(clock.nowMillis(), true, raw.channel, raw.id, nameOf(raw.channel, raw.id), raw.body.size) }
    }

    private suspend fun handle(m: RawMessage) {
        logIn(m)
        if (m.channel == CONTROL_CHANNEL) onControl(m) else onService(m)
    }

    private suspend fun onControl(m: RawMessage) {
        when (m.id) {
            ControlId.VERSION_RESPONSE -> {
                val r = VersionResponse.decode(m.body)
                changed {
                    phoneVersionStatus = r.status
                    phoneVersion = "${r.major}.${r.minor}"
                }
                if (!r.accepted) return
                enter(SimStage.HANDSHAKE)
                if (silent) return
                val policy = if (faults.rejectIdentity == IdentityRejection.TLS_ALERT) {
                    PeerCertificatePolicy { throw CertificateException("the simulated head unit refuses this identity") }
                } else {
                    PeerCertificatePolicy.ACCEPT_ANY
                }
                val s = SecureChannels.headUnitClient(identity, policy)
                secure = s
                send(EncapsulatedSsl(s.start().toBlob()), CONTROL_CHANNEL, encrypt = false)
            }

            ControlId.ENCAPSULATED_SSL -> {
                val s = secure ?: return
                if (s.isEstablished) return
                val out = try {
                    s.handshake(EncapsulatedSsl.decode(m.body).records.toByteArray())
                } catch (e: SecureChannelException) {
                    if (e.alertToSend.isNotEmpty()) send(
                        EncapsulatedSsl(e.alertToSend.toBlob()),
                        CONTROL_CHANNEL,
                        encrypt = false
                    )
                    changed { ended = "refused the phone's identity" }
                    return
                }
                if (s.isEstablished) io.secure = s // before the write, as on the phone
                if (out.isNotEmpty()) send(EncapsulatedSsl(out.toBlob()), CONTROL_CHANNEL, encrypt = false)
                if (s.isEstablished) {
                    changed { handshakeDone = true }
                    enter(SimStage.AUTH)
                    if (silent) return
                    val status = if (faults.rejectIdentity == IdentityRejection.AUTH_STATUS) -3 else 0
                    // The owner's bench sends auth complete in the clear; the phone accepts either.
                    send(AuthComplete(status), CONTROL_CHANNEL, encrypt = profile.behavior.authCompleteEncrypted)
                    enter(SimStage.DISCOVERY)
                }
            }

            ControlId.SERVICE_DISCOVERY_REQUEST -> {
                val req = ServiceDiscoveryRequest.decode(m.body)
                changed { deviceName = req.deviceName }
                if (silent) return
                val body = faults.serviceListReplace ?: (profile.serviceListBytes() + faults.serviceListAppend)
                sendRaw(RawMessage(CONTROL_CHANNEL, ControlId.SERVICE_DISCOVERY_RESPONSE, body))
                enter(SimStage.CHANNELS)
                if (profile.behavior.unsolicitedNotifications) {
                    send(AudioFocusNotification(AudioFocusNotification.LOSS, unsolicited = true), CONTROL_CHANNEL)
                    sendMessage(CONTROL_CHANNEL, UNKNOWN_CONTROL_ID, byteArrayOf(0x08, 0x01))
                }
            }

            ControlId.PING_REQUEST -> if (!silent && answeringPings) {
                val p = PingRequest.decode(m.body)
                send(PingResponse(p.timestamp, p.data), CONTROL_CHANNEL)
            }

            ControlId.PING_RESPONSE -> Unit

            ControlId.BYE_BYE_REQUEST -> {
                changed { phoneSaidGoodbye = true }
                if (!silent) {
                    send(EmptyMessage.BYE_BYE_RESPONSE, CONTROL_CHANNEL)
                    changed { goodbyeAnswered = true }
                }
            }

            ControlId.BYE_BYE_RESPONSE -> changed { goodbyeAnswered = true }

            ControlId.AUDIO_FOCUS_REQUEST -> if (!silent) {
                val type = AudioFocusRequest.decode(m.body).type
                changed { focusRequests += type }
                val behavior = profile.behavior
                val state = when (type) {
                    AudioFocusRequest.RELEASE -> AudioFocusNotification.LOSS
                    AudioFocusRequest.GAIN_TRANSIENT_MAY_DUCK -> behavior.duckingFocusGrant ?: behavior.audioFocusGrant
                    else -> behavior.audioFocusGrant
                }
                send(AudioFocusNotification(state), CONTROL_CHANNEL)
            }

            ControlId.NAV_FOCUS_REQUEST -> if (!silent) {
                send(NavFocus(ControlId.NAV_FOCUS_NOTIFICATION, NavFocus.decode(m.id, m.body).type), CONTROL_CHANNEL)
            }

            ControlId.VOICE_SESSION_NOTIFICATION -> changed { voiceSessions += VoiceSessionNotification.decode(m.body).status }

            else -> Unit
        }
    }

    private suspend fun onService(m: RawMessage) {
        val ch = m.channel
        if (m.id == ControlId.CHANNEL_OPEN_REQUEST) {
            ChannelOpenRequest.decode(m.body)
            val sensors = ch == profile.sensorService
            if (sensors && !faults.answerSensorChannel) return
            val status = if (sensors && faults.refuseSensorChannel) -1 else 0
            if (!silent) send(ChannelOpenResponse(status), ch, control = true)
            if (ch == profile.displayService) {
                enter(SimStage.DISPLAY)
                if (!silent && profile.behavior.unsolicitedNotifications) sendMessage(ch, UNKNOWN_MEDIA_ID, byteArrayOf(0x08, 0x00))
            }
            return
        }
        when (ch) {
            profile.displayService -> onDisplay(m)
            profile.audioService -> onAudio(m)
            profile.inputService -> onInput(m)
            profile.microphoneService -> onMicrophone(m)
            profile.sensorService -> onSensor(m)
        }
    }

    private suspend fun onDisplay(m: RawMessage) {
        when (m.id) {
            MediaId.SETUP -> {
                MediaSetup.decode(m.body)
                if (!silent && faults.answerDisplaySetup) {
                    val accepted = if (profile.behavior.acceptsEveryFormat) profile.videoFormats().indices.toList() else listOf(0)
                    send(MediaConfig(MediaConfig.READY, profile.ackWindow, accepted), m.channel)
                }
            }

            MediaId.START -> {
                val start = MediaStart.decode(m.body)
                videoSessionId = start.sessionId
                changed { startedFormat = start.configIndex }
                if (!silent && faults.grantFocus) {
                    val delayMillis = profile.behavior.focusDelayMillis
                    if (delayMillis <= 0) {
                        focusGranted = true
                        send(VideoFocusNotification(VideoFocusNotification.PROJECTED), m.channel)
                    } else {
                        timers?.launch {
                            delay(delayMillis)
                            if (!silent && !focusGranted) setVideoFocus(true)
                        }
                    }
                }
            }

            MediaId.CODEC_CONFIG, MediaId.DATA -> {
                val isConfig = m.id == MediaId.CODEC_CONFIG
                val payload: ByteArray
                val ts: Long?
                if (isConfig) {
                    payload = CodecConfig.decode(m.body).payload.toByteArray()
                    ts = null
                } else {
                    val d = MediaData.decode(m.body)
                    payload = d.payload.toByteArray()
                    ts = d.timestampMicros
                }
                val units = Nal.split(payload)
                val types = units.map { it.type }
                val kind = when {
                    isConfig || Nal.SPS in types -> FrameKind.CONFIG
                    Nal.IDR in types -> FrameKind.KEYFRAME
                    Nal.SLICE in types -> FrameKind.DELTA
                    else -> FrameKind.OTHER
                }
                val now = clock.nowMillis()
                changed {
                    frames += VideoFrameRecord(
                        frames.size,
                        kind,
                        payload.size,
                        ts,
                        types,
                        Nal.userData(units).map { String(it, Charsets.UTF_8) },
                        now
                    )
                    if (kind != FrameKind.CONFIG && firstFrameAt == null) firstFrameAt = now
                }
                if (kind != FrameKind.CONFIG) enter(SimStage.STREAMING)
                if (!silent && acknowledging && (!isConfig || profile.behavior.ackCodecConfig)) {
                    send(MediaAck(profile.behavior.videoAckSessionId ?: videoSessionId, 1), m.channel)
                    changed { acksSent++ }
                }
            }

            else -> Unit
        }
    }

    private suspend fun onAudio(m: RawMessage) {
        when (m.id) {
            MediaId.SETUP -> if (!silent) {
                send(MediaConfig(MediaConfig.READY, profile.behavior.audioAckWindow ?: profile.ackWindow, listOf(0)), m.channel)
            }
            MediaId.START -> changed { audioStarted = true }
            MediaId.STOP -> changed { audioStarted = false }
            MediaId.DATA -> {
                val d = MediaData.decode(m.body)
                val first = synchronized(lock) { audioMessages == 0 }
                changed {
                    audioMessages++
                    audioBytes += d.payload.size
                }
                onSound?.invoke(d.payload.toByteArray())
                if (!silent && acknowledging) send(MediaAck(1, 1), m.channel)
                if (first && !silent && profile.behavior.unsolicitedNotifications) {
                    sendMessage(m.channel, MediaId.AUDIO_UNDERFLOW, byteArrayOf(0x08, 0x00))
                }
            }
        }
    }

    private suspend fun onInput(m: RawMessage) {
        if (m.id == InputId.KEY_BINDING_REQUEST) {
            val keys = KeyBindingRequest.decode(m.body).keycodes
            changed { boundKeys = keys }
            if (!silent && faults.answerKeyBinding) send(KeyBindingResponse(0), m.channel)
        }
    }

    private suspend fun onMicrophone(m: RawMessage) {
        when (m.id) {
            MediaId.MICROPHONE_REQUEST -> {
                val r = MicrophoneRequest.decode(m.body)
                changed {
                    micRequests += r.open
                    micOpen = r.open
                }
                if (r.open && !silent) send(MicrophoneResponse(0, profile.behavior.microphoneSessionId), m.channel)
            }

            MediaId.ACK -> {
                val ack = MediaAck.decode(m.body)
                changed {
                    micAcks++
                    if (ack.sessionId == (profile.behavior.microphoneSessionId ?: 0)) micAcksMatching++
                }
            }
        }
    }

    private suspend fun onSensor(m: RawMessage) {
        if (m.id == SensorId.START_REQUEST) {
            val r = SensorStartRequest.decode(m.body)
            changed { sensorRequests += r.sensorType }
            if (r.sensorType in faults.unansweredSensors) return
            val status = if (r.sensorType in faults.rejectSensors) -1 else 0
            if (!silent) send(SensorStartResponse(status), m.channel)
        }
    }

    // ------------------------------------------------------------------------------------------------------- script

    private fun micros(): Long = (clock.nowMillis() - startedAt) * 1_000

    /** One touch report in touchscreen units. */
    suspend fun touch(action: Int, actionIndex: Int, pointers: List<Pointer>) {
        send(InputReport(micros(), TouchEvent(pointers, actionIndex, action)), profile.inputService)
    }

    /** A tap at touchscreen units ([x], [y]): down, [holdMillis], up. */
    suspend fun tapTouch(x: Int, y: Int, holdMillis: Long = 50) {
        touch(TouchAction.DOWN, 0, listOf(Pointer(x, y, 0)))
        delay(holdMillis)
        touch(TouchAction.UP, 0, listOf(Pointer(x, y, 0)))
    }

    /** A tap at a frame pixel, converted to touchscreen units by this profile's convention. */
    suspend fun tapFrame(fx: Int, fy: Int, holdMillis: Long = 50) {
        val (x, y) = profile.frameToTouch(fx, fy)
        tapTouch(x, y, holdMillis)
    }

    /**
     * A multi-finger drag in touchscreen units: fingers go down one after another (DOWN, then POINTER_DOWN), move
     * together in [steps], and lift in reverse (POINTER_UP, then UP). Pointer ids stay constant.
     */
    suspend fun drag(from: List<Pair<Int, Int>>, to: List<Pair<Int, Int>>, steps: Int = 5, stepMillis: Long = 16) {
        require(from.size == to.size && from.isNotEmpty()) { "one end point per finger" }
        fun at(i: Int): List<Pointer> = from.indices.map { f ->
            val (x0, y0) = from[f]
            val (x1, y1) = to[f]
            Pointer(x0 + (x1 - x0) * i / steps, y0 + (y1 - y0) * i / steps, f)
        }
        for (f in from.indices) {
            touch(if (f == 0) TouchAction.DOWN else TouchAction.POINTER_DOWN, f, at(0).take(f + 1))
        }
        for (i in 1..steps) {
            delay(stepMillis)
            touch(TouchAction.MOVED, 0, at(i))
        }
        for (f in from.indices.reversed()) {
            touch(if (f == 0) TouchAction.UP else TouchAction.POINTER_UP, f, at(steps).take(f + 1))
        }
    }

    /**
     * A key press (down, [holdMillis], up), or only the down for a key in [HeadUnitBehavior.keysWithoutRelease] (then
     * [longPress] flags the down and nothing waits).
     */
    suspend fun key(keycode: Int, holdMillis: Long = 100, longPress: Boolean = false) {
        if (keycode in profile.behavior.keysWithoutRelease) return keyDownOnly(keycode, longPress)
        send(InputReport(micros(), keys = listOf(KeyEvent(keycode, true))), profile.inputService)
        delay(holdMillis)
        send(
            InputReport(micros(), keys = listOf(KeyEvent(keycode, false, longPress = longPress))),
            profile.inputService
        )
    }

    /** A key down with no up ever, as the car's Talk key arrived; [longPress] as a car that flags it long. */
    suspend fun keyDownOnly(keycode: Int, longPress: Boolean = false) {
        send(InputReport(micros(), keys = listOf(KeyEvent(keycode, true, longPress = longPress))), profile.inputService)
    }

    /** The knob turned by [steps] in one report: to the right, or to the left when negative. */
    suspend fun turn(steps: Int) {
        val report = InputReport(micros(), relative = listOf(RelativeEvent(KeyCode.ROTARY_CONTROLLER, steps)))
        send(report, profile.inputService)
    }

    suspend fun sendSensors(batch: SensorBatch) = send(batch, profile.sensorService)

    /**
     * Any message, as given: an id the phone does not know, a notification it did not ask for, a body that does not
     * parse. Encrypted once the handshake is done, as everything else.
     */
    suspend fun sendMessage(channel: Int, id: Int, body: ByteArray, control: Boolean = false) =
        sendRaw(RawMessage(channel, id, body, control))

    /** The car closes its sensor channel mid-session (for example its body controller restarts). */
    suspend fun closeSensorChannel() = send(EmptyMessage.CHANNEL_CLOSE, profile.sensorService, control = true)

    /** The car reports an error for one sensor. */
    suspend fun sendSensorError(sensorType: Int, errorType: Int = 1) =
        send(SensorError(sensorType, errorType), profile.sensorService)

    /** Plays a drive: each entry at its offset from now. */
    suspend fun replay(timeline: SensorTimeline) {
        var at = 0L
        for (e in timeline.entries) {
            delay(e.atMillis - at)
            at = e.atMillis
            sendSensors(e.batch)
        }
    }

    /**
     * Sends [pcm] as microphone data in [chunkBytes] pieces every [chunkMillis] while the phone has the microphone
     * open. Returns how many pieces were sent (0 if it was never open).
     */
    suspend fun injectMicrophone(pcm: ByteArray, chunkBytes: Int = 640, chunkMillis: Long = 20): Int {
        var sent = 0
        var pos = 0
        while (pos < pcm.size) {
            if (!record().microphoneOpen) break
            val end = minOf(pcm.size, pos + chunkBytes)
            send(MediaData(micros(), pcm.copyOfRange(pos, end).toBlob()), profile.microphoneService)
            sent++
            pos = end
            delay(chunkMillis)
            if (profile.behavior.microphoneMatchesAcks) {
                // A window of one: no further piece until this one is acknowledged under our number.
                val target = sent
                withTimeoutOrNull(MIC_ACK_WAIT_MILLIS) { awaitRecord { it.microphoneAcksMatching >= target } } ?: break
            }
        }
        return sent
    }

    /** Inject a car-side interruption independently of the phone releasing focus. */
    suspend fun interruptAudio() {
        send(AudioFocusNotification(AudioFocusNotification.LOSS, unsolicited = true), CONTROL_CHANNEL)
    }

    /** Grant or take away video focus (the car showing its own screen instead). */
    suspend fun setVideoFocus(granted: Boolean) {
        focusGranted = granted
        send(
            VideoFocusNotification(
                if (granted) VideoFocusNotification.PROJECTED else VideoFocusNotification.NATIVE,
                unsolicited = true
            ), profile.displayService
        )
    }

    fun stopAcknowledging() {
        acknowledging = false
    }

    fun resumeAcknowledging() {
        acknowledging = true
    }

    /** From now on ping answers are lost; everything else goes on. */
    fun stopAnsweringPings() {
        answeringPings = false
    }

    fun resumeAnsweringPings() {
        answeringPings = true
    }

    /** From now on, answer nothing (but keep reading). */
    fun goSilent() {
        silent = true
    }

    suspend fun sendLate(kind: LateMessage) {
        when (kind) {
            LateMessage.STALE_ACK -> send(MediaAck(videoSessionId + 1000, 1), profile.displayService)
            LateMessage.UNOPENED_CHANNEL -> send(MediaAck(1, 1), 99)
            LateMessage.DUPLICATE_AUTH -> send(AuthComplete(0), CONTROL_CHANNEL)
            LateMessage.DUPLICATE_KEY_BINDING -> send(KeyBindingResponse(0), profile.inputService)
        }
    }

    /** The car ends projection politely: goodbye with [reason]. */
    suspend fun shutdownPolitely(reason: Int = ByeByeRequest.USER_SELECTION) =
        send(ByeByeRequest(reason), CONTROL_CHANNEL)

    /** Cable pulled cleanly between frames. */
    fun unplug() {
        changed { if (ended == null) ended = "unplugged" }
        transport.close()
    }

    /** Writes a structurally wrong frame: a last fragment with no first, on the control channel. */
    suspend fun sendMalformedFrame() {
        transport.writeFrame(byteArrayOf(0, 0x02, 0, 3, 0, 0x0B, 0))
        changed { log += LogEntry(clock.nowMillis(), true, CONTROL_CHANNEL, -1, "MalformedFrame", 3) }
    }

    /** Writes the first half of a frame and then drops the connection. */
    suspend fun cutMidFrame() {
        val frame = Fragmenter.frames(
            PingRequest(micros()).on(CONTROL_CHANNEL),
            secure?.takeIf { it.isEstablished }?.let { s -> { p: ByteArray -> s.encrypt(p) } })
            .first().encode()
        changed { if (ended == null) ended = "cut mid-frame" }
        transport.writeFrame(frame.copyOfRange(0, frame.size / 2))
        transport.close()
    }

    companion object {
        /** How long a microphone that matches acknowledgements waits for one before it stops sending. */
        const val MIC_ACK_WAIT_MILLIS: Long = 1_000

        /** Ids no message of `:link` has, sent by [HeadUnitBehavior.unsolicitedNotifications]. */
        const val UNKNOWN_CONTROL_ID: Int = 0x0018
        const val UNKNOWN_MEDIA_ID: Int = 0x8009

        fun nameOf(channel: Int, id: Int): String {
            if (channel == CONTROL_CHANNEL) return CONTROL_NAMES[id] ?: "0x%04x".format(id)
            return when (id) {
                ControlId.CHANNEL_OPEN_REQUEST -> "ChannelOpenRequest"
                ControlId.CHANNEL_OPEN_RESPONSE -> "ChannelOpenResponse"
                ControlId.CHANNEL_CLOSE_NOTIFICATION -> "ChannelClose"
                else -> SERVICE_NAMES[id] ?: "0x%04x".format(id)
            }
        }

        private val CONTROL_NAMES = mapOf(
            ControlId.VERSION_REQUEST to "VersionRequest",
            ControlId.VERSION_RESPONSE to "VersionResponse",
            ControlId.ENCAPSULATED_SSL to "EncapsulatedSsl",
            ControlId.AUTH_COMPLETE to "AuthComplete",
            ControlId.SERVICE_DISCOVERY_REQUEST to "ServiceDiscoveryRequest",
            ControlId.SERVICE_DISCOVERY_RESPONSE to "ServiceDiscoveryResponse",
            ControlId.PING_REQUEST to "PingRequest",
            ControlId.PING_RESPONSE to "PingResponse",
            ControlId.NAV_FOCUS_REQUEST to "NavFocusRequest",
            ControlId.NAV_FOCUS_NOTIFICATION to "NavFocusNotification",
            ControlId.BYE_BYE_REQUEST to "ByeByeRequest",
            ControlId.BYE_BYE_RESPONSE to "ByeByeResponse",
            ControlId.VOICE_SESSION_NOTIFICATION to "VoiceSession",
            ControlId.AUDIO_FOCUS_REQUEST to "AudioFocusRequest",
            ControlId.AUDIO_FOCUS_NOTIFICATION to "AudioFocusNotification",
            ControlId.UNEXPECTED_MESSAGE to "UnexpectedMessage",
        )

        private val SERVICE_NAMES = mapOf(
            MediaId.DATA to "Data",
            MediaId.CODEC_CONFIG to "CodecConfig",
            MediaId.SETUP to "Setup",
            MediaId.START to "Start/InputReport",
            MediaId.STOP to "Stop/KeyBindingRequest",
            MediaId.CONFIG to "Config/KeyBindingResponse/SensorBatch",
            MediaId.ACK to "Ack",
            MediaId.MICROPHONE_REQUEST to "MicrophoneRequest",
            MediaId.MICROPHONE_RESPONSE to "MicrophoneResponse",
            MediaId.VIDEO_FOCUS_NOTIFICATION to "VideoFocusNotification",
            MediaId.AUDIO_UNDERFLOW to "AudioUnderflow",
        )
    }
}
