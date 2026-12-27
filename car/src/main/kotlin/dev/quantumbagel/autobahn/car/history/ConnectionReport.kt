// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.history

import dev.quantumbagel.autobahn.link.message.MediaSinkService
import dev.quantumbagel.autobahn.link.message.ServiceDescriptor
import dev.quantumbagel.autobahn.link.message.ServiceDiscoveryResponse
import dev.quantumbagel.autobahn.link.message.otherFieldNumbers
import dev.quantumbagel.autobahn.link.session.TlsOffer
import dev.quantumbagel.autobahn.link.session.TracedMessage
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * The text a person copies or shares about their connections. It is put together only from [ConnectionRecord]'s typed
 * fields, line by line below, so what is not written here cannot get out: no names, addresses, serial numbers, network
 * data, certificate contents, places or app content. The one text of the car's, its make, model and year, needs
 * `includeCar`. English on purpose: it is for whoever helps, and matches the code.
 */
object ConnectionReport {
    private val TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

    fun text(
        records: List<ConnectionRecord>, includeCar: Boolean, appVersion: String, androidApi: Int,
        zone: ZoneId = ZoneId.systemDefault(),
    ): String = lines(records, includeCar, appVersion, androidApi, zone).joinToString("\n", postfix = "\n")

    fun lines(
        records: List<ConnectionRecord>, includeCar: Boolean, appVersion: String, androidApi: Int,
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<String> = buildList {
        add("Autobahn connection report")
        add("App ${appVersion.filter { it.isLetterOrDigit() || it in ".-+" }}, Android API $androidApi")
        addAll(attempts(records, includeCar, zone))
    }

    /** Only the attempts, for a report that says more than this one. */
    fun attempts(records: List<ConnectionRecord>, includeCar: Boolean, zone: ZoneId = ZoneId.systemDefault()): List<String> = buildList {
        records.forEachIndexed { i, r ->
            add("")
            attempt(i + 1, r, includeCar, zone)
        }
    }

    private fun MutableList<String>.attempt(n: Int, r: ConnectionRecord, includeCar: Boolean, zone: ZoneId) {
        val again = if (r.reconnect > 0) ", reconnect ${r.reconnect}" else ""
        add("#$n ${TIME.format(Instant.ofEpochMilli(r.startedAt).atZone(zone))}, ${r.transport}$again")
        val code = r.code?.let { "${it.code} ${it.name}" } ?: "no session"
        add("Ended: $code at ${r.reached} after ${r.durationMs} ms")
        r.cause?.let { add("Cause: $it") }
        r.pictureProblem?.let { add("Picture problem: $it") }
        r.wirelessProblem?.let { add("Wireless problem: $it") }
        r.certificate?.let { add("Certificate: $it" + if (r.selfMade) ", made on this phone" else "") }
        if (includeCar) r.car?.let { add("Car: ${it.text}") }
        if (r.setup.isNotEmpty()) add("Wireless setup, ms: " + r.setup.joinToString { (k, ms) -> "$k $ms" })
        if (r.marks.isNotEmpty()) add("Timings, ms: " + r.marks.joinToString { (k, ms) -> "$k $ms" })
        r.version?.let { add("Version asked for: ${it.first}.${it.second}") }
        r.tlsOffer?.let { add(tls(it)) }
        r.picture?.let { add(picture(it)) }
        if (r.load.isNotEmpty()) add("Held back, ms: " + r.load.joinToString { load(it) })
        r.services?.let { services(it) }
        if (r.firstMessages.isNotEmpty()) {
            add("Messages (ms from session start, < from car, channel, id, bytes):")
            r.firstMessages.forEach { add(message(it)) }
            if (r.messagesBetween > 0) add("  ${r.messagesBetween} more")
            r.lastMessages.forEach { add(message(it)) }
        }
    }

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
