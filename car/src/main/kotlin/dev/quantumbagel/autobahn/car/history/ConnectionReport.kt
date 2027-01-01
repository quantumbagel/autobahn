// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.history

import dev.quantumbagel.autobahn.car.service.ProjectionState
import dev.quantumbagel.autobahn.link.message.MediaSinkService
import dev.quantumbagel.autobahn.link.message.ServiceDescriptor
import dev.quantumbagel.autobahn.link.message.ServiceDiscoveryResponse
import dev.quantumbagel.autobahn.link.message.otherFieldNumbers
import dev.quantumbagel.autobahn.link.session.MicrophoneUse
import dev.quantumbagel.autobahn.link.session.TlsOffer
import dev.quantumbagel.autobahn.link.session.TracedMessage
import dev.quantumbagel.autobahn.link.timeline.Mark
import java.time.Instant
import java.time.LocalDate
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

    /**
     * Everything about each attempt that failed and about the last one that had a picture, or else about the last one, as they come.
     * What an earlier block already has, such as the same list of services, is only referred to. Newest first, older ones are left
     * out once it is [most] characters long: GitHub takes 65,536 in one report.
     */
    fun details(records: List<ConnectionRecord>, zone: ZoneId = ZoneId.systemDefault(), most: Int = MOST_CHARACTERS): List<String> {
        val worked = records.firstOrNull { it.hadPicture }
        val chosen = records.filter { !it.expectedEnd || it === worked }.ifEmpty { records.take(1) }
        val lines = ArrayList<String>()
        val said = HashMap<Any, String>()
        var length = 0
        for ((i, r) in chosen.withIndex()) {
            val block = details(r, zone, said)
            length += block.sumOf { it.length + 1 }
            if (i > 0 && length > most) {
                lines += "${chosen.size - i} older ones are left out here."
                break
            }
            if (i > 0) lines += ""
            lines += block
        }
        return lines
    }

    /** [said]: what was written out before, with the time of the attempt it stands at. */
    private fun details(r: ConnectionRecord, zone: ZoneId, said: MutableMap<Any, String>): List<String> = buildList {
        val time = at(r, zone)
        fun once(what: Any, name: String, full: () -> List<String>) {
            val before = said.putIfAbsent(what, time)
            if (before == null) addAll(full()) else add("$name: as at $before")
        }
        add("Details of $time, ${if (r.expectedEnd) "which worked" else "which failed"}:")
        r.cause?.let { add("Cause: $it") }
        r.certificate?.let { c ->
            val days = r.certificateDays?.let { ", valid ${LocalDate.ofEpochDay(it.from)} to ${LocalDate.ofEpochDay(it.until)}" }.orEmpty()
            add("Certificate: $c$days" + if (r.selfMade) ", made on this phone" else "")
        }
        if (r.cable.isNotEmpty()) add("Cable: " + r.cable.joinToString())
        r.otherApps.filter(PACKAGE::matches).takeIf { it.isNotEmpty() }?.let { add("Apps that may have taken the cable: " + it.joinToString()) }
        if (r.setup.isNotEmpty()) add("Wireless setup, ms: " + r.setup.joinToString { (k, ms) -> "$k $ms" })
        if (r.marks.isNotEmpty()) add("Timings, ms: " + r.marks.joinToString { (k, ms) -> "$k $ms" })
        r.version?.let { v ->
            add("Version asked for: ${v.first}.${v.second}" + (r.answered?.takeIf { it != v }?.let { ", answered with ${it.first}.${it.second}" }.orEmpty()))
        }
        r.tlsOffer?.let { once(it, "TLS offer") { listOf(tls(it)) } }
        r.picture?.let { p ->
            add(picture(p))
            if (r.marks.none { it.first == Mark.DISPLAY_READY }) add("The car never switched its screen to us")
        }
        if (r.touches != null) add("Touches: ${r.touches}, keys and knob: ${r.keyPresses ?: 0}")
        r.microphone?.takeIf { it.asked > 0 }?.let { add(microphone(it)) }
        if (r.load.isNotEmpty()) add("Held back, ms: " + r.load.joinToString { load(it) })
        r.services?.let { once(it, "Services") { buildList { services(it) } } }
        if (r.firstMessages.isNotEmpty()) {
            add("Messages (ms from session start, < from car, channel, id, bytes):")
            r.firstMessages.forEach { add(message(it)) }
            if (r.messagesBetween > 0) add("  ${r.messagesBetween} more")
            r.lastMessages.forEach { add(message(it)) }
        }
    }

    private fun microphone(m: MicrophoneUse): String =
        "Microphone: asked ${m.asked}, opened ${m.opened}, pieces of sound ${m.pieces}" + (m.refusal?.let { ", last refusal $it" }.orEmpty())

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

    private val PACKAGE = Regex("[A-Za-z]\\w*(\\.[A-Za-z]\\w*){1,12}")
    private const val MOST_CHARACTERS = 40_000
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

    private fun MutableList<String>.services(list: ServiceDiscoveryResponse) {
        add("Services: ${list.services.size}, unreadable ${list.skippedServices}")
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
