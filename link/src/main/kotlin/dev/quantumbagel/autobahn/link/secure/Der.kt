// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.secure

import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** The handful of DER encodings (ITU-T X.690) a certificate needs, written for Autobahn; it encodes and never parses. */
object Der {
    val NULL: ByteArray get() = byteArrayOf(0x05, 0x00)
    val TRUE: ByteArray get() = byteArrayOf(0x01, 0x01, 0xFF.toByte())

    fun tlv(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(tag)
        val n = content.size
        when {
            n < 0x80 -> out.write(n)
            n < 0x100 -> {
                out.write(0x81); out.write(n)
            }

            n < 0x10000 -> {
                out.write(0x82); out.write(n ushr 8); out.write(n and 0xFF)
            }

            else -> {
                out.write(0x83); out.write(n ushr 16); out.write((n ushr 8) and 0xFF); out.write(n and 0xFF)
            }
        }
        out.write(content)
        return out.toByteArray()
    }

    private fun concat(parts: Array<out ByteArray>): ByteArray =
        ByteArrayOutputStream().also { o -> parts.forEach(o::write) }.toByteArray()

    fun seq(vararg parts: ByteArray): ByteArray = tlv(0x30, concat(parts))
    fun set(vararg parts: ByteArray): ByteArray = tlv(0x31, concat(parts))
    fun integer(v: BigInteger): ByteArray = tlv(0x02, v.toByteArray())
    fun utf8(s: String): ByteArray = tlv(0x0C, s.toByteArray(Charsets.UTF_8))
    fun octetString(bytes: ByteArray): ByteArray = tlv(0x04, bytes)

    /** [bytes] with the last [unused] bits not part of the value. */
    fun bitString(bytes: ByteArray, unused: Int = 0): ByteArray = tlv(0x03, byteArrayOf(unused.toByte()) + bytes)
    fun explicit(n: Int, inner: ByteArray): ByteArray = tlv(0xA0 or n, inner)

    fun oid(dotted: String): ByteArray {
        val arcs = dotted.split('.').map { it.toLong() }
        val out = ByteArrayOutputStream()
        out.write((arcs[0] * 40 + arcs[1]).toInt())
        for (arc in arcs.drop(2)) {
            val groups = ArrayList<Int>()
            var v = arc
            do {
                groups += (v and 0x7F).toInt()
                v = v ushr 7
            } while (v > 0)
            for (i in groups.indices.reversed()) out.write(groups[i] or if (i > 0) 0x80 else 0)
        }
        return tlv(0x06, out.toByteArray())
    }

    private val UTC = DateTimeFormatter.ofPattern("yyMMddHHmmss'Z'").withZone(ZoneOffset.UTC)
    private val GENERALIZED = DateTimeFormatter.ofPattern("yyyyMMddHHmmss'Z'").withZone(ZoneOffset.UTC)

    /** UTCTime up to 2049, GeneralizedTime from 2050, as RFC 5280 requires. */
    fun time(t: Instant): ByteArray {
        val year = t.atZone(ZoneOffset.UTC).year
        return if (year in 1950..2049) tlv(0x17, UTC.format(t).toByteArray(Charsets.US_ASCII))
        else tlv(0x18, GENERALIZED.format(t).toByteArray(Charsets.US_ASCII))
    }
}
