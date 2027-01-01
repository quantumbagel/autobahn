// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.history

import dev.quantumbagel.autobahn.car.identity.VaultMetadata
import dev.quantumbagel.autobahn.car.output.LoadReason
import dev.quantumbagel.autobahn.car.output.LoadStep
import dev.quantumbagel.autobahn.car.output.OutputProblem
import dev.quantumbagel.autobahn.car.service.IdentityAtStart
import dev.quantumbagel.autobahn.car.usb.PermissionOutcome
import dev.quantumbagel.autobahn.car.usb.UsbObservation
import dev.quantumbagel.autobahn.car.wireless.WirelessProblem
import dev.quantumbagel.autobahn.car.wireless.WirelessStage
import dev.quantumbagel.autobahn.link.message.ServiceDiscoveryResponse
import dev.quantumbagel.autobahn.link.session.MicrophoneUse
import dev.quantumbagel.autobahn.link.session.TlsOffer
import dev.quantumbagel.autobahn.link.session.TracedMessage
import dev.quantumbagel.autobahn.link.state.Cause
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import dev.quantumbagel.autobahn.link.state.SessionStage
import dev.quantumbagel.autobahn.link.timeline.Mark
import dev.quantumbagel.autobahn.link.wire.Fields
import dev.quantumbagel.autobahn.link.wire.ProtoWriter

enum class Transport { USB, WIRELESS }

/** The furthest step of one attempt, from looking for a car to its picture. */
enum class Reached {
    LOOKING, PERMISSION, BLUETOOTH, WIRELESS_DETAILS, WIFI, WIFI_CONNECTION, OPENING,
    VERSION, ENCRYPTION, CERTIFICATE, SERVICES, CHANNELS, DISPLAY, PICTURE;

    companion object {
        fun of(stage: SessionStage): Reached = when (stage) {
            SessionStage.AWAITING_VERSION -> VERSION
            SessionStage.HANDSHAKE -> ENCRYPTION
            SessionStage.AUTH -> CERTIFICATE
            SessionStage.DISCOVERY -> SERVICES
            SessionStage.CHANNELS -> CHANNELS
            SessionStage.DISPLAY -> DISPLAY
            SessionStage.STREAMING -> PICTURE
        }

        fun of(stage: WirelessStage): Reached = when (stage) {
            WirelessStage.IDLE -> LOOKING
            WirelessStage.BLUETOOTH -> BLUETOOTH
            WirelessStage.NEGOTIATING -> WIRELESS_DETAILS
            WirelessStage.WIFI -> WIFI
            WirelessStage.TCP -> WIFI_CONNECTION
            WirelessStage.SESSION -> OPENING
        }
    }
}

/** The picture one session agreed on and what became of it. */
data class PictureFacts(
    val width: Int, val height: Int, val fps: Int, val widthMargin: Int, val heightMargin: Int, val dpi: Int,
    val sent: Long, val confirmed: Long, val gaps: Int,
    /** The codec's name, letters, digits and `._-` only. */
    val encoder: String? = null,
    val encoderRestarts: Int = 0,
    /** The least the encoder was asked for, in kbit/s; 0 when that was not kept. */
    val lowestKbps: Int = 0,
)

/** One step down or up for heat or memory, [atMs] from the start, and what was held back from then on. */
data class LoadFact(val atMs: Long, val reason: LoadReason, val step: LoadStep, val memoryLow: Boolean)

/** What the phone saw of the cable, one word for each thing Android told us. */
enum class CableStep {
    /** Android opened Autobahn for a car that was plugged in. Without this another app may have got it. */
    HANDED_OVER,
    HANDED_OVER_WITHOUT_CAR,
    LOOKED_FOUND_CAR, LOOKED_FOUND_OTHER_DEVICE, LOOKED_FOUND_NOTHING,
    ASKED, ALLOWED, DENIED, NOT_ANSWERED, NOT_ASKED,
    OPENED, NOT_OPENED, NEEDS_NEW_PLUG_IN,
    UNPLUGGED, RECONNECTS_TOO_OFTEN, SECOND_ATTACH;

    companion object {
        fun of(o: UsbObservation): CableStep? = when (o) {
            is UsbObservation.AttachIntent -> if (o.facts == null) HANDED_OVER_WITHOUT_CAR else HANDED_OVER
            is UsbObservation.Scan ->
                if (o.found.any { it.matches }) LOOKED_FOUND_CAR else if (o.found.isEmpty()) LOOKED_FOUND_NOTHING else LOOKED_FOUND_OTHER_DEVICE
            UsbObservation.PermissionRequested -> ASKED
            is UsbObservation.PermissionAnswered -> when (o.outcome) {
                PermissionOutcome.GRANTED -> ALLOWED
                PermissionOutcome.DENIED -> DENIED
                PermissionOutcome.TIMED_OUT -> NOT_ANSWERED
                PermissionOutcome.REQUEST_FAILED -> NOT_ASKED
                // The unplugging has its own word, and a Stop is how the attempt ended.
                PermissionOutcome.DETACHED, PermissionOutcome.ABANDONED -> null
            }
            is UsbObservation.OpenResult -> if (o.opened) OPENED else if (o.reuseRefused) NEEDS_NEW_PLUG_IN else NOT_OPENED
            UsbObservation.DetachBroadcast -> UNPLUGGED
            UsbObservation.AttachThrottled -> RECONNECTS_TOO_OFTEN
            is UsbObservation.AttachIgnored -> SECOND_ATTACH
        }
    }
}

/** The first and the last day a certificate is good for, counted from 1970. */
data class CertificateDays(val from: Long, val until: Long) {
    companion object {
        private const val DAY_SECONDS = 86_400L
        internal fun of(m: VaultMetadata): CertificateDays =
            CertificateDays(Math.floorDiv(m.notBefore.epochSecond, DAY_SECONDS), Math.floorDiv(m.notAfter.epochSecond, DAY_SECONDS))
    }
}

/** What the car calls itself and its head unit, in its own words. Never the name somebody gave it, or anything that tells it from another of its kind. */
data class CarName(val make: String?, val model: String?, val year: String?, val headUnit: String? = null) {
    override fun toString(): String = "CarName(redacted)"
}

/**
 * One attempt to connect, successful or not. Every field but [car] is a number, a fixed word of Autobahn's or of the
 * protocol, a codec name or the package name of an app: no text of the car's, the phone's network's or an exception's can be put in here.
 */
data class ConnectionRecord(
    /** Wall-clock time of the start, ms since 1970. */
    val startedAt: Long,
    val transport: Transport,
    val reached: Reached,
    val durationMs: Long,
    /** 0, or which reconnect after a drop this was. */
    val reconnect: Int = 0,
    /** Null when a wireless setup failed before there was anything the codes speak about. */
    val code: DiagnosisCode? = null,
    val cause: Cause? = null,
    val pictureProblem: OutputProblem.Kind? = null,
    val wirelessProblem: WirelessProblem? = null,
    val certificate: IdentityAtStart? = null,
    /** The certificate was made on this phone. */
    val selfMade: Boolean = false,
    /** Milliseconds from the start. */
    val setup: List<Pair<WirelessStage, Long>> = emptyList(),
    val marks: List<Pair<Mark, Long>> = emptyList(),
    val version: Pair<Int, Int>? = null,
    val tlsOffer: TlsOffer? = null,
    /** [ServiceDiscoveryResponse.shape], never the list as the car sent it. */
    val services: ServiceDiscoveryResponse? = null,
    val picture: PictureFacts? = null,
    val firstMessages: List<TracedMessage> = emptyList(),
    val messagesBetween: Long = 0,
    val lastMessages: List<TracedMessage> = emptyList(),
    val car: CarName? = null,
    val load: List<LoadFact> = emptyList(),
    val certificateDays: CertificateDays? = null,
    /** The latest things Android said about the cable, oldest first. */
    val cable: List<CableStep> = emptyList(),
    /** Packages of the apps that may take a car's cable too, when this attempt never got it. Android doesn't say which one did. */
    val otherApps: List<String> = emptyList(),
    /** The version this phone answered with; [version] is what the car asked for. */
    val answered: Pair<Int, Int>? = null,
    val microphone: MicrophoneUse? = null,
    /** How often a finger went down on the car's screen, and a key or the knob was used. Null without a session, and in old records. */
    val touches: Int? = null,
    val keyPresses: Int? = null,
) {
    /**
     * Not a failure: a picture had come before the person or the car ended it or the cable was pulled, or it was stopped before the
     * car was reached at all. A car that hangs up earlier, or stays black until somebody gives up, is one.
     */
    val expectedEnd: Boolean
        get() = code?.failure == false && pictureProblem == null && wirelessProblem == null && (hadPicture || reached < Reached.VERSION)

    /** The car confirmed a picture. [PictureFacts.confirmed] can count what comes before the first one. */
    val hadPicture: Boolean get() = marks.any { it.first == Mark.FIRST_FRAME_ACKNOWLEDGED }

    internal fun encode(): ByteArray = ProtoWriter.encode {
        varint(1, startedAt)
        string(2, transport.name)
        string(3, reached.name)
        varint(4, durationMs)
        int32(5, reconnect)
        code?.let { string(6, it.name) }
        cause?.let { c ->
            message(7) {
                string(1, c.what.name)
                c.first?.let { sint32(2, it) }
                c.second?.let { sint32(3, it) }
            }
        }
        pictureProblem?.let { string(8, it.name) }
        wirelessProblem?.let { string(9, it.name) }
        certificate?.let { string(10, it.name) }
        setup.forEach { (k, ms) -> message(11) { string(1, k.name); varint(2, ms) } }
        marks.forEach { (k, ms) -> message(12) { string(1, k.name); varint(2, ms) } }
        version?.let { v -> message(13) { int32(1, v.first); int32(2, v.second) } }
        tlsOffer?.let { t ->
            message(14) {
                int32(1, t.version)
                t.cipherSuites.forEach { int32(2, it) }
                t.extensions.forEach { int32(3, it) }
                t.signatureAlgorithms.forEach { int32(4, it) }
            }
        }
        services?.let { bytes(15, it.encode()); int32(16, it.skippedServices) }
        picture?.let { p ->
            message(17) {
                listOf(p.width, p.height, p.fps, p.widthMargin, p.heightMargin, p.dpi).forEachIndexed { i, v -> int32(i + 1, v) }
                varint(7, p.sent)
                varint(8, p.confirmed)
                int32(9, p.gaps)
                p.encoder?.let { string(10, it) }
                int32(11, p.encoderRestarts)
                int32(12, p.lowestKbps)
            }
        }
        firstMessages.forEach { m -> message(18) { message(m) } }
        varint(19, messagesBetween)
        lastMessages.forEach { m -> message(20) { message(m) } }
        bool(22, selfMade)
        load.forEach { l ->
            message(23) {
                varint(1, l.atMs)
                string(2, l.reason.name)
                string(3, l.step.name)
                bool(4, l.memoryLow)
            }
        }
        certificateDays?.let { d -> message(24) { varint(1, d.from); varint(2, d.until) } }
        cable.forEach { string(25, it.name) }
        otherApps.forEach { string(26, it) }
        answered?.let { v -> message(27) { int32(1, v.first); int32(2, v.second) } }
        microphone?.let { m ->
            message(28) {
                int32(1, m.asked)
                int32(2, m.opened)
                m.refusal?.let { sint32(3, it) }
                varint(4, m.pieces)
            }
        }
        touches?.let { int32(29, it) }
        keyPresses?.let { int32(30, it) }
        car?.let { c ->
            message(21) {
                c.make?.let { string(1, it) }
                c.model?.let { string(2, it) }
                c.year?.let { string(3, it) }
                c.headUnit?.let { string(4, it) }
            }
        }
    }

    companion object {
        private fun ProtoWriter.message(m: TracedMessage) {
            varint(1, m.atMs)
            bool(2, m.sent)
            int32(3, m.channel)
            int32(4, m.id)
            int32(5, m.bytes)
        }

        private fun traced(b: ByteArray): TracedMessage = Fields(b).let {
            TracedMessage(it.long(1) ?: 0, it.bool(2) ?: false, it.int(3) ?: 0, it.int(4) ?: 0, it.int(5) ?: 0)
        }

        private inline fun <reified E : Enum<E>> named(name: String?): E? = enumValues<E>().firstOrNull { it.name == name }

        private inline fun <reified E : Enum<E>> timed(f: Fields, field: Int): List<Pair<E, Long>> =
            f.messages(field) { b -> Fields(b).let { t -> named<E>(t.string(1))?.to(t.long(2) ?: 0L) } }.filterNotNull()

        /** Null for a record this version cannot place; a word it does not know is left out. */
        internal fun decode(bytes: ByteArray): ConnectionRecord? {
            val f = Fields(bytes)
            return ConnectionRecord(
                startedAt = f.long(1) ?: return null,
                transport = named<Transport>(f.string(2)) ?: return null,
                reached = named<Reached>(f.string(3)) ?: return null,
                durationMs = f.long(4) ?: 0,
                reconnect = f.int(5) ?: 0,
                code = named<DiagnosisCode>(f.string(6)),
                cause = f.message(7) { b ->
                    Fields(b).let { c -> named<Cause.What>(c.string(1))?.let { Cause(it, c.sint32(2), c.sint32(3)) } }
                },
                pictureProblem = named<OutputProblem.Kind>(f.string(8)),
                wirelessProblem = named<WirelessProblem>(f.string(9)),
                certificate = named<IdentityAtStart>(f.string(10)),
                selfMade = f.bool(22) ?: false,
                setup = timed(f, 11),
                marks = timed(f, 12),
                version = f.message(13) { b -> Fields(b).let { (it.int(1) ?: 0) to (it.int(2) ?: 0) } },
                tlsOffer = f.message(14) { b ->
                    Fields(b).let { TlsOffer(it.int(1) ?: 0, it.repeatedInts(2), it.repeatedInts(3), it.repeatedInts(4)) }
                },
                services = f.message(15) { ServiceDiscoveryResponse.decode(it).copy(skippedServices = f.int(16) ?: 0) },
                picture = f.message(17) { b ->
                    Fields(b).let {
                        PictureFacts(
                            it.int(1) ?: 0, it.int(2) ?: 0, it.int(3) ?: 0, it.int(4) ?: 0, it.int(5) ?: 0, it.int(6) ?: 0,
                            it.long(7) ?: 0, it.long(8) ?: 0, it.int(9) ?: 0, it.string(10), it.int(11) ?: 0, it.int(12) ?: 0,
                        )
                    }
                },
                firstMessages = f.messages(18, ::traced),
                messagesBetween = f.long(19) ?: 0,
                lastMessages = f.messages(20, ::traced),
                car = f.message(21) { b -> Fields(b).let { CarName(it.string(1), it.string(2), it.string(3), it.string(4)) } },
                load = f.messages(23) { b ->
                    Fields(b).let { l ->
                        val reason = named<LoadReason>(l.string(2)) ?: return@let null
                        val step = named<LoadStep>(l.string(3)) ?: return@let null
                        LoadFact(l.long(1) ?: 0, reason, step, l.bool(4) ?: false)
                    }
                }.filterNotNull(),
                certificateDays = f.message(24) { b -> Fields(b).let { CertificateDays(it.long(1) ?: 0, it.long(2) ?: 0) } },
                cable = f.messages(25) { named<CableStep>(it.decodeToString()) }.filterNotNull(),
                otherApps = f.messages(26) { it.decodeToString() },
                answered = f.message(27) { b -> Fields(b).let { (it.int(1) ?: 0) to (it.int(2) ?: 0) } },
                microphone = f.message(28) { b ->
                    Fields(b).let { MicrophoneUse(it.int(1) ?: 0, it.int(2) ?: 0, it.sint32(3), it.long(4) ?: 0) }
                },
                touches = f.int(29),
                keyPresses = f.int(30),
            )
        }
    }
}
