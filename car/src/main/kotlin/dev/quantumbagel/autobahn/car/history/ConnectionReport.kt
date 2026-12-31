// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.history

import dev.quantumbagel.autobahn.car.service.ProjectionState
import dev.quantumbagel.autobahn.link.message.MediaSinkService
import dev.quantumbagel.autobahn.link.message.ServiceDescriptor
import dev.quantumbagel.autobahn.link.message.ServiceDiscoveryResponse
import dev.quantumbagel.autobahn.link.message.otherFieldNumbers
import dev.quantumbagel.autobahn.link.session.TlsOffer
import dev.quantumbagel.autobahn.link.session.TracedMessage
import dev.quantumbagel.autobahn.link.timeline.Mark
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * What the report a person shares says about their cars and connections. It is put together only from [ConnectionRecord]'s typed
 * fields, line by line below, so what is not written here cannot get out: no names, addresses, serial numbers, network
 * data, certificate contents, places or app content. The one text of the car's is what it calls itself and its head unit, and of that
 * only [words]. English on purpose: it is for whoever helps, and matches the code.
 */
object ConnectionReport {
    private val TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

    /** One line for each car and way to connect: what a list of the cars that were tried needs. A car says its name only after it took the certificate. */
    fun cars(records: List<ConnectionRecord>): List<String> =
        records.groupBy { name(it.car) to it.transport }.map { (car, tries) ->
            val error = tries.firstOrNull { !it.expectedEnd }?.let { ", last error ${end(it)}" }.orEmpty()
            "${car.first ?: UNNAMED}, ${way(car.second)}: ${came(tries.any { it.hadPicture })}$error"
        }

    /** The car that is connected at this moment, which has no record yet. Null when there is none. */
    fun now(state: ProjectionState, wireless: Boolean): String? {
        if (!state.link.isLive) return null
        val car = name(state.carIdentity?.let(AttemptRecorder::nameOf)) ?: UNNAMED
        val picture = state.timeline.any { (mark, _) -> mark == Mark.FIRST_FRAME_ACKNOWLEDGED }
        return "$car, ${way(if (wireless) Transport.WIRELESS else Transport.USB)}: ${came(picture)}, ${state.phase}"
    }

    /** One line for each attempt, as they come. */
    fun attempts(records: List<ConnectionRecord>, zone: ZoneId = ZoneId.systemDefault()): List<String> = records.map { r ->
        val again = if (r.reconnect > 0) ", reconnect ${r.reconnect}" else ""
        "${at(r, zone)} ${way(r.transport)}$again: ${came(r.hadPicture)}, ended by ${end(r)} at ${r.reached} after ${r.durationMs} ms"
    }

    /** Everything about the attempt that says the most: the last one that failed, else the last. */
    fun details(records: List<ConnectionRecord>, zone: ZoneId = ZoneId.systemDefault()): List<String> = buildList {
        val r = records.firstOrNull { !it.expectedEnd } ?: records.firstOrNull() ?: return@buildList
        add("Details of ${at(r, zone)}:")
        r.cause?.let { add("Cause: $it") }
        r.certificate?.let { add("Certificate: $it" + if (r.selfMade) ", made on this phone" else "") }
        if (r.setup.isNotEmpty()) add("Wireless setup, ms: " + r.setup.joinToString { (k, ms) -> "$k $ms" })
        if (r.marks.isNotEmpty()) add("Timings, ms: " + r.marks.joinToString { (k, ms) -> "$k $ms" })
        r.version?.let { add("Version asked for: ${it.first}.${it.second}") }
        r.tlsOffer?.let { add(tls(it)) }
        r.picture?.let { add(picture(it)) }
        if (r.load.isNotEmpty()) add("Held back, ms: " + r.load.joinToString { load(it) })
        // One that failed early never heard what the car offers. Another may have.
        (listOf(r) + records).firstOrNull { it.services != null }?.let { heard ->
            services(heard.services!!, if (heard == r) "" else " of ${at(heard, zone)}")
        }
        if (r.firstMessages.isNotEmpty()) {
            add("Messages (ms from session start, < from car, channel, id, bytes):")
            r.firstMessages.forEach { add(message(it)) }
            if (r.messagesBetween > 0) add("  ${r.messagesBetween} more")
            r.lastMessages.forEach { add(message(it)) }
        }
    }

    private fun at(r: ConnectionRecord, zone: ZoneId) = TIME.format(Instant.ofEpochMilli(r.startedAt).atZone(zone))

    private fun way(t: Transport) = if (t == Transport.USB) "cable" else "wireless"

    private fun came(picture: Boolean) = if (picture) "picture" else "no picture"

    private fun end(r: ConnectionRecord): String =
        listOfNotNull(r.code?.let { "${it.code} ${it.name}" }, r.pictureProblem, r.wirelessProblem).joinToString(" ").ifEmpty { "no session" }

    private fun name(car: CarName?): String? {
        val vehicle = words(listOfNotNull(car?.make, car?.model, car?.year))
        val headUnit = words(listOfNotNull(car?.headUnit))
        return listOfNotNull(vehicle, headUnit?.let { "head unit $it" }).joinToString(", ").ifEmpty { null }
    }

    /**
     * A car can put anything into its names. A word that could be the number of this one car, an address or somebody's mail is left out: one with a
     * colon or an at sign, with six digits or more, or with twelve or more letters and digits mixed (a VIN has 17, a Bluetooth address 12).
     */
    private fun words(said: List<String>): String? = said.flatMap { it.split(SPACE) }.filter { w ->
        WORD.matches(w) && w.count(Char::isDigit) < MANY_DIGITS && !(w.count(Char::isLetterOrDigit) >= MIXED && w.any(Char::isDigit))
    }.joinToString(" ").ifEmpty { null }

    private const val UNNAMED = "Car that didn't say its name"
    private val SPACE = Regex("\\s+")
    private val WORD = Regex("[\\p{L}\\p{N}.,'&+/()_-]{1,32}")
    private const val MANY_DIGITS = 6
    private const val MIXED = 12

    private fun picture(p: PictureFacts): String =
        "Picture: ${p.width}x${p.height} at ${p.fps}, margins ${p.widthMargin}x${p.heightMargin}, ${p.dpi} dpi, " +
                "sent ${p.sent}, confirmed ${p.confirmed}, gaps ${p.gaps}, encoder ${p.encoder ?: "none"}, restarts ${p.encoderRestarts}" +
                if (p.lowestKbps > 0) ", lowest bitrate ${p.lowestKbps} kbit/s" else ""

    private fun load(l: LoadFact): String =
        "${l.step}${if (l.memoryLow) " and memory low" else ""} (${l.reason.name.lowercase()}) ${l.atMs}"

    private fun hex(values: List<Int>): String = values.joinToString(" ") { "%04x".format(it) }.ifEmpty { "none" }

    private fun tls(t: TlsOffer): String =
        "TLS offer: version %04x, suites %s, extensions %s, signatures %s".format(
            t.version, hex(t.cipherSuites), t.extensions.joinToString(" ").ifEmpty { "none" }, hex(t.signatureAlgorithms),
        )

    private fun message(m: TracedMessage): String =
        "  ${m.atMs} ${if (m.sent) ">" else "<"} ${m.channel} %04x ${m.bytes}".format(m.id)

    private fun MutableList<String>.services(list: ServiceDiscoveryResponse, of: String) {
        add("Services$of: ${list.services.size}, unreadable ${list.skippedServices}")
        list.services.forEach { add("  ${it.id}: ${service(it)}") }
        list.driverPosition?.let { add("Driver position: $it") }
    }

    private fun service(s: ServiceDescriptor): String = buildList {
        s.sensorSource?.let { add("sensors ${it.sensorTypes.joinToString(" ")}") }
        s.mediaSink?.let { add(sink(it)) }
        s.inputSource?.let { i ->
            val touch = i.touchscreens.joinToString(" ") { t -> "${t.width}x${t.height}" + (t.type?.let { " type $it" } ?: "") }
            add("input, touch ${touch.ifEmpty { "none" }}, keys ${i.keycodes.joinToString(" ").ifEmpty { "none" }}")
        }
        s.mediaSource?.let { m ->
            add("microphone codec ${m.codecType}" + (m.audioConfig?.let { " ${it.sampleRate}/${it.bitsPerSample}/${it.channels}" } ?: ""))
        }
        s.otherFieldNumbers.takeIf { it.isNotEmpty() }?.let { add("other fields ${it.joinToString(" ")}") }
    }.joinToString("; ").ifEmpty { "empty" }

    private fun sink(m: MediaSinkService): String = buildList {
        add("sink codec ${m.codecType}")
        m.audioStreamType?.let { add("stream $it") }
        m.displayId?.let { add("display id $it") }
        m.displayType?.let { add("display type $it") }
        m.audioConfigs.forEach { add("PCM ${it.sampleRate}/${it.bitsPerSample}/${it.channels}") }
        m.videoConfigs.forEach { v ->
            val size = v.size?.let { "${it.first}x${it.second}" } ?: "size ${v.resolution}"
            add("video $size rate ${v.frameRate} margins ${v.widthMargin}x${v.heightMargin} ${v.density} dpi" + (v.codec?.let { " codec $it" } ?: ""))
        }
    }.joinToString(", ")
}
